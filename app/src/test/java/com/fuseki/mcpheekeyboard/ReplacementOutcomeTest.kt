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
        packageName: String? = null,
    ) = TextEditPlanner.classifyReplacementReadback(
        deletedOk, committedOk, TextEditPlanner.effectiveFieldText(readBefore, packageName).takeIf { readBefore != null },
        readAfter, caretAfter, expect, packageName,
    )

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

    private fun atCaret(textBefore: String, deleted: String = "", inserted: String = "", isFieldStart: Boolean = true) =
        ReplacementExpectation.atCaret(textBefore, isFieldStart, deleted, inserted)

    @Test
    fun anInsertedWordIsAppliedOnlyWhereTheFieldShowsIt() {
        for (before in listOf("", "say ")) {
            val swipe = atCaret(before, inserted = "hello")
            assertEquals(ReplacementOutcome.APPLIED, classify(before + "hello", swipe))
            assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify(before, swipe, committedOk = false))
            assertEquals("a part of it", ReplacementOutcome.MISMATCH, classify(before + "hel", swipe))
            assertEquals("capitalized by the app", ReplacementOutcome.APPLIED, classify(before + "Hello", swipe))
            assertEquals(ReplacementOutcome.UNREADABLE, classify(null, swipe))
        }
        assertEquals(ReplacementOutcome.NO_OP, classify("say ", atCaret("say ", inserted = "hello")))
    }

    @Test
    fun anEditorThatShowsNoTextProvesNothing() {
        // A terminal takes the word and still reads as empty; so does a field that ignored it.
        val swipe = atCaret("", inserted = "hello")
        assertEquals(ReplacementOutcome.UNREADABLE, classify("", swipe))
        assertTrue(classify("", swipe).editorAccepted)
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify("", swipe, committedOk = false))
        // A word that was read there and is gone did leave the field.
        assertEquals(ReplacementOutcome.APPLIED, classify("", atCaret("hello", deleted = "hello")))
    }

    @Test
    fun theEditorsOwnLineBreakBeforeTheFirstWordIsNoPartOfTheEdit() {
        // Empty the field reads "", with a word in it "\nhello".
        assertEquals(ReplacementOutcome.APPLIED, classify("\nhello", atCaret("", inserted = "hello")))
        val undoneSwipe = atCaret("\nhello", deleted = "hello")
        assertEquals(ReplacementOutcome.APPLIED, classify("", undoneSwipe))
        assertEquals(ReplacementOutcome.APPLIED, classify("\n", undoneSwipe))
        assertEquals(ReplacementOutcome.NO_OP, classify("\nhello", undoneSwipe))
        assertEquals(ReplacementOutcome.MISMATCH, classify("\nhel", undoneSwipe))
        // A line break in the text itself counts.
        assertEquals(ReplacementOutcome.MISMATCH, classify("say", atCaret("say\nhello", deleted = "hello")))
    }

    @Test
    fun textTheBorderScrubHidesIsExpectedHidden() {
        // An image alone in the field reads as empty once the word after it is gone.
        val afterImage = atCaret("\uFFFChello", deleted = "hello")
        assertEquals(ReplacementOutcome.APPLIED, classify("\uFFFC", afterImage))
        assertEquals(ReplacementOutcome.NO_OP, classify("\uFFFChello", afterImage))
        // The words of a mail app's own hint, written by the user.
        val hint = atCaret("Help me ", inserted = "write")
        for (app in listOf("com.google.android.gm", "org.example.notes")) {
            assertEquals(app, ReplacementOutcome.APPLIED, classify("Help me write", hint, packageName = app))
            assertEquals(app, ReplacementOutcome.NO_OP, classify("Help me ", hint, packageName = app))
        }
    }

    @Test
    fun aChipThatRepeatsTheTypedWordIsAccepted() {
        // Nothing changes, so nothing can show it; the tap still counts.
        val same = endOfWord("say ", original = "hello", inserted = "hello")
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("say hello", same))
        assertTrue(classify("say hello", same).editorAccepted)
        assertEquals(ReplacementOutcome.MISMATCH, classify("say ", same))
    }

    @Test
    fun aRepeatedWordIsSeenWhereTheReadReachesTheFieldsStart() {
        assertEquals(ReplacementOutcome.APPLIED, classify("ha ha ", atCaret("ha ", inserted = "ha ")))
        assertEquals(ReplacementOutcome.NO_OP, classify("ha ", atCaret("ha ", inserted = "ha ")))
        // In the middle of a long run of the same word nothing tells one more from none.
        val long = atCaret("ha ".repeat(22).takeLast(64), inserted = "ha ", isFieldStart = false)
        assertEquals(ReplacementOutcome.AMBIGUOUS, classify("ha ".repeat(40).takeLast(long.beforeWindow), long))
    }

    @Test
    fun aDeletedWordIsAppliedOnlyWhereTheFieldShowsItGone() {
        for (before in listOf("", "say ")) {
            val undoneSwipe = atCaret(before + "hello", deleted = "hello")
            assertEquals(ReplacementOutcome.APPLIED, classify(before, undoneSwipe))
            assertEquals(ReplacementOutcome.NO_OP, classify(before + "hello", undoneSwipe))
            assertEquals(ReplacementOutcome.EDITOR_REJECTED, classify(before + "hello", undoneSwipe, deletedOk = false, committedOk = false))
            assertEquals("a part of it", ReplacementOutcome.MISMATCH, classify(before + "hel", undoneSwipe))
        }
    }

    @Test
    fun aReadCutByTheEditorIsNotAskedToReachFurther() {
        val prose = "the quick brown fox jumps over the lazy dog and then it sat down for a "
        fun readBefore(field: String, n: Int) = field.takeLast(minOf(n, 64))
        val inserted = atCaret(readBefore(prose, 64), inserted = "hello", isFieldStart = false)
        assertEquals(64, inserted.beforeWindow)
        assertEquals(ReplacementOutcome.APPLIED, classify(readBefore(prose + "hello", inserted.beforeWindow), inserted))
        assertEquals(ReplacementOutcome.NO_OP, classify(readBefore(prose, inserted.beforeWindow), inserted))
        val deleted = atCaret(readBefore(prose + "hello", 64), deleted = "hello", isFieldStart = false)
        assertEquals(64, deleted.beforeWindow)
        assertEquals(ReplacementOutcome.APPLIED, classify(readBefore(prose, deleted.beforeWindow), deleted))
        assertEquals(ReplacementOutcome.NO_OP, classify(readBefore(prose + "hello", deleted.beforeWindow), deleted))
    }

    @Test
    fun theReadIsNeverCutInsideACharacter() {
        val emoji = "\uD83D\uDE00".repeat(40)
        fun halves(field: String, n: Int) = field.takeLast(n)
        fun wholeOnly(field: String, n: Int) = field.takeLast(n).let { if (it.first().isLowSurrogate()) it.drop(1) else it }
        for (read in listOf(::halves, ::wholeOnly)) {
            for (word in listOf("a", "in", "the", "hello")) {
                val inserted = atCaret(read(emoji, 64), inserted = word, isFieldStart = false)
                assertEquals(word, ReplacementOutcome.APPLIED, classify(read(emoji + word, inserted.beforeWindow), inserted))
                assertEquals(word, ReplacementOutcome.NO_OP, classify(read(emoji, inserted.beforeWindow), inserted))
                val deleted = atCaret(read(emoji + word, 64), deleted = word, isFieldStart = false)
                assertEquals(word, ReplacementOutcome.APPLIED, classify(read(emoji, deleted.beforeWindow), deleted))
                assertEquals(word, ReplacementOutcome.NO_OP, classify(read(emoji + word, deleted.beforeWindow), deleted))
            }
        }
    }

    @Test
    fun aDeletionAfterTheCaretIsJudgedByTheTextAfterIt() {
        // "say he|llo world", the rest of the word deleted: "say he| world".
        val rest = ReplacementExpectation(
            precedingText = "say he",
            deletedBefore = "",
            deletedAfter = "llo",
            inserted = "",
            followingText = " world",
            followingIsFieldEnd = true,
            caretBefore = null,
            precedingIsFieldStart = true,
        )
        assertEquals(ReplacementOutcome.APPLIED, classify("say he", rest, readAfter = " world"))
        assertEquals(ReplacementOutcome.NO_OP, classify("say he", rest, readAfter = "llo world"))
        assertEquals(ReplacementOutcome.MISMATCH, classify("say he", rest, readAfter = "o world"))
        assertEquals("the text before went too", ReplacementOutcome.MISMATCH, classify("say ", rest, readAfter = " world"))
        assertEquals(ReplacementOutcome.UNREADABLE, classify("say he", rest, readAfter = null))
        assertEquals(ReplacementOutcome.UNREADABLE, classify(null, rest, readAfter = " world"))
    }

    private fun plan(old: String, from: Int, to: Int, replacement: String, baseOffset: Int = 0) = TextEditPlanner.planReplacement(
        currentText = old, caretStart = old.length, caretEnd = old.length, start = from, end = to,
        expectedOriginal = old.substring(from, to), replacement = replacement, baseOffset = baseOffset,
    )!!

    private fun planned(plan: TextEditPlanner.PlannedReplacement, read: String?, offset: Int = 0, committedOk: Boolean = true) =
        TextEditPlanner.classifyPlannedReadback(committedOk, plan, read, offset)

    @Test
    fun aPlannedFixIsAppliedOnlyWhereTheFieldShowsIt() {
        val fix = plan("teh cat sat", 0, 3, "the")
        assertEquals("teh cat sat", fix.undoRecord.textBefore)
        assertEquals(ReplacementOutcome.APPLIED, planned(fix, "the cat sat"))
        assertEquals(ReplacementOutcome.NO_OP, planned(fix, "teh cat sat"))
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, planned(fix, "teh cat sat", committedOk = false))
        assertEquals(ReplacementOutcome.EDITOR_REJECTED, planned(fix, null, committedOk = false))
        assertEquals(ReplacementOutcome.UNREADABLE, planned(fix, null))
        assertEquals("inserted, nothing replaced", ReplacementOutcome.MISMATCH, planned(fix, "theteh cat sat"))
        assertEquals("only removed", ReplacementOutcome.MISMATCH, planned(fix, " cat sat"))
        assertEquals("a refusal that landed anyway", ReplacementOutcome.APPLIED, planned(fix, "the cat sat", committedOk = false))
    }

    /** An app may take the selection and refuse the text: the next key would replace what the selection marks. */
    @Test
    fun theSelectionGoesBackWhereTheTextWasLeftAsItWas() {
        assertEquals(
            setOf(ReplacementOutcome.NO_OP, ReplacementOutcome.EDITOR_REJECTED),
            ReplacementOutcome.entries.filter { it.leftTheText }.toSet(),
        )
        val marked = TextEditPlanner.planReplacement(
            currentText = "see the dog", caretStart = 7, caretEnd = 4, start = 8, end = 11,
            expectedOriginal = "dog", replacement = "", baseOffset = 100,
        )!!
        assertEquals("in the whole field, and marked in the same direction", 107 to 104, marked.selectionBefore)
        val edit = ServiceSource.function("replacePlannedVerified")
        val back = edit.substringAfter("if (outcome.leftTheText) {").substringBefore("return outcome")
        assertTrue("val (start, end) = plan.selectionBefore" in back)
        assertTrue("if (ic.setSelection(start, end)) expectOwnSelection(start, end)" in back)
    }

    /** An editor that ignores the selection puts the replacement in at its caret. */
    @Test
    fun aReplacementPutInBesideTheOldTextIsNoUnchangedField() {
        val capital = plan("i am ok", 0, 1, "I")
        assertEquals(ReplacementOutcome.MISMATCH, planned(capital, "i am okI"))
        assertEquals(ReplacementOutcome.MISMATCH, planned(capital, "i am okI\n"))
        val rewrite = plan("hello wrld", 0, 10, "Hello world")
        assertEquals(ReplacementOutcome.MISMATCH, planned(rewrite, "Hello worldhello wrld"))
        assertEquals("next to equal letters", ReplacementOutcome.MISMATCH, planned(plan("aa b", 3, 4, "aa"), "aaaa b"))
        // The window can show more of a long text than before, whatever became of the edit.
        assertEquals(ReplacementOutcome.NO_OP, planned(capital, "i am ok,"))
        assertEquals(ReplacementOutcome.APPLIED, planned(capital, "I am ok,"))
        assertEquals("nothing was to be replaced", ReplacementOutcome.APPLIED, planned(plan("a cat", 5, 5, " sat"), "a cat sat"))
    }

    @Test
    fun aLineBreakTheEditorAddsAtTheEndHidesNoOutcome() {
        val fix = plan("one tow", 4, 7, "two")
        assertEquals(ReplacementOutcome.APPLIED, planned(fix, "one two\n"))
        assertEquals(ReplacementOutcome.NO_OP, planned(fix, "one tow\n"))
        val delete = plan("one two", 4, 7, "")
        assertEquals(ReplacementOutcome.APPLIED, planned(delete, "one "))
        assertEquals(ReplacementOutcome.APPLIED, planned(delete, "one \n"))
        assertEquals(ReplacementOutcome.NO_OP, planned(delete, "one two"))
    }

    @Test
    fun aFieldEmptiedByAPlannedDeletionMayLoseTheEditorsOwnLineBreak() {
        val delete = plan("\nhello", 1, 6, "")
        assertEquals(ReplacementOutcome.APPLIED, planned(delete, ""))
        assertEquals(ReplacementOutcome.APPLIED, planned(delete, "\n"))
        assertEquals(ReplacementOutcome.NO_OP, planned(delete, "\nhello"))
        // An edit of nothing but the line breaks in front is still told apart.
        val trimmed = plan("\n\nhello", 0, 1, "")
        assertEquals(ReplacementOutcome.APPLIED, planned(trimmed, "\nhello"))
        assertEquals(ReplacementOutcome.NO_OP, planned(trimmed, "\n\nhello"))
    }

    @Test
    fun aWindowAtAnotherPlaceIsComparedWhereItShowsTheEdit() {
        val fix = plan("see teh cat sat", 4, 7, "the", baseOffset = 100)
        assertEquals(ReplacementOutcome.APPLIED, planned(fix, "ee the cat", offset = 101))
        assertEquals(ReplacementOutcome.NO_OP, planned(fix, "ee teh cat", offset = 101))
        assertEquals(ReplacementOutcome.APPLIED, planned(fix, "I see the cat sat down", offset = 98))
        assertEquals("the edited place is not shown", ReplacementOutcome.UNREADABLE, planned(fix, "cat sat down", offset = 108))
        assertEquals("another field's text", ReplacementOutcome.MISMATCH, planned(fix, "ee xyz cat", offset = 101))
        // The end of the text removed is out of sight: gone, or only not shown.
        val delete = plan("one two", 4, 7, "")
        assertEquals(ReplacementOutcome.UNREADABLE, planned(delete, "ne ", offset = 1))
    }

    @Test
    fun aPlannedEditIsNeverReportedAsTheOppositeOfWhatHappened() {
        val random = java.util.Random(8)
        fun text(n: Int) = String(CharArray(n) { "ab \n"[random.nextInt(4)] })
        repeat(20_000) {
            val old = text(1 + random.nextInt(12))
            val from = random.nextInt(old.length)
            val to = from + random.nextInt(old.length - from + 1)
            val edit = plan(old, from, to, text(random.nextInt(5)))
            if (edit.newText == old) return@repeat
            assertEquals(ReplacementOutcome.APPLIED, planned(edit, edit.newText))
            assertEquals(ReplacementOutcome.NO_OP, planned(edit, old))
            // Seen through a window that starts elsewhere.
            val skip = 1 + random.nextInt(3)
            val applied = planned(edit, edit.newText.drop(skip), offset = skip)
            val ignored = planned(edit, old.drop(skip), offset = skip)
            assertFalse("applied, called $applied", applied == ReplacementOutcome.NO_OP || applied == ReplacementOutcome.MISMATCH)
            assertFalse("ignored, called $ignored", ignored == ReplacementOutcome.APPLIED || ignored == ReplacementOutcome.MISMATCH)
        }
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
