package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.ShadowWordRun
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The word the keyboard keeps while typing forward is the word a field read would find. */
class ShadowWordRunTest {

    private fun isWordChar(ch: Char) = ch.isLetter() && ch.code < 128 || ch == '\'' || ch == '’'

    /** Types [text] one character at a time as the keyboard's shadow does, from a field read of [synced]. */
    private fun typed(synced: String, text: String, check: (typedSoFar: String, run: ShadowWordRun) -> Unit) {
        val run = ShadowWordRun()
        run.syncFrom(synced)
        var field = synced
        check(field, run)
        for (ch in text) {
            if (isWordChar(ch)) run.append(ch, lastChar = field.lastOrNull()) else run.clear()
            field += ch
            check(field, run)
        }
    }

    @Test
    fun aLetterTypedAfterDigitsIsNoWord() {
        // Today's corruption: "1999s " auto-corrected `s` to `a`, because the shadow called `s` a word.
        for (decade in listOf("1999", "1990")) {
            typed("Born in the ", "${decade}s") { _, run -> assertNull(run.activeWord()) }
        }
        typed("the ", "x_s") { field, run -> assertEquals(if (field.endsWith(" x")) "x" else null, run.activeWord()) }
        typed("", "mp3s") { field, run ->
            assertEquals(if (field == "m" || field == "mp") field else null, run.activeWord())
        }
    }

    @Test
    fun aRunReadAfterDigitsStaysNoWordAsMoreLettersFollow() {
        // A field read lands the caret after "1990s"; the next taps make "1990sth", still no word.
        typed("Back in the 1990s", "th") { _, run -> assertNull(run.activeWord()) }
    }

    @Test
    fun ordinaryWordsAreTheWordsAFieldReadFinds() {
        typed("I said ", "the") { field, run ->
            assertEquals(field.substringAfterLast(' ').ifEmpty { null }, run.activeWord())
        }
        typed("", "don't") { field, run -> assertEquals(field.ifEmpty { null }, run.activeWord()) }
    }

    @Test
    fun theShadowAgreesWithAFieldReadAfterEveryCharacter() {
        val texts = listOf(
            "In 1999s and 1990s, the 3rd x_y was mp3 rock'n'roll 'em",
            "abcdefghijklmnopqrstuvwx abcdefghijklmnopqrstuvwxy z",
            "'' ' 'a a' 9a a9 _a a_ __ a.b a-b",
        )
        for (text in texts) {
            for (cut in text.indices) {
                typed(text.substring(0, cut), text.substring(cut)) { field, run ->
                    assertEquals("after \"$field\"", TapWordSuggester.extractActiveWord(field, "")?.word, run.activeWord())
                }
                // A field read gives the previous word a field read's word has.
                val read = text.substring(0, cut)
                val previous = ShadowWordRun().syncFrom(read)
                TapWordSuggester.extractActiveWord(read, "")?.let { assertEquals("read \"$read\"", it.previousWord, previous) }
            }
        }
    }

    @Test
    fun backspacingAnOverlongRunIntoAWordOffersSuggestionsThatCanBeTaken() {
        for (lead in listOf("", "say ")) {
            // 25 letters are no word; one Backspace makes them a 24-letter word without a field read.
            val field = lead + "helo" + "x".repeat(21)
            val run = ShadowWordRun()
            val previous = run.syncFrom(field)
            assertNull(run.activeWord())
            run.removeLast()
            val liveBefore = field.dropLast(1)
            val live = TapWordSuggester.extractActiveWord(liveBefore, "")!!
            val word = run.activeWord()!!
            assertEquals(live.word, word)
            assertEquals(live.previousWord, previous)

            val binding = TextEditPlanner.ActiveSuggestionBinding(
                sourceWord = word,
                charsBeforeCursor = word.length,
                charsAfterCursor = 0,
                caret = liveBefore.length,
                expectedBeforeSuffix = ShadowWordRun.bindingBeforeSuffix(previous, word, liveBefore.length),
                generation = 1L,
                offeredWords = listOf("hello"),
            )
            assertTrue(
                "lead \"$lead\"",
                binding.verifyForAcceptance(
                    clickedGeneration = 1L,
                    currentGeneration = 1L,
                    liveWord = live.word,
                    liveCharsBeforeCursor = live.charsBeforeCursor,
                    liveCharsAfterCursor = live.charsAfterCursor,
                    liveBeforePrefix = liveBefore.dropLast(word.length),
                    liveCaret = liveBefore.length,
                    liveHasSelection = false,
                    candidateWord = "hello",
                ),
            )
        }
    }

    @Test
    fun theRunKeepsItsLettersWhenItIsNoWord() {
        val run = ShadowWordRun()
        run.syncFrom("in 1990s")
        assertEquals("s", run.text)
        assertFalse(run.isEmpty)
        run.removeLast()
        assertTrue(run.isEmpty)
        assertNull(run.activeWord())
    }

    @Test
    fun aShadowWordMatchesTheFieldOnlyWhenTheFieldHasThatWordAtTheCaret() {
        assertTrue(ShadowWordRun.matchesLiveText("the", " the", ""))
        assertTrue(ShadowWordRun.matchesLiveText("the", "the", " "))
        // A digit or `_` on either side joins the letters to a token.
        assertFalse(ShadowWordRun.matchesLiveText("s", "99s", ""))
        assertFalse(ShadowWordRun.matchesLiveText("the", "_the", ""))
        assertFalse(ShadowWordRun.matchesLiveText("the", " the", "1"))
        // The field's word is longer than the shadow's, or goes on after the caret.
        assertFalse(ShadowWordRun.matchesLiveText("he", " the", ""))
        assertFalse(ShadowWordRun.matchesLiveText("the", " the", "y"))
    }
}
