package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.LayoutGeometryManifest
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressRelease
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which presses end without typing, and where, so each one is reported as a `press_cancel` row. */
class PressCancelTest {

    @Test
    fun enterReleaseOrRolloverOffEnterIsReportedAsACancel() {
        val enter = KeyCode.ENTER
        assertEquals(PressRelease.COMMIT, KeyboardHitTester.resolvePressRelease(enter, 3, 4, 3 to 4, repeated = false))
        assertEquals(PressRelease.CANCEL, KeyboardHitTester.resolvePressRelease(enter, 3, 4, 3 to 3, repeated = false))
        assertEquals(PressRelease.CANCEL, KeyboardHitTester.resolvePressRelease(enter, 3, 4, -1 to -1, repeated = false))
        assertEquals(
            "held finger's position missing from the event",
            PressRelease.CANCEL,
            KeyboardHitTester.resolvePressRelease(enter, 3, 4, null, repeated = false),
        )
    }

    @Test
    fun otherKeysStillTypeWhereverTheyAreReleased() {
        for (code in listOf('a'.code, KeyCode.SPACE, KeyCode.RIGHT, KeyCode.SHIFT)) {
            assertEquals(PressRelease.COMMIT, KeyboardHitTester.resolvePressRelease(code, 1, 2, 1 to 3, repeated = false))
            assertEquals(PressRelease.COMMIT, KeyboardHitTester.resolvePressRelease(code, 1, 2, null, repeated = false))
        }
    }

    @Test
    fun aPressCancelledEarlierOrAlreadyRepeatingIsNotReportedAgain() {
        // Row -1: the press was cancelled mid-move and reported then.
        assertEquals(PressRelease.NONE, KeyboardHitTester.resolvePressRelease(KeyCode.ENTER, -1, -1, 2 to 2, repeated = false))
        assertEquals(PressRelease.NONE, KeyboardHitTester.resolvePressRelease('a'.code, -1, -1, null, repeated = false))
        // Its repeats already typed.
        assertEquals(PressRelease.NONE, KeyboardHitTester.resolvePressRelease(KeyCode.RIGHT, 1, 2, 1 to 2, repeated = true))
    }

    @Test
    fun theDepartureIsTheFirstSampleOffTheKeyEvenWhenTheBatchEndsBackOnIt() {
        val onOffOn = listOf(3 to 4, 3 to 3, 3 to 4)
        assertEquals(1, KeyboardHitTester.firstSampleOffKey(KeyCode.ENTER, 3, 4, onOffOn.size) { onOffOn[it] })
        val stays = listOf(3 to 4, 3 to 4)
        assertEquals(-1, KeyboardHitTester.firstSampleOffKey(KeyCode.ENTER, 3, 4, stays.size) { stays[it] })
        // Keys with the movement allowance never "leave" on a single sample.
        assertEquals(-1, KeyboardHitTester.firstSampleOffKey('a'.code, 3, 4, onOffOn.size) { onOffOn[it] })
    }

    @Test
    fun c16AstraEnterDragOntoTheRightArrowIsCancelledAtThatSampleWithRightAsItsTarget() {
        val bottom = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA).last()
        val rows = listOf(
            KeyboardHitTester.computeRowKeyRects(
                widths = bottom.map { it.width }.toFloatArray(),
                isSpacers = bottom.map { it.isSpacer }.toBooleanArray(),
                totalWidth = 448f,
                rowTop = 0f,
                rowHeight = 60f,
                gapPx = 3f,
            ),
        )
        fun keyAt(x: Float) = KeyboardHitTester.findNearestKey(rows, x = x, y = 30f, viewHeight = 60f, marginPx = 5f)
        val down = keyAt(400f)
        assertEquals(KeyCode.ENTER, bottom[down.second].code)
        // One batched move: still on Enter, then over the right arrow, then back on Enter.
        val samplesX = listOf(398f, 370f, 401f)
        val off = KeyboardHitTester.firstSampleOffKey(KeyCode.ENTER, down.first, down.second, samplesX.size) {
            keyAt(samplesX[it])
        }
        assertEquals(1, off)
        assertEquals(KeyCode.RIGHT, bottom[keyAt(samplesX[off]).second].code)
    }

    @Test
    fun cancelReasonNamesAreDistinctSnakeCase() {
        val names = KeyboardHitTester.PressCancelReason.entries.map { it.wireName }
        assertEquals(names.size, names.toSet().size)
        for (name in names) assertTrue(name, Regex("[a-z]+(_[a-z]+)*").matches(name))
    }

    @Test
    fun manifestKeyCodeNamesAreReadFromKeyCode() {
        val names = LayoutGeometryManifest.keyCodeNames().toMap()
        assertEquals("ENTER", names[KeyCode.ENTER])
        assertEquals("RIGHT", names[KeyCode.RIGHT])
        assertEquals("DEL_WORD_AFTER", names[KeyCode.DEL_WORD_AFTER])
        assertEquals(LayoutGeometryManifest.keyCodeNames().size, names.size)
    }
}
