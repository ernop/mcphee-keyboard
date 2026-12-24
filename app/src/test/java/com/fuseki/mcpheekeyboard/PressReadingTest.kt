package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PressReading
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TouchChances
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Which press means which letter of a word, and what that says for the word. */
class PressReadingTest {
    private val board = SwipeGeometry.DEFAULT_GEOMETRY
    private val touches = TouchChances(board, FloatArray(26) { board.keyX(it) }, FloatArray(26) { board.keyY(it) }, TestLexiconAssets.meantWordRule)

    private fun middle(ch: Char) = SwipePoint(board.keyX(ch - 'a'), board.keyY(ch - 'a'))

    private fun press(ch: Char, at: SwipePoint? = middle(ch), chosen: Boolean = false, whole: Boolean = false) =
        TapStreamBuffer.Entry(ch, at, isSpace = false, chosen = chosen, whole = whole)

    private fun reading(typed: String) = PressReading(typed, typed.map { press(it) }, touches)

    private fun PressReading.slips() = listOf(swapped, extra, missed, onSpace)

    @Test
    fun theSlipsBetweenThePressesAndTheWord() {
        val none = listOf(0, 0, 0, 0)
        for ((typed, word, slips) in listOf(
            Triple("world", "world", none),
            Triple("wprld", "world", none),
            Triple("wrold", "world", listOf(1, 0, 0, 0)),
            Triple("woorld", "world", listOf(0, 1, 0, 0)),
            Triple("wrld", "world", listOf(0, 0, 1, 0)),
            Triple("wrodl", "world", listOf(2, 0, 0, 0)),
            Triple("dont", "don't", none),
            Triple("ofthe", "of the", none),
            // `b` is above the Space key, `g` is not.
            Triple("ofbthe", "of the", listOf(0, 0, 0, 1)),
            Triple("ofgthe", "of the", listOf(0, 1, 0, 0)),
            Triple("ofbtge", "of the", listOf(0, 0, 0, 1)),
        )) {
            val reading = reading(typed)
            assertTrue(reading.align(word))
            assertEquals("$typed as $word", slips, reading.slips())
        }
        // The touches of a word are those of its letters: a slip takes none.
        val letter = FloatArray(26).also { touches.ofPoint(middle('g'), it, 0) }['g' - 'a']
        for ((typed, word, letters) in listOf(Triple("world", "world", 5), Triple("woorld", "world", 5), Triple("wrld", "world", 4), Triple("wrold", "world", 5), Triple("ofbthe", "of the", 5))) {
            assertEquals("$typed as $word", letters * letter, reading(typed).apply { align(word) }.touch, 0.01f)
        }
    }

    @Test
    fun everyReadingIsTheBestThereIs() {
        val rng = Random(7)
        val letters = "asdfgqwertzxcvb"
        repeat(3_000) {
            val typed = String(CharArray(rng.nextInt(1, 6)) { letters.random(rng) })
            val word = String(CharArray(rng.nextInt(1, 7)) { letters.random(rng) }).let { if (it.length > 3 && rng.nextBoolean()) it.replaceRange(2, 3, " ") else it }
            val presses = typed.map { ch ->
                val at = middle(ch)
                when (rng.nextInt(12)) {
                    0 -> press(ch, null)
                    1 -> press(ch, chosen = true)
                    else -> press(ch, SwipePoint(at.x + rng.nextFloat() - 0.5f, at.y + rng.nextFloat() - 0.5f))
                }
            }
            val reading = PressReading(typed, presses, touches)
            val fits = typed.indices.map { i -> FloatArray(26) { reading.fit[i * 26 + it] } }
            fun isCertain(i: Int) = presses[i].chosen

            /** The most that the presses from [i] on say for the letters from [j] on. */
            fun best(i: Int, j: Int): Float {
                if (i == typed.length && j == word.length) return 0f
                var top = PressReading.IMPOSSIBLE
                val isSpace = j < word.length && word[j] == ' '
                if (i < typed.length && j < word.length) {
                    if (!isSpace) top = maxOf(top, fits[i][word[j] - 'a'] + best(i + 1, j + 1))
                    if (isSpace && !isCertain(i) && touches.isAboveSpace(presses[i].point?.y ?: middle(typed[i]).y)) {
                        top = maxOf(top, best(i + 1, j + 1) - PressReading.SLIP)
                    }
                    if (i + 1 < typed.length && j + 1 < word.length && !isSpace && word[j + 1] != ' ') {
                        top = maxOf(top, fits[i][word[j + 1] - 'a'] + fits[i + 1][word[j] - 'a'] + best(i + 2, j + 2) - PressReading.SLIP)
                    }
                }
                if (i < typed.length && !isCertain(i)) top = maxOf(top, best(i + 1, j) - PressReading.SLIP)
                if (j < word.length) top = maxOf(top, best(i, j + 1) - if (isSpace) 0f else PressReading.SLIP)
                return top
            }
            val expected = best(0, 0)
            val possible = expected > PressReading.IMPOSSIBLE / 2
            assertEquals("$typed as $word", possible, reading.align(word))
            if (possible) assertEquals("$typed as $word", expected, reading.touch - PressReading.SLIP * reading.slips().sum(), 0.01f)
        }
    }

    @Test
    fun aLetterThatIsCertainIsNeitherChangedNorDropped() {
        fun reads(presses: List<TapStreamBuffer.Entry>, word: String) =
            PressReading(presses.joinToString("") { it.ch.toString() }, presses, touches).align(word)
        val tapped = "hear".map { press(it) }
        assertTrue(reads(tapped, "year"))
        for (certain in listOf(press('h', chosen = true), press('h', null, whole = true))) {
            val presses = listOf(certain) + tapped.drop(1)
            assertFalse("another letter", reads(presses, "year"))
            assertFalse("dropped", reads(presses, "ear"))
            assertTrue(reads(presses, "hear"))
            assertTrue("the others are open", reads(presses, "heat"))
        }
        // Nor is it the Space, however low on the board it was.
        val low = "ofbthe".mapIndexed { i, ch -> press(ch, chosen = i == 2) }
        assertFalse(reads(low, "of the"))
    }

    @Test
    fun anApostropheIsNoPress() {
        val reading = PressReading("don't", "don't".map { if (it == '\'') press(it, null) else press(it) }, touches)
        assertEquals(4, reading.size)
        assertTrue(reading.align("don't"))
        assertEquals(listOf(0, 0, 0, 0), reading.slips())
        assertFalse("a character that no letter key has", reading.align("d0nt"))
    }
}
