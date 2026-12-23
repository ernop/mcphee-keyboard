package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnterPressCancelTest {

    @Test
    fun enterHoldsOnlyWhileThePointerIsOnEnterItself() {
        assertTrue(KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, 3, 4, 3, 4))
        assertFalse("onto a neighbouring key", KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, 3, 4, 3, 3))
        assertFalse("onto a key in another row", KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, 3, 4, 2, 4))
        assertFalse("off every key", KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, 3, 4, -1, -1))
    }

    @Test
    fun onlyEnterNeedsEveryBatchedSampleChecked() {
        assertTrue(KeyboardHitTester.holdsOnlyOnItsKey(KeyCode.ENTER))
        for (code in listOf('a'.code, KeyCode.SPACE, KeyCode.DELETE, KeyCode.RIGHT, KeyCode.SHIFT)) {
            assertFalse(KeyboardHitTester.holdsOnlyOnItsKey(code))
        }
    }

    @Test
    fun otherKeysKeepTheirMovementAllowance() {
        // Letters, Space, Backspace, and arrows still retarget or keep their key under the
        // letter-width movement threshold, so leaving the key alone never cancels them.
        for (code in listOf('a'.code, KeyCode.SPACE, KeyCode.DELETE, KeyCode.RIGHT, KeyCode.SHIFT)) {
            assertTrue(KeyboardHitTester.pressStillOnKey(code, 1, 2, 1, 3))
            assertTrue(KeyboardHitTester.pressStillOnKey(code, 1, 2, -1, -1))
        }
    }

    @Test
    fun c16AstraEnterToRightArrowDragCancelsBelowTheOldLetterWidthThreshold() {
        // Audit case: 448dp-wide C16 Astra, press Enter at x=400dp and drag to x=370dp (over the
        // right arrow). That is 30dp of travel, under the old 0.45 x letter-width gate (38.8dp
        // there), which let the release send anyway.
        val bottom = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA).last()
        val rects = KeyboardHitTester.computeRowKeyRects(
            widths = bottom.map { it.width }.toFloatArray(),
            isSpacers = bottom.map { it.isSpacer }.toBooleanArray(),
            totalWidth = 448f,
            rowTop = 0f,
            rowHeight = 60f,
            gapPx = 3f,
        )
        val rows = listOf(rects)
        val down = KeyboardHitTester.findNearestKey(rows, x = 400f, y = 30f, viewHeight = 60f, marginPx = 5f)
        val moved = KeyboardHitTester.findNearestKey(rows, x = 370f, y = 30f, viewHeight = 60f, marginPx = 5f)
        assertEquals(KeyCode.ENTER, bottom[down.second].code)
        assertEquals(KeyCode.RIGHT, bottom[moved.second].code)
        assertFalse(
            KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, down.first, down.second, moved.first, moved.second),
        )
        // A tap that stays on Enter still sends.
        val stayed = KeyboardHitTester.findNearestKey(rows, x = 402f, y = 33f, viewHeight = 60f, marginPx = 5f)
        assertTrue(KeyboardHitTester.pressStillOnKey(KeyCode.ENTER, down.first, down.second, stayed.first, stayed.second))
    }
}
