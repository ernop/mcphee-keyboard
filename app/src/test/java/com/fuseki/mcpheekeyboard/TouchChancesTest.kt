package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TouchChances
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** Where a finger that means a letter lands, as [TouchChances] gives it for a place or for a key. */
class TouchChancesTest {
    private val rule = TestLexiconAssets.meantWordRule
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private fun touches(board: KeyGeometry, movedX: Float = 0f, movedY: Float = 0f) =
        TouchChances(board, FloatArray(26) { board.keyX(it) + movedX }, FloatArray(26) { board.keyY(it) + movedY }, rule.spread, rule.strayPresses)

    private fun TouchChances.at(x: Float, y: Float): FloatArray = FloatArray(26).also { ofPoint(SwipePoint(x, y), it, 0) }

    private fun TouchChances.onKey(typed: Char): FloatArray = FloatArray(26).also { ofKey(typed, it, 0) }

    /** The mean chance over a rectangle, by letter meant. */
    private fun TouchChances.mean(left: Float, right: Float, top: Float, bottom: Float): DoubleArray {
        val steps = 80
        val sums = DoubleArray(26)
        for (i in 0 until steps) for (j in 0 until steps) {
            val here = at(left + (right - left) * (i + 0.5f) / steps, top + (bottom - top) * (j + 0.5f) / steps)
            for (letter in 0 until 26) sums[letter] += exp(here[letter].toDouble())
        }
        return DoubleArray(26) { sums[it] / (steps * steps) }
    }

    @Test
    fun everyPressLandsSomewhere() {
        for (board in listOf(classic, astra)) {
            val half = SwipeGeometry.ROW_ASPECT / 2
            val height = board.maxLetterRowY + SwipeGeometry.ROW_ASPECT
            val mean = touches(board).mean(0f, board.rowWidth, -half, board.maxLetterRowY + half)
            // A letter in the middle of the board: its presses hardly leave the letters.
            assertEquals(1.0, mean['g' - 'a'] * board.rowWidth * height, 0.01)
        }
    }

    @Test
    fun theSpreadIsThatOfTheRuleAroundWhereTheKeyIsPressed() {
        for (board in listOf(classic, astra)) for (moved in listOf(0f, 0.2f)) {
            val touches = touches(board, movedX = moved, movedY = -moved)
            val g = 'g' - 'a'
            fun chance(standardsRight: Float, standardsDown: Float) = touches.at(
                board.keyX(g) + moved + standardsRight * rule.spread.x * board.rowWidth,
                board.keyY(g) - moved + standardsDown * rule.spread.y * SwipeGeometry.ROW_ASPECT,
            )[g]
            // One standard deviation off costs a half, two cost two, but for the presses that land anywhere.
            assertEquals(-0.5f, chance(1f, 0f) - chance(0f, 0f), 0.01f)
            assertEquals(-0.5f, chance(0f, -1f) - chance(0f, 0f), 0.01f)
            assertEquals(-2f, chance(-2f, 0f) - chance(0f, 0f), 0.03f)
        }
    }

    @Test
    fun aStrayPressIsAsLikelyAnywhere() {
        val touches = touches(classic)
        val anywhere = ln(rule.strayPresses / (classic.rowWidth * (classic.maxLetterRowY + SwipeGeometry.ROW_ASPECT)))
        assertEquals(anywhere, touches.at(9.5f, 0f)['a' - 'a'], 1e-3f)
        assertEquals(anywhere, touches.at(5f, 2.5f)['q' - 'a'], 1e-3f)
        // Nearer to the key the two add up, without a step where the spread becomes too small to matter.
        val away = (0..300).map { touches.at(classic.keyX(0) + it / 100f, classic.keyY(0))[0] }
        away.zipWithNext().forEach { (near, far) -> assertTrue("$near $far", far <= near && near - far < 0.2f) }
    }

    @Test
    fun aPressWithoutAPlaceHasTheMeanChanceOfTheKeyItTyped() {
        // On classic every key is one unit wide; `a` is the first key of its row.
        val half = SwipeGeometry.ROW_ASPECT / 2
        for (typed in listOf('g', 'a', 'm')) {
            val x = classic.keyX(typed - 'a')
            val y = classic.keyY(typed - 'a')
            val mean = touches(classic).mean(x - 0.5f, x + 0.5f, y - half, y + half)
            val known = touches(classic).onKey(typed)
            for (letter in 0 until 26) assertEquals("$typed for ${'a' + letter}", ln(mean[letter]), known[letter].toDouble(), 0.01)
        }
    }

    @Test
    fun theLettersOfOneKeyAreAsLikely() {
        // On Astra `yuh` is one key, which a tap types as h.
        for (chances in listOf(touches(astra).onKey('h'), touches(astra).at(astra.keyX('h' - 'a') + 0.3f, astra.keyY('h' - 'a')))) {
            assertEquals(chances['h' - 'a'], chances['y' - 'a'], 0f)
            assertEquals(chances['h' - 'a'], chances['u' - 'a'], 0f)
            assertTrue(chances['h' - 'a'] > chances['t' - 'a'] + 1)
        }
    }

    @Test
    fun onlyLowOnTheBoardAPressMayHaveBeenMeantForTheSpace() {
        val touches = touches(classic)
        fun mayMeanSpace(letter: Char, y: Float?) = touches.mayMeanSpace(letter, y?.let { SwipePoint(classic.keyX(letter - 'a'), it) })
        for (letter in "bgt") {
            val y = classic.keyY(letter - 'a')
            assertEquals("$letter", letter == 'b', mayMeanSpace(letter, null))
            assertEquals("$letter in its middle", letter == 'b', mayMeanSpace(letter, y))
        }
        assertTrue(mayMeanSpace('b', 3f))
        assertTrue("low on `g`", mayMeanSpace('g', 1.7f))
        assertFalse(mayMeanSpace('g', 1.5f))
    }

    @Test
    fun theShareOfANormalSpreadBelowAPoint() {
        for ((z, share) in listOf(0f to 0.5, 1f to 0.8413447, 2f to 0.9772499, -1f to 0.1586553, -3f to 0.0013499, 40f to 1.0, -40f to 0.0)) {
            assertEquals("$z", share, TouchChances.below(z), 2e-7)
        }
    }
}
