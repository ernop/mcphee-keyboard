package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the keyboard keeps while typing forward matches what a field read of the same text finds. */
class TypingShadowTest {

    /** Types [text] one character at a time into a shadow that read [synced] from the field. */
    private fun typed(synced: String, text: String, check: (field: String, shadow: TypingShadow) -> Unit) {
        val shadow = TypingShadow()
        shadow.syncFrom(synced)
        var field = synced
        check(field, shadow)
        for (ch in text) {
            shadow.type(ch.toString())
            field += ch
            check(field, shadow)
        }
    }

    private fun binding(word: String, beforeSuffix: String?, caret: Int) = TextEditPlanner.ActiveSuggestionBinding(
        sourceWord = word,
        charsBeforeCursor = word.length,
        charsAfterCursor = 0,
        caret = caret,
        expectedBeforeSuffix = beforeSuffix,
        generation = 1L,
        offeredWords = listOf("hello"),
    )

    /** Whether a tap on "hello" offered for the shadow's word is taken when the field has [field]. */
    private fun tapIsTaken(shadow: TypingShadow, field: String): Boolean {
        val live = TapWordSuggester.extractActiveWord(field, "")!!
        val word = shadow.activeWord()!!
        return binding(word, shadow.bindingBeforeSuffix(), field.length).verifyForAcceptance(
            clickedGeneration = 1L,
            currentGeneration = 1L,
            liveWord = live.word,
            liveCharsBeforeCursor = live.charsBeforeCursor,
            liveCharsAfterCursor = live.charsAfterCursor,
            liveBeforePrefix = field.dropLast(live.word.length),
            liveCaret = field.length,
            liveHasSelection = false,
            candidateWord = "hello",
        )
    }

    @Test
    fun aLetterTypedAfterDigitsIsNoWord() {
        // On 39c99fb "1999s " auto-corrected `s` to `a`, because the shadow called `s` a word.
        for (decade in listOf("1999", "1990")) {
            typed("Born in the ", "${decade}s") { _, shadow -> assertNull(shadow.activeWord()) }
        }
        typed("the ", "x_s") { field, shadow -> assertEquals(if (field.endsWith(" x")) "x" else null, shadow.activeWord()) }
        typed("", "mp3s") { field, shadow ->
            assertEquals(if (field == "m" || field == "mp") field else null, shadow.activeWord())
        }
    }

    @Test
    fun aRunReadAfterDigitsStaysNoWordAsMoreLettersFollow() {
        // A field read leaves the caret after "1990s"; the next taps make "1990sth", still no word.
        typed("Back in the 1990s", "th") { _, shadow -> assertNull(shadow.activeWord()) }
    }

    @Test
    fun theShadowAgreesWithAFieldReadAfterEveryCharacter() {
        val texts = listOf(
            "In 1999s and 1990s, the 3rd x_y was mp3 rock'n'roll 'em",
            "abcdefghijklmnopqrstuvwx abcdefghijklmnopqrstuvwxy z",
            "'' ' 'a a' 9a a9 _a a_ __ a.b a-b",
            "Hello  there,\tWorld! It is well-known that (Quite) a lot / of words follow",
        )
        for (text in texts) {
            for (cut in text.indices) {
                typed(text.substring(0, cut), text.substring(cut)) { field, shadow ->
                    val live = TapWordSuggester.extractActiveWord(field, "")
                    assertEquals("word after \"$field\"", live?.word, shadow.activeWord())
                    val captured = live?.let { TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(field, it.charsBeforeCursor) }
                    assertEquals("text before the word after \"$field\"", captured, shadow.bindingBeforeSuffix())
                }
                // A field read gives the previous word a field read's word has.
                val read = text.substring(0, cut)
                val previous = TypingShadow().syncFrom(read)
                TapWordSuggester.extractActiveWord(read, "")?.let { assertEquals("read \"$read\"", it.previousWord, previous) }
            }
        }
    }

    @Test
    fun aTapIsTakenAfterACapitalizedWordATabOrAHyphen() {
        // The binding used to expect the lowercased previous word and one space ("hello ").
        for ((read, typedAfter) in listOf("Hello he" to "l", "Hello\the" to "l", "Hello  he" to "l", "well-he" to "l")) {
            val shadow = TypingShadow()
            shadow.syncFrom(read)
            shadow.type(typedAfter)
            assertTrue("after \"$read$typedAfter\"", tapIsTaken(shadow, read + typedAfter))
        }
    }

    @Test
    fun backspacingAnOverlongRunIntoAWordOffersSuggestionsThatCanBeTaken() {
        for (lead in listOf("", "say ")) {
            // 25 letters are no word; one Backspace makes them a 24-letter word without a field read.
            val field = lead + "helo" + "x".repeat(21)
            val shadow = TypingShadow()
            val previous = shadow.syncFrom(field)
            assertNull(shadow.activeWord())
            shadow.deleteLast()
            val liveBefore = field.dropLast(1)
            val live = TapWordSuggester.extractActiveWord(liveBefore, "")!!
            assertEquals(live.word, shadow.activeWord())
            assertEquals(live.previousWord, previous)
            assertTrue("lead \"$lead\"", tapIsTaken(shadow, liveBefore))
        }
    }

    @Test
    fun anAutoCorrectionReplacesTheWordBeforeTheCaret() {
        val shadow = TypingShadow()
        shadow.syncFrom("I sed")
        shadow.replaceWord("sed", "said ")
        assertEquals(' ', shadow.lastChar)
        assertFalse(shadow.hasRun)
        shadow.type("x")
        assertEquals("x", shadow.activeWord())
        assertEquals("I said ", shadow.bindingBeforeSuffix())
    }

    @Test
    fun theRunKeepsItsLettersWhenItIsNoWord() {
        val shadow = TypingShadow()
        shadow.syncFrom("in 1990s")
        assertEquals("s", shadow.run)
        assertTrue(shadow.hasRun)
        shadow.deleteLast()
        assertFalse(shadow.hasRun)
        assertNull(shadow.activeWord())
        assertEquals('0', shadow.lastChar)
    }

    @Test
    fun aShadowWordMatchesTheFieldOnlyWhenTheFieldHasThatWordAtTheCaret() {
        assertTrue(TypingShadow.matchesLiveText("the", " the", ""))
        assertTrue(TypingShadow.matchesLiveText("the", "the", " "))
        // A digit or `_` on either side joins the letters to a token.
        assertFalse(TypingShadow.matchesLiveText("s", "99s", ""))
        assertFalse(TypingShadow.matchesLiveText("the", "_the", ""))
        assertFalse(TypingShadow.matchesLiveText("the", " the", "1"))
        // The field's word is longer than the shadow's, or goes on after the caret.
        assertFalse(TypingShadow.matchesLiveText("he", " the", ""))
        assertFalse(TypingShadow.matchesLiveText("the", " the", "y"))
    }
}
