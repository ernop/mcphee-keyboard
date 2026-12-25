package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.telemetry.addWrittenText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val learned = LinkedHashMap<String, Pair<String, List<String?>>>()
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
            for (write in session.getValue("writes").jsonArray.map { it.jsonArray }) {
                val (kind, after, outcome) = write.take(3).map { it.jsonPrimitive.content }
                // As LearningQueries.writtenTexts selects them.
                if (kind in PersonalTypingModel.WRITTEN_KINDS && outcome == "applied") {
                    builder.addWrittenText(writtenText(sid, kind, after, inDoubt = write.getOrNull(3)?.toString())::getValue)
                }
            }
            for (text in session.getValue("texts").jsonArray.map { it.jsonObject }) {
                val message = text.getValue("message").jsonPrimitive.content
                val body = text.getValue("text").jsonPrimitive.content
                builder.addSessionText(body, sid, PersonalTypingModel.TextSource.DRAFT_COMMIT, message)
                texts.add(body)
                val kept = text["kept"]?.jsonArray?.map { if (it is JsonNull) null else it.jsonPrimitive.content }
                if (kept != null) {
                    // The import reads the same words from the text.
                    val words = tokens(body).map { it.lower }
                    assertEquals(body, kept.size, words.size)
                    kept.forEachIndexed { i, word -> if (word != null) assertEquals(body, word, words[i]) }
                    learned[message] = body to kept
                } else {
                    learned.remove(message)
                }
            }
        }
        val model = builder.build()
        val words = HashMap<String, Int>()
        val pairs = HashMap<Pair<String, String>, Int>()
        for ((text, kept) in learned.values) {
            kept.filterNotNull().forEach { words[it] = (words[it] ?: 0) + 1 }
            // A word counts after the one before it in its sentence when the keyboard wrote both, and as a first word.
            for ((i, token) in tokens(text).withIndex()) {
                if (kept[i] == null || (token.previous.isNotEmpty() && kept.getOrNull(i - 1) == null)) continue
                val pair = token.previous to token.lower
                pairs[pair] = (pairs[pair] ?: 0) + 1
            }
        }
        assertTrue(words.size > 10)
        assertEquals("a sentence that begins inside a text", 1, pairs["" to "gpt-6"])
        for (token in texts.flatMap(::tokens).toSet()) {
            assertEquals(token.lower, words[token.lower] ?: 0, model.uses(token.lower))
            assertEquals("$token", pairs[token.previous to token.lower] ?: 0, model.bigramCount(token.previous, token.lower))
        }
    }

    /** A row of [com.fuseki.mcpheekeyboard.telemetry.LearningQueries.writtenTexts]. */
    private fun writtenText(sid: Long, kind: String, text: String, inDoubt: String? = null, before: String? = null, after: String? = null) =
        mapOf(
            "session_id" to "$sid", "kind" to kind, "after_word" to text, "words_in_doubt" to inDoubt,
            "context_before" to before, "context_after" to after,
        )

    private fun tokens(text: String) =
        PersonalTypingModel.extractCleanTokensWithSurface(text, McPheeSpec.get().coreExclusionRegex)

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
        assertEquals(0, reopened.uses("notes"))
        assertEquals(1, reopened.uses("today"))
        val typed = model { sid -> text(sid) }
        assertTrue("zorbix" in typed.learnedWords)
        assertEquals(4, typed.uses("notes"))
    }

    /** The keys spelled [touched], the screen showed [word], and Space left it (KeyboardService.recordWordAsRead). */
    private fun PersonalTypingModel.Builder.leavesAsRead(sid: Long, touched: String, word: String) {
        addWrittenText(writtenText(sid, "auto_correct", word)::getValue)
        addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", touched, word, "read in $sid", sessionId = sid))
    }

    /** The letters [touched] are tapped in the row, in the place of the word that was read for them. */
    private fun PersonalTypingModel.Builder.picksTheLettersTouched(sid: Long, touched: String, targetOpId: String? = null) {
        addWrittenText(writtenText(sid, "tap_suggestion_accepted", touched)::getValue)
        addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "tap_suggestion_accepted",
                beforeWord = touched,
                afterWord = touched,
                operationId = "pick in $sid",
                targetOperationId = targetOpId,
                sessionId = sid,
            ),
        )
    }

    @Test
    fun aWordReadWhileItWasTypedCountsLikeOneTypedAndLeft() {
        fun model(keys: String) = PersonalTypingModel.Builder { it != "gomr" }.apply {
            for (sid in 1L..3L) {
                pressKeys(sid, "we go $keys today ")
                if (keys != "home") leavesAsRead(sid, keys, "home")
                addSessionText("we go home today", sid)
            }
        }.build()
        val words = listOf("we", "go", "home", "today", "gomr")
        val read = model("gomr")
        assertEquals("once in each text, behind the word before it", 3 to 3, read.uses("home") to read.bigramCount("go", "home"))
        assertEquals(model("home").about(words), read.about(words))
    }

    /** Backspace after Space takes the Space, and the row offers the letters touched again. */
    @Test
    fun aWordReadAndThenTakenBackCountsAsTheLettersTouched() {
        fun model(takenBack: Boolean) = PersonalTypingModel.Builder { it != "gomr" }.apply {
            for (sid in 1L..3L) {
                pressKeys(sid, "we go gomr ")
                leavesAsRead(sid, "gomr", "home")
                if (takenBack) picksTheLettersTouched(sid, "gomr", targetOpId = "read in $sid")
                pressKeys(sid, " today ")
                addSessionText("we go ${if (takenBack) "gomr" else "home"} today", sid)
            }
            // Picked in another field (or without causal link), the letters say nothing about the word that was left in these.
            if (!takenBack) picksTheLettersTouched(sid = 4, "gomr")
        }.build()
        val takenBack = model(takenBack = true)
        assertEquals(0, takenBack.uses("home"))
        assertEquals("the word of the user that it is", setOf("gomr"), takenBack.learnedWords)
        assertNull(takenBack.verifiedCorrection("gomr"))
        assertEquals(3, model(takenBack = false).verifiedCorrection("gomr")?.count)
    }

    /** A text of session [sid]: [typed], then the dictated words [said]. */
    private fun PersonalTypingModel.Builder.dictateAfter(typed: String, said: String, sid: Long, inDoubt: List<Int> = emptyList()) {
        pressKeys(sid, typed)
        addDictation(sid, said, inDoubt, before = typed, after = "")
        addSessionText(typed + said, sid)
    }

    /** Everything that the row of words, Space and swipes read of a model about [words]. */
    private fun PersonalTypingModel.about(words: List<String>): List<Any> = listOf(
        words.map { it to uses(it) }, words.map { a -> words.map { b -> bigramCount(a, b) } }, words.map { topNextWords(it, limit = 9) },
        learnedWords, words.map { displayForLearnedWord(it) }, sessionCount, totalTokens,
    )

    @Test
    fun aDictatedWordCountsLikeATypedOne() {
        fun model(dictated: Boolean) = PersonalTypingModel.Builder { it != "zorbix" }.apply {
            for (sid in 1L..5L) {
                val said = "their Zorbix ${if (sid % 2 == 0L) "today" else "there"}. We met "
                if (dictated) dictateAfter("we met ", said, sid) else {
                    pressKeys(sid, "we met $said")
                    addSessionText("we met $said", sid)
                }
            }
        }.build()
        val words = listOf("", "we", "met", "their", "zorbix", "today", "there")
        assertEquals(model(dictated = false).about(words), model(dictated = true).about(words))
        // The list for the recognizer has the words it did not have to find by itself.
        assertEquals(listOf("met", "we", "their", "zorbix", "there"), model(dictated = false).wordsOfSeveralTexts)
        assertEquals(listOf("met", "we", "zorbix"), model(dictated = true).wordsOfSeveralTexts)
    }

    @Test
    fun aWordTypedAndDictatedInOneTextCountsForEach() {
        val both = PersonalTypingModel.Builder { true }.apply {
            pressKeys(1L, "the bricks ")
            addDictation(1L, "the bricks and the stones", inDoubt = emptyList(), before = "the bricks ", after = "")
            addSessionText("the bricks the bricks and the stones", 1L)
        }.build()
        assertEquals(listOf(3, 2, 1), listOf("the", "bricks", "stones").map(both::uses))
        // Typed over the same word dictated: the user's, so the text counts for the recognizer's list.
        val over = PersonalTypingModel.Builder { true }.apply {
            for (sid in 1L..3L) {
                addDictation(sid, "the stones", inDoubt = emptyList(), before = "", after = "")
                pressKeys(sid, "stones ")
                addSessionText("the stones", sid)
            }
        }.build()
        assertEquals(listOf("stones"), over.wordsOfSeveralTexts)
    }

    @Test
    fun aDictatedWordThatTheRecognizerNeverFinishedTeachesNothing() {
        fun model(dictated: Boolean) = PersonalTypingModel.Builder { it != "zorbix" }.apply {
            for (sid in 1L..5L) {
                val said = "their zorbix, ${if (sid % 2 == 0L) "today" else "there"} again"
                if (dictated) dictateAfter("we met ", said, sid, inDoubt = listOf(0, 1)) else {
                    // The same words in doubt pasted: the keyboard did not write them.
                    pressKeys(sid, "we met [their zorbix, ]${said.substringAfter(", ")} ")
                    addSessionText("we met $said", sid)
                }
            }
        }.build()
        val words = listOf("", "we", "met", "their", "zorbix", "today", "there", "again")
        val dictated = model(dictated = true)
        assertEquals(model(dictated = false).about(words), dictated.about(words))
        assertEquals(listOf(0, 0, 5), listOf("their", "zorbix", "again").map(dictated::uses))
        assertEquals(emptySet<String>(), dictated.learnedWords)

        val nothingFinished = PersonalTypingModel.Builder { true }.apply { dictateAfter("", "nobody said this", 1L, inDoubt = listOf(0, 1, 2)) }.build()
        assertEquals(listOf(0, 0), listOf(nothingFinished.totalTokens, nothingFinished.sessionCount))
    }

    /** The text still holds it. */
    @Test
    fun aRemovedWordIsGoneFromEverythingThatTheModelLearned() {
        val model = PersonalTypingModel.Builder { it != "zorbix" }.apply {
            addThreeUses("zorbix", "korvel")
            addDictation(9L, "we saw the other one today", emptyList(), before = "", after = "")
            pressKeys(9L, "quasnir ")
            addSessionText("we saw the quasnir one today", 9L)
        }.build()
        fun PersonalTypingModel.lists() = listOf(learnedWords.toList(), wordsOfSeveralTexts.filter { it in setOf("zorbix", "korvel") }.sorted(), mendedWords)
        assertEquals(listOf(listOf("zorbix"), listOf("korvel", "zorbix"), listOf("quasnir")), model.lists())
        for (word in listOf("korvel", "quasnir", "zorbix", "today")) {
            assertEquals(word, model.lists().map { it - word }, model.without(setOf(word)).lists())
        }
        assertNull(model.without(setOf("zorbix")).displayForLearnedWord("zorbix"))
    }

    @Test
    fun aRecordedDictationReachesTheModelWithEverythingItSays() {
        fun model(vararg rows: Map<String, String?>) = PersonalTypingModel.Builder { true }.apply {
            rows.forEach { addWrittenText(it::getValue) }
            // What was put in at the end of a dictation is known only where nothing stood after it.
            addSessionText("we met the zorbix", 1L)
        }.build()
        val said = "we met the bricks"
        val atTheEnd = model(writtenText(1L, "voice_commit", said, before = "so ", after = ""))
        assertEquals(listOf("zorbix"), atTheEnd.mendedWords)
        assertEquals(listOf(1, 1, 1, 0), listOf("we", "met", "the", "zorbix").map(atTheEnd::uses))
        assertEquals(emptyList<String>(), model(writtenText(1L, "voice_commit", said, before = "", after = " so")).mendedWords)
        assertEquals("a row of an older build", emptyList<String>(), model(writtenText(1L, "voice_commit", said)).mendedWords)
        val inDoubt = model(writtenText(1L, "voice_commit", said, inDoubt = "[1,3]", before = "", after = ""))
        assertEquals(listOf(1, 0, 1), listOf("we", "met", "the").map(inDoubt::uses))
        assertEquals("mended", listOf("zorbix"), inDoubt.mendedWords)
        assertEquals("a correction is no dictation", emptyList<String>(), model(writtenText(1L, "auto_correct", said, before = "", after = "")).mendedWords)
    }

    @Test
    fun aWordNotWrittenBreaksTheTextThere() {
        val model = PersonalTypingModel.Builder { true }.apply {
            pressKeys(1L, "see you ")
            addSessionText("see pasted you", 1L)
        }.build()
        assertEquals(1, model.uses("you"))
        assertEquals(0, model.bigramCount("pasted", "you"))
        assertEquals(0, model.bigramCount("see", "you"))
    }
}
