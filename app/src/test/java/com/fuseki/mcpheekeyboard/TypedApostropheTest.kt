package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.suggest.KeptWords
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One key types the apostrophe and the quote mark. What stands beside it is a word like any other. */
class TypedApostropheTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private val tap by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule, TestLexiconAssets.commonNamesText,
        )
    }

    /** [word] with each key pressed in its middle. */
    private fun type(word: String, board: KeyGeometry = classic) = typedOn(board, word)

    private fun List<TapStreamBuffer.Entry>.typed(): String = joinToString("") { it.ch.toString() }

    private fun space(presses: List<TapStreamBuffer.Entry>, kept: Boolean = false, forms: PersonalFormIndex = PersonalFormIndex.EMPTY): String =
        tap.written(presses.typed(), presses = presses, kept = kept, forms = forms)

    /** No list has them with their marks, but what stands in front of these is known. */
    @Test
    fun aKnownWordStaysWithAnApostropheAndInQuoteMarks() {
        for (word in listOf("technology's", "example's", "man's", "weather'll", "y'all's", "teachers'", "'the'", "'house'", "'one'", "'watches'", "'house", "don't'", "man\u2019s")) {
            assertEquals(word, space(type(word)))
        }
    }

    @Test
    fun theKeysOnBothSidesOfAnApostropheAreWorkedOut() {
        tap.updateLayoutGeometry(astra)
        for (word in listOf("work's", "house's", "people's", "something's", "'because'", "'people's'", "we're", "you're", "they'll")) {
            val presses = type(word, astra)
            assertNotEquals(word, presses.typed())
            assertEquals(word, space(presses))
        }
    }

    /** What stands in front of the mark, or between quote marks, is decided like any other word, and gets the form that it has alone. */
    @Test
    fun aWordWithAnApostropheIsWrittenLikeTheOneInFrontOfIt() {
        tap.updateUserLists(listOf("McPhee"), listOf("quorble"))
        for ((typed, written) in listOf(
            "hosue's" to "house's", "'hosue'" to "'house'", "Hosue\u2019s" to "House\u2019s", "wnidows'" to "windows'", "'hosue's'" to "'house's'",
            "mcphee's" to "McPhee's", "sarah's" to "Sarah's", "quorble's" to "quorble's", "monday's" to space(type("monday")) + "'s",
        )) {
            assertEquals(written, space(type(typed)))
            val row = tap.suggest(typed, presses = type(typed))
            if (written != typed) assertEquals(listOf(written to true, typed to false), row.take(2).map { it.word to it.autoCommit })
        }
        val shorthand = PersonalShorthandRule(id = "s", trigger = "omw", expansion = "on my way", activation = PersonalShorthandRule.ACTIVATION_AUTO)
        val forms = PersonalKnowledgeSnapshot(shorthands = listOf(shorthand)).formIndex
        for (typed in listOf("omw's", "'omw'")) assertEquals("a shorthand is a whole word", typed, space(type(typed), forms = forms))
    }

    /** A word that is listed with an apostrophe is still found where the mark or a letter is out of its place. */
    @Test
    fun aListedWordTakesTheMarkThatWasMeantForIt() {
        for ((typed, written) in listOf(
            "dont'" to "don't", "do'nt" to "don't", "dom't" to "don't", "'dont'" to "'don't'", "youre'" to "you're", "were'nt" to "weren't", "o'brien" to "O'Brien",
        )) {
            assertEquals(written, space(type(typed)))
        }
    }

    /** Neither an ending nor a listed word: nothing speaks for other letters far from the finger. */
    @Test
    fun otherLettersBehindAnApostropheStay() {
        for (word in listOf("rock'n'roll", "l'amour", "gov't")) assertEquals(word, space(type(word)))
    }

    @Test
    fun aMissedKeyBehindAnApostropheIsFound() {
        // The s was pressed on the edge of the a.
        val s = SwipePoint(classic.keyX('s' - 'a') - 0.52f, classic.keyY('s' - 'a'))
        val presses = pressesAt("house'a", type("house'").map { it.point } + s)
        assertEquals("house's", tap.written("house'a", presses = presses))
    }

    @Test
    fun aKeptWordStaysWithinQuoteMarksToo() {
        for ((kept, typed) in listOf("hosue" to "'hosue'", "'hosue'" to "hosue", "'hosue" to "hosue'", "dont" to "\u2018dont\u2019".replace('\u2018', '\''))) {
            val words = KeptWords().apply { add(kept) }
            assertTrue("$typed after $kept", typed in words)
            assertEquals("as it was kept", setOf(kept), words.words)
        }
        assertFalse("hosue's" in KeptWords().apply { add("hosue") })
        assertEquals("'hosue'", space(type("'hosue'"), kept = true))
        assertEquals("hosue's", space(type("hosue's"), kept = true))
    }

    /** On some boards the first letters of the keys spell a word that is never suggested, though none was typed. */
    @Test
    fun keysThatSpellAWordNeverSuggestedAreStillOnlyKeys() {
        var found = 0
        for (design in PrefsStore.QwertyDesign.entries) {
            val board = KeyboardLayout.computeKeyGeometry(design)
            tap.updateLayoutGeometry(board)
            for (word in listOf("bigger", "moon", "moons", "suit", "suits")) {
                val presses = type(word, board)
                val typed = presses.typed()
                if (!TestLexiconAssets.dict2026Hunspell.isNoSuggestLower(typed)) continue
                found++
                val row = tap.suggest(typed, presses = presses)
                assertEquals("$design", listOf(word to true, null), listOf(row.first().let { it.word to it.autoCommit }, row.find { it.word == typed }))
                val picked = typedOn(board, typed, picked = typed.indices.toSet())
                assertEquals("$design, each letter picked", typed, space(picked))
            }
        }
        assertTrue("$found", found > 5)
    }
}
