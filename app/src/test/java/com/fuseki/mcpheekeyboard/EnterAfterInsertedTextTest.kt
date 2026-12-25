package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.WordEnd.Enter
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A saved phrase, a snippet or a clip is the text meant, as a picked word is: Enter sends it unchanged.
 * WordEndWiringTest checks that every way to put text in says so.
 */
class EnterAfterInsertedTextTest {
    private val board = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private val suggester by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
        ).also { it.updateLayoutGeometry(board) }
    }

    private val rules = WordRules(
        autoCorrects = true, autoCapitalizes = true, policy = FieldPolicy.DEFAULT, contentWithheld = false,
        isDrill = false, profile = "standard", forms = PersonalFormIndex.EMPTY,
    )

    /** What becomes of the last word of [text] when Enter sends it, after [happened]; null when it is not even asked. */
    private fun decided(text: String, happened: FieldTyping.() -> Unit) = FieldTyping({}) { suggester }.run {
        useBoard(board)
        startField("a field")
        happened()
        atEnd(Enter.ACTION, text.substringAfterLast(' '), text.substringBeforeLast(' ') + " ", rules, emptySet())
    }

    // Every letter of the last words is one that a tap types on this board, whichever letter of the key was meant.
    private val texts = listOf("thanks dad", "main dish", "haha lol", "that is lost")

    @Test
    fun textThatNobodyTypedHereIsSentAsItIs() {
        for (text in texts) {
            assertNull("put in by the keyboard", decided(text) { putIn(text) })
            assertNull("pasted by the app, or there before", decided(text) { })
            assertNotNull("typed", decided(text) { text.substringAfterLast(' ').forEach { typed("$it", place = null) } })
        }
    }
}
