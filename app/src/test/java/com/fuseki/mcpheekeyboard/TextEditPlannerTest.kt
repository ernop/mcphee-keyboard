package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpan
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.mcphee.ShiftStateMachine
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TextEditPlannerTest {

    @Test
    fun planReplacementAdjustsCaretAndSupportsUndo() {
        val before = "teh quick fox"
        // Caret at end (13)
        val plan = TextEditPlanner.planReplacement(
            currentText = before,
            caretStart = 13,
            caretEnd = 13,
            start = 0,
            end = 3,
            expectedOriginal = "teh",
            replacement = "the",
        )
        assertNotNull(plan)
        assertEquals("the quick fox", plan!!.newText)
        assertEquals(13, plan.newCaretStart)
        assertEquals(13, plan.newCaretEnd)

        // Shorter replacement shifts downstream caret backward accurately
        val plan2 = TextEditPlanner.planReplacement(
            currentText = "a  cat",
            caretStart = 6,
            caretEnd = 6,
            start = 1,
            end = 3,
            expectedOriginal = "  ",
            replacement = " ",
        )
        assertNotNull(plan2)
        assertEquals("a cat", plan2!!.newText)
        assertEquals(5, plan2.newCaretStart)

        val undo = TextEditPlanner.planUndo(plan2.newText, plan2.undoRecord)
        assertNotNull(undo)
        assertEquals("a  cat", undo!!.newText)
        assertEquals(6, undo.newCaretStart)
    }

    @Test
    fun planReplacementAndUndoFailClosedOnStaleText() {
        val stale = TextEditPlanner.planReplacement(
            currentText = "the quick fox",
            caretStart = 13,
            caretEnd = 13,
            start = 0,
            end = 3,
            expectedOriginal = "teh",
            replacement = "the",
        )
        assertNull("Stale expectedOriginal must fail closed", stale)

        val plan = TextEditPlanner.planReplacement(
            currentText = "teh fox",
            caretStart = 7,
            caretEnd = 7,
            start = 0,
            end = 3,
            expectedOriginal = "teh",
            replacement = "the",
        )!!
        assertNull(
            "Undo after concurrent user typing must fail closed",
            TextEditPlanner.planUndo(plan.newText + "!", plan.undoRecord),
        )
    }

    @Test
    fun occurrenceCyclingWrapsCleanly() {
        val spans = listOf(
            McPheeSpan(0, 5, "alpha"),
            McPheeSpan(20, 25, "alpha"),
            McPheeSpan(40, 45, "alpha"),
        )
        assertEquals(0, TextEditPlanner.nextOccurrenceIndex(spans, 10, 10))
        assertEquals(1, TextEditPlanner.nextOccurrenceIndex(spans, 0, 5))
        assertEquals(2, TextEditPlanner.nextOccurrenceIndex(spans, 20, 25))
        assertEquals(0, TextEditPlanner.nextOccurrenceIndex(spans, 40, 45))
    }

    @Test
    fun shiftStateMachineTransitionsCleanly() {
        val sm = ShiftStateMachine(doubleTapWindowMs = 350L)
        assertEquals(ShiftMode.OFF, sm.mode)

        // Single tap -> SHIFTED, char commit -> OFF
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(100L))
        assertEquals(ShiftMode.OFF, sm.onCharacterCommitted())

        // Double tap within window -> CAPS_LOCK, char commit stays CAPS_LOCK, tap turns OFF
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(1000L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onShiftTap(1200L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onCharacterCommitted())
        assertEquals(ShiftMode.CAPS_LOCK, sm.applyAutoShift(false))
        assertEquals(ShiftMode.OFF, sm.onShiftTap(2000L))

        // Slow second tap -> turns OFF instead of CAPS_LOCK
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(3000L))
        assertEquals(ShiftMode.OFF, sm.onShiftTap(3600L))
    }
}
