package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.RevisionChain
import com.fuseki.mcpheekeyboard.telemetry.StoredRevision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every stored revision gives back the whole text it was made from, however long. */
class RevisionChainTest {

    private class Row(val messageId: String, val stored: StoredRevision)

    private val rows = LinkedHashMap<Long, Row>()
    private val chain = RevisionChain()

    private fun store(messageId: String, text: String) = chain.store(messageId, text) {
        (rows.size + 1L).also { id -> rows[id] = Row(messageId, it) }
    }

    /** What `scripts/message_revisions.py` does. */
    private fun textOf(id: Long): String {
        val stored = rows.getValue(id).stored
        val base = textOf(stored.baseId ?: return stored.text)
        return base.take(stored.prefixLen!!) + stored.text + base.takeLast(stored.suffixLen!!)
    }

    private fun assertStored(texts: List<String>) {
        assertEquals(texts, rows.keys.map(::textOf))
        assertEquals(texts.map { it.length }, rows.values.map { it.stored.textLen })
    }

    @Test
    fun aLongTextIsKeptWholeAndItsEditsStaySmall() {
        val long = (1..5_000).joinToString(" ") { "word$it" }
        assertTrue(long.length > 40_000)
        val texts = listOf(long, long + " more", long.replace("word2500", "other") + " more", "First " + long)
        texts.forEach { store("m1", it) }
        assertStored(texts)
        assertEquals(listOf(long, " more", "other"), rows.values.take(3).map { it.stored.text })
    }

    @Test
    fun repeatedAndEmptiedTextsComeBackToo() {
        val texts = listOf("one", "one", "", "", "two", "a two b", "\uD83D\uDE00", "\uD83D\uDE01")
        texts.forEach { store("m1", it) }
        assertStored(texts)
        assertEquals("nothing changed", "", rows.getValue(2).stored.text)
    }

    @Test
    fun aRevisionNeverBuildsOnAnotherMessage() {
        store("m1", "same words")
        store("m2", "same words")
        store("m2", "same words again")
        assertNull(rows.getValue(2).stored.baseId)
        assertEquals(2L, rows.getValue(3).stored.baseId)
        assertStored(listOf("same words", "same words", "same words again"))
    }

    @Test
    fun aFailedWriteIsNeverBuiltOn() {
        store("m1", "kept")
        assertTrue(runCatching { chain.store("m1", "kept and lost") { error("disk full") } }.isFailure)
        store("m1", "kept and stored")
        assertEquals(1L, rows.getValue(2).stored.baseId)
        assertStored(listOf("kept", "kept and stored"))
    }

    @Test
    fun noDraftOrRevisionIsCut() {
        val repository = ServiceSource.main.resolve("telemetry/TelemetryRepository.kt").readText()
        for (name in listOf("recordDraftCommit", "recordMessageRevision")) {
            val body = repository.substringAfter("fun $name(").substringBefore("\n    }\n")
            assertTrue("$name cuts its text", ".take(" !in body && "substring(" !in body)
        }
    }
}
