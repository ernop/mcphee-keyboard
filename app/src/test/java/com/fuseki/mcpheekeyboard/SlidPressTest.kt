package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LongPressSelection
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.KeyPressed
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.LongPressPopupActive
import com.fuseki.mcpheekeyboard.ui.TouchContactInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A finger that goes down on one key and types another: what is recorded. That such a press says nothing about its key is
 * in the queries for the aim points (`scripts/test_learning_queries.py`).
 */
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
}
