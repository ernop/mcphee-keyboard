package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LongPressSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Holding a key gives the character it stands for, and sliding from there any other of its popup. */
class HeldKeyTest {

    private companion object {
        /** The width of a phone at three pixels to the dp, with the sizes of the popup there. */
        const val WIDTH = 1080
        const val CELL = 114
        const val PADDING = 24
        const val MARGIN = 12
        const val SLOP = 24f
    }

    private fun hold(key: KeyDef, x: Float, width: Int = WIDTH): LongPressSelection {
        val characters = key.effectiveLongPressChars().map { it.toString() }
        val default = key.defaultLongPressIndex()
        val popup = KeyboardHitTester.layoutPopupHorizontal(width, x, characters.size, CELL, PADDING, MARGIN, default)
        return LongPressSelection(characters, (popup.xInViewPx + PADDING / 2).toFloat(), popup.cellWidthPx.toFloat(), default, x, SLOP)
    }

    private fun keysWithPopups(test: (String, KeyDef, List<Float>) -> Unit) {
        for (design in PrefsStore.QwertyDesign.entries) {
            for (row in KeyboardLayout.QWERTY.getRows(false, design)) {
                val total = row.sumOf { it.width.toDouble() }
                var left = 0.0
                for (key in row) {
                    val width = key.width / total * WIDTH
                    if (!key.isSpacer && !key.isSpecial && key.effectiveLongPressChars().isNotEmpty()) {
                        test("${design.name} ${key.label}", key, (1..9).map { (left + width * it / 10).toFloat() })
                    }
                    left += width
                }
            }
        }
    }

    @Test
    fun aFingerThatStaysGetsTheCharacterOfTheKeyAlsoAtTheEdgeOfTheScreen() {
        var keys = 0
        keysWithPopups { name, key, places ->
            val expected = key.effectiveLongPressChars()[key.defaultLongPressIndex()].toString()
            for (x in places) {
                val held = hold(key, x)
                assertEquals("$name at $x", expected, held.selected)
                for (tremble in listOf(8f, -12f, 20f, -24f)) assertFalse("$name at $x", held.moveTo(x + tremble))
                assertEquals("$name at $x", expected, held.selected)
            }
            keys++
        }
        assertTrue("$keys", keys > 250)
    }

    @Test
    fun slidingReachesEveryCharacterOfThePopup() {
        keysWithPopups { name, key, places ->
            for (x in places) {
                val reached = HashSet<String>()
                for (step in listOf(-6f, 6f)) {
                    val held = hold(key, x)
                    val way = generateSequence(x) { it + step }.takeWhile { it >= 0f && it <= WIDTH }.toList()
                    // Back to where the popup opened: the cell there counts now as any other does.
                    for (at in way + way.reversed()) {
                        held.moveTo(at)
                        reached.add(held.selected)
                    }
                }
                assertEquals("$name at $x", key.effectiveLongPressChars().map { it.toString() }.toSet(), reached)
            }
        }
    }

    @Test
    fun thePeriodOfTheFullBoardGivesTheQuestionMarkItShows() {
        val period = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.QWERTY_CLASSIC).last().single { it.label == "." }
        val held = hold(period, 730f)
        assertEquals("?", held.selected)
        // From there the finger chooses the cell that it is under.
        assertTrue(held.moveTo(730f - CELL * 0.3f))
        val under = held.selected
        assertFalse(under == "?")
        assertTrue(held.moveTo(730f - CELL * 1.3f))
        assertEquals(period.longPressChars.indexOf(under) - 1, period.longPressChars.indexOf(held.selected))
    }
}
