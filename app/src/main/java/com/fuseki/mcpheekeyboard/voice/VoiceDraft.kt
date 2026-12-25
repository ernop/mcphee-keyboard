package com.fuseki.mcpheekeyboard.voice

import com.fuseki.mcpheekeyboard.telemetry.TelemetryIds
import com.fuseki.mcpheekeyboard.telemetry.VoiceDictationRecord
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper

/**
 * One stretch of dictated words. [confirmed] is false for words the recognizer showed but never
 * finished, and [withheld] true for words of a field whose content may not be stored (`ContentWithheld`).
 */
data class VoiceSegment(
    val text: String,
    val confirmed: Boolean = true,
    val withheld: Boolean = false,
    /** What the recognizer says about each word of [text]. The times count from the start of the dictation. */
    val words: List<HeardWord> = HeardWord.unknown(text),
    /** As in [HeardSpeech]. */
    val otherReadings: List<Int>? = null,
)

/**
 * Dictated words as one text. [unconfirmed] marks the parts of [text] that no final result confirmed, and
 * [withheld] those of a field whose content may not be stored. [words] has one entry for each word of [text]; of
 * words that come back from storage nothing is known.
 */
data class VoiceDraft(
    val text: String,
    val unconfirmed: List<IntRange> = emptyList(),
    val withheld: List<IntRange> = emptyList(),
    val words: List<HeardWord> = HeardWord.unknown(text),
) {

    val wordCount: Int get() = words.size

    /** What of it may be stored, null when that is nothing. */
    val storable: VoiceDraft?
        get() {
            val rest = if (withheld.isEmpty()) this else VoiceTextFormatter.joinSegments(toSegments().filterNot { it.withheld })
            return rest.takeIf { it.text.isNotEmpty() }
        }

    /** The places in [words] of those that no final result confirmed, in whole or in part. */
    val unconfirmedPlaces: List<Int>
        get() {
            fun placeOfWordAt(index: Int) = WritingArchiveHelper.countWords(text.substring(0, index + 1)) - 1
            return unconfirmed.flatMap { placeOfWordAt(it.first)..placeOfWordAt(it.last) }.distinct()
        }

    /** The text as segments again, split where [unconfirmed] or [withheld] begins or ends, and with nothing known about their words. */
    fun toSegments(): List<VoiceSegment> {
        val edges = (unconfirmed + withheld).flatMap { listOf(it.first, it.last + 1) } + 0 + text.length
        return edges.distinct().sorted().zipWithNext { from, until ->
            VoiceSegment(
                text.substring(from, until).trim(),
                confirmed = unconfirmed.none { from in it },
                withheld = withheld.any { from in it },
            )
        }.filter { it.text.isNotEmpty() }
    }
}

/** Words that left the deck, and the name of the dictation they are from ([newDictationId]). */
data class PastDictation(val words: VoiceDraft, val id: String)

/** A name for a dictation, by which the recording knows it too (`operation_id` in `VoiceDictationTable`). */
internal fun newDictationId(): String = TelemetryIds.newOperationId("voice")

/** Where the words on the deck come from. */
enum class VoiceDraftOrigin {
    /** Spoken in this session. */
    DICTATED,

    /** Left unsent by an earlier keyboard process, so where it was spoken is unknown. */
    RECOVERED,

    /** They had left the deck, and are shown again ([VoiceDraftStore.past]). */
    LAST_DICTATION,
}

/**
 * When and how long a dictation listened. A draft read back from storage has no timing at all:
 * how long it took is unknown, which is not zero.
 */
data class VoiceTiming(
    val startedAtMs: Long,
    /** When the microphone last closed. */
    val endedAtMs: Long? = null,
    /** Microphone open, summed over every pass; pauses and the gaps between passes are not in it. */
    val listeningMs: Long = 0L,
    /** From the start to the first words shown. */
    val firstWordMs: Long? = null,
    /** The speech service that listened: `on_device`, the phone's own. Older builds also used others, named by component. */
    val engine: String? = null,
    /** From the start until the recognizer first said that it listens. */
    val micOpenMs: Long? = null,
    /** How often the recognizer stopped listening before the user ended it. */
    val earlyEnds: Int = 0,
    /**
     * How long the microphone was closed after these, from the end of the speech until the next session opened it or the
     * user ended the dictation. After an error this is not counted: the deck says that dictation stopped.
     */
    val earlyClosedMs: Long = 0L,
    /** How many of the user's words the recognizer got when it was last opened. */
    val listed: WordSources? = null,
)

/** How a dictation ended when it was not inserted. */
enum class VoiceEnd(val code: String) {
    CANCELED("canceled"),

    /** It stopped, or another dictation took its place, before anything was said. */
    NO_WORDS("no_words"),
    ERROR("error"),
}

/** The dictation in counts and times, for telemetry. */
fun VoiceSessionSnapshot.toRecord(
    outcome: String,
    errorCode: String?,
    insertedAtMs: Long?,
    insertMs: Long?,
    qwertyDesign: String,
): VoiceDictationRecord = VoiceDictationRecord(
    operationId = id,
    startedAtMs = timing?.startedAtMs,
    endedAtMs = timing?.endedAtMs,
    listeningMs = timing?.listeningMs,
    firstWordMs = timing?.firstWordMs,
    insertedAtMs = insertedAtMs,
    charCount = draft.text.length,
    wordCount = draft.wordCount,
    segmentCount = segments.size,
    unconfirmedWords = draft.unconfirmedPlaces.size,
    outcome = outcome,
    errorCode = errorCode,
    engine = timing?.engine,
    qwertyDesign = qwertyDesign,
    micOpenMs = timing?.micOpenMs,
    earlyEnds = timing?.earlyEnds,
    earlyClosedMs = timing?.earlyClosedMs,
    insertMs = insertMs,
    listedText = timing?.listed?.text,
    listedMended = timing?.listed?.mended,
    listedSaved = timing?.listed?.saved,
    listedLearned = timing?.listed?.learned,
    wordCertainty = draft.words.map { it.certainty },
    wordStartMs = draft.words.map { it.startMs },
    otherReadings = segments.mapNotNull { it.otherReadings }.takeIf { it.isNotEmpty() }?.flatten(),
)
