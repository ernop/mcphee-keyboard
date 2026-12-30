package com.fuseki.mcpheekeyboard.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Result of a live WebSocket handshake check against Gemini Transcribe Live from Settings. */
sealed interface VoiceTestResult {
    data class Success(val latencyMs: Long, val model: String) : VoiceTestResult
    data class Error(val code: String, val userMessage: String) : VoiceTestResult
}

/**
 * Primary-path voice engine backed by Google Gemini Transcribe Live (`models/gemini-transcribe-live-1`).
 * Captures 16 kHz mono 16-bit PCM via [AudioRecord] and streams directly over OkHttp WebSocket.
 */
internal class GeminiTranscribeEngineFactory(
    private val context: Context,
    private val configProvider: () -> LlmConfig,
    private val withheld: () -> Boolean,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val httpClient: OkHttpClient = sharedClient,
) : VoiceEngineFactory {

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
        if (withheld()) throw VoiceStartFailure(VoiceError.PRIVATE)
        val cfg = configProvider()
        if (cfg.unreadable != null) throw VoiceStartFailure(VoiceError.CONFIG)
        val apiKey = cfg.effectiveVoiceApiKey()
        if (apiKey.isBlank()) throw VoiceStartFailure(VoiceError.API_KEY_MISSING)
        if (!GeminiTranscribeProtocol.validHeader(apiKey)) throw VoiceStartFailure(VoiceError.AUTH_FAILED)
        val voiceCfg = cfg.effectiveVoiceTranscribe()
        return GeminiTranscribeLiveAdapter(
            apiKey = apiKey,
            withheld = withheld,
            model = voiceCfg.effectiveModel(),
            languageCodes = voiceCfg.effectiveLanguageCodes(),
            listener = listener,
            mainHandler = mainHandler,
            httpClient = httpClient,
        )
    }

    companion object {
        private const val TAG = "GeminiTranscribeLive"

        internal val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Opens a real WebSocket to Gemini Transcribe Live, sends a minimal `setup` frame, waits for
         * `setupComplete`, and closes immediately without recording audio.
         */
        suspend fun testConnection(
            apiKey: String,
            model: String,
            languageCodes: List<String>,
            sockets: WebSocket.Factory = sharedClient,
            timeoutMs: Long = sharedClient.connectTimeoutMillis.toLong(),
            now: () -> Long = SystemClock::uptimeMillis,
        ): VoiceTestResult {
            val cleanKey = apiKey.trim()
            if (cleanKey.isEmpty()) {
                return VoiceTestResult.Error(VoiceError.API_KEY_MISSING.code, VoiceError.API_KEY_MISSING.userMessage)
            }
            val normalizedModel = GeminiTranscribeProtocol.normalizeModel(model)
            val setupJson = GeminiTranscribeProtocol.buildSetupJson(
                model = normalizedModel,
                languageCodes = languageCodes,
                customVocabulary = emptyList(),
            )
            val startedMs = now()

            if (!GeminiTranscribeProtocol.validHeader(cleanKey)) {
                return VoiceTestResult.Error(VoiceError.AUTH_FAILED.code, "Invalid Gemini key format")
            }
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<VoiceTestResult> { cont ->
                    val settled = AtomicBoolean()
                    fun finish(result: VoiceTestResult, ws: WebSocket) {
                        if (!settled.compareAndSet(false, true)) return
                        if (result is VoiceTestResult.Success) ws.close(1000, "test_complete") else ws.cancel()
                        cont.resume(result)
                    }

                    val request = Request.Builder()
                        .url(GeminiTranscribeProtocol.WEBSOCKET_URL)
                        .header(GeminiTranscribeProtocol.API_KEY_HEADER, cleanKey)
                        .build()

                    val wsListener = object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (!settled.get() && !webSocket.send(setupJson)) {
                                finish(VoiceTestResult.Error(VoiceError.NETWORK.code, "Failed to send setup frame"), webSocket)
                            }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            handlePayload(webSocket, text)
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            handlePayload(webSocket, bytes.utf8())
                        }

                        private fun handlePayload(webSocket: WebSocket, payload: String) {
                            for (event in GeminiTranscribeProtocol.parseServerEvents(payload)) {
                                when (event) {
                                    GeminiServerEvent.SetupComplete -> {
                                        val latency = now() - startedMs
                                        finish(VoiceTestResult.Success(latency, normalizedModel), webSocket)
                                        return
                                    }
                                    is GeminiServerEvent.ProtocolError -> {
                                        val (err, msg) = GeminiTranscribeProtocol.mapProtocolError(event)
                                        finish(VoiceTestResult.Error(err.code, msg), webSocket)
                                        return
                                    }
                                    else -> Unit
                                }
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(1000, null)
                            val (err, msg) = GeminiTranscribeProtocol.mapCloseCode(code, reason)
                            finish(VoiceTestResult.Error(err.code, msg), webSocket)
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            val (err, msg) = GeminiTranscribeProtocol.mapCloseCode(code, reason)
                            finish(VoiceTestResult.Error(err.code, msg), webSocket)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (settled.get()) return
                            val (err, msg) = response?.let { GeminiTranscribeProtocol.mapHttpFailure(it.code) }
                                ?: GeminiTranscribeProtocol.mapTransportException(t)
                            Log.w(TAG, "VOICE_TEST_FAILED code=${err.code} http=${response?.code} err=${t.javaClass.simpleName}")
                            finish(VoiceTestResult.Error(err.code, msg), webSocket)
                        }
                    }

                    val ws = sockets.newWebSocket(request, wsListener)
                    cont.invokeOnCancellation {
                        if (settled.compareAndSet(false, true)) ws.cancel()
                    }
                }
            } ?: VoiceTestResult.Error(VoiceError.NETWORK_TIMEOUT.code, VoiceError.NETWORK_TIMEOUT.userMessage)
        }
    }
}

/** Accessed under the adapter lock. Only the recording thread can seal the audio stream. */
internal class VoiceAudioPipe(private val send: (String) -> Boolean) {
    private val opening = ArrayDeque<String>()
    var ready = false
        private set
    var drained = false
        private set
    var ended = false
        private set
    var hasAudio = false
        private set
    var closed = false
        private set

    fun audio(frame: String): Boolean {
        if (closed || drained) return false
        hasAudio = true
        if (ready) return send(frame)
        opening.addLast(frame)
        return true
    }

    fun setupComplete(): Boolean {
        if (closed || ready) return false
        ready = true
        while (opening.isNotEmpty()) {
            if (!send(opening.first())) return false
            opening.removeFirst()
        }
        return endIfReady()
    }

    fun captureFinished(): Boolean {
        if (closed || drained) return false
        drained = true
        return endIfReady()
    }

    private fun endIfReady(): Boolean {
        if (!ready || !drained) return true
        if (hasAudio && !send(GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON)) return false
        ended = true
        return true
    }

    fun close() {
        closed = true
        opening.clear()
    }
}

private class GeminiTranscribeLiveAdapter(
    private val apiKey: String,
    private val withheld: () -> Boolean,
    private val model: String,
    private val languageCodes: List<String>,
    private val listener: VoiceRecognizerListener,
    private val mainHandler: Handler,
    private val httpClient: OkHttpClient,
) : VoiceRecognizerAdapter {

    override val engine: String = GeminiTranscribeProtocol.ENGINE_NAME

    private val sendLock = Any()
    private val recordingActive = AtomicBoolean(false)
    private var webSocket: WebSocket? = null
    private val pipe = VoiceAudioPipe { frame -> checkNotNull(webSocket).send(frame) }
    private var rollover = false
    private var pendingSpeech = false
    private var openedAt = 0L
    private var setupMs = 0L
    private var timer: Runnable? = null

    override fun startListening(words: List<String>) {
        if (withheld() || words.isNotEmpty()) throw VoiceStartFailure(VoiceError.PRIVATE)
        val setupJson = GeminiTranscribeProtocol.buildSetupJson(
            model = model,
            languageCodes = languageCodes,
            customVocabulary = emptyList(),
        )
        Log.i(TAG, "VOICE_WS_OPEN vocab=${words.size}")

        val request = Request.Builder()
            .url(GeminiTranscribeProtocol.WEBSOCKET_URL)
            .header(GeminiTranscribeProtocol.API_KEY_HEADER, apiKey)
            .build()

        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ok = synchronized(sendLock) {
                    if (pipe.closed) return
                    webSocket.send(setupJson)
                }
                if (!ok) {
                    deliverError(VoiceError.NETWORK, "Failed to send voice setup")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerPayload(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerPayload(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketClose(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketClose(code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code
                val (err, msg) = if (httpCode != null) {
                    GeminiTranscribeProtocol.mapHttpFailure(httpCode)
                } else {
                    GeminiTranscribeProtocol.mapTransportException(t)
                }
                Log.w(TAG, "VOICE_WS_FAILURE code=${err.code} http=$httpCode err=${t.javaClass.simpleName}")
                deliverError(err, msg)
            }
        }

        synchronized(sendLock) {
            if (pipe.closed) return
            openedAt = SystemClock.elapsedRealtime()
            webSocket = httpClient.newWebSocket(request, wsListener)
            armTimer(httpClient.connectTimeoutMillis.toLong()) {
                deliverError(VoiceError.NETWORK_TIMEOUT, "Voice setup timed out")
            }
            recordingActive.set(true)
        }
        startAudioCapture()
    }

    override fun stopListening() = synchronized(sendLock) {
        recordingActive.set(false)
    }

    override fun cancel() = synchronized(sendLock) { closeLocked(success = false) }

    override fun destroy() = cancel()

    private fun closeLocked(success: Boolean) {
        if (pipe.closed) return
        pipe.close()
        recordingActive.set(false)
        clearTimer()
        val ws = webSocket
        webSocket = null
        if (success) ws?.close(1000, "done") else ws?.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun startAudioCapture() {
        val minBuf = AudioRecord.getMinBufferSize(
            GeminiTranscribeProtocol.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            Log.e(TAG, "VOICE_AUDIO_MINBUF_INVALID minBuf=$minBuf")
            deliverError(VoiceError.AUDIO, "Microphone audio configuration unsupported")
            return
        }
        val bufferBytes = maxOf(minBuf * 2, GeminiTranscribeProtocol.CHUNK_BYTES * 8)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                GeminiTranscribeProtocol.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrElse { err ->
            Log.e(TAG, "VOICE_AUDIO_INIT_ERR err=${err.javaClass.simpleName}")
            deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "VOICE_AUDIO_UNINITIALIZED state=${recorder.state}")
            runCatching { recorder.release() }
            deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
            return
        }

        val thread = Thread({
            try {
                if (!recordingActive.get()) return@Thread
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    Log.e(TAG, "VOICE_AUDIO_START_FAILED state=${recorder.recordingState}")
                    deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
                    return@Thread
                }

                val chunk = ByteArray(GeminiTranscribeProtocol.CHUNK_BYTES)
                var filled = 0
                while (recordingActive.get()) {
                    val toRead = minOf(chunk.size - filled, READ_SLICE_BYTES)
                    val read = recorder.read(chunk, filled, toRead)
                    if (read <= 0) {
                        Log.e(TAG, "VOICE_AUDIO_READ_ERROR code=$read")
                        deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
                        break
                    }
                    filled += read
                    if (filled >= chunk.size) {
                        enqueueOrSendAudio(chunk, filled)
                        filled = 0
                    }
                }
                if (filled > 0) {
                    enqueueOrSendAudio(chunk, filled)
                }
            } catch (err: RuntimeException) {
                Log.e(TAG, "VOICE_AUDIO_LOOP_ERR err=${err.javaClass.simpleName}")
                deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
            } finally {
                recorder.release()
                synchronized(sendLock) {
                    if (!pipe.closed) {
                        if (!pipe.captureFinished()) sendFailed()
                        else if (pipe.ended) waitForTail()
                    }
                }
            }
        }, "McPheeVoiceAudio")
        thread.start()
    }

    private fun enqueueOrSendAudio(pcm: ByteArray, length: Int) {
        val b64 = Base64.encodeToString(pcm, 0, length, Base64.NO_WRAP)
        val frame = GeminiTranscribeProtocol.buildAudioChunkJson(b64)
        synchronized(sendLock) {
            if (!pipe.closed && !pipe.audio(frame)) sendFailed()
        }
    }

    private fun sendFailed() = deliverError(VoiceError.NETWORK, "Voice stream write rejected")

    private fun handleServerPayload(payload: String) {
        val events = GeminiTranscribeProtocol.parseServerEvents(payload)
        synchronized(sendLock) {
            for (event in events) {
                if (pipe.closed) return
                when (event) {
                    GeminiServerEvent.SetupComplete -> {
                        clearTimer()
                        setupMs = SystemClock.elapsedRealtime() - openedAt
                        if (!pipe.setupComplete()) return sendFailed()
                        if (!pipe.ended) mainHandler.post { listener.onReadyForSpeech() }
                    }
                    GeminiServerEvent.ActivityStart -> {
                        pendingSpeech = true
                        mainHandler.post { listener.onBeginningOfSpeech() }
                    }
                    is GeminiServerEvent.InterimTranscript -> {
                        pendingSpeech = true
                        mainHandler.post { listener.onPartialText(event.text) }
                    }
                    is GeminiServerEvent.FinalTranscript -> {
                        pendingSpeech = false
                        val heard = HeardSpeech(event.text, HeardWord.unknown(event.text), otherReadings = null)
                        mainHandler.post { listener.onSegment(heard) }
                    }
                    GeminiServerEvent.TurnComplete -> Unit // An earlier turn may finish while the last audio is in flight.
                    GeminiServerEvent.ActivityEnd -> mainHandler.post { listener.onEndOfSpeech() }
                    is GeminiServerEvent.GoAway -> {
                        if (!pipe.ready) return deliverError(VoiceError.SERVER, "Voice session expired during setup")
                        rollover = true
                        recordingActive.set(false)
                    }
                    is GeminiServerEvent.ProtocolError -> {
                        val (err, msg) = GeminiTranscribeProtocol.mapProtocolError(event)
                        return deliverError(err, msg)
                    }
                }
            }
            if (pipe.ended && events.isNotEmpty()) waitForTail()
        }
    }

    private fun handleSocketClose(code: Int, reason: String) {
        synchronized(sendLock) {
            if (pipe.closed) return
            if (code == 1000 && pipe.ended && !pendingSpeech && webSocket?.queueSize() == 0L) {
                finishLocked()
            } else {
                val (err, msg) = GeminiTranscribeProtocol.mapCloseCode(code, reason)
                deliverError(err, msg)
            }
        }
    }

    private fun deliverError(error: VoiceError, userMessage: String) {
        synchronized(sendLock) {
            if (pipe.closed) return
            closeLocked(success = false)
            mainHandler.post { listener.onError(error, userMessage) }
        }
    }

    private fun finishLocked() {
        closeLocked(success = true)
        mainHandler.post {
            if (rollover) listener.onEndOfSegmentedSession() else listener.onFinal(null)
        }
    }

    // Silence need not produce a server event. Allow a setup round trip plus a frame
    // after the latest event. Never count outstanding speech or queued bytes as silence.
    private fun waitForTail() {
        if (pipe.closed) return
        if (!pipe.hasAudio) return finishLocked()
        val delay = if (pendingSpeech) httpClient.writeTimeoutMillis.toLong()
            else setupMs + GeminiTranscribeProtocol.CHUNK_DURATION_MS
        armTimer(delay) {
            if (pendingSpeech || checkNotNull(webSocket).queueSize() != 0L) {
                deliverError(VoiceError.NETWORK_TIMEOUT, "Last audio not confirmed")
            } else finishLocked()
        }
    }

    private fun armTimer(delay: Long, expired: () -> Unit) {
        clearTimer()
        val task = object : Runnable {
            override fun run() = synchronized(sendLock) {
                if (timer === this && !pipe.closed) expired()
            }
        }
        timer = task
        mainHandler.postDelayed(task, delay)
    }

    private fun clearTimer() {
        timer?.let(mainHandler::removeCallbacks)
        timer = null
    }

    private companion object {
        const val TAG = "GeminiTranscribeLive"
        const val READ_SLICE_BYTES = GeminiTranscribeProtocol.CHUNK_BYTES / 2
    }
}
