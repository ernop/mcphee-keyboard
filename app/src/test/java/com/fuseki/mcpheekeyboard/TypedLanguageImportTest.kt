package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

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
            addSessionText("open the door", sessionId = 1)
            addSessionText("open the door", sessionId = 2)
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
}
