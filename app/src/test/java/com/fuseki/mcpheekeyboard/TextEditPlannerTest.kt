package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpan
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.mcphee.ShiftStateMachine
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun aLateAutomaticCapitalReadLeavesAShiftSetByHandAlone() {
        // After "hello " the text calls for no capital, and that answer arrives after the tap.
        val on = ShiftStateMachine()
        on.onShiftTap(1_000L)
        assertEquals("the caret of the tap is not known yet", ShiftMode.SHIFTED, on.applyAutoShift(false, caret = 6))
        on.onTapCaretRead(6)
        assertEquals(ShiftMode.SHIFTED, on.applyAutoShift(false, caret = 6))
        assertEquals("nor is a caret that the editor does not tell a move", ShiftMode.SHIFTED, on.applyAutoShift(false, caret = null))
        assertEquals("used by the letter", ShiftMode.OFF, on.onCharacterCommitted())

        // At a sentence start the capital was turned off by hand.
        val off = ShiftStateMachine()
        assertEquals(ShiftMode.SHIFTED, off.applyAutoShift(true))
        assertEquals(ShiftMode.OFF, off.onShiftTap(1_000L))
        off.onTapCaretRead(12)
        assertEquals(ShiftMode.OFF, off.applyAutoShift(true, caret = 12))
    }

    @Test
    fun automaticCapitalsComeBackAfterACharacterACaretMoveOrAnotherField() {
        fun tapped() = ShiftStateMachine().apply {
            onShiftTap(1_000L)
            onTapCaretRead(6)
        }
        assertEquals("the caret moved", ShiftMode.OFF, tapped().applyAutoShift(false, caret = 2))
        assertEquals("a sentence start typed since", ShiftMode.SHIFTED, tapped().run {
            onCharacterCommitted()
            applyAutoShift(true, caret = 6)
        })
        assertEquals("another field", ShiftMode.OFF, tapped().run {
            reset()
            applyAutoShift(false, caret = 6)
        })
        // The caret read of an earlier tap says nothing about the next one.
        val again = tapped()
        again.onCharacterCommitted()
        again.onShiftTap(9_000L)
        assertEquals(ShiftMode.SHIFTED, again.applyAutoShift(false, caret = 7))
        // Nobody touched Shift: the text decides.
        assertEquals(ShiftMode.SHIFTED, ShiftStateMachine().applyAutoShift(true, caret = 6))
        assertEquals(ShiftMode.OFF, ShiftStateMachine().run {
            applyAutoShift(true, caret = 6)
            applyAutoShift(false, caret = 6)
        })
    }

    @Test
    fun findCursorWordHandlesInteriorBoundariesContractionsHyphensAndQuotes() {
        val mid = TextEditPlanner.findCursorWord("prefix he", "llo suffix")
        assertNotNull(mid)
        assertEquals("hello", mid!!.word)
        assertEquals(2, mid.charsBefore)
        assertEquals(3, mid.charsAfter)
        assertTrue(mid.isInsideWord)
        assertFalse(mid.isAtWordStart)
        assertFalse(mid.isAtWordEnd)

        val end = TextEditPlanner.findCursorWord("hello", " world")
        assertNotNull(end)
        assertEquals("hello", end!!.word)
        assertEquals(5, end.charsBefore)
        assertEquals(0, end.charsAfter)
        assertTrue(end.isAtWordEnd)
        assertFalse(end.isInsideWord)

        val start = TextEditPlanner.findCursorWord("hello ", "world")
        assertNotNull(start)
        assertEquals("world", start!!.word)
        assertEquals(0, start.charsBefore)
        assertEquals(5, start.charsAfter)
        assertTrue(start.isAtWordStart)
        assertFalse(start.isInsideWord)

        val contraction = TextEditPlanner.findCursorWord("I don'", "t stop")
        assertNotNull(contraction)
        assertEquals("don't", contraction!!.word)
        assertEquals(4, contraction.charsBefore)
        assertEquals(1, contraction.charsAfter)
        assertTrue(contraction.isInsideWord)

        val hyphen = TextEditPlanner.findCursorWord("well-k", "nown fact")
        assertNotNull(hyphen)
        assertEquals("well-known", hyphen!!.word)
        assertEquals(6, hyphen.charsBefore)
        assertEquals(4, hyphen.charsAfter)

        val insideQuoted = TextEditPlanner.findCursorWord("'", "hello'")
        assertNotNull(insideQuoted)
        assertEquals("hello", insideQuoted!!.word)
        assertEquals(0, insideQuoted.charsBefore)
        assertEquals(5, insideQuoted.charsAfter)

        assertNull(TextEditPlanner.findCursorWord("", "'hello"))
        assertNull(TextEditPlanner.findCursorWord("hello ", " world"))
        assertNull(TextEditPlanner.findCursorWord("-", "--"))
    }

    @Test
    fun wordScopedDeletesAndClearAllPlanCleanlyWithUndo() {
        val text = "alpha bravo charlie"
        // Caret inside "bravo" between 'a' and 'v' (index 8: "alpha br|avo charlie")
        val caret = 8
        val ctx = TextEditPlanner.findCursorWord(text.substring(0, caret), text.substring(caret))!!
        assertEquals("bravo", ctx.word)
        assertEquals(2, ctx.charsBefore)
        assertEquals(3, ctx.charsAfter)

        val delWhole = TextEditPlanner.planReplacement(
            currentText = text,
            caretStart = caret,
            caretEnd = caret,
            start = caret - ctx.charsBefore,
            end = caret + ctx.charsAfter,
            expectedOriginal = text.substring(caret - ctx.charsBefore, caret + ctx.charsAfter),
            replacement = "",
        )!!
        assertEquals("alpha  charlie", delWhole.newText)
        assertEquals(6, delWhole.newCaretStart)
        assertEquals(text, TextEditPlanner.planUndo(delWhole.newText, delWhole.undoRecord)!!.newText)

        val delBefore = TextEditPlanner.planReplacement(
            currentText = text,
            caretStart = caret,
            caretEnd = caret,
            start = caret - ctx.charsBefore,
            end = caret,
            expectedOriginal = "br",
            replacement = "",
        )!!
        assertEquals("alpha avo charlie", delBefore.newText)
        assertEquals(6, delBefore.newCaretStart)

        val delAfter = TextEditPlanner.planReplacement(
            currentText = text,
            caretStart = caret,
            caretEnd = caret,
            start = caret,
            end = caret + ctx.charsAfter,
            expectedOriginal = "avo",
            replacement = "",
        )!!
        assertEquals("alpha br charlie", delAfter.newText)
        assertEquals(8, delAfter.newCaretStart)

        val cleared = TextEditPlanner.planReplacement(
            currentText = text,
            caretStart = caret,
            caretEnd = caret,
            start = 0,
            end = text.length,
            expectedOriginal = text,
            replacement = "",
        )!!
        assertEquals("", cleared.newText)
        assertEquals(0, cleared.newCaretStart)
        val restored = TextEditPlanner.planUndo(cleared.newText, cleared.undoRecord)!!
        assertEquals(text, restored.newText)
        assertEquals(caret, restored.newCaretStart)
    }

    @Test
    fun hostGhostPlaceholderAndFullClearUndoHandleGmailEmptyBanner() {
        val gmailGhost = "\u200bHelp me writeSwipe \u279e"
        assertTrue(TextEditPlanner.isHostGhostPlaceholder(gmailGhost, "com.google.android.gm"))
        assertEquals("", TextEditPlanner.effectiveFieldText(gmailGhost, "com.google.android.gm"))
        assertTrue(TextEditPlanner.isHostGhostPlaceholder("\u200b", "org.thoughtcrime.securesms"))
        assertFalse(TextEditPlanner.isHostGhostPlaceholder("Help me write an email", "com.google.android.gm"))
        assertFalse(TextEditPlanner.isHostGhostPlaceholder("Bhgg ", "com.google.android.gm"))

        val clearPlan = TextEditPlanner.planReplacement(
            currentText = "Bhgg ",
            caretStart = 5,
            caretEnd = 5,
            start = 0,
            end = 5,
            expectedOriginal = "Bhgg ",
            replacement = "",
        )!!
        val fullClearUndo = clearPlan.undoRecord.copy(isFullFieldClear = true)

        // Gmail injects ghost prompt right after Clear; Undo must still restore "Bhgg ".
        val gmailRestored = TextEditPlanner.planUndo(gmailGhost, fullClearUndo, "com.google.android.gm")
        assertNotNull(gmailRestored)
        assertEquals("Bhgg ", gmailRestored!!.newText)
        assertEquals(0, gmailRestored.selectStart)
        assertEquals(gmailGhost.length, gmailRestored.selectEnd)

        // WebView lone newline after Clear also restores cleanly.
        val webViewRestored = TextEditPlanner.planUndo("\n", fullClearUndo, "com.android.chrome")
        assertNotNull(webViewRestored)
        assertEquals("Bhgg ", webViewRestored!!.newText)

        // Real user typing after Clear still fails closed so Undo never clobbers new text.
        assertNull(TextEditPlanner.planUndo("new text", fullClearUndo, "com.google.android.gm"))
    }

    @Test
    fun capitalizeChipLabelAndAutoSpaceRetractPunctuation() {
        assertEquals("\u2191B", TextEditPlanner.capitalizeChipLabel("bartleby"))
        assertEquals("\u2191W", TextEditPlanner.capitalizeChipLabel("wilson"))
        assertNull(TextEditPlanner.capitalizeChipLabel("Bartleby"))
        assertNull(TextEditPlanner.capitalizeChipLabel("a"))
        assertNull(TextEditPlanner.capitalizeChipLabel("abc123"))

        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore(','))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('.'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('?'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('!'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore(';'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore(':'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('\''))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('\u2019'))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('\u201d'))
        // Double quote retracts only when closing an unbalanced quote, not when opening a new quote.
        assertFalse(TextEditPlanner.shouldRetractAutoSpaceBefore('"', "he said"))
        assertTrue(TextEditPlanner.shouldRetractAutoSpaceBefore('"', "he said \"hello"))
        assertFalse(TextEditPlanner.shouldRetractAutoSpaceBefore('"', "he said \"hello\" and"))
        assertFalse(TextEditPlanner.shouldRetractAutoSpaceBefore('a'))
        assertFalse(TextEditPlanner.shouldRetractAutoSpaceBefore(' '))
    }

    @Test
    fun trailingSpaceAndSymbolAutoReturnRulesMatchObservedTyping() {
        // Trailing space helper shared across tap suggestion, next-word, and cross-space merge.
        assertTrue(TextEditPlanner.shouldAppendTrailingSpace(""))
        assertTrue(TextEditPlanner.shouldAppendTrailingSpace("(note)"))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace(" next"))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace("\nnext"))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace("."))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace(","))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace("\""))
        assertFalse(TextEditPlanner.shouldAppendTrailingSpace("'s"))

        // Symbol-layer auto-return (Option B): Space/Enter always return; openers return immediately;
        // '-' returns immediately except after digits; digits and sentence enders stay until Space/Enter.
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols(" ", '?'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols(" ", '6'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("\n", '!'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("'", 't'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("\"", ' '))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("(", ' '))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("/", 'a'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("@", ' '))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("-", 'l'))
        assertTrue(TextEditPlanner.shouldAutoReturnFromSymbols("-", null))
        assertFalse(TextEditPlanner.shouldAutoReturnFromSymbols("-", '0'))
        assertFalse(TextEditPlanner.shouldAutoReturnFromSymbols("?", 'o'))
        assertFalse(TextEditPlanner.shouldAutoReturnFromSymbols("!", 's'))
        assertFalse(TextEditPlanner.shouldAutoReturnFromSymbols("2", null))
        assertFalse(TextEditPlanner.shouldAutoReturnFromSymbols("0", '2'))
    }

    @Test
    fun rejectsSurrogateSplitsWindowOriginDriftAndStaleInsertBelow() {
        // Surrogate pair '😀' occupies UTF-16 indices 0..2; index 1 splits it and must fail closed.
        val emojiText = "\uD83D\uDE00"
        assertEquals(2, emojiText.length)
        assertFalse(TextEditPlanner.isValidUtf16Boundary(emojiText, 1))
        assertTrue(TextEditPlanner.isValidUtf16Boundary(emojiText, 0))
        assertTrue(TextEditPlanner.isValidUtf16Boundary(emojiText, 2))
        assertEquals(
            null,
            TextEditPlanner.planReplacement(
                currentText = emojiText,
                caretStart = 2,
                caretEnd = 2,
                start = 1,
                end = 1,
                expectedOriginal = "",
                replacement = "x",
            ),
        )

        // AI Insert Below verifies source span, window origin, and surrogate boundaries.
        val insertPlan = TextEditPlanner.planInsertBelow(
            currentText = "Draft paragraph.",
            currentBaseOffset = 100,
            caretStart = 16,
            caretEnd = 16,
            expectedBaseOffset = 100,
            expectedSourceStart = 0,
            expectedSourceEnd = 16,
            expectedSourceText = "Draft paragraph.",
            output = "AI reply.",
        )
        assertTrue(insertPlan != null)
        assertEquals("Draft paragraph.\n\nAI reply.", insertPlan!!.newText)
        assertEquals(100, insertPlan.undoRecord.baseOffset)

        // Mutated or cleared source text fails closed instead of inserting into unrelated text.
        assertEquals(
            null,
            TextEditPlanner.planInsertBelow(
                currentText = "Completely different",
                currentBaseOffset = 100,
                caretStart = 20,
                caretEnd = 20,
                expectedBaseOffset = 100,
                expectedSourceStart = 0,
                expectedSourceEnd = 16,
                expectedSourceText = "Draft paragraph.",
                output = "AI reply.",
            ),
        )
        assertEquals(
            null,
            TextEditPlanner.planInsertBelow(
                currentText = emojiText,
                currentBaseOffset = 0,
                caretStart = 2,
                caretEnd = 2,
                expectedBaseOffset = 0,
                expectedSourceStart = 0,
                expectedSourceEnd = 1,
                expectedSourceText = "a",
                output = "AI reply.",
            ),
        )
        // Moved extracted-text window origin rejects both insert-below and undo.
        assertEquals(
            null,
            TextEditPlanner.planInsertBelow(
                currentText = "Draft paragraph.",
                currentBaseOffset = 200,
                caretStart = 16,
                caretEnd = 16,
                expectedBaseOffset = 100,
                expectedSourceStart = 0,
                expectedSourceEnd = 16,
                expectedSourceText = "Draft paragraph.",
                output = "AI reply.",
            ),
        )
        assertEquals(
            null,
            TextEditPlanner.planUndo(
                currentText = insertPlan.newText,
                undoRecord = insertPlan.undoRecord,
                currentBaseOffset = 200,
            ),
        )
        val undoPlan = TextEditPlanner.planUndo(
            currentText = insertPlan.newText,
            undoRecord = insertPlan.undoRecord,
            currentBaseOffset = 100,
        )
        assertTrue(undoPlan != null)
        assertEquals("Draft paragraph.", undoPlan!!.newText)
    }

    @Test
    fun pendingCaretAnchorAndUtf16SliceFailClosed() {
        val anchor = TextEditPlanner.PendingCaretAnchor(
            expectedCaret = 4,
            allowedTransientCarets = setOf(0, 3),
            expectedPrecedingText = "the ",
            createdAtMs = 1000L,
            echoGraceMs = 600L,
        )
        // Transient batch-edit echo stays alive before settling.
        val afterTransient = anchor.onSelectionUpdate(0, 0, nowMs = 1100L)
        assertNotNull(afterTransient)
        assertFalse(afterTransient!!.settled)
        // Expected caret settles the anchor; subsequent move to another occurrence clears immediately.
        val settled = afterTransient.onSelectionUpdate(4, 4, nowMs = 1150L)
        assertNotNull(settled)
        assertTrue(settled!!.settled)
        assertNull(settled.onSelectionUpdate(0, 0, nowMs = 1200L))
        // Execution verification enforces both caret and exact preceding text.
        assertTrue(settled.verifyAtExecution(liveCaret = 4, textBeforeCursor = "the ", nowMs = 1500L))
        assertFalse(settled.verifyAtExecution(liveCaret = 12, textBeforeCursor = "the ", nowMs = 1500L))
        assertFalse(settled.verifyAtExecution(liveCaret = 4, textBeforeCursor = "cat ", nowMs = 1500L))

        assertNull(TextEditPlanner.sliceOrNull("\uD83D\uDE00", 0, 1))
        assertEquals("\uD83D\uDE00", TextEditPlanner.sliceOrNull("\uD83D\uDE00", 0, 2))
    }

    @Test
    fun activeSuggestionBindingAndSuppressionFailClosedOnStaleState() {
        val before = "hello teh"
        val binding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = "teh",
            charsBeforeCursor = 3,
            charsAfterCursor = 0,
            caret = 9,
            expectedBeforeSuffix = TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(before, 3),
            generation = 42L,
            offeredWords = listOf("the", "tea"),
        )
        assertEquals("hello ", binding.expectedBeforeSuffix)

        // Exact live match succeeds.
        assertTrue(
            binding.verifyForAcceptance(
                clickedGeneration = 42L,
                currentGeneration = 42L,
                liveWord = "teh",
                liveCharsBeforeCursor = 3,
                liveCharsAfterCursor = 0,
                liveBeforePrefix = "hello ",
                liveCaret = 9,
                liveHasSelection = false,
                candidateWord = "the",
            ),
        )
        // Moving to an unrelated word fails closed.
        assertFalse(
            binding.verifyForAcceptance(
                clickedGeneration = 42L,
                currentGeneration = 42L,
                liveWord = "world",
                liveCharsBeforeCursor = 5,
                liveCharsAfterCursor = 0,
                liveBeforePrefix = "hello ",
                liveCaret = 11,
                liveHasSelection = false,
                candidateWord = "the",
            ),
        )
        // Moving to a second occurrence of the same word at a different caret fails closed.
        assertFalse(
            binding.verifyForAcceptance(
                clickedGeneration = 42L,
                currentGeneration = 42L,
                liveWord = "teh",
                liveCharsBeforeCursor = 3,
                liveCharsAfterCursor = 0,
                liveBeforePrefix = "hello ",
                liveCaret = 25,
                liveHasSelection = false,
                candidateWord = "the",
            ),
        )
        // Even when liveCaret is unavailable, preceding context drift rejects a jump to another occurrence.
        assertFalse(
            binding.verifyForAcceptance(
                clickedGeneration = 42L,
                currentGeneration = 42L,
                liveWord = "teh",
                liveCharsBeforeCursor = 3,
                liveCharsAfterCursor = 0,
                liveBeforePrefix = "other ",
                liveCaret = null,
                liveHasSelection = false,
                candidateWord = "the",
            ),
        )
        // Stale click generation, bumped current generation, caret shift inside word, selection, or unoffered word reject.
        assertFalse(binding.verifyForAcceptance(41L, 42L, "teh", 3, 0, "hello ", 9, false, "the"))
        assertFalse(binding.verifyForAcceptance(42L, 43L, "teh", 3, 0, "hello ", 9, false, "the"))
        assertFalse(binding.verifyForAcceptance(42L, 42L, "teh", 2, 1, "hello ", 8, false, "the"))
        assertFalse(binding.verifyForAcceptance(42L, 42L, "teh", 3, 0, "hello ", 9, true, "the"))
        assertFalse(binding.verifyForAcceptance(42L, 42L, "teh", 3, 0, "hello ", 9, false, "other"))

        // Empty-prefix binding (start of field) rejects when caret moves to a non-empty prefix with same word.
        val startBinding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = "teh",
            charsBeforeCursor = 3,
            charsAfterCursor = 0,
            caret = null,
            expectedBeforeSuffix = "",
            generation = 5L,
            offeredWords = listOf("the"),
        )
        assertTrue(startBinding.verifyForAcceptance(5L, 5L, "teh", 3, 0, "", null, false, "the"))
        assertFalse(startBinding.verifyForAcceptance(5L, 5L, "teh", 3, 0, "prefix ", null, false, "the"))

        // Unanchored binding (neither caret nor expectedBeforeSuffix verified) must fail closed.
        val unanchoredBinding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = "teh",
            charsBeforeCursor = 3,
            charsAfterCursor = 0,
            caret = null,
            expectedBeforeSuffix = null,
            generation = 6L,
            offeredWords = listOf("the"),
        )
        assertFalse(unanchoredBinding.verifyForAcceptance(6L, 6L, "teh", 3, 0, "hello ", 9, false, "the"))
        assertFalse(unanchoredBinding.verifyForAcceptance(6L, 6L, "teh", 3, 0, "", null, false, "the"))

        val caretOnlyBinding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = "teh",
            charsBeforeCursor = 3,
            charsAfterCursor = 0,
            caret = 9,
            expectedBeforeSuffix = null,
            generation = 7L,
            offeredWords = listOf("the"),
        )
        assertTrue(caretOnlyBinding.verifyForAcceptance(7L, 7L, "teh", 3, 0, "hello ", 9, false, "the"))
        assertFalse(caretOnlyBinding.verifyForAcceptance(7L, 7L, "teh", 3, 0, "hello ", null, false, "the"))

        // SuppressedReSuggest holds across async selection echoes at the accepted word/caret,
        // and releases on cursor move, mid-word edit, or word change.
        val suppressed = TextEditPlanner.SuppressedReSuggest(word = "tomorrow", expectedCaret = 14)
        assertTrue(suppressed.shouldSuppress("tomorrow", charsAfterCursor = 0, liveCaret = 14))
        assertTrue(suppressed.shouldSuppress("tomorrow", charsAfterCursor = 0, liveCaret = null))
        assertFalse(suppressed.shouldSuppress("tomorrow", charsAfterCursor = 0, liveCaret = 40))
        assertFalse(suppressed.shouldSuppress("tomorrow", charsAfterCursor = 2, liveCaret = 12))
        assertFalse(suppressed.shouldSuppress("today", charsAfterCursor = 0, liveCaret = 14))
    }

    @Test
    fun afterInsertedPolicyAppendsSequentialVoiceChunksAndEmojiInOrder() {
        val chunks = listOf(
            "First chunk. ",
            "Second chunk. ",
            "Third chunk. ",
            "Fourth chunk. ",
            "Fifth chunk. ",
            "Sixth chunk 😀 ",
            "Seventh chunk.",
        )
        var text = ""
        var caret = 0
        for (chunk in chunks) {
            val plan = TextEditPlanner.planReplacement(
                currentText = text,
                caretStart = caret,
                caretEnd = caret,
                start = caret,
                end = caret,
                expectedOriginal = "",
                replacement = chunk,
                selectionPolicy = TextEditPlanner.SelectionPolicy.AFTER_INSERTED,
            )!!
            text = plan.newText
            assertEquals(caret + chunk.length, plan.newCaretStart)
            assertEquals(caret + chunk.length, plan.newCaretEnd)
            caret = plan.newCaretEnd
        }
        assertEquals(chunks.joinToString(""), text)
        assertEquals(text.length, caret)

        // Replacing an active selection with voice also places caret after the inserted text.
        val replaceSel = TextEditPlanner.planReplacement(
            currentText = "Hello old world",
            caretStart = 6,
            caretEnd = 9,
            start = 6,
            end = 9,
            expectedOriginal = "old",
            replacement = "new 😀",
            selectionPolicy = TextEditPlanner.SelectionPolicy.AFTER_INSERTED,
        )!!
        assertEquals("Hello new 😀 world", replaceSel.newText)
        assertEquals(6 + "new 😀".length, replaceSel.newCaretStart)
        assertEquals(6 + "new 😀".length, replaceSel.newCaretEnd)

        // PRESERVE_ADJUSTED keeps caret at start of an edit starting at caret, and keeps active selection intact
        // when inserting at selection start.
        val fixAtCaretStart = TextEditPlanner.planReplacement(
            currentText = "teh fox",
            caretStart = 0,
            caretEnd = 0,
            start = 0,
            end = 3,
            expectedOriginal = "teh",
            replacement = "the",
            selectionPolicy = TextEditPlanner.SelectionPolicy.PRESERVE_ADJUSTED,
        )!!
        assertEquals(0, fixAtCaretStart.newCaretStart)
        assertEquals(0, fixAtCaretStart.newCaretEnd)

        val insertAtSelectionStart = TextEditPlanner.planReplacement(
            currentText = "hello world",
            caretStart = 6,
            caretEnd = 11,
            start = 6,
            end = 6,
            expectedOriginal = "",
            replacement = "big ",
            selectionPolicy = TextEditPlanner.SelectionPolicy.PRESERVE_ADJUSTED,
        )!!
        assertEquals("hello big world", insertAtSelectionStart.newText)
        assertEquals(10, insertAtSelectionStart.newCaretStart)
        assertEquals(15, insertAtSelectionStart.newCaretEnd)
    }

    @Test
    fun onlyAVoiceInsertLeavesTheCursorWhereTheCommitPutIt() {
        val voice = TextEditPlanner.planReplacement(
            currentText = "say ", caretStart = 4, caretEnd = 4, start = 4, end = 4, expectedOriginal = "",
            replacement = "hello ", selectionPolicy = TextEditPlanner.SelectionPolicy.AFTER_INSERTED,
        )!!
        assertTrue(voice.caretFromCommit)
        assertEquals(10, voice.newCaretStart)
        assertEquals(10, voice.newCaretEnd)
        // A fix elsewhere keeps the cursor it adjusts, which commitText does not.
        val fix = TextEditPlanner.planReplacement(
            currentText = "teh cat", caretStart = 7, caretEnd = 7, start = 0, end = 3, expectedOriginal = "teh", replacement = "the",
        )!!
        assertFalse(fix.caretFromCommit)
        assertEquals(7, fix.newCaretStart)
    }


    private fun anchorAfterFix(preCaret: Int, deletedBefore: Int, inserted: String, lastReported: Int?, inFlight: Set<Int>) =
        TextEditPlanner.postEditAnchor(
            preCaret = preCaret,
            deletedBefore = deletedBefore,
            insertedText = inserted,
            lastReportedCaret = lastReported,
            inFlight = inFlight,
            expectedPrecedingText = inserted,
            nowMs = 1000L,
            echoGraceMs = 600L,
        )!!

    @Test
    fun aReportAtTheFixsOwnEarlierCaretKeepsItsAnchorButCannotRunTheRevert() {
        // "the teh|" with teh -> the gives "the the|" (caret 7). A report at 4 (after the deletion)
        // may be the fix's own echo, so the anchor stays; but a move to "the |the" reports the same
        // caret, and with no live read the revert must not turn the first "the" into "teh".
        val anchor = anchorAfterFix(preCaret = 7, deletedBefore = 3, inserted = "the", lastReported = 7, inFlight = emptySet())
        val after = anchor.onSelectionUpdate(4, 4, nowMs = 1100L)
        assertNotNull(after)
        assertFalse(after!!.settled)
        assertFalse(after.verifyAtExecution(liveCaret = 4, textBeforeCursor = "the ", nowMs = 1200L))
        assertTrue(after.verifyAtExecution(liveCaret = 7, textBeforeCursor = "the the", nowMs = 1200L))
    }

    @Test
    fun aReportAtAnErasedLettersCaretKeepsTheAnchorButCannotRunTheRevert() {
        // "teh| the": four letters typed and erased before any report leave 4..7 in flight; then
        // teh -> the (caret 3). A move to "the the|" reports 7, the same caret as a late echo.
        val anchor = anchorAfterFix(preCaret = 3, deletedBefore = 3, inserted = "the", lastReported = 3, inFlight = setOf(4, 5, 6, 7))
        val after = anchor.onSelectionUpdate(7, 7, nowMs = 1100L)
        assertNotNull(after)
        assertFalse(after!!.verifyAtExecution(liveCaret = 7, textBeforeCursor = "the the", nowMs = 1200L))
    }

    @Test
    fun theRevertRunsBeforeAnyReportOnlyAtTheFixsCaret() {
        // Before the editor reports the fix, only a read at its caret lets the revert run; the
        // caret before the fix or its deletion point proves nothing about where the caret is now.
        val anchor = anchorAfterFix(preCaret = 7, deletedBefore = 3, inserted = "the", lastReported = 7, inFlight = emptySet())
        assertTrue(anchor.verifyAtExecution(liveCaret = 7, textBeforeCursor = "the the", nowMs = 1050L))
        assertFalse(anchor.verifyAtExecution(liveCaret = 4, textBeforeCursor = "the ", nowMs = 1050L))
        assertFalse(anchor.verifyAtExecution(liveCaret = null, textBeforeCursor = "the the", nowMs = 1050L))
    }

    @Test
    fun anEditWhoseCaretIsUnknownGetsNoAnchor() {
        // With no caret to check, a revert could match "the " at another copy of the word.
        assertNull(
            TextEditPlanner.postEditAnchor(
                preCaret = null,
                deletedBefore = 3,
                insertedText = "the",
                lastReportedCaret = 3,
                inFlight = emptySet(),
                expectedPrecedingText = "the",
                nowMs = 1000L,
                echoGraceMs = 600L,
            ),
        )
    }

    @Test
    fun anAnchorStartsFromAReadOrTrackedCaretNeverFromTheLastReportAlone() {
        // "the|" reported at 3, then the keyboard pastes " teh" while it does not know the field: the
        // caret is 7 but nothing reported it, so a correction at Space has no caret to anchor to.
        assertNull(TextEditPlanner.anchorStartCaret(readCaret = null, typingSynced = false, trackedCaret = -1))
        assertNull(TextEditPlanner.anchorStartCaret(readCaret = null, typingSynced = false, trackedCaret = 3))
        assertEquals(7, TextEditPlanner.anchorStartCaret(readCaret = 7, typingSynced = false, trackedCaret = -1))
        assertEquals(7, TextEditPlanner.anchorStartCaret(readCaret = null, typingSynced = true, trackedCaret = 7))
        assertEquals(8, TextEditPlanner.anchorStartCaret(readCaret = 8, typingSynced = true, trackedCaret = 7))
    }

    @Test
    fun aReadWithNoCaretSyncsOnlyToATrackedCaret() {
        assertEquals(9, TextEditPlanner.syncCaret(readCaret = 9, trackedCaret = 3))
        assertEquals(9, TextEditPlanner.syncCaret(readCaret = 9, trackedCaret = -1))
        assertEquals(3, TextEditPlanner.syncCaret(readCaret = null, trackedCaret = 3))
        assertNull(TextEditPlanner.syncCaret(readCaret = null, trackedCaret = -1))
    }

    @Test
    fun anUntrackedInsertThenARefreshWithNoCaretLeavesTheNextCorrectionWithoutAnAnchor() {
        // "the|" reported at 3; the keyboard inserts " teh" without tracking it (tracked caret lost)
        // and no report comes. A refresh reads "the teh" with no absolute caret: typing stays unsynced
        // rather than taking 3, so Space's correction of "teh" has no caret to anchor to, and a later
        // reported move to "the |the " cannot settle an anchor at a wrong caret.
        val tracked = -1
        val synced = TextEditPlanner.syncCaret(readCaret = null, trackedCaret = tracked) != null
        assertFalse(synced)
        val start = TextEditPlanner.anchorStartCaret(readCaret = null, typingSynced = synced, trackedCaret = tracked)
        assertNull(start)
        assertNull(
            TextEditPlanner.postEditAnchor(
                preCaret = start,
                deletedBefore = 3,
                insertedText = "the",
                lastReportedCaret = 3,
                inFlight = emptySet(),
                expectedPrecedingText = "the",
                nowMs = 1000L,
                echoGraceMs = 600L,
            ),
        )
    }
}
