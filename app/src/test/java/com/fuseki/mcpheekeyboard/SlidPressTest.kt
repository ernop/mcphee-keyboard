package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LongPressSelection
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.KeyPressed
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.LongPressPopupActive
import com.fuseki.mcpheekeyboard.ui.Press
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import com.fuseki.mcpheekeyboard.ui.TouchContactInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A finger that goes down on one key and types another: what is recorded, and what calibration may learn from it. */
class SlidPressTest {

    private val keys = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.QWERTY_CLASSIC).first()
    private val boxes = listOf(
        KeyboardHitTester.computeRowKeyRects(
            widths = keys.map { it.width }.toFloatArray(),
            isSpacers = keys.map { it.isSpacer }.toBooleanArray(),
            totalWidth = 1000f,
            rowTop = 0f,
            rowHeight = 150f,
            gapPx = 12f,
        ),
    )

    private fun keyAt(x: Float) = KeyboardHitTester.findNearestKey(boxes, x = x, y = 75f, viewHeight = 150f, marginPx = 12f)

    private fun pressAt(x: Float): KeyPressed {
        val (r, c) = keyAt(x)
        return KeyPressed(r, c, keys[c], x, 75f, 0L, TouchContactInfo("g", 0, 0f, 0f, 0f, 0f, "QWERTY"))
    }

    private fun KeyPressed.slideToKeyAt(x: Float) = keyAt(x).let { (r, c) -> slideTo(r, c, keys[c]) }

    /** Whether the row recorded for [press] counts as evidence of where its key is pressed. */
    private fun counts(press: Press, recordedKeyChanged: Boolean?): Boolean {
        val box = boxes[press.row][press.col]
        return TouchCalibration.wentDownOnItsKey(
            keyChanged = recordedKeyChanged,
            downX = press.downX, downY = press.downY,
            keyCenterX = (box.left + box.right) / 2f, keyCenterY = (box.top + box.bottom) / 2f,
            keyWidthPx = box.right - box.left, keyHeightPx = box.bottom - box.top,
        )
    }

    @Test
    fun aSlideOntoTheNeighbourSaysThatTheKeyChanged() {
        val press = pressAt(250f)
        assertEquals("e", press.key.label.lowercase())
        assertFalse(press.keyChanged)
        press.slideToKeyAt(350f)
        assertEquals("r", press.key.label.lowercase())
        assertTrue(press.keyChanged)
        assertEquals("the touch-down stays where the finger first touched", 250f, press.downX, 0f)
    }

    @Test
    fun aFingerBackOnItsFirstKeyDidNotChangeIt() {
        val press = pressAt(250f)
        press.slideToKeyAt(350f)
        press.slideToKeyAt(260f)
        assertFalse(press.keyChanged)
    }

    /** Near the point where it landed the finger is on its first key again, though it has hardly moved from there. */
    @Test
    fun aFingerSlidBackToWhereItLandedIsFollowedThere() {
        val press = pressAt(250f)
        assertFalse("a small movement stays with its key", press.followsFingerTo(270f, 75f, farPx = 45f))
        assertTrue(press.followsFingerTo(350f, 75f, farPx = 45f))
        press.slideToKeyAt(350f)
        assertTrue(press.followsFingerTo(255f, 75f, farPx = 45f))
        press.slideToKeyAt(255f)
        assertEquals("e", press.key.label.lowercase())
        val view = ServiceSource.main.resolve("ui/KeyboardView.kt").readText()
        assertTrue("if (st.followsFingerTo(x, y, moveThreshold)) {" in view)
    }

    @Test
    fun aPopupOpenedAfterASlideKeepsTheChange() {
        val selection = LongPressSelection(listOf("4"), firstCellLeft = 0f, cellWidth = 40f, defaultIndex = 0, openedAt = 20f, slop = 8f)
        val press = pressAt(250f)
        assertFalse(LongPressPopupActive(press, selection).keyChanged)
        press.slideToKeyAt(350f)
        val popup = LongPressPopupActive(press, selection)
        assertTrue(popup.keyChanged)
        assertEquals(press.col, popup.col)
    }

    @Test
    fun onlyPressesThatWentDownOnTheirKeyAreEvidenceForIt() {
        val stayed = pressAt(250f)
        val slid = pressAt(250f).apply { slideToKeyAt(350f) }
        assertTrue(counts(stayed, recordedKeyChanged = stayed.keyChanged))
        assertFalse(counts(slid, recordedKeyChanged = slid.keyChanged))
        // Before schema v9 the change was not recorded; the typed key's box decides.
        assertTrue(counts(stayed, recordedKeyChanged = null))
        assertFalse(counts(slid, recordedKeyChanged = null))
        // In the gap between two keys an old row does not show which key was touched first; a new one says it.
        val inGap = pressAt(204f)
        assertEquals("e", inGap.key.label.lowercase())
        assertFalse(counts(inGap, recordedKeyChanged = null))
        assertTrue(counts(inGap, recordedKeyChanged = false))
        // An old row with no recorded box shows nothing.
        assertFalse(TouchCalibration.wentDownOnItsKey(null, 250f, 75f, null, null, null, null))
    }

    @Test
    fun slidPressesNoLongerMoveTheirKeysCalibration() {
        val rX = SwipeGeometry.DEFAULT_GEOMETRY.keyX('r' - 'a')
        val rY = SwipeGeometry.DEFAULT_GEOMETRY.keyY('r' - 'a')
        // Presses on r itself, a little right of its middle, and fingers that slid over from e: they
        // went down 0.6 key widths left of r, close enough to pass the limit for gross slips.
        val onKey = List(60) { Triple('r', rX + 0.05f, rY) to false }
        val fromNeighbour = List(30) { Triple('r', rX - 0.6f, rY) to true }
        val all = onKey + fromNeighbour
        val kept = all.filter { (_, changed) ->
            TouchCalibration.wentDownOnItsKey(changed, null, null, null, null, null, null)
        }
        val clean = TouchCalibration.buildFromSamples(onKey.map { it.first }).forChar('r')!!
        val filtered = TouchCalibration.buildFromSamples(kept.map { it.first }).forChar('r')!!
        val polluted = TouchCalibration.buildFromSamples(all.map { it.first }).forChar('r')!!
        assertEquals(clean.biasX, filtered.biasX, 0f)
        assertTrue("${polluted.biasX} would put r toward e", clean.biasX > 0f && polluted.biasX < 0f)
    }
}
