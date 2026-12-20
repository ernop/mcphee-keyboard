package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementExpectation
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplacementOutcomeTest {

    private fun endOfWord(precedingText: String?, original: String = "helo", inserted: String = "hello ") =
        ReplacementExpectation(
            precedingText = precedingText,
            deletedBefore = original,
            deletedAfter = "",
            inserted = inserted,
            followingText = null,
            followingIsFieldEnd = false,
        )

    private fun classify(
        readBefore: String?,
        expect: ReplacementExpectation,
        readAfter: String? = null,
        deletedOk: Boolean = true,
        committedOk: Boolean = true,
    ) = TextEditPlanner.classifyReplacementReadback(deletedOk, committedOk, readBefore, readAfter, expect)

    @Test
    fun appliedOnlyWhenTheReadbackShowsTheReplacementInPlace() {
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello ", endOfWord("say ")))
        assertEquals(ReplacementOutcome.APPLIED, classify("hello ", endOfWord("")))
    }

    @Test
    fun trueReturningNoOpIsDetected() {
        val outcome = classify("say helo", endOfWord("say "))
        assertEquals(ReplacementOutcome.NO_OP, outcome)
        assertEquals("no_op", outcome.code)
        assertFalse(outcome.editorAccepted)
    }

    @Test
    fun partialMutationBeforeTheCaretIsNeverReportedAsApplied() {
        // The deletion silently did nothing and the insertion was appended after the old word.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say helohello ", endOfWord("say ")))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say helohello ", endOfWord(null)))
        // Only part of the insertion landed.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hel", endOfWord("say ")))
    }

    @Test
    fun midWordReplacementChecksTheTextAfterTheCaretToo() {
        // Caret inside "he|lo" with " world" after it; the edit should leave "hello| world".
        val midWord = ReplacementExpectation(
            precedingText = "say ",
            deletedBefore = "he",
            deletedAfter = "lo",
            inserted = "hello",
            followingText = " world",
            followingIsFieldEnd = true,
        )
        assertEquals(" world".length + "lo".length, midWord.afterWindow)
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello", midWord, readAfter = " world"))
        // The host deleted only the part before the caret: "hello|lo world".
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hello", midWord, readAfter = "lo world"))
        // Nothing changed: "he|lo world".
        assertEquals(ReplacementOutcome.NO_OP, classify("say he", midWord, readAfter = "lo world"))
        // The text after the caret cannot be read: no proof either way.
        assertEquals(ReplacementOutcome.UNREADABLE, classify("say hello", midWord, readAfter = null))

        // At the end of the field the remainder must match exactly ("hello|lo" is not applied).
        val atFieldEnd = midWord.copy(followingText = "")
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello", atFieldEnd, readAfter = ""))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hello", atFieldEnd, readAfter = "lo"))

        // When the window was cut off, more text may follow the expected remainder.
        val truncated = midWord.copy(followingIsFieldEnd = false)
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello", truncated, readAfter = " worldlo"))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hello", truncated, readAfter = "lo world"))
    }

    @Test
    fun unknownPrecedingTextRequiresAWordBoundaryBeforeTheSpan() {
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello ", endOfWord(null)))
        assertEquals(ReplacementOutcome.APPLIED, classify("hello ", endOfWord(null)))
        assertEquals(ReplacementOutcome.APPLIED, classify("(hello ", endOfWord(null)))
        assertEquals(ReplacementOutcome.MISMATCH, classify("don'hello ", endOfWord(null)))
        assertEquals(ReplacementOutcome.NO_OP, classify("say helo", endOfWord(null)))
    }

    @Test
    fun editorRefusalsAndUnreadableResultsAreKeptDistinct() {
        val delRefused = classify(null, endOfWord("say "), deletedOk = false, committedOk = false)
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, delRefused)
        assertEquals("editor_rejected", delRefused.code)
        assertFalse(delRefused.editorAccepted)
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify(null, endOfWord("say "), committedOk = false))
        val unreadable = classify(null, endOfWord("say "))
        assertEquals(ReplacementOutcome.UNREADABLE, unreadable)
        assertEquals("unverified", unreadable.code)
        assertEquals("READBACK_UNAVAILABLE", unreadable.errorCode)
        assertTrue("an unreadable result is not proof of failure", unreadable.editorAccepted)
    }

    @Test
    fun readbackWindowsCoverThePrefixTheLongerSpanAndTheRemainder() {
        assertEquals(4 + 6, endOfWord("say ").beforeWindow)
        assertEquals(1 + 9, endOfWord(null, original = "something", inserted = "some").beforeWindow)
        assertEquals(0, endOfWord("say ").afterWindow)
    }

    @Test(expected = IllegalArgumentException::class)
    fun deletingAfterTheCaretRequiresTheExpectedFollowingText() {
        ReplacementExpectation(
            precedingText = "",
            deletedBefore = "he",
            deletedAfter = "lo",
            inserted = "hello",
            followingText = null,
            followingIsFieldEnd = false,
        )
    }
}
