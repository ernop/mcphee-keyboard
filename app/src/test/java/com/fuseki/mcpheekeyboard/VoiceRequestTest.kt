package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.voice.GeminiServerEvent
import com.fuseki.mcpheekeyboard.voice.GeminiTranscribeEngineFactory
import com.fuseki.mcpheekeyboard.voice.VoiceTestResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import com.fuseki.mcpheekeyboard.voice.GeminiTranscribeProtocol
import com.fuseki.mcpheekeyboard.voice.VoiceError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Verifies the Gemini Transcribe Live wire protocol, event parsing, error mapping, and
 * primary-path Android engine wiring (no SpeechRecognizer leftovers, key strictly in header).
 */
class VoiceRequestTest {
    private class Socket : WebSocket, WebSocket.Factory {
        lateinit var listener: WebSocketListener
        var cancelled = 0
        var closed = 0
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            this.listener = listener
            return this
        }
        override fun cancel() { cancelled++ }
        override fun close(code: Int, reason: String?): Boolean { closed++; return true }
        override fun queueSize() = 0L
        override fun request(): Request = error("unexpected request")
        override fun send(text: String) = error("unexpected frame")
        override fun send(bytes: ByteString) = error("unexpected bytes")
    }

    @Test
    fun connectionCheckSettlesOnlyOnceOnTimeoutCancellationOrSetup() = runTest {
        suspend fun handshake(s: Socket) = GeminiTranscribeEngineFactory.testConnection(
            "synthetic", "test-model", emptyList(), s, 100, now = { 42L },
        )
        val timeout = Socket()
        assertEquals(VoiceError.NETWORK_TIMEOUT.code, (handshake(timeout) as VoiceTestResult.Error).code)
        val cancelled = Socket()
        async(start = CoroutineStart.UNDISPATCHED) { handshake(cancelled) }.cancelAndJoin()
        val ready = """{"setupComplete":{}}"""
        for (s in listOf(timeout, cancelled)) {
            s.listener.onMessage(s, ready)
            assertEquals(1 to 0, s.cancelled to s.closed)
        }
        val ok = Socket()
        val result = async(start = CoroutineStart.UNDISPATCHED) { handshake(ok) }
        ok.listener.onMessage(ok, ready)
        ok.listener.onMessage(ok, ready)
        assertTrue(result.await() is VoiceTestResult.Success)
        assertEquals(0 to 1, ok.cancelled to ok.closed)
    }


    @Test
    fun setupFrameEncodesModelLanguagesAndCustomVocabulary() {
        val raw = GeminiTranscribeProtocol.buildSetupJson(
            model = "gemini-transcribe-live-1",
            languageCodes = listOf("en-US", " en-US ", ""),
            customVocabulary = listOf("McPhee", "Cupertino", "mcphee", "  Kitka ", "Portner"),
        )
        val root = Json.parseToJsonElement(raw).jsonObject
        val setup = root.getValue("setup").jsonObject
        assertEquals("models/gemini-transcribe-live-1", setup.getValue("model").jsonPrimitive.content)
        assertEquals(
            listOf("TEXT"),
            setup.getValue("generationConfig").jsonObject.getValue("responseModalities").jsonArray.map { it.jsonPrimitive.content },
        )
        val transcribe = setup.getValue("inputAudioTranscription").jsonObject
        assertEquals("VERBATIM", transcribe.getValue("mode").jsonPrimitive.content)
        assertEquals(listOf("en-US"), transcribe.getValue("languageCodes").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            listOf("McPhee", "Cupertino", "Kitka", "Portner"),
            transcribe.getValue("customVocabulary").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun setupFrameOmitsEmptyLanguagesAndVocabularyAndNormalizesModelPrefix() {
        val raw = GeminiTranscribeProtocol.buildSetupJson(
            model = "/models/gemini-transcribe-live-1",
            languageCodes = emptyList(),
            customVocabulary = listOf("", "   "),
        )
        val setup = Json.parseToJsonElement(raw).jsonObject.getValue("setup").jsonObject
        assertEquals("models/gemini-transcribe-live-1", setup.getValue("model").jsonPrimitive.content)
        val transcribe = setup.getValue("inputAudioTranscription").jsonObject
        assertFalse("languageCodes omitted for auto-detect", "languageCodes" in transcribe)
        assertFalse("empty customVocabulary omitted", "customVocabulary" in transcribe)
        assertEquals("models/gemini-transcribe-live-1", GeminiTranscribeProtocol.normalizeModel("  "))
    }

    @Test
    fun customVocabularyHonorsExternalMaxLimitAndPriorityOrder() {
        val words = (1..1_250).map { "Term$it" }
        val sanitized = GeminiTranscribeProtocol.sanitizeVocabulary(words)
        assertEquals(GeminiTranscribeProtocol.MAX_CUSTOM_VOCABULARY, sanitized.size)
        assertEquals("Term1", sanitized.first())
        assertEquals("Term1000", sanitized.last())
    }

    @Test
    fun onlyDrainedCaptureCanSendEndEvenWhenStopOvertakesSetup() {
        for (setupAt in listOf(0, 1, 2)) {
            val sent = mutableListOf<String>()
            val pipe = com.fuseki.mcpheekeyboard.voice.VoiceAudioPipe(sent::add)
            if (setupAt == 0) assertTrue(pipe.setupComplete())
            val frames = (0..60).map(Int::toString) + "last partial"
            frames.forEach { assertTrue(pipe.audio(it)) }
            if (setupAt == 1) assertTrue(pipe.setupComplete())
            assertFalse(pipe.ended)
            assertTrue(pipe.captureFinished())
            if (setupAt == 2) assertTrue(pipe.setupComplete())
            assertTrue(pipe.ended)
            assertFalse(pipe.captureFinished())
            assertFalse(pipe.audio("late"))
            assertEquals(frames + GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON, sent)
        }
    }

    @Test
    fun cancelledAndRejectedStreamsNeverReportAFlush() {
        val cancelled = com.fuseki.mcpheekeyboard.voice.VoiceAudioPipe { error("sent after cancel") }
        cancelled.audio("early")
        cancelled.close()
        assertFalse(cancelled.setupComplete())
        assertFalse(cancelled.captureFinished())
        for (reject in listOf("audio", GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON)) {
            val pipe = com.fuseki.mcpheekeyboard.voice.VoiceAudioPipe { it != reject }
            pipe.audio("audio")
            assertFalse(pipe.setupComplete() && pipe.captureFinished())
            assertFalse(pipe.ended)
        }
        assertFalse(GeminiTranscribeProtocol.validHeader("line\nbreak"))
        assertTrue(GeminiTranscribeProtocol.validHeader("fake-key"))
    }

    @Test
    fun audioChunkAndStreamEndFramesMatchGeminiLiveWireFormat() {
        val chunk = Json.parseToJsonElement(GeminiTranscribeProtocol.buildAudioChunkJson("AAECAw==")).jsonObject
        val audio = chunk.getValue("realtimeInput").jsonObject.getValue("audio").jsonObject
        assertEquals("audio/pcm;rate=16000", audio.getValue("mimeType").jsonPrimitive.content)
        assertEquals("AAECAw==", audio.getValue("data").jsonPrimitive.content)
        assertEquals(3_200, GeminiTranscribeProtocol.CHUNK_BYTES)

        val end = Json.parseToJsonElement(GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON).jsonObject
        assertEquals("true", end.getValue("realtimeInput").jsonObject.getValue("audioStreamEnd").jsonPrimitive.content)
    }

    @Test
    fun parsesAllObservedGeminiLiveServerFramesInOrder() {
        assertEquals(listOf(GeminiServerEvent.SetupComplete), GeminiTranscribeProtocol.parseServerEvents("""{"setupComplete":{}}"""))
        assertEquals(
            listOf(GeminiServerEvent.ActivityStart),
            GeminiTranscribeProtocol.parseServerEvents("""{"serverContent":{},"voiceActivity":{"type":"ACTIVITY_START","audioOffset":"0.400s"}}"""),
        )
        assertEquals(
            listOf(GeminiServerEvent.InterimTranscript("Hello from McPhee")),
            GeminiTranscribeProtocol.parseServerEvents("""{"serverContent":{"interimInputTranscription":{"text":" Hello from McPhee "}}}"""),
        )
        assertEquals(
            listOf(
                GeminiServerEvent.FinalTranscript("Testing live transcription in Cupertino with Kitka and Portner."),
                GeminiServerEvent.TurnComplete,
                GeminiServerEvent.ActivityEnd,
            ),
            GeminiTranscribeProtocol.parseServerEvents(
                """{"serverContent":{"inputTranscription":{"text":" Testing live transcription in Cupertino with Kitka and Portner."},"generationComplete":true},"voiceActivity":{"type":"ACTIVITY_END","audioOffset":"7.720s"}}""",
            ),
        )
        assertEquals(
            listOf(GeminiServerEvent.GoAway("30s")),
            GeminiTranscribeProtocol.parseServerEvents("""{"goAway":{"timeLeft":"30s"}}"""),
        )
        assertEquals(
            listOf(GeminiServerEvent.ProtocolError(403, "PERMISSION_DENIED", "API key not valid")),
            GeminiTranscribeProtocol.parseServerEvents("""{"error":{"code":403,"status":"PERMISSION_DENIED","message":"API key not valid"}}"""),
        )
        // Blank transcriptions and malformed frames produce no bogus events.
        assertEquals(emptyList<GeminiServerEvent>(), GeminiTranscribeProtocol.parseServerEvents("""{"serverContent":{"interimInputTranscription":{"text":"   "}}}"""))
        for (bad in listOf("not json", """{"setupComplete":false}""", """{"serverContent":{"inputTranscription":{"text":[]}}}""")) {
            assertTrue(GeminiTranscribeProtocol.parseServerEvents(bad).single() is GeminiServerEvent.ProtocolError)
        }
    }

    @Test
    fun mapsHttpCloseProtocolAndTransportErrorsWithoutLeakingSecrets() {
        assertEquals(VoiceError.AUTH_FAILED, GeminiTranscribeProtocol.mapHttpFailure(401).first)
        assertEquals(VoiceError.AUTH_FAILED, GeminiTranscribeProtocol.mapHttpFailure(403).first)
        assertEquals(VoiceError.RATE_LIMITED, GeminiTranscribeProtocol.mapHttpFailure(429).first)
        assertEquals(VoiceError.SERVER, GeminiTranscribeProtocol.mapHttpFailure(503).first)

        val secret = "fake-gemini-key-not-to-echo-12345"
        val (authErr, authMsg) = GeminiTranscribeProtocol.mapCloseCode(1008, "API key $secret not valid")
        assertEquals(VoiceError.AUTH_FAILED, authErr)
        assertFalse(secret in authMsg)

        val (protoErr, protoMsg) = GeminiTranscribeProtocol.mapProtocolError(
            GeminiServerEvent.ProtocolError(403, "PERMISSION_DENIED", "API key $secret invalid"),
        )
        assertEquals(VoiceError.AUTH_FAILED, protoErr)
        assertFalse(secret in protoMsg)

        assertEquals(VoiceError.NETWORK_TIMEOUT, GeminiTranscribeProtocol.mapTransportException(SocketTimeoutException("timeout")).first)
        assertEquals(VoiceError.NETWORK, GeminiTranscribeProtocol.mapTransportException(IOException("reset")).first)
    }

    @Test
    fun primaryPathUsesGeminiLiveOnlyAndSendsApiKeyStrictlyInHeader() {
        val allMain = ServiceSource.main.walk().filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        for (obsolete in listOf("SpeechRecognizer", "RecognitionListener", "createOnDeviceSpeechRecognizer", "AndroidVoiceEngineFactory")) {
            assertFalse("obsolete Android speech backend removed: $obsolete", obsolete in allMain)
        }
        val manifest = Files.readString(Path.of("src/main/AndroidManifest.xml"))
        assertFalse("obsolete RecognitionService query removed", "android.speech.RecognitionService" in manifest)

        val protocol = ServiceSource.main.resolve("voice/GeminiTranscribeProtocol.kt").readText()
        assertFalse("API key never in WebSocket URL query string", "key=" in protocol)

        val engine = ServiceSource.main.resolve("voice/GeminiTranscribeLiveEngine.kt").readText()
        assertTrue("API key passed via header", ".header(GeminiTranscribeProtocol.API_KEY_HEADER," in engine)
        assertTrue("text frames handled", "override fun onMessage(webSocket: WebSocket, text: String)" in engine)
        assertTrue("binary UTF-8 frames handled", "override fun onMessage(webSocket: WebSocket, bytes: ByteString)" in engine)
        assertTrue("16 kHz mono PCM16 capture", "AudioFormat.ENCODING_PCM_16BIT" in engine)
    }
}
