package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.TelemetrySchema
import com.fuseki.mcpheekeyboard.telemetry.VoiceDictationTable
import com.fuseki.mcpheekeyboard.voice.HeardWord
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTiming
import com.fuseki.mcpheekeyboard.voice.WordSources
import com.fuseki.mcpheekeyboard.voice.toRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDictationTableTest {

    private val said = VoiceSessionSnapshot(
        sessionId = 1L,
        id = "voice_1",
        state = VoiceSessionState.FINISHING,
        segments = listOf(
            VoiceSegment(
                "Three words said.", words = listOf(HeardWord(5, 700), HeardWord(1, 1_100), HeardWord(null, 1_600)),
                otherReadings = listOf(2, 1),
            ),
            VoiceSegment("and two", confirmed = false),
        ),
        timing = VoiceTiming(
            startedAtMs = 1_000L, endedAtMs = 9_000L, listeningMs = 6_000L, firstWordMs = 800L, engine = "test_engine",
            micOpenMs = 250L, earlyEnds = 2, earlyClosedMs = 640L,
        ),
        listed = WordSources(text = 3, mended = 1, saved = 7, learned = 5),
    )

    /** Column name to its SQL type and constraint, as the table is created. */
    private val declared: Map<String, String> = VoiceDictationTable.CREATE
        .substringAfter("(").substringBeforeLast(")")
        .split(",").map { it.trim() }
        .associate { it.substringBefore(' ') to it.substringAfter(' ') }

    @Test
    fun aRowFillsEveryColumnOfTheTable() {
        val row = VoiceDictationTable.columns(7L, said.toRecord("applied", null, 9_500L, 480L, "mixed_08"))
        assertEquals(declared.keys.toList(), listOf("id") + row.keys)
        assertEquals(
            mapOf(
                "session_id" to 7L,
                "operation_id" to "voice_1",
                "started_at_ms" to 1_000L,
                "ended_at_ms" to 9_000L,
                "listening_ms" to 6_000L,
                "first_word_ms" to 800L,
                "inserted_at_ms" to 9_500L,
                "char_count" to 25L,
                "word_count" to 5L,
                "segment_count" to 2L,
                "unconfirmed_words" to 2L,
                "outcome" to "applied",
                "error_code" to null,
                "engine" to "test_engine",
                "qwerty_design" to "mixed_08",
                "mic_open_ms" to 250L,
                "early_ends" to 2L,
                "early_closed_ms" to 640L,
                "insert_ms" to 480L,
                "listed_text" to 3L,
                "listed_mended" to 1L,
                "listed_saved" to 7L,
                "listed_learned" to 5L,
                "word_certainty" to "51000",
                "word_start_ms" to "[700,1100,1600,null,null]",
                "other_reading_stretches" to 2L,
                "other_readings" to 3L,
            ),
            row,
        )
        for ((name, value) in row) {
            if (value != null) assertEquals(name, if (value is String) "TEXT" else "INTEGER", declared.getValue(name).substringBefore(' '))
        }
    }

    @Test
    fun aRowHoldsNoneOfTheWords() {
        val row = VoiceDictationTable.columns(7L, said.toRecord("applied", null, 9_500L, 480L, "mixed_08"))
        val texts = row.values.filterIsInstance<String>()
        for (word in listOf("three", "words", "said", "and", "two")) {
            assertFalse(word, texts.any { it.contains(word, ignoreCase = true) })
        }
    }

    @Test
    fun whatIsNotKnownIsNullAndNotZero() {
        // A draft found after a restart: its words are counted, its times are lost.
        val found = VoiceDictationTable.columns(null, said.copy(timing = null, listed = null).toRecord("canceled", null, null, null, "mixed_08"))
        for (name in listOf(
            "session_id", "started_at_ms", "ended_at_ms", "listening_ms", "first_word_ms", "inserted_at_ms", "engine",
            "mic_open_ms", "early_ends", "early_closed_ms", "insert_ms", "listed_text", "listed_mended", "listed_saved", "listed_learned",
        )) {
            assertTrue(name, name in found)
            assertNull(name, found[name])
            assertFalse("$name may be null", "NOT NULL" in declared.getValue(name))
        }
        assertEquals(5L, found["word_count"])
        assertEquals("a dictation has its name however it ends", "voice_1", found["operation_id"])

        // A recognizer that says nothing about its words: each has its place, and none a value.
        val plain = said.copy(segments = said.segments.map { VoiceSegment(it.text) })
        val bare = VoiceDictationTable.columns(7L, plain.toRecord("canceled", null, null, null, "mixed_08"))
        assertEquals("00000", bare["word_certainty"])
        assertEquals("[null,null,null,null,null]", bare["word_start_ms"])
        for (name in listOf("other_reading_stretches", "other_readings")) assertNull(name, bare[name])
        // One that looked for other readings and found none.
        val sure = VoiceDictationTable.columns(7L, plain.copy(segments = listOf(VoiceSegment("Three", otherReadings = emptyList()))).toRecord("canceled", null, null, null, "mixed_08"))
        assertEquals(listOf(0L, 0L), listOf("other_reading_stretches", "other_readings").map(sure::get))

        // Listened to the end without a word: measured, and zero words.
        val silent = said.copy(segments = emptyList(), timing = said.timing!!.copy(firstWordMs = null))
        val row = VoiceDictationTable.columns(7L, silent.toRecord("error", "VOICE_NO_MATCH", null, null, "mixed_08"))
        assertEquals(listOf(6_000L, 0L, 0L, 0L), listOf("listening_ms", "word_count", "char_count", "segment_count").map(row::get))
        assertNull(row["first_word_ms"])
        assertEquals(listOf("", "[]"), listOf("word_certainty", "word_start_ms").map(row::get))
        assertEquals("VOICE_NO_MATCH", row["error_code"])
    }

    @Test
    fun newAndExistingDatabasesGetTheSameTable() {
        assertEquals(1, TelemetrySchema.create.count { it == VoiceDictationTable.CREATE })
        assertEquals(listOf(9), TelemetrySchema.steps.filter { VoiceDictationTable.CREATE in it.statements }.map { it.version })
        assertTrue(VoiceDictationTable.CREATE.startsWith("CREATE TABLE IF NOT EXISTS voice_dictations ("))
        // Version 11 adds the last ones, and a dictation recorded before it says that nothing is known of them.
        val added = TelemetrySchema.steps.single { it.version == 11 }.columns.filter { it.table == VoiceDictationTable.NAME }
        assertEquals(declared.entries.toList().takeLast(added.size).map { "${it.key} ${it.value}" }, added.map { it.definition })
    }
}
