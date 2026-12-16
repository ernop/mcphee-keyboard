package com.fuseki.mcpheekeyboard.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import java.util.Locale

/** Pure-Kotlin dictation text formatting and SpeechRecognizer error mapping (shared with JVM tests). */
object VoiceTextFormatter {

    private val SENTENCE_END = charArrayOf('.', '!', '?', '\n')

    /**
     * Formats [spokenText] for clean insertion after [textBeforeCursor]:
     * - Trims outer whitespace.
     * - Capitalizes the leading letter when at the start of a field or sentence.
     * - Prepends a space when [SwipeTextHelper.needsLeadingSpace] requires separation.
     * - Appends a trailing space so the user can keep typing or speaking immediately.
     */
    fun formatDictationInsertion(
        spokenText: String,
        textBeforeCursor: String,
        appendTrailingSpace: Boolean = true,
    ): String {
        val trimmed = spokenText.trim()
        if (trimmed.isEmpty()) return ""
        val atSentenceStart = shouldCapitalizeAfter(textBeforeCursor)
        val cased = if (atSentenceStart && trimmed[0].isLowerCase()) {
            trimmed.replaceFirstChar { it.titlecase(Locale.US) }
        } else {
            trimmed
        }
        val leading = if (SwipeTextHelper.needsLeadingSpace(textBeforeCursor)) " " else ""
        val trailing = if (appendTrailingSpace) " " else ""
        return leading + cased + trailing
    }

    fun shouldCapitalizeAfter(textBeforeCursor: String): Boolean {
        val trimmedEnd = textBeforeCursor.trimEnd(' ', '\t')
        if (trimmedEnd.isEmpty()) return true
        return trimmedEnd.last() in SENTENCE_END
    }

    /** Returns `(structuredCode, userMessage)` for a `SpeechRecognizer.ERROR_*` code. */
    fun describeError(errorCode: Int): Pair<String, String> = when (errorCode) {
        SpeechRecognizer.ERROR_AUDIO -> "VOICE_AUDIO" to "Microphone audio error"
        SpeechRecognizer.ERROR_CLIENT -> "VOICE_CLIENT" to "Voice input canceled"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "VOICE_PERMISSION" to "Mic permission needed"
        SpeechRecognizer.ERROR_NETWORK -> "VOICE_NETWORK" to "Speech network error"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "VOICE_NETWORK_TIMEOUT" to "Speech network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "VOICE_NO_MATCH" to "No speech recognized"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "VOICE_BUSY" to "Speech recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "VOICE_SERVER" to "Speech service error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "VOICE_TIMEOUT" to "No speech heard"
        12 -> "VOICE_LANGUAGE_NOT_SUPPORTED" to "Voice language not supported"
        13 -> "VOICE_LANGUAGE_UNAVAILABLE" to "Offline voice pack unavailable"
        14 -> "VOICE_SERVER_DISCONNECTED" to "Speech service disconnected"
        15 -> "VOICE_TOO_MANY_REQUESTS" to "Too many voice requests"
        else -> "VOICE_ERR_$errorCode" to "Voice input error ($errorCode)"
    }
}

internal interface VoiceRecognizerAdapter {
    fun startListening()
    fun stopListening()
    fun cancel()
    fun destroy()
}

internal interface VoiceRecognizerListener {
    fun onReadyForSpeech()
    fun onPartialText(partial: String?)
    fun onFinalText(finalText: String?)
    fun onError(errorCode: Int)
}

internal interface VoiceEngineFactory {
    fun hasRecordAudioPermission(): Boolean
    fun isServiceAvailable(): Boolean
    fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter?
}

/**
 * In-keyboard speech-to-text controller backed by Android's system [SpeechRecognizer]
 * (preferring Pixel/Android 12+ on-device recognition via `createOnDeviceSpeechRecognizer`,
 * matching Gboard's local speech engine without switching IMEs).
 */
class VoiceDictationController internal constructor(
    private val factory: VoiceEngineFactory,
    private val callback: Callback,
    private val logInfo: (String) -> Unit = { msg -> Log.i(TAG, msg) },
    private val logWarn: (String) -> Unit = { msg -> Log.w(TAG, msg) },
    private val logError: (String) -> Unit = { msg -> Log.e(TAG, msg) },
) {

    constructor(context: Context, callback: Callback) : this(
        factory = AndroidVoiceEngineFactory(context),
        callback = callback,
    )

    interface Callback {
        fun onVoiceStateChanged(listening: Boolean, partialText: String?)
        fun onVoiceFinalText(sessionId: Long, spokenText: String)
        fun onVoiceError(errorCode: String, userMessage: String)
    }

    private var recognizer: VoiceRecognizerAdapter? = null
    private var listening: Boolean = false
    private var stopping: Boolean = false
    private var latestPartial: String? = null
    private var currentSessionId: Long = 0L

    val isListening: Boolean get() = listening
    val activeSessionId: Long get() = currentSessionId

    fun hasRecordAudioPermission(): Boolean = factory.hasRecordAudioPermission()

    fun isServiceAvailable(): Boolean = factory.isServiceAvailable()

    fun start(): Boolean {
        if (!hasRecordAudioPermission()) {
            logWarn("VOICE_START_REJECTED code=VOICE_PERMISSION")
            callback.onVoiceError("VOICE_PERMISSION", "Mic permission needed")
            return false
        }
        destroyRecognizer()

        val sid = ++currentSessionId
        val sessionListener = object : VoiceRecognizerListener {
            override fun onReadyForSpeech() {
                if (sid != currentSessionId || !listening) return
                callback.onVoiceStateChanged(listening = true, partialText = latestPartial)
            }

            override fun onPartialText(partial: String?) {
                if (sid != currentSessionId || !listening) return
                val trimmed = partial?.trim()
                if (!trimmed.isNullOrEmpty() && trimmed != latestPartial) {
                    latestPartial = trimmed
                    callback.onVoiceStateChanged(listening = true, partialText = trimmed)
                }
            }

            override fun onFinalText(finalText: String?) {
                if (sid != currentSessionId) return
                val best = finalText?.trim().orEmpty()
                val hadPartial = !latestPartial.isNullOrBlank()
                destroyRecognizer()
                callback.onVoiceStateChanged(listening = false, partialText = null)
                if (best.isNotEmpty()) {
                    logInfo("VOICE_RESULT chars=${best.length}")
                    callback.onVoiceFinalText(sid, best)
                } else {
                    logWarn("VOICE_RESULT_EMPTY hadPartial=$hadPartial")
                    callback.onVoiceError("VOICE_NO_MATCH", "No speech recognized")
                }
            }

            override fun onError(errorCode: Int) {
                if (sid != currentSessionId) return
                val hadPartial = !latestPartial.isNullOrBlank()
                destroyRecognizer()
                callback.onVoiceStateChanged(listening = false, partialText = null)
                val (code, msg) = VoiceTextFormatter.describeError(errorCode)
                logWarn("VOICE_ERROR code=$code raw=$errorCode hadPartial=$hadPartial")
                callback.onVoiceError(code, msg)
            }
        }

        val rec = try {
            factory.create(sessionListener)
        } catch (t: Throwable) {
            logError("VOICE_INIT_FAILED err=${t.javaClass.simpleName}")
            callback.onVoiceError("VOICE_INIT_FAILED", "Voice engine failed to start")
            return false
        }

        if (rec == null) {
            logWarn("VOICE_START_REJECTED code=VOICE_SERVICE_UNAVAILABLE")
            callback.onVoiceError("VOICE_SERVICE_UNAVAILABLE", "No speech recognition service available")
            return false
        }

        recognizer = rec
        latestPartial = null
        stopping = false

        try {
            listening = true
            callback.onVoiceStateChanged(listening = true, partialText = null)
            rec.startListening()
            val stillActive = listening && currentSessionId == sid
            if (stillActive) {
                logInfo("VOICE_START ok=true sid=$sid")
            }
            return stillActive
        } catch (t: Throwable) {
            logError("VOICE_START_FAILED err=${t.javaClass.simpleName}")
            destroyRecognizer()
            callback.onVoiceStateChanged(listening = false, partialText = null)
            callback.onVoiceError("VOICE_START_FAILED", "Failed to start voice input")
            return false
        }
    }

    /**
     * Stops listening and asks the recognizer to finalize any speech already captured, even if no
     * partial transcript has arrived yet. A second stop while already finalizing cancels cleanly.
     */
    fun stop() {
        val rec = recognizer ?: run {
            if (listening) {
                listening = false
                stopping = false
                latestPartial = null
                callback.onVoiceStateChanged(listening = false, partialText = null)
            }
            return
        }
        if (stopping) {
            cancel()
            return
        }
        stopping = true
        runCatching { rec.stopListening() }.onFailure { err ->
            logError("VOICE_STOP_FAILED err=${err.javaClass.simpleName}")
            cancel()
            callback.onVoiceError("VOICE_STOP_FAILED", "Voice stop failed; try again")
        }
    }

    /** Immediately aborts voice input and releases the microphone without inserting text. */
    fun cancel() {
        val wasActive = listening || recognizer != null
        destroyRecognizer()
        if (wasActive) {
            callback.onVoiceStateChanged(listening = false, partialText = null)
        }
    }

    fun destroy() {
        destroyRecognizer()
    }

    private fun destroyRecognizer() {
        // Bump session ID first so any callbacks triggered during cancel/destroy are ignored.
        currentSessionId++
        listening = false
        stopping = false
        latestPartial = null
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    companion object {
        private const val TAG = "VoiceDictation"
    }
}

private class AndroidVoiceEngineFactory(
    private val context: Context,
) : VoiceEngineFactory {

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    override fun isServiceAvailable(): Boolean {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        return onDevice || SpeechRecognizer.isRecognitionAvailable(context)
    }

    override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val rec = when {
            useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            SpeechRecognizer.isRecognitionAvailable(context) ->
                SpeechRecognizer.createSpeechRecognizer(context)
            else -> null
        } ?: return null

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
            }
        }

        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.onReadyForSpeech()
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) = listener.onError(error)
            override fun onResults(results: Bundle?) {
                val best = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                listener.onFinalText(best)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                listener.onPartialText(partial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        return object : VoiceRecognizerAdapter {
            override fun startListening() = rec.startListening(intent)
            override fun stopListening() = rec.stopListening()
            override fun cancel() = rec.cancel()
            override fun destroy() = rec.destroy()
        }
    }
}
