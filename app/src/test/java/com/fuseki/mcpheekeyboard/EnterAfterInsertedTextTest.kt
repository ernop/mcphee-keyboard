package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.WordEnd.Enter
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A saved phrase, a snippet or a clip is the text meant, as a picked word is: Enter sends it unchanged.
 * WordEndWiringTest checks that every way to put text in says so.
 */
class EnterAfterInsertedTextTest {
    private val board = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    /** Writes another word whenever it may. */
    private val suggester by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, ruleWith(lead = -1_000f),
        ).also { it.updateLayoutGeometry(board) }
    }

    private val rules = WordRules(
        autoCorrects = true, autoCapitalizes = true, policy = FieldPolicy.DEFAULT, contentWithheld = false,
        isDrill = false, lettersFollow = false, profile = "standard", forms = PersonalFormIndex.EMPTY,
    )

    /** What is sent of [text] with Enter, after [happened]. */
    private fun sent(text: String, happened: FieldTyping.() -> Unit): String = FieldTyping({}) { suggester }.run {
        useBoard(board)
        startField("a field", textLeft = null)
        happened()
        val before = text.substringBeforeLast(' ') + " "
        before + atEnd(Enter.ACTION, text.substringAfterLast(' '), before, rules, emptySet())!!.written
    }

    // Every letter of the last words is one that a tap types on this board, whichever letter of the key was meant.
    private val texts = listOf("thanks dad", "main dish", "haha lol", "that is lost")

    @Test
    fun textThatNobodyTypedHereIsSentAsItIs() {
        for (text in texts) {
            assertEquals("put in by the keyboard", text, sent(text) { putIn(text) })
            assertEquals("pasted by the app, or there before", text, sent(text) { })
            assertNotEquals("typed", text, sent(text) { text.substringAfterLast(' ').forEach { typed("$it", place = null) } })
        }
    }
}
