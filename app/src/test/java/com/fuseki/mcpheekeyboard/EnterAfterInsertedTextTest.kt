package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.mcphee.WordEnd.Enter
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Test

/** A saved phrase, a snippet or a clip is the text meant, as a picked word is: Enter sends it unchanged. */
class EnterAfterInsertedTextTest {

    private val suggester by lazy {
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)
            .also { it.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)) }
    }

    /** What Enter sends for [text], with the presses [known] for it: the steps of `handleBoundaryCommit`. */
    private fun sent(text: String, known: TapStreamBuffer): String {
        val word = text.substringAfterLast(' ')
        val presses = known.pressesOf(word)
        if (!Enter.ACTION.mayChangeWord(FieldPolicy.DEFAULT, presses, suggester.isUndecidedWord(word, presses))) return text
        if (!suggester.needsBoundaryAutoCorrectCheck(word, presses = presses)) return text
        val written = suggester.suggestForBoundary(
            rawWord = word,
            previousWord = text.substringBeforeLast(' ').substringAfterLast(' '),
            prefixClause = text.removeSuffix(word),
            grammarScorer = HarperGrammarBridge::scoreCandidates,
            presses = presses,
            boundary = Enter.ACTION.boundary,
        ).firstOrNull { it.autoCommit }?.word ?: word
        return text.substringBeforeLast(' ') + " " + written
    }

    // Every letter of the last words is one that a tap types on this board, whichever letter of the key was meant.
    private val texts = listOf("thanks dad", "main dish", "haha lol", "that is lost")

    @Test
    fun textThatNobodyTypedHereIsSentAsItIs() {
        for (text in texts) {
            assertEquals("put in by the keyboard", text, sent(text, TapStreamBuffer().apply { putWhole(text) }))
            assertEquals("pasted by the app, or there before", text, sent(text, TapStreamBuffer()))
        }
    }

    /** Else a word typed earlier in the field would pass for the same word of the text put in. */
    @Test
    fun everyWayThatPutsKnownTextInSaysSo() {
        val ways = listOf(
            "onSwipeGesture", "onActiveSuggestionClicked", "onSwipeAlternativeClicked", "onNextWordClicked",
            "onCrossSpaceMergeClicked", "commitVoiceDictation", "onInsertPhrase", "onPhraseShortcutClicked",
            "onPersonalSnippetClicked", "pasteClipContent", "onApplyPendingWriterDraft", "maybeApplyPendingWriterReturn",
        )
        assertEquals(emptyList<String>(), ways.filterNot { "tapStream.putWhole(" in ServiceSource.function(it) })
    }
}
