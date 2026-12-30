package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.BackspaceScrubSession
import com.fuseki.mcpheekeyboard.mcphee.Deletion
import com.fuseki.mcpheekeyboard.ui.BackspaceScrubTrack
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackspaceScrubTest {

    @Test
    fun wordStopsBeforeMatchesNaturalBackwardDeletion() {
        assertArrayEquals(intArrayOf(0), Deletion.wordStopsBefore(""))

        val sentence = "I'm free Friday after work"
        val stops = Deletion.wordStopsBefore(sentence)
        val slices = stops.map { sentence.takeLast(it) }
        assertEquals(
            listOf(
                "",
                "work",
                "after work",
                "Friday after work",
                "free Friday after work",
                "I'm free Friday after work",
            ),
            slices,
        )

        val spaced = "hello world   "
        val spacedStops = Deletion.wordStopsBefore(spaced)
        assertEquals(listOf("", "world   ", "hello world   "), spacedStops.map { spaced.takeLast(it) })

        val lines = "one\r\ntwo"
        val lineStops = Deletion.wordStopsBefore(lines)
        assertEquals(listOf("", "two", "\r\ntwo", "one\r\ntwo"), lineStops.map { lines.takeLast(it) })

        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val withEmoji = "hi $family"
        val emojiStops = Deletion.wordStopsBefore(withEmoji)
        assertEquals(listOf("", family, "hi $family"), emojiStops.map { withEmoji.takeLast(it) })
    }

    @Test
    fun sessionPreviewsBidirectionalSelectionAndCancelsCleanly() {
        val text = "I'm free Friday after work"
        val session = BackspaceScrubSession.create(
            beforeSelection = text,
            selectedChars = 0,
            origStart = 100 + text.length,
            origEnd = 100 + text.length,
            anchorEnd = 100 + text.length,
        )
        assertTrue(session.canPreviewSelection)
        assertEquals(5, session.maxStep)

        // Slide left 3 words: "work" -> "after work" -> "Friday after work".
        assertEquals(122 to 126, session.previewSelectionFor(1))
        assertEquals("work", text.substring(22, 26))
        assertEquals(116 to 126, session.previewSelectionFor(2))
        assertEquals("after work", text.substring(16, 26))
        assertEquals(109 to 126, session.previewSelectionFor(3))
        assertEquals("Friday after work", text.substring(9, 26))

        // Slide right 1 word: un-marks "Friday", leaving "after work".
        assertEquals(116 to 126, session.previewSelectionFor(2))
        assertEquals(10, session.deleteCharsAt(2))

        // Slide all the way back right to 0: restores collapsed caret, deletes nothing.
        assertEquals(126 to 126, session.previewSelectionFor(0))
        assertEquals(0, session.deleteCharsAt(0))

        // Clamping beyond bounds stays safe.
        assertEquals(100 to 126, session.previewSelectionFor(99))
        assertEquals(text.length, session.deleteCharsAt(99))
        assertEquals(0, session.deleteCharsAt(-5))
    }

    @Test
    fun sessionWithPreExistingSelectionRestoresOriginalOnCancelAndExtendsLeft() {
        // "I'm free [Friday] after" with reversed selection (15..9)
        val session = BackspaceScrubSession.create(
            beforeSelection = "I'm free ",
            selectedChars = 6,
            origStart = 15,
            origEnd = 9,
            anchorEnd = 15,
        )
        assertEquals(3, session.maxStep)
        // Step 0 restores original selection direction untouched.
        assertEquals(15 to 9, session.previewSelectionFor(0))
        assertEquals(0, session.deleteCharsAt(0))
        // Step 1 marks the existing selection for deletion.
        assertEquals(9 to 15, session.previewSelectionFor(1))
        assertEquals(6, session.deleteCharsAt(1))
        // Step 2 extends backward across "free ".
        assertEquals(4 to 15, session.previewSelectionFor(2))
        assertEquals(11, session.deleteCharsAt(2))
        // Step 3 extends to "I'm free Friday".
        assertEquals(0 to 15, session.previewSelectionFor(3))
        assertEquals(15, session.deleteCharsAt(3))
    }

    @Test
    fun sessionWithoutEditorOffsetsStillComputesWordDeleteCounts() {
        val session = BackspaceScrubSession.create(beforeSelection = "alpha beta gamma")
        assertFalse(session.canPreviewSelection)
        assertEquals(3, session.maxStep)
        assertNull(session.previewSelectionFor(1))
        assertNull(session.previewSelectionFor(0))
        assertEquals(5, session.deleteCharsAt(1))
        assertEquals(10, session.deleteCharsAt(2))
        assertEquals(16, session.deleteCharsAt(3))
    }

    @Test
    fun trackScrubsLeftAndRightWithHysteresisAndZeroDeadZoneAtEnds() {
        // 400px wide track, 60px thumb, activate at 22px, 26px per step, 6px hysteresis, 3 words available.
        val track = BackspaceScrubTrack(
            maxSteps = 3,
            trackLeft = 4f,
            trackRight = 404f,
            thumbWidth = 60f,
            activatePx = 22f,
            stepPx = 26f,
            hysteresisPx = 6f,
            initialTravelPx = 22f,
        )
        assertEquals(3, track.reachableSteps)
        assertEquals(1, track.currentStep)
        assertEquals(374f - 22f, track.thumbCenterX, 1e-3f)

        // Small jitter rightward inside the 6px hysteresis band keeps step 1.
        assertFalse(track.moveBy(+4f))
        assertEquals(1, track.currentStep)

        // Further right past 22 - 6 = 16px returns to step 0 (cancel).
        assertTrue(track.moveBy(+3f))
        assertEquals(0, track.currentStep)

        // Dragging right past the right rest edge clamps cleanly to 0 travel (no dead zone).
        assertFalse(track.moveBy(+120f))
        assertEquals(0f, track.travelPx, 1e-3f)
        assertEquals(track.restCenterX, track.thumbCenterX, 1e-3f)

        // Dragging left immediately re-engages step 1 -> 2 -> 3.
        assertTrue(track.moveBy(-22f))
        assertEquals(1, track.currentStep)
        assertTrue(track.moveBy(-26f))
        assertEquals(2, track.currentStep)
        assertTrue(track.moveBy(-26f))
        assertEquals(3, track.currentStep)

        // Dragging far past step 3 clamps cleanly near step 3 so reversing right responds immediately.
        assertFalse(track.moveBy(-200f))
        assertEquals(3, track.currentStep)
        val clampedTravel = track.travelPx
        assertTrue("clamped near step 3", clampedTravel < track.enterLeftPx(3) + 15f)

        // Moving right by one small stroke drops immediately from 3 -> 2 (no dead travel).
        assertTrue(track.moveBy(+20f))
        assertEquals(2, track.currentStep)
    }

    @Test
    fun trackHandlesEmptyTextAndNarrowTracksSafely() {
        val empty = BackspaceScrubTrack(
            maxSteps = 0,
            trackLeft = 4f,
            trackRight = 404f,
            thumbWidth = 60f,
            activatePx = 22f,
            stepPx = 26f,
            hysteresisPx = 6f,
            initialTravelPx = 25f,
        )
        assertEquals(0, empty.reachableSteps)
        assertEquals(0, empty.currentStep)
        assertFalse(empty.moveBy(-80f))
        assertEquals(0, empty.currentStep)
        assertEquals(empty.restCenterX, empty.thumbCenterX, 1e-3f)

        val narrow = BackspaceScrubTrack(
            maxSteps = 5,
            trackLeft = 0f,
            trackRight = 50f,
            thumbWidth = 48f,
            activatePx = 22f,
            stepPx = 26f,
            hysteresisPx = 6f,
            initialTravelPx = 22f,
        )
        assertEquals(0, narrow.reachableSteps)
        assertEquals(0, narrow.currentStep)
    }

    @Test
    fun previewIsBoundToItsWindowAndExactSelection() {
        val w = com.fuseki.mcpheekeyboard.mcphee.EditorWindow("one two", 0, 7, 4)
        val scrub = BackspaceScrubSession.at(w)
        assertTrue(scrub.matches(w, w))
        scrub.markPreviewed(2)
        val marked = w.copy(start = 0, end = 7)
        assertTrue(scrub.matches(w, marked))
        assertFalse(scrub.matches(w, marked.copy(text = "one SIX")))
        assertFalse(scrub.matches(w, marked.copy(offset = 1)))
        assertFalse(scrub.matches(w, w))
        assertEquals(7 to 4, scrub.previewSelectionFor(0))
    }

    @Test
    fun serviceWiresScrubSelectionEchoesAndSessionCleanup() {
        assertTrue("activeBackspaceScrub != null && ownSelection" in ServiceSource.function("onUpdateSelection"))
        assertTrue("activeBackspaceScrub = null" in ServiceSource.function("endEditSession"))
        assertTrue("expectOwnSelection(selStart, selEnd)" in ServiceSource.function("onBackspaceScrubStep"))
        assertTrue("handleWordDelete(WordDeleteMode.BEFORE_CURSOR, tapMetrics, scrub = target)" in ServiceSource.function("onBackspaceScrubCommit"))
        assertTrue("!scrubIsCurrent(target)" in ServiceSource.function("onBackspaceScrubCancel"))
    }
}
