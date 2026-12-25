package com.fuseki.mcpheekeyboard.telemetry

/** One finished dictation in counts and times, never its words. A null is not known, which is not zero. */
data class VoiceDictationRecord(
    val operationId: String?,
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
)

/**
 * `voice_dictations`, new in schema v9: one row per dictation, written when it is inserted or ends
 * without that. Inserting the last dictation adds none, also one that was cancelled before.
 *
 * Speaking speed in words per minute is `word_count * 60000.0 / listening_ms`.
 * - `listening_ms`: microphone open, summed over every stretch of listening, without the pauses
 * - `started_at_ms`, `ended_at_ms`: the dictation's start, and when the microphone last closed
 * - `first_word_ms`: from the start to the first words shown
 * - all of these and `engine` are NULL when earlier words were read back from storage and their times
 *   are unknown: a draft found after a restart, or the last dictation continued, whose words count again
 * - `outcome`: `applied` or `unverified` (inserted, as its `voice_commit` was judged), `canceled` (its
 *   words, if any, became the last dictation), `no_words` (it stopped before anything was said), or `error`
 *   (recognition failed, and nothing was said); `inserted_at_ms` and `operation_id` (that `voice_commit`)
 *   are NULL unless it was inserted
 * - the counts describe the words inserted, or on the deck at Cancel; segments removed before that
 *   are not in them. `unconfirmed_words` were shown while speaking and never confirmed
 * - `session_id`: the typing session open when the row was written, NULL when none was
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
            qwerty_design TEXT NOT NULL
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
    )
}
