package com.fuseki.mcpheekeyboard.telemetry

/** One finished dictation in counts and times, never its words. A null is not known, which is not zero. */
data class VoiceDictationRecord(
    val operationId: String,
    val startedAtMs: Long?,
    val endedAtMs: Long?,
    val listeningMs: Long?,
    val firstWordMs: Long?,
    val insertedAtMs: Long?,
    val charCount: Int,
    val wordCount: Int,
    val segmentCount: Int,
    val unconfirmedWords: Int,
    val outcome: String,
    val errorCode: String?,
    val engine: String?,
    val qwertyDesign: String,
    val micOpenMs: Long?,
    val earlyEnds: Int?,
    val earlyClosedMs: Long?,
    val insertMs: Long?,
    val listedText: Int?,
    val listedMended: Int?,
    val listedSaved: Int?,
    val listedLearned: Int?,
    /** One entry for each word, as the next one. */
    val wordCertainty: List<Int?>,
    val wordStartMs: List<Long?>,
    /** For each stretch with other readings, how many. */
    val otherReadings: List<Int>?,
)

/**
 * `voice_dictations`, new in schema v9: one row per dictation, written when it is inserted or ends
 * without that. A past dictation that is shown again and inserted adds none, also one that was cancelled before.
 * - `operation_id` names the dictation. The `voice_commit` that inserted it has the same one, also when it had been
 *   closed before that, and its row says how: whether a dictation got into a field is told by that commit. One that
 *   went on after it was closed has another row with its name, and with all its words. An insert once more of words
 *   that were inserted already is an operation of its own, without a row. In rows of builds before v11 it is NULL
 *   unless `outcome` says that this one was inserted
 *
 * Speaking speed in words per minute is `word_count * 60000.0 / listening_ms`.
 * - `listening_ms`: microphone open, summed over every stretch of listening, without the pauses
 * - `started_at_ms`, `ended_at_ms`: the dictation's start, and when the microphone last closed
 * - a recognizer that ends by itself closed the microphone when the speaker fell silent. Builds before v11 counted it as
 *   open until the last words were recognized
 * - `first_word_ms`: from the start to the first words shown
 * - all of these and `engine` are NULL when earlier words were read back from storage and their times
 *   are unknown: a draft found after a restart, or a past dictation continued, whose words count again
 * - `outcome`: `applied` or `unverified` (inserted, as its `voice_commit` was judged), `canceled` (its
 *   words, if any, are a past dictation then), `no_words` (it stopped before anything was said), or `error`
 *   (recognition failed, and nothing was said); `inserted_at_ms` is NULL unless it was inserted
 * - the counts describe the words inserted, or on the deck at Cancel; segments removed before that
 *   are not in them. `unconfirmed_words` were shown while speaking and never confirmed
 * - `session_id`: the typing session open when the row was written, NULL when none was
 *
 * New in schema v11, and NULL in rows of earlier builds:
 * - `mic_open_ms`: from the start until the recognizer first said that it listens, NULL when it never did
 * - `early_ends`: how often the recognizer stopped listening before the user ended it. `early_closed_ms`: how long the
 *   microphone was closed then, from the end of the speech until the next session opened it or the user ended the
 *   dictation. An end with an error counts in the first only, since the deck says that dictation stopped
 * - `listed_text`, `listed_mended`, `listed_saved`, `listed_learned`: how many of the user's words the recognizer got
 *   when it was last opened (`WordSources`): from the dictation and the field's text, put in for misheard ones, saved,
 *   and learned. All 0 where it got no list, as one that may use the internet. NULL when none was opened
 * - all of these are NULL too where the times are unknown, as above
 * - `insert_ms`: from the tap on Insert until the field was read with the words in it, NULL unless inserted. Where Insert
 *   stopped before that, as for unconfirmed words, the wait after that tap is in it, and the time until the next one not
 * - `word_certainty`: a digit for each word, 1 (least sure) to 5 as the recognizer said, 0 where it said nothing.
 *   `word_start_ms`: a JSON array with, for each word, when it began, counted from the start, null where not known.
 *   Words are what spaces separate in the text, which stands in `after_word` of the `voice_commit`: the same words
 *   unless some were dropped, or spoken in addition, after a cancelled one was shown again
 * - `other_reading_stretches`: how many stretches the recognizer could also read another way; `other_readings`: how
 *   many other ways in all. The readings themselves are not recorded. NULL when it said nothing about them, which
 *   Google's recognizers also do when there are none
 */
internal object VoiceDictationTable {
    const val NAME = "voice_dictations"

    val CREATE = """
        CREATE TABLE IF NOT EXISTS $NAME (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            session_id INTEGER,
            operation_id TEXT,
            started_at_ms INTEGER,
            ended_at_ms INTEGER,
            listening_ms INTEGER,
            first_word_ms INTEGER,
            inserted_at_ms INTEGER,
            char_count INTEGER NOT NULL,
            word_count INTEGER NOT NULL,
            segment_count INTEGER NOT NULL,
            unconfirmed_words INTEGER NOT NULL,
            outcome TEXT NOT NULL,
            error_code TEXT,
            engine TEXT,
            qwerty_design TEXT NOT NULL,
            mic_open_ms INTEGER,
            early_ends INTEGER,
            early_closed_ms INTEGER,
            insert_ms INTEGER,
            listed_text INTEGER,
            listed_mended INTEGER,
            listed_saved INTEGER,
            listed_learned INTEGER,
            word_certainty TEXT,
            word_start_ms TEXT,
            other_reading_stretches INTEGER,
            other_readings INTEGER
        )
    """.trimIndent()

    /** Every column but the id; each value is a Long, a String or null. */
    fun columns(sessionId: Long?, record: VoiceDictationRecord): Map<String, Any?> = linkedMapOf(
        "session_id" to sessionId,
        "operation_id" to record.operationId,
        "started_at_ms" to record.startedAtMs,
        "ended_at_ms" to record.endedAtMs,
        "listening_ms" to record.listeningMs,
        "first_word_ms" to record.firstWordMs,
        "inserted_at_ms" to record.insertedAtMs,
        "char_count" to record.charCount.toLong(),
        "word_count" to record.wordCount.toLong(),
        "segment_count" to record.segmentCount.toLong(),
        "unconfirmed_words" to record.unconfirmedWords.toLong(),
        "outcome" to record.outcome,
        "error_code" to record.errorCode,
        "engine" to record.engine,
        "qwerty_design" to record.qwertyDesign,
        "mic_open_ms" to record.micOpenMs,
        "early_ends" to record.earlyEnds?.toLong(),
        "early_closed_ms" to record.earlyClosedMs,
        "insert_ms" to record.insertMs,
        "listed_text" to record.listedText?.toLong(),
        "listed_mended" to record.listedMended?.toLong(),
        "listed_saved" to record.listedSaved?.toLong(),
        "listed_learned" to record.listedLearned?.toLong(),
        "word_certainty" to record.wordCertainty.joinToString("") { "${it ?: 0}" },
        "word_start_ms" to record.wordStartMs.joinToString(",", "[", "]"),
        "other_reading_stretches" to record.otherReadings?.size?.toLong(),
        "other_readings" to record.otherReadings?.sum()?.toLong(),
    )
}
