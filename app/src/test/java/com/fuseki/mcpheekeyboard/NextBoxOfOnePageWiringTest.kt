package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The boxes of one web page differ here only by their input type, and input restarts between them. */
class NextBoxOfOnePageWiringTest {
    private val start = ServiceSource.function("onStartInput")

    /** Else Caps Lock from one box writes the next one, while the Undo of a Clear knows it is another. */
    @Test
    fun undoShiftAHeldBackEnterAndAWriterDraftAgreeWhichBoxIsTheSame() {
        assertEquals(1, Regex("""val sameField = !fieldChanged && attribute\?\.inputType == currentInputType\n""").findAll(start).count())
        for (use in listOf("endEditSession(sameField)", "shiftState.onStartInput(sameField)", "if (sameField) performHeldEnter()", "sameEditor = sameField,")) {
            assertTrue(use, use in start)
        }
    }

    /** `closeTelemetrySession` with a connection reads the field once more, and by then it is the next box's. */
    @Test
    fun theNextBoxIsNotReadIntoTheSessionOfTheLastOne() {
        assertTrue("closeTelemetrySession(ic = null, closeReason = \"input_type_change\")" in start)
        assertFalse(start.contains("closeTelemetrySession(currentInputConnection"))
    }
}
