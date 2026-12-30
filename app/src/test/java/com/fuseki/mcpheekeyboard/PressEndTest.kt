package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.BackspaceScrubTrack
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressCancelReason
import com.fuseki.mcpheekeyboard.ui.LongPressSelection
import com.fuseki.mcpheekeyboard.ui.PointerGestureState
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.ArrowFlick
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.BackspaceScrub
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.BackspaceSwipe
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.KeyPressed
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.LongPressPopupActive
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.SpaceLocked
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.SpaceTrackpad
import com.fuseki.mcpheekeyboard.ui.PointerGestureState.SwipeActive
import com.fuseki.mcpheekeyboard.ui.PressEnd
import com.fuseki.mcpheekeyboard.ui.PressOutcome
import com.fuseki.mcpheekeyboard.ui.TouchContactInfo
import com.fuseki.mcpheekeyboard.ui.outcomeAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What a held press does when its finger lifts, when another finger lands, and when the system takes the touch. */
class PressEndTest {

    private val contact = TouchContactInfo("g", 0, 0f, 0f, 0f, 0f, "QWERTY")

    private fun pressed(key: KeyDef, row: Int = 1, col: Int = 2) = KeyPressed(row, col, key, 10f, 10f, 0L, contact)

    private fun popup(selected: Int = 1) = LongPressPopupActive(
        pressed(KeyDef("w", mergedChars = "we")),
        LongPressSelection(listOf("w", "e"), firstCellLeft = 100f, cellWidth = 40f, defaultIndex = selected, openedAt = 160f, slop = 8f),
    )

    private val space = SpaceLocked(3, 2, 10f, 10f, 0L, contact)
    private val swipe = SwipeActive(10f, 10f, 0L, contact)
    private fun backspace(repeated: Boolean = false) =
        BackspaceSwipe(2, 7, 10f, 10f, 0L, contact, didRepeat = repeated)
    private fun backspaceScrub(initialTravelPx: Float = 50f) = BackspaceScrub(
        row = 0,
        col = 4,
        downX = 360f,
        downY = 40f,
        downTimeMs = 0L,
        contact = contact,
        lastX = 360f - initialTravelPx,
        track = BackspaceScrubTrack(
            maxSteps = 4,
            trackLeft = 4f,
            trackRight = 404f,
            thumbWidth = 60f,
            activatePx = 22f,
            stepPx = 26f,
            hysteresisPx = 6f,
            initialTravelPx = initialTravelPx,
        ),
    )
    private fun arrow(repeated: Boolean = false, flicked: Boolean = false) =
        ArrowFlick(3, 5, KeyCode.LEFT, KeyCode.WORD_LEFT, 10f, 10f, 0L, contact, didRepeat = repeated, didFlick = flicked)

    /** Presses a lift types, with what they type. */
    private val typing: List<Pair<PointerGestureState, PressOutcome>> = listOf(
        pressed(KeyDef("t")) to PressOutcome.TypeKey,
        space to PressOutcome.TypeKey,
        backspace() to PressOutcome.TypeKey,
        arrow() to PressOutcome.TypeKey,
        popup() to PressOutcome.TypePopupCharacter("e"),
        swipe to PressOutcome.DecodeSwipe,
    )

    /** Presses that already did what they do, or never were one. */
    private val finished: List<PointerGestureState> = listOf(
        PointerGestureState.Idle,
        SpaceTrackpad(3, 2, 10f, 10f, 0L, contact, lastX = 40f),
        backspace(repeated = true),
        arrow(repeated = true),
        arrow(flicked = true),
        pressed(KeyDef("t")).apply { cancel() },
    )

    @Test
    fun aSecondThumbLandingWhileAPopupIsOpenTypesItsCharacterAsALiftDoes() {
        // Thumb one rests on "we" long enough to open its popup; thumb two lands on the next key.
        val held = popup()
        assertEquals(PressOutcome.TypePopupCharacter("e"), held.outcomeAt(PressEnd.OTHER_FINGER, 1 to 2))
        assertEquals(held.outcomeAt(PressEnd.LIFT, 1 to 2), held.outcomeAt(PressEnd.OTHER_FINGER, 1 to 2))
        // The popup's character does not depend on the event carrying the first thumb's position.
        assertEquals(PressOutcome.TypePopupCharacter("e"), held.outcomeAt(PressEnd.OTHER_FINGER, null))
    }

    @Test
    fun aSecondThumbEndsEveryPressAsALiftWould() {
        for ((state, types) in typing) {
            assertEquals("$state", types, state.outcomeAt(PressEnd.LIFT, 1 to 2))
            assertEquals("$state", types, state.outcomeAt(PressEnd.OTHER_FINGER, 1 to 2))
        }
        for (state in finished) {
            for (end in PressEnd.entries) assertEquals("$state $end", PressOutcome.None, state.outcomeAt(end, 1 to 2))
        }
    }

    @Test
    fun thePopupSelectionFollowsTheFingerAndStopsAtBothEnds() {
        val held = popup(selected = 1)
        assertTrue(held.selection.moveTo(110f))
        assertEquals(PressOutcome.TypePopupCharacter("w"), held.outcomeAt(PressEnd.LIFT, 0 to 0))
        assertFalse("still over the same character", held.selection.moveTo(125f))
        assertTrue(held.selection.moveTo(500f))
        assertEquals(PressOutcome.TypePopupCharacter("e"), held.outcomeAt(PressEnd.OTHER_FINGER, -1 to -1))
        assertTrue(held.selection.moveTo(-500f))
        assertEquals("w", held.selection.selected)
    }

    @Test
    fun aPressTheSystemTakesTypesNothingAndIsReportedOnlyWhenALiftWouldHaveTyped() {
        for ((state, types) in typing) {
            val reason = when (types) {
                is PressOutcome.TypePopupCharacter -> PressCancelReason.SYSTEM_CANCEL_LONG_PRESS
                PressOutcome.DecodeSwipe -> PressCancelReason.SYSTEM_CANCEL_SWIPE
                else -> PressCancelReason.SYSTEM_CANCEL
            }
            assertEquals("$state", PressOutcome.Cancel(reason), state.outcomeAt(PressEnd.SYSTEM_CANCEL, null))
        }
    }

    @Test
    fun enterEndedOffItselfIsCancelledWithTheReasonForHowItEnded() {
        val enter = pressed(KeyDef("\u21b5", KeyCode.ENTER, isSpecial = true), row = 3, col = 4)
        assertEquals(PressOutcome.TypeKey, enter.outcomeAt(PressEnd.LIFT, 3 to 4))
        assertEquals(PressOutcome.TypeKey, enter.outcomeAt(PressEnd.OTHER_FINGER, 3 to 4))
        assertEquals(PressOutcome.Cancel(PressCancelReason.RELEASED_OFF_KEY), enter.outcomeAt(PressEnd.LIFT, 3 to 3))
        assertEquals(PressOutcome.Cancel(PressCancelReason.ROLLOVER_OFF_KEY), enter.outcomeAt(PressEnd.OTHER_FINGER, 3 to 3))
        assertEquals(PressOutcome.Cancel(PressCancelReason.ROLLOVER_POINTER_MISSING), enter.outcomeAt(PressEnd.OTHER_FINGER, null))
    }

    @Test
    fun aKeyThatRepeatedTypesNothingMoreButAKeySlidOntoAfterwardsStillTypes() {
        val held = pressed(KeyDef("\u2190", KeyCode.LEFT, isSpecial = true))
        held.didRepeat = true
        for (end in PressEnd.entries) assertEquals(PressOutcome.None, held.outcomeAt(end, 1 to 2))
        held.slideTo(1, 3, KeyDef("t"))
        assertEquals(PressOutcome.TypeKey, held.outcomeAt(PressEnd.LIFT, 1 to 3))
        assertEquals(PressOutcome.TypeKey, held.outcomeAt(PressEnd.OTHER_FINGER, 1 to 3))
    }

    @Test
    fun aBackspaceScrubCommitsOnlyOnTheOwningLift() {
        val active = backspaceScrub(initialTravelPx = 50f)
        assertEquals(PressOutcome.CommitBackspaceScrub(2), active.outcomeAt(PressEnd.LIFT, 0 to 1))
        assertEquals(PressOutcome.CancelBackspaceScrub, active.outcomeAt(PressEnd.OTHER_FINGER, null))
        assertEquals(PressOutcome.CancelBackspaceScrub, active.outcomeAt(PressEnd.OTHER_FINGER, 0 to 1))
        assertEquals(PressOutcome.CancelBackspaceScrub, active.outcomeAt(PressEnd.LIFT, null))
        assertEquals(PressOutcome.CancelBackspaceScrub, active.outcomeAt(PressEnd.SYSTEM_CANCEL, null))

        val returned = backspaceScrub(initialTravelPx = 0f)
        assertEquals(PressOutcome.CommitBackspaceScrub(0), returned.outcomeAt(PressEnd.LIFT, 0 to 4))
        assertEquals(PressOutcome.CancelBackspaceScrub, returned.outcomeAt(PressEnd.SYSTEM_CANCEL, null))
    }

    @Test
    fun theViewAlwaysStartsThePressOfTheFingerThatLanded() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val view = File(src, "com/fuseki/mcpheekeyboard/ui/KeyboardView.kt").readText()
        val branch = view.substringAfter("MotionEvent.ACTION_POINTER_DOWN -> {").substringBefore("MotionEvent.ACTION_MOVE -> {")
        val ended = branch.indexOf("endPress(PressEnd.OTHER_FINGER")
        val started = branch.indexOf("startPointerPress(")
        assertTrue("the held press ends before the new one starts", ended in 0 until started)
        assertEquals("the only way out is after the new press", 1, Regex("""\breturn\b""").findAll(branch).count())
        assertTrue(branch.indexOf("return") > started)
    }
}
