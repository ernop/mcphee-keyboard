package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementExpectation
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplacementOutcomeTest {

    private fun endOfWord(
        precedingText: String?,
        original: String = "helo",
        inserted: String = "hello ",
        caretBefore: Int? = null,
    ) =
        ReplacementExpectation(
            precedingText = precedingText,
            deletedBefore = original,
            deletedAfter = "",
            inserted = inserted,
            followingText = null,
            followingIsFieldEnd = false,
            caretBefore = caretBefore,
        )

    private fun classify(
        readBefore: String?,
        expect: ReplacementExpectation,
        readAfter: String? = null,
        deletedOk: Boolean = true,
        committedOk: Boolean = true,
        caretAfter: Int? = null,
    ) = TextEditPlanner.classifyReplacementReadback(deletedOk, committedOk, readBefore, readAfter, caretAfter, expect)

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
    fun aRevertWhoseDeletionWasIgnoredIsAMismatchOnceThePrecedingTextIsKnown() {
        // Reverting "from " back to "form": the deleted span ends with the typed space, so the
        // word-boundary check alone cannot tell a landed deletion from an ignored one.
        fun revert(precedingText: String?) = endOfWord(precedingText, original = "from ", inserted = "form")
        val ignored = "a new from form"
        assertEquals(ReplacementOutcome.APPLIED, classify(ignored, revert(null)))
        assertEquals(ReplacementOutcome.MISMATCH, classify(ignored, revert("a new ")))
        assertFalse(classify(ignored, revert("a new ")).editorAccepted)
        // Contrast: the landed revert, the untouched field, and a revert at the start of the field.
        assertEquals(ReplacementOutcome.APPLIED, classify("a new form", revert("a new ")))
        assertEquals(ReplacementOutcome.NO_OP, classify("a new from ", revert("a new ")))
        assertEquals(ReplacementOutcome.APPLIED, classify("form", revert("")))
    }

    @Test
    fun theCaretShowsAnIgnoredDeletionAtTheStartOfTheField() {
        // "from |" reverted to "form": no text precedes the correction, so only the caret can tell
        // "form|" (caret 4) from "from form|" (caret 9), whose read-back window " form" fits both.
        fun revert(caretBefore: Int?) = endOfWord(null, original = "from ", inserted = "form", caretBefore = caretBefore)
        assertEquals(6, revert(5).beforeWindow)
        assertEquals(ReplacementOutcome.APPLIED, classify("m form", revert(null)))
        assertEquals(ReplacementOutcome.MISMATCH, classify("m form", revert(5), caretAfter = 9))
        assertEquals(ReplacementOutcome.APPLIED, classify("form", revert(5), caretAfter = 4))
        // The field untouched, a caret left somewhere else, and an unreadable caret.
        assertEquals(ReplacementOutcome.NO_OP, classify("from ", revert(5), caretAfter = 5))
        assertEquals(ReplacementOutcome.MISMATCH, classify("form", revert(5), caretAfter = 2))
        assertEquals(ReplacementOutcome.APPLIED, classify("form", revert(5), caretAfter = null))
        // Equal lengths put the caret in the same place either way, so a caret there is no
        // evidence; at the field start an ignored deletion moves it on ("cat catt|", caret 8).
        val sameLength = endOfWord("a ", original = "cat ", inserted = "catt", caretBefore = 6)
        assertEquals(ReplacementOutcome.APPLIED, classify("a catt", sameLength, caretAfter = 6))
        val sameLengthAtStart = endOfWord(null, original = "cat ", inserted = "catt", caretBefore = 4)
        assertEquals(ReplacementOutcome.APPLIED, classify(" catt", sameLengthAtStart))
        assertEquals(ReplacementOutcome.MISMATCH, classify(" catt", sameLengthAtStart, caretAfter = 8))
        assertEquals(ReplacementOutcome.APPLIED, classify("catt", sameLengthAtStart, caretAfter = 4))
    }

    @Test
    fun aRevertInAnEditorThatCapsReadsKeepsItsCheckWithinTheCap() {
        // An editor that returns at most 64 units before the caret, reverting "hello " to the
        // longer "hellooo": the preceding text is cut so the read-back asks for 64 units.
        val cap = 64
        val prose = "the quick brown fox jumps over the lazy dog and then it sat down for a "
        fun readBefore(field: String, n: Int) = field.takeLast(minOf(n, cap))
        val textBefore = readBefore(prose + "hello ", 6 + 64)
        val preceding = TextEditPlanner.revertPrecedingText(textBefore, "hello ", "hellooo")
        assertEquals(cap - 7, preceding?.length)
        val expect = endOfWord(preceding, original = "hello ", inserted = "hellooo")
        assertEquals(cap, expect.beforeWindow)
        assertEquals(ReplacementOutcome.APPLIED, classify(readBefore(prose + "hellooo", expect.beforeWindow), expect))
        assertEquals(
            ReplacementOutcome.MISMATCH,
            classify(readBefore(prose + "hello hellooo", expect.beforeWindow), expect),
        )
        // Uncut, the same preceding text would need 65 units and fail the landed revert.
        val uncut = endOfWord(textBefore.dropLast(6), original = "hello ", inserted = "hellooo")
        assertEquals(ReplacementOutcome.MISMATCH, classify(readBefore(prose + "hellooo", uncut.beforeWindow), uncut))
    }

    @Test
    fun revertPrecedingTextIsWhatTheReadShowsBeforeTheCorrection() {
        assertEquals("a new ", TextEditPlanner.revertPrecedingText("a new from ", "from ", "form"))
        assertEquals("new ", TextEditPlanner.revertPrecedingText("a new teh ", "teh ", "tehhhh"))
        assertEquals(null, TextEditPlanner.revertPrecedingText("from ", "from ", "form"))
        assertEquals(null, TextEditPlanner.revertPrecedingText("a cat ", "dog ", "dogg"))
        assertEquals(null, TextEditPlanner.revertPrecedingText(null, "from ", "form"))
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
            caretBefore = null,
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
    fun anEmptyExpectedRemainderInACutOffWindowProvesNothing() {
        // The word's remainder "lo" filled the whole after-caret window, so nothing past it is known.
        val blind = ReplacementExpectation(
            precedingText = "say ",
            deletedBefore = "he",
            deletedAfter = "lo",
            inserted = "hello",
            followingText = "",
            followingIsFieldEnd = false,
            caretBefore = null,
        )
        // Left side replaced but "lo" still after the caret: must not be APPLIED.
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("say hello", blind, readAfter = "lo"))
        // "lo" gone, but an over-deletion cannot be ruled out either.
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("say hello", blind, readAfter = "xy"))
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("say he", blind, readAfter = "lo"))
        assertTrue(ReplacementOutcome.AMBIGUOUS.editorAccepted)
        assertEquals("READBACK_AMBIGUOUS", ReplacementOutcome.AMBIGUOUS.errorCode)
        // A visibly wrong left side is still a mismatch.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hxllo", blind, readAfter = "lo"))
    }

    @Test
    fun aReadbackThatFitsBothStatesIsAmbiguousNotApplied() {
        // Following text "lo" repeats the deleted remainder "lo": "lolo" fits both outcomes.
        val repeating = ReplacementExpectation(
            precedingText = "say ",
            deletedBefore = "he",
            deletedAfter = "lo",
            inserted = "hello",
            followingText = "lo",
            followingIsFieldEnd = false,
            caretBefore = null,
        )
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("say hello", repeating, readAfter = "lolo"))
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello", repeating, readAfter = "lo x"))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say he", repeating, readAfter = "lo x"))
    }

    @Test
    fun aVisiblyWrongSideIsAMismatchEvenWhenTheOtherSideIsUnreadable() {
        val midWord = ReplacementExpectation(
            precedingText = "say ",
            deletedBefore = "he",
            deletedAfter = "lo",
            inserted = "hello",
            followingText = " world",
            followingIsFieldEnd = true,
            caretBefore = null,
        )
        assertEquals(ReplacementOutcome.MISMATCH, classify("say hxllo", midWord, readAfter = null))
        assertEquals(ReplacementOutcome.UNREADABLE, classify("say hello", midWord, readAfter = null))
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
    fun aRefusedInsertionAfterALandedDeletionIsAMismatchNotARejection() {
        // deleteSurroundingText removed "helo", then commitText returned false: the word is gone.
        val deletedOnly = classify("say ", endOfWord("say "), committedOk = false)
        assertEquals(ReplacementOutcome.MISMATCH, deletedOnly)
        assertFalse("no acceptance effect may follow a visibly wrong edit", deletedOnly.editorAccepted)
        // The same refusal with the field unchanged is a plain rejection.
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify("say helo", endOfWord("say "), committedOk = false))
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify("say helo", endOfWord("say "), deletedOk = false, committedOk = false))
        // A false return whose edit landed anyway is applied: the field shows it.
        assertEquals(ReplacementOutcome.APPLIED, classify("say hello ", endOfWord("say "), committedOk = false))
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
            caretBefore = null,
        )
    }
}
