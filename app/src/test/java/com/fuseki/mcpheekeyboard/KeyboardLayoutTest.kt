package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardLayoutTest {

    @Test
    fun allLayoutsHaveValidRowsAndEssentialKeys() {
        val qwerty = KeyboardLayout.QWERTY.getRows(includeNumberRow = false)
        assertEquals(4, qwerty.size)
        assertEquals(5, KeyboardLayout.QWERTY.getRows(includeNumberRow = true).size)

        val flatQwerty = qwerty.flatten().filter { !it.isSpacer }
        assertTrue(flatQwerty.any { it.code == KeyCode.SHIFT })
        assertTrue(flatQwerty.any { it.code == KeyCode.DELETE })
        assertTrue(flatQwerty.any { it.code == KeyCode.FORWARD_DELETE })
        assertTrue(flatQwerty.any { it.code == KeyCode.SYMBOLS })
        assertTrue(flatQwerty.any { it.code == KeyCode.SPACE })
        assertTrue(flatQwerty.any { it.code == KeyCode.ENTER })
        assertTrue(flatQwerty.any { it.code == KeyCode.NAV })
        val nav = KeyboardLayout.NAV.getRows(false).flatten().map { it.code }
        for (code in listOf(KeyCode.LEFT, KeyCode.RIGHT, KeyCode.UP, KeyCode.DOWN, KeyCode.WORD_LEFT, KeyCode.WORD_RIGHT, KeyCode.SELECT_TOGGLE)) {
            assertTrue("NAV missing $code", code in nav)
        }

        for (symLayout in listOf(KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val flat = symLayout.getRows(false).flatten().filter { !it.isSpacer }
            assertTrue("${symLayout.name} should have Backspace", flat.any { it.code == KeyCode.DELETE })
            assertTrue("${symLayout.name} should have Del", flat.any { it.code == KeyCode.FORWARD_DELETE })
        }

        for (mainLayout in listOf(KeyboardLayout.QWERTY, KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val spaceKey = mainLayout.getRows(false).flatten().first { it.code == KeyCode.SPACE }
            // QWERTY places Nav (0.9) to the left of Space (4.0).
            val expected = if (mainLayout == KeyboardLayout.QWERTY) 4.0f else 4.5f
            assertEquals("${mainLayout.name} spacebar width", expected, spaceKey.width, 1e-4f)
        }
        val bottomRowCodes = qwerty.last().map { it.code }
        val navIdx = bottomRowCodes.indexOf(KeyCode.NAV)
        val spaceIdx = bottomRowCodes.indexOf(KeyCode.SPACE)
        assertTrue("Nav should sit to the left of Space on QWERTY bottom row", navIdx in 0 until spaceIdx)
        val flatNumber = KeyboardLayout.NUMBER.getRows(false).flatten().filter { !it.isSpacer }
        assertTrue("NUMBER layout should include FORWARD_DELETE", flatNumber.any { it.code == KeyCode.FORWARD_DELETE })

        for (layout in KeyboardLayout.entries) {
            val flat = layout.getRows(false).flatten()
            assertTrue("${layout.name} should not have keyboard switcher icon", flat.none { it.label == "\u2328" })
        }

        for (includeNum in listOf(false, true)) {
            for (row in KeyboardLayout.QWERTY.getRows(includeNum)) {
                val sum = row.sumOf { it.width.toDouble() }
                assertEquals("QWERTY (num=$includeNum) row width should sum to 10.0", 10.0, sum, 1e-4)
            }
        }
        for (symLayout in listOf(KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val rows = symLayout.getRows(false)
            assertEquals(10.0, rows[0].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(9.0, rows[1].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(10.0, rows[2].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(10.0, rows[3].sumOf { it.width.toDouble() }, 1e-4)
        }

        for (layout in KeyboardLayout.entries) {
            val rows = layout.getRows(false)
            assertTrue("${layout.name} should have rows", rows.isNotEmpty())
            for (row in rows) {
                assertTrue("${layout.name} row total weight > 0", row.sumOf { it.width.toDouble() } > 0.0)
            }
        }
    }
}
