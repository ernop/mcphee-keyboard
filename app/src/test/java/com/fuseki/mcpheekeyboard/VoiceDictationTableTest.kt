package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.VoiceDictationTable
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTiming
import com.fuseki.mcpheekeyboard.voice.toRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceDictationTableTest {

    private val source = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }

    private val said = VoiceSessionSnapshot(
        sessionId = 1L,
        state = VoiceSessionState.FINISHING,
        segments = listOf(VoiceSegment("Three words said."), VoiceSegment("and two", confirmed = false)),
        timing = VoiceTiming(startedAtMs = 1_000L, endedAtMs = 9_000L, listeningMs = 6_000L, firstWordMs = 800L, engine = "test_engine"),
    )

    /** Column name to its SQL type and constraint, as the table is created. */
    private val declared: Map<String, String> = VoiceDictationTable.CREATE
        .substringAfter("(").substringBeforeLast(")")
        .split(",").map { it.trim() }
        .associate { it.substringBefore(' ') to it.substringAfter(' ') }

    @Test
    fun aRowFillsEveryColumnOfTheTable() {
        val row = VoiceDictationTable.columns(7L, said.toRecord("applied", null, "voice_1", 9_500L, "mixed_08"))
        assertEquals(declared.keys, setOf("id") + row.keys)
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
            ),
            row,
        )
        for ((name, value) in row) {
            if (value != null) assertEquals(name, if (value is String) "TEXT" else "INTEGER", declared.getValue(name).substringBefore(' '))
        }
    }

    @Test
    fun aRowHoldsNoneOfTheWords() {
        val row = VoiceDictationTable.columns(7L, said.toRecord("applied", null, "voice_1", 9_500L, "mixed_08"))
        val texts = row.values.filterIsInstance<String>()
        for (word in listOf("three", "words", "said", "and", "two")) {
            assertFalse(word, texts.any { it.contains(word, ignoreCase = true) })
        }
    }

    @Test
    fun whatIsNotKnownIsNullAndNotZero() {
        // A draft found after a restart: its words are counted, its times are lost.
        val found = VoiceDictationTable.columns(null, said.copy(timing = null).toRecord("canceled", null, null, null, "mixed_08"))
        for (name in listOf("session_id", "operation_id", "started_at_ms", "ended_at_ms", "listening_ms", "first_word_ms", "inserted_at_ms", "engine")) {
            assertTrue(name, name in found)
            assertNull(name, found[name])
            assertFalse("$name may be null", "NOT NULL" in declared.getValue(name))
        }
        assertEquals(5L, found["word_count"])

        // Listened to the end without a word: measured, and zero words.
        val silent = said.copy(segments = emptyList(), timing = said.timing!!.copy(firstWordMs = null))
        val row = VoiceDictationTable.columns(7L, silent.toRecord("error", "VOICE_NO_MATCH", null, null, "mixed_08"))
        assertEquals(listOf(6_000L, 0L, 0L, 0L), listOf("listening_ms", "word_count", "char_count", "segment_count").map(row::get))
        assertNull(row["first_word_ms"])
        assertEquals("VOICE_NO_MATCH", row["error_code"])
    }

    @Test
    fun newAndExistingDatabasesGetTheSameTable() {
        val store = File(source, "com/fuseki/mcpheekeyboard/telemetry/TelemetryStore.kt").readText()
        val create = store.substringAfter("override fun onCreate(").substringBefore("\n    }\n")
        val upgrade = store.substringAfter("override fun onUpgrade(").substringBefore("\n    }\n")
        assertTrue("db.execSQL(VoiceDictationTable.CREATE)" in create)
        assertTrue("if (oldVersion < 9) db.execSQL(VoiceDictationTable.CREATE)" in upgrade)
        assertTrue(VoiceDictationTable.CREATE.startsWith("CREATE TABLE IF NOT EXISTS voice_dictations ("))
    }
}
