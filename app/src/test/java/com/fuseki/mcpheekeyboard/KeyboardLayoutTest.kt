package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertFalse("Nav moved to stationary utility bar (Issue 06)", flatQwerty.any { it.code == KeyCode.NAV })
        val nav = KeyboardLayout.NAV.getRows(false).flatten().map { it.code }
        for (code in listOf(
            KeyCode.LEFT, KeyCode.RIGHT, KeyCode.UP, KeyCode.DOWN,
            KeyCode.WORD_LEFT, KeyCode.WORD_RIGHT,
            KeyCode.HOME, KeyCode.END,
            KeyCode.SELECT_TOGGLE,
            KeyCode.ERR_PREV, KeyCode.ERR_NEXT,
            KeyCode.DEL_WORD_BEFORE, KeyCode.DEL_WORD, KeyCode.DEL_WORD_AFTER,
            KeyCode.LETTERS, KeyCode.SPACE, KeyCode.DELETE, KeyCode.FORWARD_DELETE, KeyCode.ENTER,
        )) {
            assertTrue("NAV missing $code", code in nav)
        }
        assertFalse("NAV must not duplicate top-bar Cut/Copy/Paste (Issue 07)", KeyCode.CUT in nav || KeyCode.COPY in nav)

        for (symLayout in listOf(KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val flat = symLayout.getRows(false).flatten().filter { !it.isSpacer }
            assertTrue("${symLayout.name} should have Backspace", flat.any { it.code == KeyCode.DELETE })
            assertTrue("${symLayout.name} should have Del", flat.any { it.code == KeyCode.FORWARD_DELETE })
        }

        for (mainLayout in listOf(KeyboardLayout.QWERTY, KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val spaceKey = mainLayout.getRows(false).flatten().first { it.code == KeyCode.SPACE }
            val expected = if (mainLayout == KeyboardLayout.QWERTY) 4.9f else 4.5f
            assertEquals("${mainLayout.name} spacebar width", expected, spaceKey.width, 1e-4f)
        }
        assertEquals("QWERTY bottom row should have 6 spacious keys", 6, qwerty.last().size)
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

    @Test
    fun hitTesterEliminatesDeadGuttersSpacersAndGuardsTinyJitter() {
        val margin = 3f
        val keyH = 44f
        val unitW = 40f
        val totalW = 10f * unitW + 11f * margin

        val boxes = KeyboardLayout.QWERTY.getRows(includeNumberRow = false).mapIndexed { rIdx, row ->
            val y = margin + rIdx * (keyH + margin)
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
            val nonSpacerCount = row.count { !it.isSpacer }
            val availW = totalW - margin * (nonSpacerCount + 1)
            var x = margin
            row.map { kd ->
                val w = (kd.width / totalWeight) * availW
                val box = KeyHitBox(x, y, x + w, y + keyH, kd.isSpacer)
                x += if (kd.isSpacer) w else w + margin
                box
            }
        }
        val extraPad = 14f
        val viewH = 4 * keyH + 5 * margin + extraPad

        // 1. Horizontal 3px gutter between 'q' (col 0) and 'w' (col 1) never returns -1.
        val qRight = boxes[0][0].right
        val wLeft = boxes[0][1].left
        assertEquals(0 to 0, KeyboardHitTester.findNearestKey(boxes, qRight + 0.5f, keyH * 0.5f, viewH, margin))
        assertEquals(0 to 1, KeyboardHitTester.findNearestKey(boxes, wLeft - 0.5f, keyH * 0.5f, viewH, margin))

        // 2. Vertical 3px gutter between row 0 and row 1 resolves to nearest row's key.
        val row0Bottom = boxes[0][0].bottom
        assertEquals(0, KeyboardHitTester.findNearestKey(boxes, wLeft + 10f, row0Bottom + 0.5f, viewH, margin).first)
        assertEquals(1, KeyboardHitTester.findNearestKey(boxes, wLeft + 10f, boxes[1][1].top - 0.5f, viewH, margin).first)

        // 3. Row 1 edge spacers resolve cleanly to 'a' (col 1) on left and 'l' (col 9) on right.
        val row1Y = (boxes[1][1].top + boxes[1][1].bottom) * 0.5f
        assertEquals(1 to 1, KeyboardHitTester.findNearestKey(boxes, 1f, row1Y, viewH, margin))
        assertEquals(1 to 9, KeyboardHitTester.findNearestKey(boxes, totalW - 1f, row1Y, viewH, margin))

        // 4. Touch inside the bottom 14px cushion directly under Spacebar hits Spacebar.
        val spaceIdx = KeyboardLayout.QWERTY.getRows(false).last().indexOfFirst { it.code == KeyCode.SPACE }
        val spaceBox = boxes[3][spaceIdx]
        val cushionY = spaceBox.bottom + 10f
        assertEquals(3 to spaceIdx, KeyboardHitTester.findNearestKey(boxes, (spaceBox.left + spaceBox.right) * 0.5f, cushionY, viewH, margin))

        // 5. Small thumb jitter (~20px net across a border) does not start a swipe; real glide (>1.1x unitW) does.
        assertFalse(KeyboardHitTester.shouldStartSwipe(leftStartKey = true, netDistPx = 20f, totalDistPx = 24f, unitW = unitW))
        assertTrue(KeyboardHitTester.shouldStartSwipe(leftStartKey = true, netDistPx = unitW * 1.1f, totalDistPx = unitW * 1.15f, unitW = unitW))
        assertTrue(KeyboardHitTester.shouldStartSwipe(leftStartKey = false, netDistPx = unitW * 1.3f, totalDistPx = unitW * 1.3f, unitW = unitW))

        // 6. Del-to-Send protection: Del never slides onto Enter, no key slides into Enter, and sliding off Enter cancels.
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.FORWARD_DELETE, KeyCode.FORWARD_DELETE, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.FORWARD_DELETE, KeyCode.FORWARD_DELETE, '.'.code),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget('.'.code, '.'.code, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.CANCEL_PRESS,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.ENTER, KeyCode.ENTER, KeyCode.FORWARD_DELETE),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.CANCEL_PRESS,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.ENTER, 0, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.SWITCH_TO_TARGET,
            KeyboardHitTester.resolveMoveRetarget('a'.code, 'a'.code, 's'.code),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.SWITCH_TO_TARGET,
            KeyboardHitTester.resolveMoveRetarget('a'.code, 's'.code, 'a'.code),
        )
    }
}
