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
import java.util.concurrent.atomic.AtomicReference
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
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val httpClient: OkHttpClient = sharedClient,
) : VoiceEngineFactory {

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun hasApiKey(): Boolean = configProvider().effectiveVoiceApiKey().isNotBlank()

    override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
        val cfg = configProvider()
        val apiKey = cfg.effectiveVoiceApiKey()
        if (apiKey.isBlank()) return null
        val voiceCfg = cfg.effectiveVoiceTranscribe()
        return GeminiTranscribeLiveAdapter(
            apiKey = apiKey,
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
            httpClient: OkHttpClient = sharedClient,
        ): VoiceTestResult {
            val cleanKey = apiKey.trim()
            if (cleanKey.isEmpty()) {
                return VoiceTestResult.Error(VoiceError.API_KEY_MISSING.code, VoiceError.API_KEY_MISSING.userMessage)
            }
            val normalizedModel = GeminiTranscribeProtocol.normalizeModel(model)
            val setupJson = GeminiTranscribeProtocol.buildSetupJson(
                model = normalizedModel,
                languageCodes = emptyList(),
                customVocabulary = emptyList(),
            )
            val startedMs = SystemClock.uptimeMillis()

            return suspendCancellableCoroutine { cont ->
                val settled = AtomicBoolean(false)
                var wsRef: WebSocket? = null
                val timeoutHandler = Handler(Looper.getMainLooper())
                val timeoutTask = Runnable {
                    if (settled.compareAndSet(false, true)) {
                        wsRef?.cancel()
                        cont.resume(VoiceTestResult.Error(VoiceError.NETWORK_TIMEOUT.code, VoiceError.NETWORK_TIMEOUT.userMessage))
                    }
                }
                timeoutHandler.postDelayed(timeoutTask, TEST_TIMEOUT_MS)

                fun finish(result: VoiceTestResult, ws: WebSocket? = wsRef) {
                    if (!settled.compareAndSet(false, true)) return
                    timeoutHandler.removeCallbacks(timeoutTask)
                    if (result is VoiceTestResult.Success) {
                        runCatching { ws?.close(1000, "test_complete") }
                    } else {
                        runCatching { ws?.cancel() }
                    }
                    cont.resume(result)
                }

                val request = Request.Builder()
                    .url(GeminiTranscribeProtocol.WEBSOCKET_URL)
                    .header(GeminiTranscribeProtocol.API_KEY_HEADER, cleanKey)
                    .build()

                val wsListener = object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (!webSocket.send(setupJson)) {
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
                                    val latency = (SystemClock.uptimeMillis() - startedMs).coerceAtLeast(1L)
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
                        val (err, msg) = response?.let { GeminiTranscribeProtocol.mapHttpFailure(it.code) }
                            ?: GeminiTranscribeProtocol.mapTransportException(t)
                        Log.w(TAG, "VOICE_TEST_FAILED code=${err.code} http=${response?.code} err=${t.javaClass.simpleName}")
                        finish(VoiceTestResult.Error(err.code, msg), webSocket)
                    }
                }

                val ws = httpClient.newWebSocket(request, wsListener)
                wsRef = ws
                cont.invokeOnCancellation {
                    timeoutHandler.removeCallbacks(timeoutTask)
                    if (settled.compareAndSet(false, true)) {
                        runCatching { ws.cancel() }
                    }
                }
            }
        }

        private const val TEST_TIMEOUT_MS = 10_000L
    }
}

private class GeminiTranscribeLiveAdapter(
    private val apiKey: String,
    private val model: String,
    private val languageCodes: List<String>,
    private val listener: VoiceRecognizerListener,
    private val mainHandler: Handler,
    private val httpClient: OkHttpClient,
) : VoiceRecognizerAdapter {

    override val engine: String = GeminiTranscribeProtocol.ENGINE_NAME

    private val sendLock = Any()
    private val recordingActive = AtomicBoolean(false)
    private val preSetupQueue = ArrayDeque<String>()

    private var webSocket: WebSocket? = null
    private var captureThread: Thread? = null
    private var setupComplete = false
    private var stopping = false
    private var closed = false
    private var terminalDelivered = false
    private var speechActive = false
    private var hasUnfinalizedSpeech = false
    private var sentAudioSinceLastFinal = false
    private val flushTimeoutTask = AtomicReference<Runnable?>(null)

    override fun startListening(words: List<String>) {
        val cleanVocab = GeminiTranscribeProtocol.sanitizeVocabulary(words)
        val setupJson = GeminiTranscribeProtocol.buildSetupJson(
            model = model,
            languageCodes = languageCodes,
            customVocabulary = cleanVocab,
        )
        Log.i(TAG, "VOICE_WS_OPEN model=${GeminiTranscribeProtocol.normalizeModel(model)} vocab=${cleanVocab.size}")

        val request = Request.Builder()
            .url(GeminiTranscribeProtocol.WEBSOCKET_URL)
            .header(GeminiTranscribeProtocol.API_KEY_HEADER, apiKey)
            .build()

        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ok = synchronized(sendLock) {
                    if (closed) false else webSocket.send(setupJson)
                }
                if (!ok) {
                    deliverError(VoiceError.NETWORK, "Failed to send voice setup")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerPayload(webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerPayload(webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runCatching { webSocket.close(1000, null) }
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
            if (closed) return
            webSocket = httpClient.newWebSocket(request, wsListener)
        }
        startAudioCapture()
    }

    override fun stopListening() {
        recordingActive.set(false)
        var immediateFinal = false
        var flushTimeoutMs = 0L
        var wsToClose: WebSocket? = null

        synchronized(sendLock) {
            if (closed || terminalDelivered || stopping) return
            stopping = true
            val ws = webSocket
            if (!setupComplete) {
                if (preSetupQueue.isEmpty()) {
                    // Nothing captured before user stopped; finish immediately without waiting on handshake.
                    closed = true
                    terminalDelivered = true
                    wsToClose = ws
                    immediateFinal = true
                }
                // Otherwise, wait for setupComplete to drain preSetupQueue + send audioStreamEnd.
            } else if (!hasUnfinalizedSpeech && !speechActive && !sentAudioSinceLastFinal) {
                closed = true
                terminalDelivered = true
                wsToClose = ws
                immediateFinal = true
            } else {
                ws?.send(GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON)
                flushTimeoutMs = if (hasUnfinalizedSpeech || speechActive) {
                    STOP_FLUSH_ACTIVE_SPEECH_MS
                } else {
                    STOP_FLUSH_IDLE_TRAIL_MS
                }
            }
        }

        wsToClose?.let { runCatching { it.close(1000, "done") } }
        if (immediateFinal) {
            mainHandler.post { listener.onFinal(null) }
        } else if (flushTimeoutMs > 0L) {
            armFlushTimeout(flushTimeoutMs)
        }
    }

    override fun cancel() {
        val wsToClose: WebSocket?
        synchronized(sendLock) {
            closed = true
            terminalDelivered = true
            preSetupQueue.clear()
            wsToClose = webSocket
            webSocket = null
        }
        recordingActive.set(false)
        clearFlushTimeout()
        wsToClose?.let { runCatching { it.close(1000, "cancelled") } }
    }

    override fun destroy() {
        val wsToCancel: WebSocket?
        synchronized(sendLock) {
            closed = true
            terminalDelivered = true
            preSetupQueue.clear()
            wsToCancel = webSocket
            webSocket = null
        }
        recordingActive.set(false)
        clearFlushTimeout()
        wsToCancel?.let { runCatching { it.cancel() } }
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

        recordingActive.set(true)
        val thread = Thread({
            try {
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
                    if (read < 0) {
                        if (recordingActive.get()) {
                            Log.e(TAG, "VOICE_AUDIO_READ_ERROR code=$read")
                            deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
                        }
                        break
                    }
                    if (read == 0) continue
                    filled += read
                    if (filled >= chunk.size) {
                        enqueueOrSendAudio(chunk, filled)
                        filled = 0
                    }
                }
                if (filled > 0) {
                    enqueueOrSendAudio(chunk, filled)
                }
            } catch (err: Throwable) {
                if (recordingActive.get()) {
                    Log.e(TAG, "VOICE_AUDIO_LOOP_ERR err=${err.javaClass.simpleName}")
                    deliverError(VoiceError.AUDIO, VoiceError.AUDIO.userMessage)
                }
            } finally {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder.release() }
            }
        }, "McPheeVoiceAudio")
        captureThread = thread
        thread.start()
    }

    private fun enqueueOrSendAudio(pcm: ByteArray, length: Int) {
        val b64 = Base64.encodeToString(pcm, 0, length, Base64.NO_WRAP)
        val frame = GeminiTranscribeProtocol.buildAudioChunkJson(b64)
        synchronized(sendLock) {
            if (closed || stopping) return
            if (!setupComplete) {
                // Keep a short ring of opening audio while WebSocket setup completes (~200 ms).
                if (preSetupQueue.size >= MAX_PRE_SETUP_CHUNKS) {
                    preSetupQueue.removeFirst()
                }
                preSetupQueue.addLast(frame)
            } else {
                sentAudioSinceLastFinal = true
                webSocket?.send(frame)
            }
        }
    }

    private fun handleServerPayload(ws: WebSocket, payload: String) {
        val events = GeminiTranscribeProtocol.parseServerEvents(payload)
        if (events.isEmpty()) return

        for (event in events) {
            when (event) {
                GeminiServerEvent.SetupComplete -> handleSetupComplete(ws)
                GeminiServerEvent.ActivityStart -> {
                    synchronized(sendLock) {
                        if (closed || terminalDelivered) return
                        speechActive = true
                        hasUnfinalizedSpeech = true
                    }
                    mainHandler.post { listener.onBeginningOfSpeech() }
                }
                is GeminiServerEvent.InterimTranscript -> {
                    synchronized(sendLock) {
                        if (closed || terminalDelivered) return
                        hasUnfinalizedSpeech = true
                    }
                    mainHandler.post { listener.onPartialText(event.text) }
                }
                is GeminiServerEvent.FinalTranscript -> handleFinalTranscript(ws, event.text)
                GeminiServerEvent.TurnComplete -> handleTurnComplete(ws)
                GeminiServerEvent.ActivityEnd -> {
                    synchronized(sendLock) {
                        if (closed || terminalDelivered) return
                        speechActive = false
                    }
                    mainHandler.post { listener.onEndOfSpeech() }
                }
                is GeminiServerEvent.GoAway -> handleServerEndOfSession(ws)
                is GeminiServerEvent.ProtocolError -> {
                    val (err, msg) = GeminiTranscribeProtocol.mapProtocolError(event)
                    Log.w(TAG, "VOICE_PROTOCOL_ERROR code=${err.code} status=${event.status} grpc=${event.code}")
                    deliverError(err, msg)
                    return
                }
            }
        }
    }

    private fun handleSetupComplete(ws: WebSocket) {
        var shouldSendEnd = false
        var immediateFinal = false
        synchronized(sendLock) {
            if (closed || terminalDelivered) return
            setupComplete = true
            while (preSetupQueue.isNotEmpty()) {
                sentAudioSinceLastFinal = true
                ws.send(preSetupQueue.removeFirst())
            }
            if (stopping) {
                if (sentAudioSinceLastFinal) {
                    ws.send(GeminiTranscribeProtocol.AUDIO_STREAM_END_JSON)
                    shouldSendEnd = true
                } else {
                    closed = true
                    terminalDelivered = true
                    immediateFinal = true
                }
            }
        }

        if (immediateFinal) {
            runCatching { ws.close(1000, "done") }
            mainHandler.post { listener.onFinal(null) }
        } else if (shouldSendEnd) {
            armFlushTimeout(STOP_FLUSH_ACTIVE_SPEECH_MS)
        } else {
            mainHandler.post { listener.onReadyForSpeech() }
        }
    }

    private fun handleFinalTranscript(ws: WebSocket, text: String) {
        val heard = HeardSpeech(text, HeardWord.unknown(text), otherReadings = null)
        val finishNow: Boolean
        synchronized(sendLock) {
            if (closed || terminalDelivered) return
            hasUnfinalizedSpeech = false
            sentAudioSinceLastFinal = false
            finishNow = stopping
            if (finishNow) {
                closed = true
                terminalDelivered = true
            }
        }
        if (finishNow) {
            clearFlushTimeout()
            runCatching { ws.close(1000, "done") }
            mainHandler.post { listener.onFinal(heard) }
        } else {
            mainHandler.post { listener.onSegment(heard) }
        }
    }

    private fun handleTurnComplete(ws: WebSocket) {
        val finishNow: Boolean
        synchronized(sendLock) {
            if (closed || terminalDelivered) return
            hasUnfinalizedSpeech = false
            finishNow = stopping
            if (finishNow) {
                closed = true
                terminalDelivered = true
            }
        }
        if (finishNow) {
            clearFlushTimeout()
            runCatching { ws.close(1000, "done") }
            mainHandler.post { listener.onFinal(null) }
        }
    }

    private fun handleServerEndOfSession(ws: WebSocket) {
        val deliverEnd: Boolean
        val deliverFinal: Boolean
        synchronized(sendLock) {
            if (closed || terminalDelivered) return
            closed = true
            terminalDelivered = true
            deliverFinal = stopping
            deliverEnd = !stopping
        }
        recordingActive.set(false)
        clearFlushTimeout()
        runCatching { ws.close(1000, "go_away") }
        if (deliverFinal) {
            mainHandler.post { listener.onFinal(null) }
        } else if (deliverEnd) {
            mainHandler.post { listener.onEndOfSegmentedSession() }
        }
    }

    private fun handleSocketClose(code: Int, reason: String) {
        val deliverFinal: Boolean
        val deliverEnd: Boolean
        val deliverErr: Pair<VoiceError, String>?
        synchronized(sendLock) {
            if (closed || terminalDelivered) return
            closed = true
            terminalDelivered = true
            if (code == 1000) {
                deliverFinal = stopping
                deliverEnd = !stopping
                deliverErr = null
            } else {
                deliverFinal = false
                deliverEnd = false
                deliverErr = GeminiTranscribeProtocol.mapCloseCode(code, reason)
            }
        }
        recordingActive.set(false)
        clearFlushTimeout()
        when {
            deliverFinal -> mainHandler.post { listener.onFinal(null) }
            deliverEnd -> mainHandler.post { listener.onEndOfSegmentedSession() }
            deliverErr != null -> {
                Log.w(TAG, "VOICE_WS_CLOSED code=$code mapped=${deliverErr.first.code}")
                mainHandler.post { listener.onError(deliverErr.first, deliverErr.second) }
            }
        }
    }

    private fun deliverError(error: VoiceError, userMessage: String) {
        val wsToClose: WebSocket?
        synchronized(sendLock) {
            if (terminalDelivered) return
            closed = true
            terminalDelivered = true
            preSetupQueue.clear()
            wsToClose = webSocket
            webSocket = null
        }
        recordingActive.set(false)
        clearFlushTimeout()
        wsToClose?.let { runCatching { it.cancel() } }
        mainHandler.post { listener.onError(error, userMessage) }
    }

    private fun armFlushTimeout(delayMs: Long) {
        val task = Runnable {
            val wsToClose: WebSocket?
            val shouldFinish: Boolean
            synchronized(sendLock) {
                shouldFinish = !terminalDelivered
                if (shouldFinish) {
                    closed = true
                    terminalDelivered = true
                }
                wsToClose = webSocket
                webSocket = null
            }
            if (shouldFinish) {
                wsToClose?.let { runCatching { it.close(1000, "flush_timeout") } }
                listener.onFinal(null)
            }
        }
        flushTimeoutTask.getAndSet(task)?.let(mainHandler::removeCallbacks)
        mainHandler.postDelayed(task, delayMs)
    }

    private fun clearFlushTimeout() {
        flushTimeoutTask.getAndSet(null)?.let(mainHandler::removeCallbacks)
    }

    private companion object {
        const val TAG = "GeminiTranscribeLive"
        const val READ_SLICE_BYTES = GeminiTranscribeProtocol.CHUNK_BYTES / 2
        const val MAX_PRE_SETUP_CHUNKS = 40
        const val STOP_FLUSH_ACTIVE_SPEECH_MS = 2_000L
        const val STOP_FLUSH_IDLE_TRAIL_MS = 450L
    }
}
