package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeNormalizer
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TypedLanguageImportTest {

    @Test
    fun parsesTheScriptsPayload() {
        val import = TypedLanguageImport.parse(
            """{"version":1,"words":["GlimmerBox"],"word_counts":{"glimmerbox":2,"don't":1},""" +
                """"pair_counts":[["the","glimmerbox",2],["the","door",1]]}""",
        )
        assertEquals(listOf("GlimmerBox"), import.words)
        assertEquals(mapOf("glimmerbox" to 2, "don't" to 1), import.counts.words)
        assertEquals(mapOf("the" to mapOf("glimmerbox" to 2, "door" to 1)), import.counts.pairs)
    }

    @Test
    fun refusesOtherVersionsSentencesAndEmptyCounts() {
        fun payload(version: Int = 1, words: String = "", counts: String = "", pairs: String = "") =
            """{"version":$version,"words":[$words],"word_counts":{$counts},"pair_counts":[$pairs]}"""
        TypedLanguageImport.parse(payload())
        for (bad in listOf(
            payload(version = 2),
            payload(words = "\"two words\""),
            payload(words = "\"\""),
            payload(counts = "\"door\":0"),
            payload(pairs = "[\"the\",\"door\"]"),
            payload(words = "\"'\""),
            payload(counts = "\"Door\":1"),
            payload(pairs = "[\"The\",\"door\",1]"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { TypedLanguageImport.parse(bad) }
        }
    }

    @Test
    fun countsFromElsewhereAddToThePhonesOwnForVerifiedWordsOnly() {
        val verified = setOf("open", "the", "door", "gate")
        val counts = TypedCounts(
            words = mapOf("gate" to 5, "zorvexa" to 50),
            pairs = mapOf("the" to mapOf("gate" to 5, "zorvexa" to 9), "zorvexa" to mapOf("door" to 9)),
        )
        fun model(elsewhere: TypedCounts) = PersonalTypingModel.Builder { it in verified }.apply {
            addTypedText("open the door", sessionId = 1)
            addTypedText("open the door", sessionId = 2)
            addTypedElsewhere(elsewhere)
        }.build()
        val phoneOnly = model(TypedCounts.EMPTY)
        val both = model(counts)
        assertEquals(listOf("door"), phoneOnly.topNextWords("the"))
        assertEquals(listOf("gate", "door"), both.topNextWords("the"))
        assertEquals(phoneOnly.unigramBoostBits("door"), both.unigramBoostBits("door"), 0f)
        assertTrue(both.unigramBoostBits("gate") > both.unigramBoostBits("door"))
        assertEquals(phoneOnly.totalTokens + 5, both.totalTokens)
        assertEquals(0f, both.unigramBoostBits("zorvexa"), 0f)
        assertTrue(both.topNextWords("zorvexa").isEmpty())
        assertFalse("zorvexa" in both.learnedWords)
    }

    @Test
    fun aModelIsBuiltFromTheWordsOfItsOwnRevision() {
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        // The import has arrived; the suggester's own lists have not caught up yet.
        val revision = suggester.verifiedWordCheck(listOf("Zorvexa"), emptyList(), listOf("Kelbrinx"))
        assertFalse(suggester.isVerifiedWord("zorvexa"))
        assertTrue(revision("zorvexa"))
        assertTrue(revision("Kelbrinx"))
        assertTrue(revision("door"))
        assertFalse(revision("quillonx"))
        val counts = TypedCounts(words = mapOf("zorvexa" to 4), pairs = mapOf("the" to mapOf("zorvexa" to 4)))
        val model = PersonalTypingModel.Builder(revision).apply { addTypedElsewhere(counts) }.build()
        assertEquals(listOf("zorvexa"), model.topNextWords("the"))
    }

    @Test
    fun onlySingleWordsCanBeSavedFromTheComputer() {
        for (word in listOf("Zorvexa", "GPT-6", "don\u2019t", " padded ")) {
            assertTrue(word, PersonalKnowledgeNormalizer.isSingleWord(word))
        }
        for (notWord in listOf("", "  ", "two words", "a,b", "tab\there")) {
            assertFalse(notWord, PersonalKnowledgeNormalizer.isSingleWord(notWord))
        }
    }

    @Test
    fun importsAndEditsKeepOneRevisionAndEveryRemoval() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val store = File(src, "com/fuseki/mcpheekeyboard/knowledge/PersonalKnowledgeStore.kt").readText()
        // A removal is remembered even when the word is not saved yet.
        val delete = store.substringAfter("private fun deleteCustomWord(").substringBefore("\n    }\n")
        assertFalse(delete, "return false" in delete)
        assertTrue(delete, "db.insertWithOnConflict(TABLE_REMOVED_WORDS" in delete)
        // The computer's edits are checked whole, then applied in one transaction.
        val edits = store.substringAfter("fun editCustomWords(").substringBefore("\n    }\n")
        assertTrue(edits.indexOf("require(absent.isEmpty())") < edits.indexOf("db.beginTransaction()"))
        assertTrue(edits.indexOf("require(notWords.isEmpty())") < edits.indexOf("db.beginTransaction()"))
        val provider = File(src, "com/fuseki/mcpheekeyboard/knowledge/PersonalKnowledgeSyncProvider.kt").readText()
        val call = provider.substringAfter("METHOD_EDIT_WORDS -> {").substringBefore("\n            }\n")
        assertEquals(listOf("store.editCustomWords(remove, save)"), Regex("""store\.\w+\([^)]*\)""").findAll(call).map { it.value }.toList())
        // The model is rebuilt from one snapshot's words and counts whenever either changes.
        val service = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val rebuild = service.substringAfter("private fun refreshTouchCalibrationAsync(").substringBefore("\n    }\n")
        assertTrue("val knowledge = latestPersonalKnowledge" in rebuild)
        assertTrue("customWords = knowledge.customWords.values," in rebuild)
        assertTrue("contactNames = knowledge.contactNames.values," in rebuild)
        assertTrue("savedWords = knowledge.customWords.keys," in rebuild)
        assertTrue("typedElsewhere = knowledge.typedCounts," in rebuild)
        assertFalse("suggester::isVerifiedWord" in rebuild)
        val collector = service.substringAfter("pkStore.state.collectLatest { snap ->").substringBefore("refreshTouchCalibrationAsync(force = true)")
        for (part in listOf("customWords", "contactNames", "ignoredWords", "typedCounts")) {
            assertTrue(part, "snap.$part != previous.$part" in collector)
        }
    }

    @Test
    fun anUpgradeDropsTheImportThatLearnedFromTheComputer() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val store = File(src, "com/fuseki/mcpheekeyboard/knowledge/PersonalKnowledgeStore.kt").readText()
        assertTrue("private const val DB_VERSION = 6" in store)
        val step = store.substringAfter("if (oldVersion < 6) {").substringBefore("\n        }\n")
        assertTrue("db.delete(TABLE_CUSTOM_WORDS, \"source = ?\", arrayOf(SOURCE_TYPED))" in step)
        assertTrue("db.delete(TABLE_TYPED_COUNTS, null, null)" in step)
        assertTrue("META_TYPED_IMPORTED_AT_V5" in step)
        // Saves and removals are the user's own and stay.
        assertFalse("TABLE_REMOVED_WORDS" in step || "SOURCE_MANUAL" in step)
    }

}
