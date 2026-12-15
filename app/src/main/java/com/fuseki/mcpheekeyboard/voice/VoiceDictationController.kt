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

/**
 * In-keyboard speech-to-text controller backed by Android's system [SpeechRecognizer]
 * (preferring Pixel/Android 12+ on-device recognition via `createOnDeviceSpeechRecognizer`,
 * matching Gboard's local speech engine without switching IMEs).
 */
class VoiceDictationController(
    private val context: Context,
    private val callback: Callback,
) {

    interface Callback {
        fun onVoiceStateChanged(listening: Boolean, partialText: String?)
        fun onVoiceFinalText(spokenText: String)
        fun onVoiceError(errorCode: String, userMessage: String)
    }

    private var recognizer: SpeechRecognizer? = null
    private var listening: Boolean = false
    private var latestPartial: String? = null
    private var ignoringCancelError: Boolean = false

    val isListening: Boolean get() = listening

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isServiceAvailable(): Boolean {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        return onDevice || SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun start(): Boolean {
        if (!hasRecordAudioPermission()) {
            Log.w(TAG, "VOICE_START_REJECTED code=VOICE_PERMISSION")
            callback.onVoiceError("VOICE_PERMISSION", "Mic permission needed")
            return false
        }
        destroyRecognizer()

        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val rec = try {
            when {
                useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                SpeechRecognizer.isRecognitionAvailable(context) ->
                    SpeechRecognizer.createSpeechRecognizer(context)
                else -> null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "VOICE_INIT_FAILED onDevice=$useOnDevice err=${t.javaClass.simpleName}")
            callback.onVoiceError("VOICE_INIT_FAILED", "Voice engine failed to start")
            return false
        }

        if (rec == null) {
            Log.w(TAG, "VOICE_START_REJECTED code=VOICE_SERVICE_UNAVAILABLE")
            callback.onVoiceError("VOICE_SERVICE_UNAVAILABLE", "No speech recognition service available")
            return false
        }

        recognizer = rec
        latestPartial = null
        ignoringCancelError = false
        rec.setRecognitionListener(listener)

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

        try {
            listening = true
            callback.onVoiceStateChanged(listening = true, partialText = null)
            rec.startListening(intent)
            Log.i(TAG, "VOICE_START ok=true onDevice=$useOnDevice")
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "VOICE_START_FAILED onDevice=$useOnDevice err=${t.javaClass.simpleName}")
            destroyRecognizer()
            callback.onVoiceError("VOICE_START_FAILED", "Failed to start voice input")
            return false
        }
    }

    /** Stops listening and asks the recognizer to finalize any speech already captured. */
    fun stop() {
        val rec = recognizer ?: run {
            if (listening) {
                listening = false
                latestPartial = null
                callback.onVoiceStateChanged(listening = false, partialText = null)
            }
            return
        }
        val partial = latestPartial?.trim().orEmpty()
        if (partial.isEmpty()) {
            cancel()
            return
        }
        runCatching { rec.stopListening() }.onFailure {
            cancel()
        }
    }

    /** Immediately aborts voice input and releases the microphone without inserting text. */
    fun cancel() {
        val wasActive = listening || recognizer != null
        ignoringCancelError = true
        destroyRecognizer()
        if (wasActive) {
            callback.onVoiceStateChanged(listening = false, partialText = null)
        }
    }

    fun destroy() {
        ignoringCancelError = true
        destroyRecognizer()
    }

    private fun destroyRecognizer() {
        listening = false
        latestPartial = null
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (listening) {
                callback.onVoiceStateChanged(listening = true, partialText = latestPartial)
            }
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            // Keep UI visibly finishing until onResults / onError delivers.
        }

        override fun onError(error: Int) {
            val ignore = ignoringCancelError
            val partial = latestPartial?.trim().orEmpty()
            destroyRecognizer()
            callback.onVoiceStateChanged(listening = false, partialText = null)
            if (ignore) return

            // If user stopped after speaking and recognizer returned NO_MATCH/TIMEOUT with partial text,
            // do not silently drop spoken words or invent them; report clear error unless partial wasn't finalized.
            val (code, msg) = VoiceTextFormatter.describeError(error)
            Log.w(TAG, "VOICE_ERROR code=$code raw=$error hadPartial=${partial.isNotEmpty()}")
            if (error != SpeechRecognizer.ERROR_CLIENT) {
                callback.onVoiceError(code, msg)
            }
        }

        override fun onResults(results: Bundle?) {
            val best = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
                .orEmpty()
            val fallbackPartial = latestPartial?.trim().orEmpty()
            destroyRecognizer()
            callback.onVoiceStateChanged(listening = false, partialText = null)
            val chosen = best.ifEmpty { fallbackPartial }
            if (chosen.isNotEmpty()) {
                Log.i(TAG, "VOICE_RESULT chars=${chosen.length}")
                callback.onVoiceFinalText(chosen)
            } else {
                Log.w(TAG, "VOICE_RESULT_EMPTY")
                callback.onVoiceError("VOICE_NO_MATCH", "No speech recognized")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!listening) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
            if (!partial.isNullOrEmpty() && partial != latestPartial) {
                latestPartial = partial
                callback.onVoiceStateChanged(listening = true, partialText = partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        private const val TAG = "VoiceDictation"
    }
}
