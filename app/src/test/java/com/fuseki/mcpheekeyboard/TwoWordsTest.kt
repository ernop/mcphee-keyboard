package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Letters without the Space between two words become the two, unless they are one word themselves. */
class TwoWordsTest {
    private val boards = listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC, PrefsStore.QwertyDesign.COMPACT_16_ASTRA, PrefsStore.QwertyDesign.MERGE_10)
        .map(KeyboardLayout::computeKeyGeometry)

    private val tap by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText, TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
        )
    }

    private fun typed(board: KeyGeometry, letters: String, before: String): WordDecision {
        tap.updateLayoutGeometry(board)
        val presses = typedOn(board, letters)
        return tap.decide(presses.joinToString("") { it.ch.toString() }, before, presses = presses)
    }

    @Test
    fun wordsTypedWithoutTheSpaceAreParted() {
        for (board in boards) for ((before, words) in listOf(
            "the" to "old house", "the" to "front door", "the" to "bottom shelf", "the" to "next page", "the" to "last week",
            "walk" to "in the", "the end" to "of the", "I" to "want to", "turn" to "off the", "she" to "has a",
        )) {
            val decision = typed(board, words.replace(" ", ""), before)
            assertEquals("$before $words", words, decision.written)
            assertEquals(TapSuggestion.Kind.SPLIT, decision.row.single { it.autoCommit }.kind)
        }
        // Words that are hardly ever seen together, where each key has one letter.
        for (words in listOf("top page", "big tree", "blue one", "cold day", "new coat")) assertEquals(words, typed(boards[0], words.replace(" ", ""), "the").written)
        assertEquals("the letters stay one tap away", "toppage", typed(boards[0], "toppage", "the").row[1].word)
    }

    /** Letters that no list has are rather two words than one, also where the two are seldom seen together. */
    @Test
    fun aStringThatNobodyKnowsIsRatherTwoWords() {
        for (words in listOf("tin roof", "old mill", "milk jug", "red boat", "cold tea", "boat shed", "wood stove")) {
            assertEquals(words, typed(boards[0], words.replace(" ", ""), "the").written)
        }
        // Another word that is likelier than the two takes their place as ever, and no lead of theirs keeps it out.
        for ((typed, word) in listOf("amall" to "small", "ahip" to "ship", "ahop" to "shop", "inear" to "linear")) assertEquals(word, typed(boards[0], typed, "the").written)
        // The letters stay where the two would be far-fetched, and where the user has saved them.
        for (unknown in listOf("blufyn", "zorblat", "wobblefish", "mavekin")) assertEquals(unknown, typed(boards[0], unknown, "the").written)
        tap.updateUserLists(customWords = listOf("tinroof"), ignoredWords = emptyList())
        assertEquals("tinroof", typed(boards[0], "tinroof", "the").written)
    }

    /** The key says which letters could be meant, and not only the one that names it. */
    @Test
    fun onSharedKeysTheTwoLikeliestWordsAreFound() {
        for ((board, words) in listOf(boards[1] to "moon base", boards[1] to "book club", boards[2] to "moon base", boards[2] to "car wash", boards[2] to "book club")) {
            val decision = typed(board, words.replace(" ", ""), "the")
            assertEquals(words, decision.written)
        }
    }

    /** These could be two words as well, and as one they are far more common. */
    @Test
    fun aCommonWordIsNotParted() {
        for (board in boards) for (word in listOf(
            "onto", "into", "today", "maybe", "another", "cannot", "without", "outside", "sometimes", "everyone", "nobody", "together", "however", "anyway", "myself",
            "alone", "area", "away", "about", "asleep", "weekend", "background", "website", "notebook", "bedroom", "sunset", "workshop", "toothbrush", "doorbell", "teapot",
        )) for (before in listOf("", "the")) assertEquals("$before $word", word, typed(board, word, before).written)
    }

    /** A slip in either word, or a press above the Space key, does not hide the two. */
    @Test
    fun aSlipInOneOfThemDoesNotKeepThemTogether() {
        for ((typed, words) in listOf("ofrhe" to "of the", "frontfoor" to "front door", "lastwerk" to "last week", "ofbthe" to "of the", "nextbpage" to "next page")) {
            val decision = typed(boards[0], typed, "the")
            assertTrue("$typed: ${decision.written} of ${decision.row.map { it.word }}", decision.written == words)
        }
    }
}
