package com.fuseki.mcpheekeyboard.voice

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import java.util.Locale

enum class VoiceSessionState {
    IDLE,
    STARTING,
    LISTENING,
    REARMING,
    PAUSED,
    FINISHING,
    INTERRUPTED,
}

data class VoiceSessionSnapshot(
    val sessionId: Long = 0L,
    val state: VoiceSessionState = VoiceSessionState.IDLE,
    val finalizedSegments: List<String> = emptyList(),
    val currentPartial: String = "",
    val startedAtMs: Long = 0L,
    val restartCount: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val targetChanged: Boolean = false,
    /** The draft was left by an earlier keyboard process, so where it was spoken is unknown. */
    val recoveredDraft: Boolean = false,
    /** Words shown as a partial were dropped by the recognizer; Insert stops to say so first. */
    val wordsLost: Boolean = false,
    /** An earlier insert of this draft could not be read back, so the field may already hold it. */
    val insertUnconfirmed: Boolean = false,
) {
    val isActive: Boolean get() = state != VoiceSessionState.IDLE
    val isCapturing: Boolean
        get() = state == VoiceSessionState.STARTING ||
            state == VoiceSessionState.LISTENING ||
            state == VoiceSessionState.REARMING
    val finalizedText: String get() = VoiceTextFormatter.joinSegments(finalizedSegments)
    val hasFinalizedText: Boolean get() = finalizedSegments.isNotEmpty()
    val hasAnyText: Boolean get() = finalizedSegments.isNotEmpty() || currentPartial.isNotBlank()

    /** What a restart should recover: exactly the finalized text of an active session, else nothing. */
    val persistableDraft: VoiceDraft?
        get() = if (isActive && finalizedSegments.isNotEmpty()) {
            finalizedText.ifEmpty { null }?.let { VoiceDraft(it, insertUnconfirmed, wordsLost) }
        } else {
            null
        }
}

/**
 * An unsent voice draft with what is known about it: [insertUnconfirmed] when an earlier insert
 * may already have put it in a field, [wordsLost] when the recognizer dropped words it had shown.
 */
data class VoiceDraft(
    val text: String,
    val insertUnconfirmed: Boolean = false,
    val wordsLost: Boolean = false,
)

/** Pure-Kotlin dictation text formatting, segment stitching, and SpeechRecognizer error mapping. */
object VoiceTextFormatter {

    private val SENTENCE_END = charArrayOf('.', '!', '?', '\n')
    private val APOSTROPHES = charArrayOf('\'', '\u2019')
    private val CLOSING_MARKS = charArrayOf('"', '\'', '\u201d', '\u2019', ')', ']', '}')
    private val DASHES = charArrayOf('-', '\u2013', '\u2014')

    /**
     * Joins finalized speech segments into one continuous utterance without heuristic word stripping
     * (preserving intentional repetitions like "very very").
     */
    fun joinSegments(segments: List<String>): String {
        if (segments.isEmpty()) return ""
        val sb = StringBuilder()
        for (raw in segments) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (sb.isNotEmpty()) {
                val before = sb.toString()
                val needsCap = shouldCapitalizeAfter(before)
                val piece = if (needsCap && trimmed[0].isLowerCase()) {
                    trimmed.replaceFirstChar { it.titlecase(Locale.US) }
                } else {
                    trimmed
                }
                if (SwipeTextHelper.needsLeadingSpace(before) && !piece[0].isWhitespace() && piece[0] !in ",.!?;:") {
                    sb.append(' ')
                }
                sb.append(piece)
            } else {
                sb.append(trimmed)
            }
        }
        return sb.toString()
    }

    /**
     * Formats [spokenText] for clean insertion after [textBeforeCursor]:
     * - Trims outer whitespace.
     * - Capitalizes the leading letter when at the start of a field or sentence.
     * - Inside a sentence, takes back the capital the recognizer gives the first word of every
     *   transcript, when [isOrdinaryWord] says the word has none of its own.
     * - Prepends a space when the text before needs separation.
     * - Appends a trailing space so the user can keep typing or speaking immediately.
     */
    fun formatDictationInsertion(
        spokenText: String,
        textBeforeCursor: String,
        appendTrailingSpace: Boolean = true,
        isOrdinaryWord: (String) -> Boolean = { false },
    ): String {
        val words = spokenText.trim()
        if (words.isEmpty()) return ""
        val first = words.takeWhile { it.isLetter() || it in APOSTROPHES }
        val cased = when {
            shouldCapitalizeAfter(textBeforeCursor) -> capitalizeFirst(words)
            isInsideSentence(textBeforeCursor) && first.drop(1).none { it.isUpperCase() } &&
                isOrdinaryWord(first.lowercase(Locale.US).replace('\u2019', '\'')) -> words.replaceFirstChar { it.lowercase(Locale.US) }
            else -> words
        }
        val needsSpace = SwipeTextHelper.needsLeadingSpace(textBeforeCursor) || endsWithLooseDash(textBeforeCursor)
        val leading = if (needsSpace) " " else ""
        val trailing = if (appendTrailingSpace) " " else ""
        return leading + cased + trailing
    }

    /**
     * Whether [lower] is normally written in lowercase, so a capital on it only marks a sentence
     * start. A word that can also be a name ("mark") does not count, except a function word ("will").
     */
    internal fun isOrdinaryWord(lower: String, dictionary: HunspellDictionary): Boolean {
        val functionWords = McPheeSpec.get().stopwords
        fun ordinary(word: String) = word != "i" && dictionary.hasLowercaseWord(word) &&
            (word in functionWords || !dictionary.hasCapitalizedForm(word))
        return ordinary(lower) || ordinary(lower.substringBefore('\''))
    }

    private fun capitalizeFirst(words: String): String = words.replaceFirstChar { it.titlecase(Locale.US) }

    /**
     * The text before the cursor stops in the middle of a sentence: at a word, a comma or a
     * semicolon, looked for behind dashes and closing marks. An opening quote starts something new.
     */
    private fun isInsideSentence(textBeforeCursor: String): Boolean {
        var text = textBeforeCursor.trimEnd(' ', '\t')
        while (text.isNotEmpty() && (text.last() in DASHES || (text.last() in CLOSING_MARKS && SwipeTextHelper.needsLeadingSpace(text)))) {
            text = text.dropLast(1).trimEnd(' ', '\t')
        }
        val last = text.lastOrNull() ?: return false
        return last.isLetterOrDigit() || last == ',' || last == ';'
    }

    /** A dash attached to no word stands between two words or marks a list item, and takes a space. */
    private fun endsWithLooseDash(text: String): Boolean =
        text.isNotEmpty() && text.last() in DASHES && (text.length == 1 || text[text.length - 2].isWhitespace())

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
        10 -> "VOICE_TOO_MANY_REQUESTS" to "Too many voice requests"
        11 -> "VOICE_SERVER_DISCONNECTED" to "Speech service disconnected"
        12 -> "VOICE_LANGUAGE_NOT_SUPPORTED" to "Voice language not supported"
        13 -> "VOICE_LANGUAGE_UNAVAILABLE" to "Offline voice pack unavailable"
        14 -> "VOICE_CANNOT_CHECK_SUPPORT" to "Speech service cannot check language support"
        15 -> "VOICE_DOWNLOAD_EVENTS_UNAVAILABLE" to "Speech model download events unavailable"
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
    fun onSegmentText(segmentText: String?) {}
    fun onEndOfSegmentedSession() {}
    fun onFinalText(finalText: String?)
    fun onError(errorCode: Int)
}

internal interface VoiceEngineFactory {
    fun hasRecordAudioPermission(): Boolean
    fun isServiceAvailable(): Boolean
    fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter?
}

/**
 * Persistent manual-stop speech-to-text controller backed by Android's on-device [SpeechRecognizer].
 *
 * Separates the user's dictation session ([VoiceSessionSnapshot]) from Android's bounded
 * recognition requests: segments stream via Android 13+ `EXTRA_SEGMENTED_SESSION` (`onSegmentResults`)
 * and cleanly rearm across long pauses (`ERROR_SPEECH_TIMEOUT`, `ERROR_NO_MATCH`, or segment end)
 * until the user explicitly taps Insert, Pause, or Cancel.
 */
class VoiceDictationController internal constructor(
    private val factory: VoiceEngineFactory,
    private val callback: Callback,
    private val logInfo: (String) -> Unit = { msg -> Log.i(TAG, msg) },
    private val logWarn: (String) -> Unit = { msg -> Log.w(TAG, msg) },
    private val logError: (String) -> Unit = { msg -> Log.e(TAG, msg) },
    private val scheduleDelay: (Long, Runnable) -> Unit = { _, _ -> },
    private val cancelDelay: (Runnable) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    constructor(context: Context, callback: Callback) : this(context, callback, Handler(Looper.getMainLooper()))

    // A Handler removes only the callbacks it posted itself, so posting and removal share one.
    private constructor(context: Context, callback: Callback, handler: Handler) : this(
        factory = AndroidVoiceEngineFactory(context),
        callback = callback,
        scheduleDelay = { delayMs, r -> handler.postDelayed(r, delayMs) },
        cancelDelay = { r -> handler.removeCallbacks(r) },
    )

    interface Callback {
        fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
        fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
            val preview = if (snapshot.isActive) {
                val joined = snapshot.finalizedText
                when {
                    joined.isNotEmpty() && snapshot.currentPartial.isNotEmpty() -> "$joined ${snapshot.currentPartial}"
                    joined.isNotEmpty() -> joined
                    snapshot.currentPartial.isNotEmpty() -> snapshot.currentPartial
                    else -> null
                }
            } else {
                null
            }
            onVoiceStateChanged(listening = snapshot.isActive, partialText = preview)
        }
        /** The finished transcript with its marks, already saved through an active snapshot. */
        fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft)
        fun onVoiceError(errorCode: String, userMessage: String)
    }

    private var recognizer: VoiceRecognizerAdapter? = null
    private var sessionState: VoiceSessionState = VoiceSessionState.IDLE
    private var currentSessionId: Long = 0L
    private var recognizerGen: Long = 0L
    private var sessionStartedAtMs: Long = 0L
    private var restartCount: Int = 0
    private var readySinceStart: Boolean = false
    private var errorCode: String? = null
    private var errorMessage: String? = null
    private var targetChanged: Boolean = false
    private var recoveredDraft: Boolean = false
    private var wordsLost: Boolean = false
    private var insertUnconfirmed: Boolean = false
    private var finishIntent: FinishIntent = FinishIntent.COMMIT
    private val finalizedSegments = ArrayList<String>()
    private var latestPartial: String = ""
    private var stopTimeoutRunnable: Runnable? = null
    private var rearmRunnable: Runnable? = null

    val isListening: Boolean get() = sessionState != VoiceSessionState.IDLE
    val isCapturing: Boolean
        get() = sessionState == VoiceSessionState.STARTING ||
            sessionState == VoiceSessionState.LISTENING ||
            sessionState == VoiceSessionState.REARMING
    val activeSessionId: Long get() = currentSessionId

    fun snapshot(): VoiceSessionSnapshot = VoiceSessionSnapshot(
        sessionId = currentSessionId,
        state = sessionState,
        finalizedSegments = finalizedSegments.toList(),
        currentPartial = latestPartial,
        startedAtMs = sessionStartedAtMs,
        restartCount = restartCount,
        errorCode = errorCode,
        errorMessage = errorMessage,
        targetChanged = targetChanged,
        recoveredDraft = recoveredDraft,
        wordsLost = wordsLost,
        insertUnconfirmed = insertUnconfirmed,
    )

    fun hasRecordAudioPermission(): Boolean = factory.hasRecordAudioPermission()

    fun isServiceAvailable(): Boolean = factory.isServiceAvailable()

    /** Starts a fresh persistent manual-stop dictation session. */
    fun start(): Boolean {
        if (!hasRecordAudioPermission()) {
            logWarn("VOICE_START_REJECTED code=VOICE_PERMISSION")
            callback.onVoiceError("VOICE_PERMISSION", "Mic permission needed")
            return false
        }
        teardownRecognizer()
        clearTimers()

        currentSessionId++
        finalizedSegments.clear()
        latestPartial = ""
        sessionStartedAtMs = clockMs()
        restartCount = 0
        errorCode = null
        errorMessage = null
        targetChanged = false
        recoveredDraft = false
        wordsLost = false
        insertUnconfirmed = false
        return beginRecognizerPass(isRearm = false)
    }

    /**
     * Shows [draft] paused, without opening the microphone, for an explicit Insert here, with its
     * marks. [recovered] marks a draft left by an earlier keyboard process rather than a failed insert.
     */
    fun restorePausedDraft(draft: VoiceDraft, recovered: Boolean = false): Boolean {
        val trimmed = draft.text.trim()
        if (trimmed.isEmpty() || sessionState != VoiceSessionState.IDLE) return false
        currentSessionId++
        finalizedSegments.clear()
        finalizedSegments.add(trimmed)
        latestPartial = ""
        sessionStartedAtMs = clockMs()
        restartCount = 0
        errorCode = null
        errorMessage = null
        targetChanged = true
        recoveredDraft = recovered
        wordsLost = draft.wordsLost
        insertUnconfirmed = draft.insertUnconfirmed
        sessionState = VoiceSessionState.PAUSED
        emitSnapshot()
        return true
    }

    /**
     * Stops microphone capture and keeps the transcript. Speech the recognizer is still working on
     * is finalized first, as for Insert, so the last words join the draft before it pauses.
     */
    fun pause(markTargetChanged: Boolean = false) {
        if (sessionState == VoiceSessionState.IDLE) return
        if (markTargetChanged) targetChanged = true
        val rec = recognizer
        when {
            sessionState == VoiceSessionState.FINISHING -> {
                if (finishIntent == FinishIntent.PAUSE && !markTargetChanged) return
                finishIntent = FinishIntent.PAUSE
                logInfo("VOICE_PAUSE_AFTER_FINALIZING sid=$currentSessionId targetChanged=$targetChanged")
                emitSnapshot()
            }
            sessionState == VoiceSessionState.LISTENING && rec != null -> beginFinishing(rec, FinishIntent.PAUSE)
            else -> enterPaused()
        }
    }

    private fun enterPaused() {
        clearTimers()
        teardownRecognizer()
        latestPartial = ""
        sessionState = VoiceSessionState.PAUSED
        errorCode = null
        errorMessage = null
        logInfo("VOICE_PAUSE sid=$currentSessionId segs=${finalizedSegments.size} targetChanged=$targetChanged")
        emitSnapshot()
    }

    /** Resumes microphone capture from PAUSED or INTERRUPTED while keeping all buffered segments. */
    fun resume(): Boolean {
        if (sessionState != VoiceSessionState.PAUSED && sessionState != VoiceSessionState.INTERRUPTED) {
            return false
        }
        if (!hasRecordAudioPermission()) {
            enterInterrupted("VOICE_PERMISSION", "Mic permission needed")
            return false
        }
        clearTimers()
        teardownRecognizer()
        latestPartial = ""
        errorCode = null
        errorMessage = null
        return beginRecognizerPass(isRearm = false)
    }

    /** Removes the most recent finalized segment from the buffered transcript. */
    fun undoLastSegment(): Boolean {
        if (sessionState == VoiceSessionState.IDLE || finalizedSegments.isEmpty()) return false
        finalizedSegments.removeAt(finalizedSegments.lastIndex)
        emitSnapshot()
        return true
    }

    /** Marks the host target changed while pausing capture so the user explicitly confirms Insert here. */
    fun markHostTargetChanged() {
        if (sessionState == VoiceSessionState.IDLE) return
        if (isCapturing || sessionState == VoiceSessionState.FINISHING) {
            pause(markTargetChanged = true)
        } else if (!targetChanged) {
            targetChanged = true
            emitSnapshot()
        }
    }

    /**
     * Finishes the session and commits the accumulated transcript.
     *
     * - While capturing: asks Android to finalize any in-flight utterance (`stopListening()`), then
     *   commits all finalized segments. A second tap while finalizing waits for the same last words.
     * - While finalizing for a pause: commits once the last words arrive, instead of pausing.
     * - While paused or interrupted: commits all finalized segments immediately.
     * - When the recognizer dropped words it had shown, the first Insert stops to say so instead,
     *   and the next one commits.
     */
    fun stop() {
        if (sessionState == VoiceSessionState.IDLE) return
        val nothingInFlight = sessionState == VoiceSessionState.PAUSED ||
            sessionState == VoiceSessionState.INTERRUPTED ||
            sessionState == VoiceSessionState.REARMING ||
            (sessionState != VoiceSessionState.FINISHING && recognizer == null)
        if (wordsLost && nothingInFlight) {
            reportLostWords()
            return
        }

        if (sessionState == VoiceSessionState.PAUSED || sessionState == VoiceSessionState.INTERRUPTED) {
            commitTranscript("paused")
            return
        }

        if (sessionState == VoiceSessionState.FINISHING) {
            if (finishIntent == FinishIntent.PAUSE) {
                finishIntent = FinishIntent.COMMIT
                logInfo("VOICE_INSERT_AFTER_FINALIZING sid=$currentSessionId")
                emitSnapshot()
                return
            }
            // Inserting now would drop the words still being recognized; the timeout ends a stuck wait.
            logInfo("VOICE_INSERT_ALREADY_FINALIZING sid=$currentSessionId")
            return
        }

        if (sessionState == VoiceSessionState.REARMING) {
            commitTranscript("rearming")
            return
        }

        val rec = recognizer ?: run {
            commitTranscript("no_recognizer")
            return
        }

        beginFinishing(rec, FinishIntent.COMMIT)
    }

    /** Asks the recognizer for its last words; [intent] says whether they are then inserted or paused. */
    private fun beginFinishing(rec: VoiceRecognizerAdapter, intent: FinishIntent) {
        finishIntent = intent
        sessionState = VoiceSessionState.FINISHING
        emitSnapshot()
        clearTimers()
        val timeout = object : Runnable {
            override fun run() {
                // Each attempt owns its own timeout, so a stale one never ends a later attempt.
                if (stopTimeoutRunnable !== this || sessionState != VoiceSessionState.FINISHING) return
                stopTimeoutRunnable = null
                onFinalizationTimeout()
            }
        }
        stopTimeoutRunnable = timeout
        scheduleDelay(STOP_FINALIZATION_TIMEOUT_MS, timeout)
        runCatching { rec.stopListening() }.onFailure { err ->
            logError("VOICE_STOP_FAILED err=${err.javaClass.simpleName} intent=$finishIntent")
            endFinishing(FinishFailure("VOICE_STOP_FAILED", "Voice stop failed"))
        }
    }

    private fun onFinalizationTimeout() {
        val bufferedChars = VoiceTextFormatter.joinSegments(finalizedSegments).length
        logWarn("VOICE_STOP_TIMEOUT sid=$currentSessionId intent=$finishIntent bufferedChars=$bufferedChars")
        endFinishing(FinishFailure("VOICE_STOP_TIMEOUT", "Last words not recognized in time"))
    }

    /** Why finalizing ended without all the words: the code and message the user is shown. */
    private data class FinishFailure(val code: String, val message: String)

    /**
     * Ends finalizing. With every word returned it inserts or pauses as asked; otherwise it keeps
     * the draft unsent and says what went wrong, so nothing is inserted with words missing.
     */
    private fun endFinishing(failure: FinishFailure?) {
        val sid = currentSessionId
        if (failure == null) {
            if (finishIntent == FinishIntent.PAUSE) {
                if (targetChanged && finalizedSegments.isEmpty()) {
                    // Set aside while listening, and no words came back: there is nothing to keep,
                    // but words an earlier pass dropped are still reported.
                    if (wordsLost) {
                        reportLostWords()
                    } else {
                        logInfo("VOICE_SET_ASIDE_EMPTY sid=$sid")
                        resetToIdle()
                    }
                    return
                }
                enterPaused()
                return
            }
            if (wordsLost) {
                reportLostWords()
                return
            }
            commitTranscript("finalized")
            return
        }
        logWarn("VOICE_FINISH_INCOMPLETE sid=$sid code=${failure.code} intent=$finishIntent segs=${finalizedSegments.size}")
        if (finalizedSegments.isNotEmpty() || finishIntent == FinishIntent.PAUSE) {
            enterInterrupted(failure.code, failure.message)
        } else {
            resetToIdle()
            callback.onVoiceError(failure.code, failure.message)
        }
    }

    /**
     * Ends the session and hands its transcript to Insert. The transcript, last words and marks
     * included, is emitted in an active snapshot first, so it is saved before the session state
     * is cleared and a process death in between cannot lose it.
     */
    private fun commitTranscript(from: String) {
        val sid = currentSessionId
        val restarts = restartCount
        val draft = snapshot().persistableDraft
        if (draft != null) emitSnapshot()
        resetToIdle()
        if (draft != null) {
            logInfo("VOICE_RESULT from=$from chars=${draft.text.length} restarts=$restarts")
            callback.onVoiceFinalText(sid, draft)
        } else {
            logWarn("VOICE_RESULT_EMPTY from=$from restarts=$restarts")
            callback.onVoiceError("VOICE_NO_MATCH", "No speech recognized")
        }
    }

    /** Words were dropped earlier in the session: the draft stays unsent until Insert is tapped again. */
    private fun reportLostWords() {
        logWarn("VOICE_INSERT_HELD code=${TAIL_LOST.code} sid=$currentSessionId segs=${finalizedSegments.size}")
        if (finalizedSegments.isEmpty()) {
            resetToIdle()
            callback.onVoiceError(TAIL_LOST.code, TAIL_LOST.message)
        } else {
            enterInterrupted(TAIL_LOST.code, TAIL_LOST.message)
        }
    }

    /** A partial the recognizer showed was dropped without a final result while dictation goes on. */
    private fun markWordsLost(sid: Long, reason: String) {
        wordsLost = true
        logWarn("VOICE_TAIL_LOST sid=$sid reason=$reason segs=${finalizedSegments.size}")
    }

    /** Immediately aborts voice input and discards all buffered text without touching the host field. */
    fun cancel() {
        val wasActive = sessionState != VoiceSessionState.IDLE || recognizer != null
        resetToIdle(emit = wasActive)
    }

    fun destroy() {
        resetToIdle(emit = false)
    }

    private fun beginRecognizerPass(isRearm: Boolean): Boolean {
        val sid = currentSessionId
        val gen = ++recognizerGen
        readySinceStart = false

        val listener = object : VoiceRecognizerListener {
            override fun onReadyForSpeech() {
                if (sid != currentSessionId || gen != recognizerGen) return
                readySinceStart = true
                if (sessionState == VoiceSessionState.STARTING || sessionState == VoiceSessionState.REARMING) {
                    sessionState = VoiceSessionState.LISTENING
                    emitSnapshot()
                }
            }

            override fun onPartialText(partial: String?) {
                if (sid != currentSessionId || gen != recognizerGen) return
                if (!isCapturing && sessionState != VoiceSessionState.FINISHING) return
                readySinceStart = true
                val trimmed = partial?.trim().orEmpty()
                if (trimmed.isNotEmpty() && trimmed != latestPartial) {
                    latestPartial = trimmed
                    if (sessionState == VoiceSessionState.STARTING || sessionState == VoiceSessionState.REARMING) {
                        sessionState = VoiceSessionState.LISTENING
                    }
                    emitSnapshot()
                }
            }

            override fun onSegmentText(segmentText: String?) {
                if (sid != currentSessionId || gen != recognizerGen) return
                if (!isCapturing && sessionState != VoiceSessionState.FINISHING) return
                readySinceStart = true
                val seg = segmentText?.trim().orEmpty()
                if (seg.isNotEmpty()) {
                    finalizedSegments.add(seg)
                    latestPartial = ""
                    if (sessionState == VoiceSessionState.STARTING || sessionState == VoiceSessionState.REARMING) {
                        sessionState = VoiceSessionState.LISTENING
                    }
                    logInfo("VOICE_SEGMENT sid=$sid segs=${finalizedSegments.size} chars=${seg.length}")
                    emitSnapshot()
                }
            }

            override fun onEndOfSegmentedSession() {
                if (sid != currentSessionId || gen != recognizerGen) return
                handlePassBoundary(sid, finalText = null)
            }

            override fun onFinalText(finalText: String?) {
                if (sid != currentSessionId || gen != recognizerGen) return
                handlePassBoundary(sid, finalText = finalText)
            }

            override fun onError(errorCode: Int) {
                if (sid != currentSessionId || gen != recognizerGen) return
                handleRecognizerError(sid, errorCode)
            }
        }

        val rec = try {
            factory.create(listener)
        } catch (t: Throwable) {
            logError("VOICE_INIT_FAILED err=${t.javaClass.simpleName}")
            if (finalizedSegments.isNotEmpty()) {
                enterInterrupted("VOICE_INIT_FAILED", "Voice engine failed to restart")
            } else {
                resetToIdle()
                callback.onVoiceError("VOICE_INIT_FAILED", "Voice engine failed to start")
            }
            return false
        }

        if (rec == null) {
            logWarn("VOICE_START_REJECTED code=VOICE_SERVICE_UNAVAILABLE")
            if (finalizedSegments.isNotEmpty()) {
                enterInterrupted("VOICE_SERVICE_UNAVAILABLE", "Speech service unavailable")
            } else {
                resetToIdle()
                callback.onVoiceError("VOICE_SERVICE_UNAVAILABLE", "No speech recognition service available")
            }
            return false
        }

        recognizer = rec
        sessionState = if (isRearm) VoiceSessionState.REARMING else VoiceSessionState.STARTING
        emitSnapshot()

        try {
            rec.startListening()
            val stillActive = sessionState != VoiceSessionState.IDLE && currentSessionId == sid && recognizerGen == gen
            if (stillActive) {
                logInfo("VOICE_START ok=true sid=$sid gen=$gen rearm=$isRearm")
            }
            return stillActive
        } catch (t: Throwable) {
            logError("VOICE_START_FAILED err=${t.javaClass.simpleName}")
            teardownRecognizer()
            if (finalizedSegments.isNotEmpty()) {
                enterInterrupted("VOICE_START_FAILED", "Failed to restart voice input")
            } else {
                resetToIdle()
                callback.onVoiceError("VOICE_START_FAILED", "Failed to start voice input")
            }
            return false
        }
    }

    private fun handlePassBoundary(sid: Long, finalText: String?) {
        val trimmed = finalText?.trim().orEmpty()
        // Words shown as a partial that no final result replaced were never recognized.
        val tailLost = trimmed.isEmpty() && latestPartial.isNotEmpty()
        if (trimmed.isNotEmpty()) {
            finalizedSegments.add(trimmed)
        }
        latestPartial = ""

        if (sessionState == VoiceSessionState.FINISHING) {
            endFinishing(if (tailLost) TAIL_LOST else null)
            return
        }

        if (!isCapturing) return
        if (tailLost) markWordsLost(sid, reason = "empty_final")
        scheduleRearm(sid, reason = if (trimmed.isNotEmpty()) "segment_end" else "session_end")
    }

    private fun handleRecognizerError(sid: Long, rawErrorCode: Int) {
        val (code, msg) = VoiceTextFormatter.describeError(rawErrorCode)
        val isSilenceBoundary = rawErrorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            rawErrorCode == SpeechRecognizer.ERROR_NO_MATCH

        if (sessionState == VoiceSessionState.FINISHING) {
            // Silence means nothing more was said, unless a partial was showing; any other error
            // may have cost words.
            val failure = when {
                !isSilenceBoundary -> FinishFailure(code, msg)
                latestPartial.isNotEmpty() -> TAIL_LOST
                else -> null
            }
            latestPartial = ""
            endFinishing(failure)
            return
        }

        // Long pause without speech: keep the session alive and rearm, as long as the recognizer
        // actually became ready (preventing a tight restart loop on broken services).
        if (isSilenceBoundary && isCapturing && readySinceStart) {
            if (latestPartial.isNotEmpty()) markWordsLost(sid, reason = code)
            latestPartial = ""
            logInfo("VOICE_SILENCE_REARM sid=$sid code=$code segs=${finalizedSegments.size}")
            scheduleRearm(sid, reason = code)
            return
        }

        logWarn("VOICE_ERROR code=$code raw=$rawErrorCode ready=$readySinceStart segs=${finalizedSegments.size}")
        if (finalizedSegments.isNotEmpty()) {
            enterInterrupted(code, msg)
        } else {
            resetToIdle()
            callback.onVoiceError(code, msg)
        }
    }

    private fun scheduleRearm(sid: Long, reason: String) {
        teardownRecognizer()
        clearTimers()
        restartCount++
        sessionState = VoiceSessionState.REARMING
        emitSnapshot()
        val task = object : Runnable {
            override fun run() {
                if (rearmRunnable !== this || sid != currentSessionId || sessionState != VoiceSessionState.REARMING) return
                rearmRunnable = null
                logInfo("VOICE_REARM_EXEC sid=$sid count=$restartCount reason=$reason")
                beginRecognizerPass(isRearm = true)
            }
        }
        rearmRunnable = task
        scheduleDelay(REARM_DELAY_MS, task)
    }

    private fun enterInterrupted(code: String, msg: String) {
        clearTimers()
        teardownRecognizer()
        if (code == TAIL_LOST.code) wordsLost = false
        latestPartial = ""
        errorCode = code
        errorMessage = msg
        sessionState = VoiceSessionState.INTERRUPTED
        emitSnapshot()
    }

    private fun emitSnapshot() {
        callback.onVoiceSessionChanged(snapshot())
    }

    private fun clearTimers() {
        stopTimeoutRunnable?.let {
            stopTimeoutRunnable = null
            runCatching { cancelDelay(it) }
        }
        rearmRunnable?.let {
            rearmRunnable = null
            runCatching { cancelDelay(it) }
        }
    }

    private fun teardownRecognizer() {
        recognizerGen++
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    private fun resetToIdle(emit: Boolean = true) {
        currentSessionId++
        clearTimers()
        teardownRecognizer()
        sessionState = VoiceSessionState.IDLE
        finalizedSegments.clear()
        latestPartial = ""
        sessionStartedAtMs = 0L
        restartCount = 0
        readySinceStart = false
        errorCode = null
        errorMessage = null
        targetChanged = false
        recoveredDraft = false
        wordsLost = false
        insertUnconfirmed = false
        finishIntent = FinishIntent.COMMIT
        if (emit) emitSnapshot()
    }

    /** What a finalizing session does with the recognizer's last words. */
    private enum class FinishIntent { COMMIT, PAUSE }

    companion object {
        private const val TAG = "VoiceDictation"
        private val TAIL_LOST = FinishFailure("VOICE_TAIL_LOST", "Last words not recognized")
        internal const val STOP_FINALIZATION_TIMEOUT_MS = 4_000L
        internal const val REARM_DELAY_MS = 120L
    }
}

private class AndroidVoiceEngineFactory(
    private val context: Context,
) : VoiceEngineFactory {

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun resolveConfiguredRecognitionComponent(): ComponentName? {
        val flat = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        }.getOrNull()?.trim().orEmpty()
        if (flat.isEmpty()) return null
        val component = ComponentName.unflattenFromString(flat) ?: return null
        val queryIntent = Intent("android.speech.RecognitionService").setComponent(component)
        val resolved = runCatching {
            context.packageManager.resolveService(queryIntent, 0)
        }.getOrNull() ?: return null
        return if (resolved.serviceInfo?.enabled == true) component else null
    }

    override fun isServiceAvailable(): Boolean {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        return onDevice || resolveConfiguredRecognitionComponent() != null
    }

    override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
        val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val configuredComponent = if (!useOnDevice) resolveConfiguredRecognitionComponent() else null
        val rec = when {
            useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                Log.i("VoiceDictation", "VOICE_ENGINE_MODE mode=on_device")
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            }
            configuredComponent != null -> {
                Log.i("VoiceDictation", "VOICE_ENGINE_MODE mode=configured_offline component=${configuredComponent.flattenToShortString()}")
                SpeechRecognizer.createSpeechRecognizer(context, configuredComponent)
            }
            else -> {
                Log.w("VoiceDictation", "VOICE_ENGINE_UNAVAILABLE onDevice=false configuredComponent=null")
                null
            }
        } ?: return null

        val langTag = Locale.getDefault().toLanguageTag().ifBlank { "en-US" }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 8_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                )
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
            override fun onSegmentResults(segmentResults: Bundle) {
                val seg = segmentResults
                    .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                listener.onSegmentText(seg)
            }
            override fun onEndOfSegmentedSession() = listener.onEndOfSegmentedSession()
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
