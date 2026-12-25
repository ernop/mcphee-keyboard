package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** When newly learned aim points come into use is [com.fuseki.mcpheekeyboard.ui.AimPointsInUse]'s part. Here: what the service does with it. */
class AimPointsWiringTest {

    private fun functionsWith(part: String): Set<String> = ServiceSource.functions.filterValues { part in it }.keys

    private fun assertInOrder(function: String, vararg parts: String) {
        val body = ServiceSource.function(function)
        val places = parts.map { part -> body.indexOf(part).also { assertTrue("$function has no $part", it >= 0) } }
        assertEquals(parts.zip(places).joinToString("\n"), places.sorted(), places)
    }

    /** Counting the words takes much longer than reading the presses, so the borders do not wait for it. */
    @Test
    fun theAimPointsDoNotWaitForTheWords() {
        assertInOrder(
            "refreshTouchCalibrationAsync", "repo.loadTouchCalibration(", "if (aimPoints.learned(", ") useAimPoints()", "repo.loadPersonalTypingModel(",
        )
    }

    /** Learned when a field has closed and all of it is recorded, in use when the next one opens, and never changed in between. */
    @Test
    fun aFieldKeepsTheBordersItOpenedWith() {
        assertInOrder("onFinishInputView", "closeTelemetrySession(", "refreshTouchCalibrationAsync(force = false)")
        assertEquals(setOf("onStartInputView"), functionsWith("aimPoints.openField()"))
        assertInOrder("onStartInputView", "if (!restarting && aimPoints.openField()) useAimPoints()", "openTelemetrySessionIfNeeded(", "applyPrefsToViews()")
    }

    /** A practice on the painted keys reads nothing, so none may be in use after the layout was changed in it. */
    @Test
    fun aFieldThatFindsNoneInUseDoesNotWaitForThem() {
        assertEquals(setOf("onStartInputView", "onFinishInputView"), functionsWith("refreshTouchCalibrationAsync(force = false)"))
        assertInOrder("onStartInputView", "aimPoints.openField()", "if (aimPoints.none) refreshTouchCalibrationAsync(force = false)")
        assertInOrder("refreshTouchCalibrationAsync", "if (!force && !aimPoints.none) delay(", "repo.loadTouchCalibration(")
    }

    /** The keys, the words and the record of the field all go by the same aim points. */
    @Test
    fun allPartsGoByTheSameAimPoints() {
        assertInOrder("useAimPoints", "SwipeEngineHolder.updateTouchCalibration(", "applyTouchAdaptation()", "recordAimPoints(")
        assertEquals("one place decides what the keys go by", setOf("applyTouchAdaptation"), functionsWith("setTouchAdaptation("))
        assertEquals(setOf("useAimPoints", "refreshTouchCalibrationAsync"), functionsWith("useAimPoints()") - "onStartInputView")
    }
}
