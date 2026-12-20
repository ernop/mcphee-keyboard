package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplacementOutcomeTest {

    private fun classify(
        readBack: String?,
        precedingText: String?,
        original: String = "helo",
        inserted: String = "hello ",
        deletedOk: Boolean = true,
        committedOk: Boolean = true,
    ) = TextEditPlanner.classifyReplacementReadback(deletedOk, committedOk, readBack, precedingText, original, inserted)

    @Test
    fun appliedOnlyWhenTheReadbackShowsTheReplacementInPlace() {
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello ", precedingText = "say "))
        assertEquals(ReplacementOutcome.APPLIED, classify("hello ", precedingText = ""))
    }

    @Test
    fun trueReturningNoOpIsDetected() {
        val outcome = classify("say helo", precedingText = "say ")
        assertEquals(ReplacementOutcome.NO_OP, outcome)
        assertEquals("no_op", outcome.code)
        assertFalse(outcome.editorAccepted)
    }

    @Test
    fun partialMutationIsNeverReportedAsApplied() {
        // The deletion silently did nothing and the insertion was appended after the old word.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say helohello ", precedingText = "say "))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say helohello ", precedingText = null))
        // Only part of the insertion landed.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hel", precedingText = "say "))
    }

    @Test
    fun unknownPrecedingTextRequiresAWordBoundaryBeforeTheSpan() {
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello ", precedingText = null))
        assertEquals(ReplacementOutcome.APPLIED, classify("hello ", precedingText = null))
        assertEquals(ReplacementOutcome.APPLIED, classify("(hello ", precedingText = null))
        assertEquals(ReplacementOutcome.MISMATCH, classify("don'hello ", precedingText = null))
        assertEquals(ReplacementOutcome.NO_OP, classify("say helo", precedingText = null))
    }

    @Test
    fun editorRefusalsAndUnreadableResultsAreKeptDistinct() {
        val delRefused = classify(null, "say ", deletedOk = false, committedOk = false)
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, delRefused)
        assertEquals("editor_rejected", delRefused.code)
        assertFalse(delRefused.editorAccepted)
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify(null, "say ", committedOk = false))
        val unreadable = classify(null, "say ")
        assertEquals(ReplacementOutcome.UNREADABLE, unreadable)
        assertEquals("unverified", unreadable.code)
        assertEquals("READBACK_UNAVAILABLE", unreadable.errorCode)
        assertTrue("an unreadable result is not proof of failure", unreadable.editorAccepted)
    }

    @Test
    fun readbackWindowCoversThePrefixAndTheLongerSpan() {
        assertEquals(4 + 6, TextEditPlanner.replacementReadbackWindow("say ", "helo", "hello "))
        assertEquals(1 + 9, TextEditPlanner.replacementReadbackWindow(null, "something", "some"))
    }
}
