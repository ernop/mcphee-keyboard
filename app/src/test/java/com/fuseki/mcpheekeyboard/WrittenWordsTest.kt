package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/** The phone's model learns a field's text only where the keyboard wrote it. */
class WrittenWordsTest {
    @Test
    fun theModelKeepsWhatTheImportKeepsFromTheSharedFixture() {
        val root = Json.parseToJsonElement(Files.readString(Path.of("../eval/written-words-fixture.json"))).jsonObject
        val builder = PersonalTypingModel.Builder { true }
        val learned = LinkedHashMap<String, List<String?>>()
        val texts = ArrayList<String>()
        for (session in root.getValue("sessions").jsonArray.map { it.jsonObject }) {
            val sid = session.getValue("id").jsonPrimitive.long
            val events = session["events"]?.jsonArray
            if (events == null) {
                builder.pressKeys(sid, session.getValue("keys").jsonPrimitive.content)
            } else {
                for (row in events.map { e -> e.jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.content } }) {
                    builder.addKeyEvent(sid, row[0]!!, row[1], row[2])
                }
            }
            for (write in session.getValue("writes").jsonArray.map { w -> w.jsonArray.map { it.jsonPrimitive.content } }) {
                val (kind, after, outcome) = write
                // As TelemetryStore selects them.
                if (kind in PersonalTypingModel.WRITTEN_KINDS && outcome == "applied") builder.addWrite(sid, after)
            }
            for (text in session.getValue("texts").jsonArray.map { it.jsonObject }) {
                val message = text.getValue("message").jsonPrimitive.content
                val body = text.getValue("text").jsonPrimitive.content
                builder.addSessionText(body, sid, PersonalTypingModel.TextSource.DRAFT_COMMIT, message)
                texts.add(body)
                val kept = text["kept"]?.jsonArray?.map { if (it is JsonNull) null else it.jsonPrimitive.content }
                if (kept != null) {
                    // The import reads the same words from the text.
                    val words = tokens(body)
                    assertEquals(body, kept.size, words.size)
                    kept.forEachIndexed { i, word -> if (word != null) assertEquals(body, word, words[i]) }
                    learned[message] = kept
                } else {
                    learned.remove(message)
                }
            }
        }
        val model = builder.build()
        val words = HashMap<String, Int>()
        val pairs = HashMap<Pair<String, String>, Int>()
        for (kept in learned.values) {
            kept.filterNotNull().forEach { words[it] = (words[it] ?: 0) + 1 }
            kept.zipWithNext().forEach { (a, b) -> if (a != null && b != null) pairs[a to b] = (pairs[a to b] ?: 0) + 1 }
        }
        assertTrue(words.size > 10)
        for (word in texts.flatMap(::tokens).toSet()) {
            assertEquals(word, words[word] ?: 0, model.unigramCount(word))
        }
        for (text in texts) {
            for ((a, b) in tokens(text).zipWithNext()) assertEquals("$a $b", pairs[a to b] ?: 0, model.bigramCount(a, b))
        }
    }

    private fun tokens(text: String) =
        PersonalTypingModel.extractCleanTokensWithSurface(text, McPheeSpec.get().coreExclusionRegex).map { it.lower }

    @Test
    fun aDocumentReopenedInManySessionsTeachesOnlyWhatWasTypedIntoIt() {
        fun text(sid: Long) = "notes on the zorbix ${listOf("monday", "tuesday", "friday", "today")[sid.toInt() - 1]}"
        fun model(typed: (Long) -> String) = PersonalTypingModel.Builder { it != "zorbix" }.apply {
            for (sid in 1L..4L) {
                pressKeys(sid, typed(sid))
                addSessionText(text(sid), sid)
            }
        }.build()
        val reopened = model { "today " }
        assertFalse("zorbix" in reopened.learnedWords)
        assertEquals(0, reopened.unigramCount("notes"))
        assertEquals(1, reopened.unigramCount("today"))
        val typed = model { sid -> text(sid) }
        assertTrue("zorbix" in typed.learnedWords)
        assertEquals(4, typed.unigramCount("notes"))
    }

    @Test
    fun dictationAfterTypedWordsCountsEveryDictatedWord() {
        val model = PersonalTypingModel.Builder { true }.apply {
            pressKeys(1L, "hello ")
            addWrite(1L, "world again")
            addSessionText("hello world again", 1L)
        }.build()
        assertEquals(1, model.unigramCount("world"))
        assertEquals(1, model.bigramCount("hello", "world"))
    }

    @Test
    fun aWordNotWrittenBreaksTheTextThere() {
        val model = PersonalTypingModel.Builder { true }.apply {
            pressKeys(1L, "see you ")
            addSessionText("see pasted you", 1L)
        }.build()
        assertEquals(1, model.unigramCount("you"))
        assertEquals(0, model.bigramCount("pasted", "you"))
        assertEquals(0, model.bigramCount("see", "you"))
    }
}
