package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.OneLetterWords
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.suggest.joinsLetter
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A letter typed alone in a sentence: a slip for a word of one letter, short for a longer word, or the letter itself. */
class LettersAloneTest {
    private val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)

    /** On these the letter u shares its key with others, with another letter in front on two of them. */
    private val merged = listOf(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, PrefsStore.QwertyDesign.MERGE_10, PrefsStore.QwertyDesign.MERGE_06).map(KeyboardLayout::computeKeyGeometry)

    private fun engine() = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
        TestLexiconAssets.commonNamesText, TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
    )

    private val tap by lazy { engine() }

    /** [letter] pressed [off] key widths to the right of its middle. */
    private fun press(board: KeyGeometry, letter: Char, off: Float = 0f): List<TapStreamBuffer.Entry> {
        val low = letter.lowercaseChar()
        val key = board.tapLetterOf(low)
        return pressesAt(if (letter.isUpperCase()) key.uppercase() else "$key", listOf(SwipePoint(board.keyX(low - 'a') + off, board.keyY(low - 'a'))))
    }

    private fun typed(letter: Char, before: String, board: KeyGeometry = classic, off: Float = 0f, tap: TapWordSuggester = this.tap, kept: Boolean = false, mayChange: Boolean = true): WordDecision {
        tap.updateLayoutGeometry(board)
        val presses = press(board, letter, off)
        return tap.decide("${presses.single().ch}", before, presses = presses, kept = kept, mayChange = mayChange)
    }

    private fun WordDecision.words() = row.map { it.word }

    @Test
    fun aLetterThatNobodyMeansNeverStays() {
        for (board in listOf(classic) + merged) {
            for (before in listOf("", "if", "see", "do", "can", "and", "the letter", "an", "maybe", "that is", "lantern")) for (off in listOf(-0.4f, 0f, 0.4f)) {
                val decision = typed('u', before, board, off)
                assertTrue("$before u: ${decision.written}", decision.written.lowercase() in listOf("you", "i"))
                assertEquals("and what is written is marked", decision.written, decision.row.single { it.autoCommit }.word)
            }
            for (before in listOf("if", "thank", "do", "love")) assertEquals("$before u", "you", typed('u', before, board).written)
        }
        tap.updateLayoutGeometry(classic)
        assertEquals("nor where the place of the touch is not known", "you", tap.decide("u", "if").written)
    }

    /** `u` lies beside `i`: the touch and the word before say which of the two it was. */
    @Test
    fun aSlipOnTheKeyBesideIsTheWordOfOneLetter() {
        for (before in listOf("", "and", "yesterday", "maybe")) assertEquals("$before i", "I", typed('u', before, off = 0.45f).written)
        for (before in listOf("such", "it was", "there is")) assertEquals("$before a", "a", typed('s', before, off = -0.45f).written)
        assertEquals("the middle of its key says \"you\"", "you", typed('u', "maybe").written)
    }

    @Test
    fun aCapitalComesFromTheWord() {
        assertEquals("You", tap.apply { updateLayoutGeometry(classic) }.decide("U", "", presses = press(classic, 'U'), automaticCapitals = true).written)
        assertEquals("on purpose, inside a sentence", "U", typed('U', "plan").written)
        assertEquals("B", typed('B', "plan").written)
        for (board in merged) typed('B', "plan", board).let { assertEquals(it.question.word, it.written) }
    }

    @Test
    fun lettersThatAreMeantAsOnesStay() {
        for ((before, letter) in listOf("plan" to 'b', "vitamin" to 'c', "vitamin" to 'd', "size" to 'm', "step" to 'n', "model" to 's', "model" to 'y', "variable" to 'x')) {
            assertEquals("$before $letter", "$letter", typed(letter, before).written)
        }
        for (before in listOf("x/", "m-", "a+", "B.", "=", "#", "@", "&", "~/")) {
            assertTrue(before, joinsLetter(before))
            for (letter in listOf('u', 'n', 'y')) assertEquals("$before$letter", "$letter", typed(letter, before).written)
        }
        // A period or another mark behind a whole word ends a sentence or a part of it, and a letter is a word again there.
        for (before in listOf("", "lamp ", "lamp. ", "lamp.", "lamp, ", "(", "\u201c")) assertFalse(before, joinsLetter(before))
        assertEquals("quote marks", "'u'", tap.decide("'u'", "the key").written)
    }

    @Test
    fun aLetterThatTheUserWantsStays() {
        assertEquals("taken back", "u", typed('u', "if", kept = true).written)
        assertEquals("no corrections here", "u", typed('u', "if", mayChange = false).written)
        assertTrue("it is offered all the same", "you" in typed('u', "if", mayChange = false).words())
        tap.updateLayoutGeometry(merged[0])
        assertEquals("picked from the popup of its key", "u", tap.decide("u", "if", presses = typedOn(merged[0], "u", picked = setOf(0))).written)
        val saved = engine().apply { updateUserLists(listOf("u"), emptyList(), emptyList()) }
        assertEquals("a word of the user's own", "u", typed('u', "if", tap = saved).written)
    }

    /** Most letters alone are the beginning of a word that is not finished. */
    @Test
    fun theRowHasTheWordTheLetterAndWhatItBegins() {
        for (before in listOf("if", "maybe", "")) {
            val decision = typed('u', before)
            val words = decision.words()
            assertEquals("the word marked, then the letter", listOf(decision.written, "u"), words.take(2))
            assertTrue("$words", words.map { it.lowercase() }.containsAll(listOf("you", "i")))
            assertTrue("$words", words.count { it.length > 1 && it.startsWith("u") } == TapWordSuggester.ROW_WORDS - 1)
        }
        for ((letter, word) in listOf('r' to "are", 'n' to "and", 'y' to "why", 'k' to "OK", 'b' to "be", 'c' to "see")) {
            val decision = typed(letter, "the lamps")
            assertTrue("$letter: ${decision.words()}", decision.words().any { it.equals(word, ignoreCase = true) })
            assertEquals("${decision.words()}", TapWordSuggester.ROW_WORDS, decision.words().count { it != word && it.startsWith(letter, ignoreCase = true) })
        }
        // With several letters on the key it can be short for the words of any of them, and its own letter is only the name of the key.
        for (board in merged) {
            val words = typed('u', "if", board).words()
            assertTrue("$words", words.containsAll(listOf("you", "I")))
        }
    }

    /** A letter that is more than one tap is a word like any other. */
    @Test
    fun onlyALetterAloneIsShortForAWord() {
        for (string in listOf("uu", "up", "us")) assertFalse("${tap.decide(string, "if", presses = typedOn(classic, string)).words()}", "you" in tap.decide(string, "if", presses = typedOn(classic, string)).words().take(1))
    }

    @Test
    fun theListOfWordsWrittenWithOneLetter() {
        val list = OneLetterWords.parse(TestLexiconAssets.oneLetterWordsText)
        assertEquals("you", list.words['u'])
        assertEquals(setOf('u'), list.never)
        val common = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toSet()
        for ((letter, word) in list.words) assertTrue("$letter $word", word.length > 1 && word in common)
        for (letter in listOf('a', 'i', 'o')) assertNull("a word by itself", list.words[letter])
        assertEquals(mapOf('q' to "cue"), OneLetterWords.parse("# why\n\nq cue\n").words)
        for (broken in listOf("u", "u you often", "uu you", "U you", "1 one", "u  you never")) {
            val error = assertThrows(broken, IllegalArgumentException::class.java) { OneLetterWords.parse(broken) }
            assertTrue("$error", error.message.orEmpty().startsWith("ONE_LETTER_WORDS_LINE"))
        }
    }
}
