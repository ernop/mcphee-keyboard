package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.ContractionSpec.LongForm
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.shareAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The web texts behind the lists know no contractions, but they know the two words that each stands for. */
class ListedWordsTest {
    private val words = listOf("the", "we", "so", "are", "late", "she", "would", "had", "gone", "not", "can", "don't")

    /** [pairs] as `first second half-bits`: two for each time that the second word is half as likely after the first. */
    private fun listed(vararg pairs: String): ListedWords {
        val lines = pairs.map { it.split(' ') }.groupBy({ words.indexOf(it[0]) }) { "${words.indexOf(it[1]).toString(36)}:${it[2].toInt().toString(36)}" }
        return ListedWords(words, SwipeBigramTable.parse(lines.entries.joinToString("\n", postfix = "\n") { (first, next) -> "${first.toString(36)} ${next.joinToString(" ")}" }))
    }

    private fun ListedWords.halfBits(first: String, second: String): Int = pairs.lookupHalfBits(idOf(first), idOf(second))

    /** The pairs are kept to the half-bit. */
    private fun ListedWords.assertShare(expected: Double, first: String, second: String) {
        val halfBits = halfBits(first, second)
        assertTrue("$first $second: $halfBits for $expected", halfBits > 0 && abs(halfBits - SwipeBigramTable.halfBitsOf(expected)) <= 1)
    }

    private fun rankOf(contraction: String): Int = LexiconConstants.CONTRACTIONS.single { it.lower == contraction }.rank

    @Test
    fun everyContractionIsTwoListedWords() {
        val forms = LexiconConstants.CONTRACTIONS.associate { it.lower to it.longForm }
        for ((word, form) in mapOf(
            "we're" to LongForm("we", listOf("are")), "i'm" to LongForm("i", listOf("am")), "we'll" to LongForm("we", listOf("will")),
            "should've" to LongForm("should", listOf("have")), "it's" to LongForm("it", listOf("is", "has")), "she'd" to LongForm("she", listOf("would", "had")),
            "didn't" to LongForm("did", listOf("not")), "can't" to LongForm("can", listOf("not")), "won't" to LongForm("will", listOf("not")), "let's" to LongForm("let", listOf("us")),
        )) assertEquals(word, form, forms.getValue(word))
        assertEquals("one word, or short for several", setOf("o'clock", "ma'am", "ain't"), forms.filterValues { it == null }.keys)
        val listed = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toSet()
        for ((word, form) in forms) if (form != null) assertTrue(word, form.first in listed && listed.containsAll(form.second))
    }

    @Test
    fun aContractionComesAfterWhatItsFirstWordComesAfter() {
        val listed = listed("so we 4", "we are 2", "are late 6")
        val part = shareAt(rankOf("we're") - 1) / shareAt(words.indexOf("we"))
        listed.assertShare(0.25 * part, "so", "we're")
        assertEquals("`the we` is no pair", -1, listed.halfBits("the", "we're"))
        assertEquals("the pairs that were counted stay", listOf(4, 2, 6), listOf(listed.halfBits("so", "we"), listed.halfBits("we", "are"), listed.halfBits("are", "late")))
    }

    @Test
    fun whatFollowsAContractionFollowsItsSecondWord() {
        val listed = listed("so we 4", "we are 2", "are late 6", "are not 4", "are so 3")
        for ((next, halfBits) in listOf("late" to 6, "not" to 4, "so" to 3)) assertEquals(next, halfBits, listed.halfBits("we're", next))
        assertEquals("the likeliest first", listOf("so", "not", "late"), listed.pairs.topNextWordIds(listed.idOf("we're"), 4).map(listed::wordOf))
        // The second word can have a contraction behind it that goes on with the clause.
        listed("we are 2", "are can 4", "can not 3").run { assertTrue(halfBits("we're", "can't") > halfBits("we're", "can")) }
    }

    /** "are we" is a question, and "she we" is nothing: `we're` belongs to a clause that begins. */
    @Test
    fun noClauseBeginsInFrontOfTheVerbOrBehindAHelpingOne() {
        val listed = listed("so we 4", "are we 3", "she we 5", "not we 6", "we are 2", "are can 4", "can not 3")
        assertTrue(listed.halfBits("so", "we're") > 0)
        for (before in listOf("are", "she", "we're", "don't", "can't")) assertEquals(before, -1, listed.halfBits(before, "we're"))
        assertTrue("one that stands further in does come there", listed.halfBits("are", "can't") > 0)
        for (word in listOf("we", "she", "are", "would", "had", "can", "we're", "don't", "let's")) assertTrue(word, listed.clauseGoesOnAfter(listed.idOf(word)))
        for (word in listOf("the", "so", "late", "not", "o'clock", "qzx")) assertFalse(word, listed.clauseGoesOnAfter(listed.idOf(word)))
        assertEquals("the verbs of the contractions", setOf(
            "am", "are", "is", "has", "have", "had", "will", "would", "do", "does", "did", "was", "were", "can", "could", "should", "might", "must", "need",
        ), LexiconConstants.CONTRACTIONS.flatMap { it.helpingVerbs }.toSet())
    }

    /** `she'd` is "she would" or "she had", each as often as it follows "she". */
    @Test
    fun whereTheSecondWordCanBeEitherOfTwoBothCount() {
        val listed = listed("she would 4", "she had 6", "would not 3", "had not 5", "had gone 2")
        val would = 0.25 / (0.25 + 0.125)
        listed.assertShare((1 - would) * 0.5, "she'd", "gone")
        listed.assertShare(would * SwipeBigramTable.shareOf(3) + (1 - would) * SwipeBigramTable.shareOf(5), "she'd", "not")
        assertEquals("only one of them follows", 2, listed("she had 6", "would not 3", "had gone 2").halfBits("she'd", "gone"))
    }

    @Test
    fun thePairsCountedOfAContractionItselfCountWhereTheySayMore() {
        val listed = listed("so don't 9", "don't late 3", "don't gone 20", "not gone 5", "do not 2")
        assertEquals(9, listed.halfBits("so", "don't"))
        assertEquals(3, listed.halfBits("don't", "late"))
        assertEquals("as what follows \"not\", since that is likelier", 5, listed("the not 9", "not gone 5", "can not 2").halfBits("can't", "gone"))
    }

    @Test
    fun theSubjectsThatFollowAWord() {
        val listed = listed("so we 4", "so late 6", "we are 2", "are she 6")
        val subjects = LexiconConstants.SUBJECTS
        fun after(word: String) = listed.subjectsAfter(listed.idOf(word))
        val anywhere = listed.subjects
        assertEquals("as often as their places say", shareAt(1) / shareAt(5), anywhere[subjects.indexOf("we")] / anywhere[subjects.indexOf("she")], 1e-9)
        assertEquals("not listed", 0.0, anywhere[subjects.indexOf("they")], 0.0)
        val so = after("so")
        assertEquals(0.25, so.shares[subjects.indexOf("we")], 1e-6)
        // The rarest pair of "so" is one in eight. That is more than "she" has anywhere, so nothing speaks against it.
        assertEquals(anywhere[subjects.indexOf("she")], so.shares[subjects.indexOf("she")], 1e-9)
        assertEquals("seen once in as many words", 8.0, so.words, 1e-3)
        // Where a pair was seen that is rarer than a subject is anywhere, a subject without one is no more frequent than that pair.
        val rare = listed("so late 20").run { subjectsAfter(idOf("so")) }
        assertEquals(SwipeBigramTable.shareOf(20).toDouble(), rare.shares[subjects.indexOf("we")], 1e-9)
        assertTrue("and none of the rarer subjects is likelier", rare.shares[subjects.indexOf("she")] < rare.shares[subjects.indexOf("we")])
        for (word in listOf("gone", "qzx")) {
            assertEquals("nothing is known of $word", 0.0, after(word).words, 0.0)
            assertEquals(anywhere.toList(), after(word).shares.toList())
        }
        assertEquals("after a contraction as after its second word", after("are").shares.toList(), after("we're").shares.toList())
    }

    /** With the app's own lists: these show how a clause begins after some words and not after others. */
    @Test
    fun aSubjectFollowsAConjunctionAndNoArticle() {
        val listed = ListedWords(LexiconConstants.parseWordList(TestLexiconAssets.en30kText), SwipeBigramTable.parse(TestLexiconAssets.bigramsText))
        fun after(word: String) = listed.subjectsAfter(listed.idOf(word)).shares.sum() / listed.subjects.sum()
        for (word in listOf("because", "if", "that", "when", "think", "but")) assertTrue("$word ${after(word)}", after(word) > 2)
        for (word in listOf("the", "my", "an", "your", "of", "very")) assertTrue("$word ${after(word)}", after(word) < 0.2)
    }
}
