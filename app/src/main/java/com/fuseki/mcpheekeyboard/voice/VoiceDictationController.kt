package com.fuseki.mcpheekeyboard.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper
import java.util.Locale

enum class VoiceSessionState {
    IDLE,
    STARTING,
    LISTENING,

    /** Between two recognizer passes: the microphone is closed, or about to open again. */
    REARMING,
    PAUSED,
    FINISHING,
    INTERRUPTED,
}

data class VoiceSessionSnapshot(
    val sessionId: Long = 0L,
    /** Names the dictation, also when it goes on after it was closed and shown again. Empty when there is none. */
    val id: String = "",
    val state: VoiceSessionState = VoiceSessionState.IDLE,
    val segments: List<VoiceSegment> = emptyList(),
    /** Words still being recognized. */
    val currentPartial: String = "",
    val restartCount: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    /** The words are no longer bound to the cursor they were spoken at; Insert puts them at the current one. */
    val targetChanged: Boolean = false,
    /** Typing or another field took over, and the draft waits. */
    val setAside: Boolean = false,
    val origin: VoiceDraftOrigin = VoiceDraftOrigin.DICTATED,
    /** The ones before a past dictation that is shown, the newest first. */
    val before: List<PastDictation> = emptyList(),
    val timing: VoiceTiming? = null,
    /** How many of the user's words the recognizer got when it was last opened, null when none was. */
    val listed: WordSources? = null,
    /** It listened in a field whose content may not be stored, or holds words from one. */
    val withheld: Boolean = false,
    /**
     * When Insert was tapped for these words, by `SystemClock.uptimeMillis`. Earlier taps that brought no text move it
     * back by the time that the user waited after them.
     */
    val insertTappedAtMs: Long? = null,
) {
    val isActive: Boolean get() = state != VoiceSessionState.IDLE
    val isCapturing: Boolean
        get() = state == VoiceSessionState.STARTING ||
            state == VoiceSessionState.LISTENING ||
            state == VoiceSessionState.REARMING

    /** Every word on the deck but the ones still being recognized. */
    val draft: VoiceDraft by lazy(LazyThreadSafetyMode.NONE) { VoiceTextFormatter.joinSegments(segments) }
    val hasAnyText: Boolean get() = segments.isNotEmpty() || currentPartial.isNotBlank()

    /** Words on the deck, those still being recognized included. */
    val wordCount: Int get() = draft.wordCount + WritingArchiveHelper.countWords(currentPartial)

    /**
     * What a restart should recover: exactly the unsent words of an active session that may be
     * stored, else nothing. A past dictation left the deck before, and is stored as that.
     */
    val persistableDraft: VoiceDraft?
        get() = if (isActive && origin != VoiceDraftOrigin.LAST_DICTATION) draft.storable else null

    /** What is kept of it when its words leave the deck. */
    val asPast: PastDictation get() = PastDictation(draft, id)
}

/** Pure-Kotlin dictation text formatting, segment stitching, and SpeechRecognizer error mapping. */
object VoiceTextFormatter {

    private val SENTENCE_END = charArrayOf('.', '!', '?', '\n')
    private val APOSTROPHES = charArrayOf('\'', '\u2019')
    private val CLOSING_MARKS = charArrayOf('"', '\'', '\u201d', '\u2019', ')', ']', '}')
    private val DASHES = charArrayOf('-', '\u2013', '\u2014')

    /**
     * Joins speech segments into one continuous text without heuristic word stripping
     * (preserving intentional repetitions like "very very").
     */
    fun joinSegments(segments: List<VoiceSegment>): VoiceDraft {
        val text = StringBuilder()
        val unconfirmed = ArrayList<IntRange>()
        val withheld = ArrayList<IntRange>()
        val heard = ArrayList<HeardWord>()
        for (segment in segments) {
            val words = segment.text.trim()
            if (words.isEmpty()) continue
            if (SwipeTextHelper.needsLeadingSpace(text.toString()) && words[0] !in ",.!?;:") text.append(' ')
            val start = text.length
            text.append(words)
            if (!segment.confirmed) unconfirmed.add(start until text.length)
            if (segment.withheld) withheld.add(start until text.length)
            // Without a space between them the last word goes on in this segment.
            val goesOn = start > 0 && !text[start - 1].isWhitespace()
            if (goesOn) heard[heard.lastIndex] = heard.last().joinedWith(segment.words.first())
            heard.addAll(if (goesOn) segment.words.drop(1) else segment.words)
        }
        return VoiceDraft(text.toString(), unconfirmed, withheld, heard)
    }

    /**
     * [words] with their first letter as [textBefore] asks for: a capital at the start of a field or
     * sentence, and inside a sentence none, because the recognizer gives one to the first word of
     * every transcript. A word keeps it there unless [isOrdinaryWord] says it has none of its own.
     */
    fun caseFirstWord(words: String, textBefore: String, isOrdinaryWord: (String) -> Boolean): String {
        val first = words.takeWhile { it.isLetter() || it in APOSTROPHES }
        return when {
            shouldCapitalizeAfter(textBefore) -> words.replaceFirstChar { it.titlecase(Locale.US) }
            isInsideSentence(textBefore) && first.drop(1).none { it.isUpperCase() } &&
                isOrdinaryWord(first.lowercase(Locale.US).replace('\u2019', '\'')) -> words.replaceFirstChar { it.lowercase(Locale.US) }
            else -> words
        }
    }

    /**
     * Formats [spokenText] for clean insertion after [textBeforeCursor]:
     * - Trims outer whitespace.
     * - Gives the leading letter the case [caseFirstWord] says.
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
        val needsSpace = SwipeTextHelper.needsLeadingSpace(textBeforeCursor) || endsWithLooseDash(textBeforeCursor)
        val leading = if (needsSpace) " " else ""
        val trailing = if (appendTrailingSpace) " " else ""
        return leading + caseFirstWord(words, textBeforeCursor, isOrdinaryWord) + trailing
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
    /** The speech service that listens, as [VoiceTiming.engine] records it. */
    val engine: String

    /** Whether the app behind it has permission to use the internet, true also where Android does not tell. */
    val mayUseInternet: Boolean

    /** [words]: the user's own, for the recognizer to tell from similar ones. */
    fun startListening(words: List<String>)
    fun stopListening()
    fun cancel()
    fun destroy()
}

internal interface VoiceRecognizerListener {
    fun onReadyForSpeech()

    /** Somebody began to speak, or stopped: at every pause of a session that goes on, and at the last one when it ends by itself. */
    fun onBeginningOfSpeech()
    fun onEndOfSpeech()
    fun onPartialText(partial: String?)

    /** One piece of a session that goes on, null when it has no words. */
    fun onSegment(heard: HeardSpeech?)
    fun onEndOfSegmentedSession()

    /** The end of a session, with its last words if there are any. */
    fun onFinal(heard: HeardSpeech?)
    fun onError(errorCode: Int)
}

internal interface VoiceEngineFactory {
    fun hasRecordAudioPermission(): Boolean

    /** The phone's own recognizer, null when it has none. */
    fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter?
}

/**
 * Persistent manual-stop speech-to-text controller backed by Android's on-device [SpeechRecognizer]. No other
 * recognizer takes its place: that would be the user's choice, since it may send the sound away.
 *
 * Separates the user's dictation session ([VoiceSessionSnapshot]) from Android's bounded recognition
 * requests. One request ([dictationRequest]) goes on through pauses and gives its text in segments; when it
 * ends, or a recognizer ends it at a pause all the same, the next one follows, until the user taps Insert,
 * Pause or Cancel. In between the microphone is closed ([VoiceSessionState.REARMING]).
 *
 * Words the recognizer showed and never finished stay as an unconfirmed segment, whatever stopped it.
 * A session that stops without any words ends, so a still deck always holds some.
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
    private val elapsedMs: () -> Long = SystemClock::uptimeMillis,
    private val isOrdinaryWord: (String) -> Boolean = { false },
    private val isContentWithheld: () -> Boolean = { false },
    private val dictationWords: (String) -> DictationWords = { DictationWords() },
) {

    /**
     * [isOrdinaryWord] as in [VoiceTextFormatter.caseFirstWord]; [isContentWithheld]: the field in
     * use now keeps its content out of storage; [dictationWords]: the user's words for a recognizer
     * that opens now, after the dictation so far.
     */
    constructor(
        context: Context,
        isOrdinaryWord: (String) -> Boolean,
        isContentWithheld: () -> Boolean,
        dictationWords: (String) -> DictationWords,
        callback: Callback,
    ) : this(context, isOrdinaryWord, isContentWithheld, dictationWords, callback, Handler(Looper.getMainLooper()))

    // A Handler removes only the callbacks it posted itself, so posting and removal share one.
    private constructor(
        context: Context,
        isOrdinaryWord: (String) -> Boolean,
        isContentWithheld: () -> Boolean,
        dictationWords: (String) -> DictationWords,
        callback: Callback,
        handler: Handler,
    ) : this(
        factory = AndroidVoiceEngineFactory(context),
        callback = callback,
        scheduleDelay = { delayMs, r -> handler.postDelayed(r, delayMs) },
        cancelDelay = { r -> handler.removeCallbacks(r) },
        isOrdinaryWord = isOrdinaryWord,
        isContentWithheld = isContentWithheld,
        dictationWords = dictationWords,
    )

    interface Callback {
        fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {}

        /** Undo takes words off the deck, which held those of [all], the ones still being recognized as unconfirmed. */
        fun onVoiceUndo(all: VoiceSessionSnapshot) {}

        /** The finished dictation to insert, already saved through an active snapshot. */
        fun onVoiceFinalText(finished: VoiceSessionSnapshot)

        /** The session ended without an insert, with the words of [ended] on the deck. */
        fun onVoiceEnded(ended: VoiceSessionSnapshot, how: VoiceEnd, errorCode: String?) {}

        /** Recognition failed. Words said before that wait on the deck; without any the session has ended. */
        fun onVoiceError(errorCode: String, userMessage: String)
    }

    private var recognizer: VoiceRecognizerAdapter? = null
    private var sessionState: VoiceSessionState = VoiceSessionState.IDLE
    private var currentSessionId: Long = 0L
    private var dictationId: String = ""
    private var recognizerGen: Long = 0L
    private var restartCount: Int = 0
    private var errorCode: String? = null
    private var errorMessage: String? = null
    private var targetChanged: Boolean = false
    private var setAside: Boolean = false
    private var origin: VoiceDraftOrigin = VoiceDraftOrigin.DICTATED
    private var before: List<PastDictation> = emptyList()
    private var timing: VoiceTiming? = null
    private var listed: WordSources? = null
    private var startedAtElapsedMs: Long = 0L

    /** When the microphone opened in the current recognizer pass; null while it is closed. */
    private var micOpenedAtElapsedMs: Long? = null

    /** When the recognizer of this pass said that it listens. It counts the times of its words from there. */
    private var readyAtElapsedMs: Long? = null

    /** When the speaker fell silent in this pass, null while one speaks. */
    private var silentSinceElapsedMs: Long? = null

    /** When the recognizer stopped listening by itself, until the next one listens. */
    private var closedEarlyAtElapsedMs: Long? = null

    /** As [VoiceSessionSnapshot.insertTappedAtMs]; null while no Insert is under way. */
    private var insertTappedAtElapsedMs: Long? = null

    /** How long the user waited after the taps on Insert that brought no text. */
    private var waitedMs: Long = 0L
    private var finishIntent: FinishIntent = FinishIntent.COMMIT
    private val segments = ArrayList<VoiceSegment>()
    private var latestPartial: String = ""

    /** Of the field the microphone opened in. Its last words can arrive after another field has taken over. */
    private var withheld: Boolean = false

    /** That it did so in this session once. */
    private var withheldOnce: Boolean = false
    private var stopTimeoutRunnable: Runnable? = null
    private var rearmRunnable: Runnable? = null

    val isListening: Boolean get() = sessionState != VoiceSessionState.IDLE
    val isCapturing: Boolean
        get() = sessionState == VoiceSessionState.STARTING ||
            sessionState == VoiceSessionState.LISTENING ||
            sessionState == VoiceSessionState.REARMING
    val activeSessionId: Long get() = currentSessionId
    private val hasWords: Boolean get() = segments.isNotEmpty() || latestPartial.isNotEmpty()

    fun snapshot(): VoiceSessionSnapshot = VoiceSessionSnapshot(
        sessionId = currentSessionId,
        id = dictationId,
        state = sessionState,
        segments = segments.toList(),
        currentPartial = latestPartial,
        restartCount = restartCount,
        errorCode = errorCode,
        errorMessage = errorMessage,
        targetChanged = targetChanged,
        setAside = setAside,
        origin = origin,
        before = before,
        timing = timing,
        listed = listed,
        withheld = withheldOnce || segments.any { it.withheld },
        insertTappedAtMs = insertTappedAtElapsedMs,
    )

    fun hasRecordAudioPermission(): Boolean = factory.hasRecordAudioPermission()

    /** Starts a fresh persistent manual-stop dictation session. One set aside before any word gives way to it. */
    fun start(): Boolean {
        if (sessionState != VoiceSessionState.IDLE && (!setAside || hasWords)) return false
        if (!hasRecordAudioPermission()) {
            logWarn("VOICE_START_REJECTED code=VOICE_PERMISSION")
            callback.onVoiceError("VOICE_PERMISSION", "Mic permission needed")
            return false
        }
        if (sessionState != VoiceSessionState.IDLE) end(VoiceEnd.NO_WORDS)
        currentSessionId++
        dictationId = newDictationId()
        startedAtElapsedMs = elapsedMs()
        timing = VoiceTiming(startedAtMs = clockMs())
        return beginRecognizerPass(isRearm = false)
    }

    /** Shows the unsent [draft] that an earlier process left. */
    fun showRecovered(draft: VoiceDraft): Boolean =
        showPaused(VoiceSessionSnapshot(id = newDictationId(), segments = draft.toSegments(), origin = VoiceDraftOrigin.RECOVERED))

    /** Shows the first of [past] again. Where Undo has taken all its words, it shows the one before. */
    fun showPast(past: List<PastDictation>): Boolean = past.isNotEmpty() && showPaused(firstOf(past))

    /** Shows [finished] again as it was: it reached no field. */
    fun putBack(finished: VoiceSessionSnapshot): Boolean = showPaused(finished)

    /**
     * Shows the words of [held] paused, without opening the microphone, for an explicit Insert here. A session
     * in which nothing has been said gives way to them.
     */
    private fun showPaused(held: VoiceSessionSnapshot): Boolean {
        if (hasWords) return false
        if (sessionState != VoiceSessionState.IDLE) end(VoiceEnd.NO_WORDS)
        currentSessionId++
        place(held)
        return true
    }

    private fun place(held: VoiceSessionSnapshot) {
        dictationId = held.id
        segments.addAll(held.segments)
        origin = held.origin
        before = held.before
        timing = held.timing
        listed = held.listed
        restartCount = held.restartCount
        withheldOnce = held.withheld
        waitedMs = held.insertTappedAtMs?.let { elapsedMs() - it } ?: 0L
        errorCode = null
        errorMessage = null
        targetChanged = true
        sessionState = VoiceSessionState.PAUSED
        emitSnapshot()
    }

    private fun firstOf(past: List<PastDictation>) = VoiceSessionSnapshot(
        id = past.first().id,
        segments = past.first().words.toSegments(),
        origin = VoiceDraftOrigin.LAST_DICTATION,
        before = past.drop(1),
    )

    /**
     * Stops microphone capture and keeps the transcript. Speech the recognizer is still working on
     * is finalized first, as for Insert, so the last words join the draft before it pauses.
     */
    fun pause() {
        val rec = recognizer
        when {
            sessionState == VoiceSessionState.IDLE -> return
            sessionState == VoiceSessionState.FINISHING -> {
                finishIntent = FinishIntent.PAUSE
                insertGaveWay()
                emitSnapshot()
            }
            sessionState == VoiceSessionState.LISTENING && rec != null -> beginFinishing(rec, FinishIntent.PAUSE)
            else -> enterPaused()
        }
    }

    /** Nothing more is coming: the words wait on the deck, and a session without any ends. */
    private fun enterPaused() {
        closeRecognizer()
        if (segments.isEmpty()) {
            end(VoiceEnd.NO_WORDS)
            return
        }
        errorCode = null
        errorMessage = null
        sessionState = VoiceSessionState.PAUSED
        logInfo("VOICE_PAUSE sid=$currentSessionId segs=${segments.size} setAside=$setAside")
        emitSnapshot()
    }

    /** Resumes microphone capture from PAUSED or INTERRUPTED while keeping all buffered segments. */
    fun resume(): Boolean {
        if (sessionState != VoiceSessionState.PAUSED && sessionState != VoiceSessionState.INTERRUPTED) {
            return false
        }
        if (!hasRecordAudioPermission()) return fail("VOICE_PERMISSION", "Mic permission needed")
        errorCode = null
        errorMessage = null
        setAside = false
        origin = VoiceDraftOrigin.DICTATED
        before = emptyList()
        return beginRecognizerPass(isRearm = false)
    }

    /**
     * Takes the last piece back: the words still being recognized, else the most recent segment. A still
     * deck ends with the last of its words, or shows the dictation [before] them.
     */
    fun undoLastSegment(): Boolean {
        if (!hasWords) return false
        // The words of a past one are kept already.
        if (origin != VoiceDraftOrigin.LAST_DICTATION) {
            callback.onVoiceUndo(snapshot().copy(segments = segments + listOfNotNull(partialSegment()), currentPartial = ""))
        }
        if (latestPartial.isNotEmpty()) {
            forgetPartial()
            return true
        }
        segments.removeAt(segments.lastIndex)
        val wordsMayFollow = isCapturing || sessionState == VoiceSessionState.FINISHING
        when {
            segments.isEmpty() && before.isNotEmpty() -> place(firstOf(before))
            segments.isEmpty() && !wordsMayFollow -> end(VoiceEnd.CANCELED)
            // The words Insert stopped for are gone, and what it said about them with them.
            errorCode == TAIL_UNCONFIRMED && segments.last().confirmed -> enterPaused()
            else -> emitSnapshot()
        }
        return true
    }

    /**
     * The recognizer still holds these words and would send them, so its pass ends with them. Dictation
     * goes on with another; where Insert or Pause waits for the last words, it does so with the rest.
     */
    private fun forgetPartial() {
        latestPartial = ""
        when {
            sessionState != VoiceSessionState.FINISHING -> scheduleRearm(reason = "undo", early = false)
            segments.isEmpty() -> end(VoiceEnd.CANCELED)
            else -> endFinishing()
        }
    }

    /**
     * Typing, another field or another screen took over. The microphone closes, words still being
     * recognized join the draft, and it waits for an explicit Insert here.
     */
    fun setAside() {
        if (sessionState == VoiceSessionState.IDLE) return
        val alreadyWaiting = targetChanged && setAside
        targetChanged = true
        setAside = true
        when {
            isCapturing || (sessionState == VoiceSessionState.FINISHING && finishIntent == FinishIntent.COMMIT) -> pause()
            !alreadyWaiting -> emitSnapshot()
        }
    }

    /** Opens a draft that was set aside on the full deck again. */
    fun bringBack() {
        if (!setAside) return
        setAside = false
        emitSnapshot()
    }

    /**
     * Finishes the session and commits the accumulated transcript.
     *
     * - While capturing: asks Android to finalize any in-flight utterance (`stopListening()`), then
     *   commits. A second tap while finalizing waits for the same last words.
     * - While finalizing for a pause: commits once the last words arrive, instead of pausing.
     * - Otherwise nothing is in flight, and it commits at once.
     */
    fun stop() {
        val rec = recognizer
        if (sessionState == VoiceSessionState.IDLE) return
        // A second tap waits for the same words.
        if (insertTappedAtElapsedMs == null) insertTappedAtElapsedMs = elapsedMs() - waitedMs
        when {
            sessionState == VoiceSessionState.FINISHING -> {
                finishIntent = FinishIntent.COMMIT
                emitSnapshot()
            }
            isCapturing && sessionState != VoiceSessionState.REARMING && rec != null ->
                beginFinishing(rec, FinishIntent.COMMIT)
            else -> commitTranscript()
        }
    }

    /** Asks the recognizer for its last words; [intent] says whether they are then inserted or paused. */
    private fun beginFinishing(rec: VoiceRecognizerAdapter, intent: FinishIntent) {
        finishIntent = intent
        sessionState = VoiceSessionState.FINISHING
        closeMicrophone()
        emitSnapshot()
        clearTimers()
        val timeout = object : Runnable {
            override fun run() {
                // Each attempt owns its own timeout, so a stale one never ends a later attempt.
                if (stopTimeoutRunnable === this) fail("VOICE_STOP_TIMEOUT", "Last words not recognized in time")
            }
        }
        stopTimeoutRunnable = timeout
        scheduleDelay(STOP_FINALIZATION_TIMEOUT_MS, timeout)
        runCatching { rec.stopListening() }.onFailure { err ->
            logError("VOICE_STOP_FAILED err=${err.javaClass.simpleName} intent=$intent")
            if (recognizer === rec) fail("VOICE_STOP_FAILED", "Voice stop failed")
        }
    }

    /** Insert was under way and brought no text: what it stopped for or what the user tapped instead comes first. */
    private fun insertGaveWay() {
        waitedMs = elapsedMs() - (insertTappedAtElapsedMs ?: return)
        insertTappedAtElapsedMs = null
    }

    /** The recognizer returned all it had: insert or pause, as asked. */
    private fun endFinishing() {
        if (finishIntent == FinishIntent.COMMIT) commitTranscript() else enterPaused()
    }

    /**
     * Hands the transcript to Insert. When dictation was still running and its last words came out
     * unconfirmed, it stops on the deck first with those words marked, to keep or drop; from a still
     * deck, where they already stand marked, Insert takes them along.
     */
    private fun commitTranscript() {
        val wasRunning = sessionState != VoiceSessionState.PAUSED && sessionState != VoiceSessionState.INTERRUPTED
        closeRecognizer()
        if (segments.isEmpty()) {
            fail("VOICE_NO_MATCH", "No speech recognized")
            return
        }
        if (wasRunning && !segments.last().confirmed) {
            fail(TAIL_UNCONFIRMED, "Last words not confirmed")
            return
        }
        // Emitted while still active, so the last words are saved before the session state is
        // cleared and a process death in between cannot lose them.
        emitSnapshot()
        val finished = snapshot()
        reset()
        logInfo("VOICE_RESULT chars=${finished.draft.text.length} segs=${finished.segments.size} restarts=${finished.restartCount}")
        callback.onVoiceFinalText(finished)
    }

    /** Ends dictation at once without touching the field. Words still being recognized leave the deck with the others. */
    fun cancel() {
        if (sessionState != VoiceSessionState.IDLE) end(VoiceEnd.CANCELED)
    }

    /** The keyboard is going away: words still being recognized are saved with the draft first. */
    fun destroy() {
        if (sessionState == VoiceSessionState.IDLE) return
        closeRecognizer()
        if (segments.isEmpty()) end(VoiceEnd.NO_WORDS) else emitSnapshot()
    }

    private fun beginRecognizerPass(isRearm: Boolean): Boolean {
        val gen = ++recognizerGen
        readyAtElapsedMs = null
        silentSinceElapsedMs = null
        val listener = object : VoiceRecognizerListener {
            override fun onReadyForSpeech() {
                if (gen != recognizerGen) return
                noteReady()
                noteListening()
            }

            override fun onBeginningOfSpeech() {
                if (gen != recognizerGen) return
                noteListening()
                silentSinceElapsedMs = null
            }

            override fun onEndOfSpeech() {
                if (gen == recognizerGen) silentSinceElapsedMs = elapsedMs()
            }

            override fun onPartialText(partial: String?) {
                if (gen != recognizerGen) return
                noteListening()
                val words = partial?.trim().orEmpty()
                if (words.isEmpty() || words == latestPartial) return
                latestPartial = words
                noteFirstWords()
                emitSnapshot()
            }

            override fun onSegment(heard: HeardSpeech?) {
                if (gen != recognizerGen) return
                noteListening()
                addUtterance(heard)
                emitSnapshot()
            }

            override fun onEndOfSegmentedSession() {
                if (gen == recognizerGen) handlePassEnd(lastWords = null)
            }

            override fun onFinal(heard: HeardSpeech?) {
                if (gen == recognizerGen) handlePassEnd(heard)
            }

            override fun onError(errorCode: Int) {
                if (gen == recognizerGen) handleRecognizerError(errorCode)
            }
        }

        val rec = runCatching { factory.create(listener) }.getOrElse { err ->
            logError("VOICE_INIT_FAILED err=${err.javaClass.simpleName}")
            return fail("VOICE_INIT_FAILED", "Voice engine failed to start")
        } ?: return fail("VOICE_SERVICE_UNAVAILABLE", "The phone has no speech recognizer of its own")

        recognizer = rec
        withheld = isContentWithheld()
        withheldOnce = withheldOnce || withheld
        timing = timing?.copy(engine = rec.engine)
        sessionState = if (isRearm) VoiceSessionState.REARMING else VoiceSessionState.STARTING
        emitSnapshot()

        // Without what was said into a field whose content is withheld.
        val said = VoiceTextFormatter.joinSegments(segments).storable?.text.orEmpty()
        val words = if (rec.mayUseInternet) DictationWords() else dictationWords(said)
        listed = words.sources
        val started = runCatching { rec.startListening(words.list) }
        started.exceptionOrNull()?.let { logError("VOICE_START_FAILED err=${it.javaClass.simpleName}") }
        // The recognizer may already have ended this pass from inside that call.
        if (gen != recognizerGen) return false
        if (started.isFailure) return fail("VOICE_START_FAILED", "Voice input failed to start")
        logInfo("VOICE_START ok=true sid=$currentSessionId gen=$gen rearm=$isRearm internet=${rec.mayUseInternet} words=${words.sources}")
        return true
    }

    private fun noteReady() {
        if (readyAtElapsedMs != null) return
        readyAtElapsedMs = elapsedMs()
        timing = timing?.let { if (it.micOpenMs == null) it.copy(micOpenMs = elapsedMs() - startedAtElapsedMs) else it }
    }

    /** The recognizer said it listens, or words arrived without it saying so. */
    private fun noteListening() {
        if (!isCapturing) return
        if (micOpenedAtElapsedMs == null) {
            micOpenedAtElapsedMs = elapsedMs()
            endEarlyGap()
        }
        if (sessionState != VoiceSessionState.LISTENING) {
            sessionState = VoiceSessionState.LISTENING
            emitSnapshot()
        }
    }

    private fun noteFirstWords() {
        val known = timing ?: return
        if (known.firstWordMs == null) timing = known.copy(firstWordMs = elapsedMs() - startedAtElapsedMs)
    }

    /** Adds what the recognizer made of an utterance; an empty result leaves the words it had shown. */
    private fun addUtterance(heard: HeardSpeech?) {
        if (heard == null) {
            keepPartial()
            return
        }
        noteFirstWords()
        val words = heard.words.map { it.copy(startMs = it.startMs?.let(::sinceStart)) }
        add(segmentFor(VoiceSegment(heard.text, words = words, otherReadings = heard.otherReadings)))
        logInfo(
            "VOICE_SEGMENT sid=$currentSessionId segs=${segments.size} chars=${heard.text.length} words=${words.size} " +
                "rated=${words.count { it.certainty != null }} timed=${words.count { it.startMs != null }} " +
                "stretches=${heard.otherReadings?.size}",
        )
    }

    /**
     * The time of a word that began [ms] after the recognizer said that it listens, counted from the start of the dictation.
     * One that lies after this moment was counted from somewhere else, and is not known.
     */
    private fun sinceStart(ms: Long): Long? {
        val readyAt = readyAtElapsedMs ?: return null
        if (timing == null || ms > elapsedMs() - readyAt) return null
        return readyAt - startedAtElapsedMs + ms
    }

    /** Words that were shown and will get no final result stay, marked, for the user to keep or drop. */
    private fun keepPartial() {
        val unfinished = partialSegment() ?: return
        add(unfinished)
        logWarn("VOICE_WORDS_UNCONFIRMED sid=$currentSessionId segs=${segments.size} chars=${unfinished.text.length}")
    }

    private fun partialSegment(): VoiceSegment? =
        if (latestPartial.isEmpty()) null else segmentFor(VoiceSegment(latestPartial, confirmed = false))

    private fun add(segment: VoiceSegment) {
        segments.add(segment)
        latestPartial = ""
    }

    /** [said] after the segments so far. The first one keeps the recognizer's capital until Insert, which knows the text before the cursor. */
    private fun segmentFor(said: VoiceSegment): VoiceSegment {
        val textBefore = VoiceTextFormatter.joinSegments(segments).text
        val cased = if (textBefore.isEmpty()) said.text else VoiceTextFormatter.caseFirstWord(said.text, textBefore, isOrdinaryWord)
        return said.copy(text = cased, withheld = withheld)
    }

    private fun handlePassEnd(lastWords: HeardSpeech?) {
        if (lastWords != null) noteListening()
        val wasListening = noteEarlyEnd(closedAt = silentSinceElapsedMs ?: elapsedMs())
        addUtterance(lastWords)
        when {
            sessionState == VoiceSessionState.FINISHING -> endFinishing()
            wasListening -> scheduleRearm(reason = "pass_end", early = true)
            else -> fail("VOICE_NO_MATCH", "No speech recognized")
        }
    }

    private fun handleRecognizerError(rawErrorCode: Int) {
        val (code, message) = VoiceTextFormatter.describeError(rawErrorCode)
        val isSilence = rawErrorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            rawErrorCode == SpeechRecognizer.ERROR_NO_MATCH
        // Only this one comes after speech, about which the recognizer then thought.
        val afterSpeech = rawErrorCode == SpeechRecognizer.ERROR_NO_MATCH
        val wasListening = noteEarlyEnd(closedAt = silentSinceElapsedMs?.takeIf { afterSpeech } ?: elapsedMs())
        when {
            isSilence && sessionState == VoiceSessionState.FINISHING -> {
                keepPartial()
                endFinishing()
            }
            isSilence && wasListening -> scheduleRearm(reason = code, early = true)
            else -> fail(code, message)
        }
    }

    /**
     * The recognizer ended its session, having closed the microphone at [closedAt]: when it ends by itself, that is when
     * the speaker fell silent, before it works on the last words. Returns whether it was still listening, so that nobody
     * had asked for the end.
     */
    private fun noteEarlyEnd(closedAt: Long): Boolean {
        if (micOpenedAtElapsedMs == null) return false
        closeMicrophone(closedAt)
        closedEarlyAtElapsedMs = closedAt
        timing = timing?.let { it.copy(earlyEnds = it.earlyEnds + 1) }
        return true
    }

    /** The microphone is open again, or the user no longer waits for it. */
    private fun endEarlyGap() {
        val since = closedEarlyAtElapsedMs ?: return
        closedEarlyAtElapsedMs = null
        timing = timing?.let { it.copy(earlyClosedMs = it.earlyClosedMs + elapsedMs() - since) }
    }

    /**
     * A long pause ended the recognizer's pass, and the session goes on with another. Only after a
     * pass that listened: a service that never does would be restarted in a tight loop. [early]: the
     * recognizer ended it, and not the user.
     */
    private fun scheduleRearm(reason: String, early: Boolean) {
        closeRecognizer()
        if (early) closedEarlyAtElapsedMs = elapsedMs()
        restartCount++
        sessionState = VoiceSessionState.REARMING
        emitSnapshot()
        val task = object : Runnable {
            override fun run() {
                if (rearmRunnable !== this) return
                rearmRunnable = null
                logInfo("VOICE_REARM_EXEC sid=$currentSessionId count=$restartCount reason=$reason")
                beginRecognizerPass(isRearm = true)
            }
        }
        rearmRunnable = task
        scheduleDelay(REARM_DELAY_MS, task)
    }

    /** Recognition failed: words already said wait on the deck, and a session without any ends. */
    private fun fail(code: String, message: String): Boolean {
        insertGaveWay()
        closeRecognizer()
        logWarn("VOICE_ERROR code=$code state=$sessionState segs=${segments.size}")
        if (segments.isEmpty()) {
            end(VoiceEnd.ERROR, code)
        } else {
            errorCode = code
            errorMessage = message
            sessionState = VoiceSessionState.INTERRUPTED
            emitSnapshot()
        }
        callback.onVoiceError(code, message)
        return false
    }

    /** Ends the session without an insert. */
    private fun end(how: VoiceEnd, errorCode: String? = null) {
        closeRecognizer()
        val ended = snapshot()
        reset()
        logInfo("VOICE_ENDED how=${how.code} code=$errorCode segs=${ended.segments.size}")
        callback.onVoiceEnded(ended, how, errorCode)
    }

    private fun emitSnapshot() {
        callback.onVoiceSessionChanged(snapshot())
    }

    private fun clearTimers() {
        stopTimeoutRunnable?.let(cancelDelay)
        stopTimeoutRunnable = null
        rearmRunnable?.let(cancelDelay)
        rearmRunnable = null
    }

    private fun closeMicrophone(closedAt: Long = elapsedMs()) {
        val openedAt = micOpenedAtElapsedMs ?: return
        micOpenedAtElapsedMs = null
        timing = timing?.let {
            it.copy(listeningMs = it.listeningMs + closedAt - openedAt, endedAtMs = clockMs() - (elapsedMs() - closedAt))
        }
    }

    /** Ends the recognizer pass, however it came to its end. */
    private fun closeRecognizer() {
        clearTimers()
        closeMicrophone()
        endEarlyGap()
        keepPartial()
        // Raised first, so callbacks the teardown itself triggers are stale.
        recognizerGen++
        val rec = recognizer ?: return
        recognizer = null
        runCatching { rec.cancel() }
        runCatching { rec.destroy() }
    }

    private fun reset() {
        currentSessionId++
        dictationId = ""
        sessionState = VoiceSessionState.IDLE
        segments.clear()
        restartCount = 0
        errorCode = null
        errorMessage = null
        targetChanged = false
        setAside = false
        origin = VoiceDraftOrigin.DICTATED
        before = emptyList()
        timing = null
        listed = null
        withheldOnce = false
        insertTappedAtElapsedMs = null
        waitedMs = 0L
        finishIntent = FinishIntent.COMMIT
        emitSnapshot()
    }

    /** What a finalizing session does with the recognizer's last words. */
    private enum class FinishIntent { COMMIT, PAUSE }

    companion object {
        private const val TAG = "VoiceDictation"
        private const val TAIL_UNCONFIRMED = "VOICE_TAIL_UNCONFIRMED"
        internal const val STOP_FINALIZATION_TIMEOUT_MS = 4_000L
        internal const val REARM_DELAY_MS = 120L
    }
}

/** The longest session that Google's recognizers accept; they ignore a longer one. */
private const val SESSION_LENGTH_MS = 300_000

/**
 * What the recognizer is asked for, as the extras of its intent. From Android 13 on that is one session through
 * all pauses, with its text in segments: it lasts [SESSION_LENGTH_MS] and then until the speaker is silent. Google's
 * recognizers read the length as an Int. A Long reads as 0 there, and the session would end at the first pause.
 * How long a silence may be is left out, since they cut it to 10 seconds.
 *
 * [words] are the user's own. The names of the phone's contacts are not among them: the recognizer is asked to look them
 * up itself. From Android 14 on it is also asked how sure it is of each word and when the word began.
 */
internal fun dictationRequest(language: String, callingPackage: String, sdk: Int, words: List<String>): Map<String, Any> = buildMap {
    put(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    put(RecognizerIntent.EXTRA_LANGUAGE, language)
    put(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    put(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
    put(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
    put(RecognizerIntent.EXTRA_CALLING_PACKAGE, callingPackage)
    if (sdk >= Build.VERSION_CODES.TIRAMISU) {
        put(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
        put(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_LENGTH_MS)
        put(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        put(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
        // They refuse an empty list.
        if (words.isNotEmpty()) put(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(words))
        put(RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT, true)
    }
    if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        put(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE, true)
        put(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
    }
}

private class AndroidVoiceEngineFactory(
    private val context: Context,
) : VoiceEngineFactory {

    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * What Android says now about the app of the phone's own recognizer: an update can give it the permission. Only the
     * system's configuration names that app.
     */
    @SuppressLint("DiscouragedApi")
    private fun recognizerMayUseInternet(): Boolean {
        val id = context.resources.getIdentifier("config_defaultOnDeviceSpeechRecognitionService", "string", "android")
        val app = if (id == 0) null else ComponentName.unflattenFromString(context.getString(id))?.packageName
        // Android also answers "denied" for an app that it does not show or that is not there.
        val shown = app != null && runCatching { context.packageManager.getPackageInfo(app, 0) }.isSuccess
        if (!shown) Log.w("VoiceDictation", "VOICE_ENGINE_APP_UNKNOWN app=$app")
        return !shown || context.packageManager.checkPermission(Manifest.permission.INTERNET, app) == PackageManager.PERMISSION_GRANTED
    }

    private fun intentFor(words: List<String>): Intent {
        val langTag = Locale.getDefault().toLanguageTag().ifBlank { "en-US" }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        for ((name, value) in dictationRequest(langTag, context.packageName, Build.VERSION.SDK_INT, words)) when (value) {
            is Int -> intent.putExtra(name, value)
            is Boolean -> intent.putExtra(name, value)
            is String -> intent.putExtra(name, value)
            is ArrayList<*> -> intent.putStringArrayListExtra(name, value.mapTo(ArrayList()) { it as String })
            else -> error("No recognizer reads $name as ${value.javaClass.simpleName}")
        }
        return intent
    }

    override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return null
        val rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listener.onReadyForSpeech()
            override fun onBeginningOfSpeech() = listener.onBeginningOfSpeech()
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() = listener.onEndOfSpeech()
            override fun onError(error: Int) = listener.onError(error)
            override fun onSegmentResults(segmentResults: Bundle) = listener.onSegment(heardIn(segmentResults))
            override fun onEndOfSegmentedSession() = listener.onEndOfSegmentedSession()
            override fun onResults(results: Bundle?) = listener.onFinal(heardIn(results))
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                listener.onPartialText(partial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        return object : VoiceRecognizerAdapter {
            override val engine = "on_device"
            override val mayUseInternet = recognizerMayUseInternet()
            override fun startListening(words: List<String>) = rec.startListening(intentFor(words))
            override fun stopListening() = rec.stopListening()
            override fun cancel() = rec.cancel()
            override fun destroy() = rec.destroy()
        }
    }
}
