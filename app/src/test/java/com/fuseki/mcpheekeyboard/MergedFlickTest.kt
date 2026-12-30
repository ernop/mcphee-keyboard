package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.MergedFlickTracker
import com.fuseki.mcpheekeyboard.ui.PointerGestureState
import com.fuseki.mcpheekeyboard.ui.PressEnd
import com.fuseki.mcpheekeyboard.ui.PressOutcome
import com.fuseki.mcpheekeyboard.ui.TouchContactInfo
import com.fuseki.mcpheekeyboard.ui.outcomeAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MergedFlickTest {

    private val contact = TouchContactInfo("g1", 0, 0f, 10f, 10f, 1f, "QWERTY")

    private fun tracker(
        chars: String,
        uppercase: Boolean = false,
        downX: Float = 100f,
        downY: Float = 100f,
        boxLeft: Float = 0f,
        boxTop: Float = 0f,
        boxRight: Float = 200f,
        boxBottom: Float = 200f,
        touchSlopPx: Float = 12f,
    ) = MergedFlickTracker(
        slots = chars.toList(),
        uppercase = uppercase,
        downX = downX,
        downY = downY,
        downTimeMs = 1000L,
        boxLeft = boxLeft,
        boxTop = boxTop,
        boxRight = boxRight,
        boxBottom = boxBottom,
        touchSlopPx = touchSlopPx,
    )

    private fun pointAt(cx: Float, cy: Float, rNorm: Float, deg: Float, w: Float = 200f, h: Float = 200f): Pair<Float, Float> {
        val rad = Math.toRadians(deg.toDouble())
        return (cx + (rNorm * cos(rad) * w).toFloat()) to (cy + (rNorm * sin(rad) * h).toFloat())
    }

    @Test
    fun twoThreeAndFourLetterKeysMapEveryPrintedSlot() {
        // 2-letter key: ml -> Left = m, Right = l
        run {
            val (lx, ly) = pointAt(100f, 100f, 0.35f, 180f)
            assertEquals("m", tracker("ml").classifyLift(lx, ly, 1090L, true)?.character)
            val (rx, ry) = pointAt(100f, 100f, 0.35f, 0f)
            assertEquals("l", tracker("ml").classifyLift(rx, ry, 1090L, true)?.character)
            // Up/Down on 2-letter key must NOT match
            val (ux, uy) = pointAt(100f, 100f, 0.35f, 270f)
            assertNull(tracker("ml").classifyLift(ux, uy, 1090L, true))
        }

        // 3-letter key: yuh -> Left = y, Up = u, Right = h; Down unassigned
        run {
            val cases = listOf(180f to "y", 270f to "u", 0f to "h")
            for ((deg, expected) in cases) {
                val (px, py) = pointAt(100f, 100f, 0.35f, deg)
                val res = tracker("yuh").classifyLift(px, py, 1085L, true)
                assertNotNull("deg=$deg", res)
                assertEquals(expected, res!!.character)
            }
            val (dx, dy) = pointAt(100f, 100f, 0.35f, 90f)
            assertNull("down must remain unassigned on 3-letter keys", tracker("yuh").classifyLift(dx, dy, 1085L, true))
        }

        // 4-letter 2x2 key: qwer -> NW=q, NE=w, SW=e, SE=r (plus uppercase check)
        run {
            val cases = listOf(225f to "Q", 315f to "W", 135f to "E", 45f to "R")
            for ((deg, expected) in cases) {
                val (px, py) = pointAt(100f, 100f, 0.35f, deg)
                val res = tracker("qwer", uppercase = true).classifyLift(px, py, 1095L, true)
                assertNotNull("deg=$deg", res)
                assertEquals(expected, res!!.character)
            }
            // Pure cardinal directions sit in the gaps between NW/NE/SW/SE and must NOT match
            for (gapDeg in listOf(0f, 90f, 180f, 270f)) {
                val (gx, gy) = pointAt(100f, 100f, 0.35f, gapDeg)
                assertNull("gap deg=$gapDeg must return null", tracker("qwer").classifyLift(gx, gy, 1095L, true))
            }
        }
    }

    @Test
    fun angularBoundaryDurationSlopStraightnessAndDeadZoneFiltersHold() {
        // Exact ±25° cone boundary around 0° (Right on "ml")
        val (inX, inY) = pointAt(100f, 100f, 0.35f, 24f)
        assertEquals("l", tracker("ml").classifyLift(inX, inY, 1090L, true)?.character)
        val (outX, outY) = pointAt(100f, 100f, 0.35f, 26f)
        assertNull(tracker("ml").classifyLift(outX, outY, 1090L, true))

        // Dead zone below r=0.28
        val (nearX, nearY) = pointAt(100f, 100f, 0.24f, 0f)
        assertNull(tracker("ml").classifyLift(nearX, nearY, 1080L, true))

        // Below touch slop
        val (slopX, slopY) = pointAt(100f, 100f, 0.35f, 0f)
        assertNull(tracker("ml", touchSlopPx = 90f).classifyLift(slopX, slopY, 1080L, true))

        // Equal timestamps (dt == 0) and slow hold (> 220ms) rejected
        assertNull(tracker("ml").classifyLift(inX, inY, 1000L, true))
        assertNull(tracker("ml").classifyLift(inX, inY, 1221L, true))

        // Slow velocity (r/t < 1.5, e.g. r=0.29 over 0.215s -> 1.35) rejected
        val (slowX, slowY) = pointAt(100f, 100f, 0.29f, 0f)
        assertNull(tracker("ml").classifyLift(slowX, slowY, 1215L, true))

        // Out-and-back meander failing straightness r/p < 0.82 rejected
        val meander = tracker("yuh")
        meander.onSample(40f, 100f, true) // go left
        meander.onSample(170f, 100f, true) // reverse right
        assertNull(meander.classifyLift(170f, 100f, 1100L, true))

        // Entering preview and returning to center drops preview and lifts as ordinary tap
        val rev = tracker("yuh")
        assertTrue(rev.onSample(170f, 100f, true))
        assertEquals(2, rev.previewSlot)
        assertTrue(rev.onSample(105f, 100f, true))
        assertNull(rev.previewSlot)
        assertNull(rev.classifyLift(105f, 100f, 1080L, true))
    }

    @Test
    fun offKeyDeparturePermanentlyDisqualifiesFlickEvenAfterReentry() {
        val tr = tracker("qwer")
        // Leave painted box briefly via historical sample
        tr.onSample(210f, 100f, ownedByStartKey = false)
        assertTrue(tr.disqualified)
        // Return cleanly to SE quadrant inside box -> STILL disqualified
        val (seX, seY) = pointAt(100f, 100f, 0.35f, 45f)
        assertFalse(tr.onSample(seX, seY, ownedByStartKey = true))
        assertNull(tr.previewSlot)
        assertNull(tr.classifyLift(seX, seY, 1090L, ownedByStartKey = true))
    }

    @Test
    fun rolloverAndCancelNeverSynthesizeFlickAndFiveLetterKeyUnsupported() {
        assertFalse(MergedFlickTracker.supportsSlotCount(1))
        assertTrue(MergedFlickTracker.supportsSlotCount(2))
        assertTrue(MergedFlickTracker.supportsSlotCount(3))
        assertTrue(MergedFlickTracker.supportsSlotCount(4))
        assertFalse(MergedFlickTracker.supportsSlotCount(5))

        val key = KeyDef(label = "yuh", code = 'h'.code, mergedChars = "yuh")
        val tr = tracker("yuh")
        val (ux, uy) = pointAt(100f, 100f, 0.35f, 270f)
        val kp = PointerGestureState.KeyPressed(0, 2, key, 100f, 100f, 1000L, contact, flick = tr)
        kp.resolvedFlick = tr.classifyLift(ux, uy, 1080L, true)
        assertNotNull(kp.resolvedFlick)

        // Genuine LIFT commits flick character
        assertEquals(PressOutcome.TypeFlickCharacter(1, "u"), kp.outcomeAt(PressEnd.LIFT, 0 to 2))
        // Rollover (OTHER_FINGER) preserves ordinary tap and NEVER synthesizes flick
        assertEquals(PressOutcome.TypeKey, kp.outcomeAt(PressEnd.OTHER_FINGER, 0 to 2))
        // System cancel never emits flick
        assertEquals(
            PressOutcome.Cancel(KeyboardHitTester.PressCancelReason.SYSTEM_CANCEL),
            kp.outcomeAt(PressEnd.SYSTEM_CANCEL, 0 to 2),
        )
    }
}
