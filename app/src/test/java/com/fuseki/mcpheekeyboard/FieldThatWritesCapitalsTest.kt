package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementExpectation
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An app may show every letter it gets as a capital. The word there is still the one the keyboard typed or put in. */
class FieldThatWritesCapitalsTest {

    private fun atCaret(textBefore: String, deleted: String = "", inserted: String = "") =
        ReplacementExpectation.atCaret(textBefore, isFieldStart = true, deleted = deleted, inserted = inserted)

    private fun shown(readBefore: String, expect: ReplacementExpectation) = TextEditPlanner.classifyReplacementReadback(
        deletedOk = true, committedOk = true, readBefore = readBefore, readAfter = null, caretAfter = null, expect = expect,
    )

    @Test
    fun aWordShownInCapitalsWasPutIn() {
        val swipe = atCaret("WE GO TO", inserted = " work")
        assertEquals(ReplacementOutcome.APPLIED, shown("WE GO TO WORK", swipe))
        assertEquals("a part of it", ReplacementOutcome.MISMATCH, shown("WE GO TO WO", swipe))
        assertEquals("nothing went in", ReplacementOutcome.NO_OP, shown("WE GO TO", swipe))
        val correction = ReplacementExpectation(
            precedingText = null, deletedBefore = "teh", deletedAfter = "", inserted = "the ",
            followingText = null, followingIsFieldEnd = false, caretBefore = null,
        )
        assertEquals(ReplacementOutcome.APPLIED, shown(" THE ", correction))
        assertEquals("the typed word stands", ReplacementOutcome.NO_OP, shown(" TEH", correction))
        assertEquals("the deletion was ignored", ReplacementOutcome.MISMATCH, shown(" TEHTHE ", correction))
    }

    /** Where an edit changes nothing but capitals, they are what tells whether it landed. */
    @Test
    fun anEditOfCapitalsAloneIsStillJudgedByThem() {
        val capitals = atCaret("spacex", deleted = "spacex", inserted = "SpaceX")
        assertEquals(ReplacementOutcome.APPLIED, shown("SpaceX", capitals))
        assertEquals(ReplacementOutcome.NO_OP, shown("spacex", capitals))
        assertEquals("shows neither, and proves neither", ReplacementOutcome.AMBIGUOUS, shown("SPACEX", capitals))
    }

    @Test
    fun aPlannedEditIsSeenAndCanBeUndone() {
        val plan = TextEditPlanner.planReplacement("SEE TEH CAT", 11, 11, start = 4, end = 7, expectedOriginal = "teh", replacement = "the")!!
        fun seen(text: String) = TextEditPlanner.classifyPlannedReadback(committedOk = true, plan = plan, readText = text, readOffset = 0)
        assertEquals(ReplacementOutcome.APPLIED, seen("SEE THE CAT"))
        assertEquals(ReplacementOutcome.NO_OP, seen("SEE TEH CAT"))
        assertEquals("the selection was ignored", ReplacementOutcome.MISMATCH, seen("SEE TEH CATTHE"))
        assertEquals("SEE TEH CAT", TextEditPlanner.planUndo("SEE THE CAT", plan.undoRecord)?.newText)
        assertNull("changed since", TextEditPlanner.planUndo("SEE THE CATS", plan.undoRecord))
    }

    @Test
    fun dictatedWordsShownInCapitalsWerePutIn() {
        fun read(text: String) = TextEditPlanner.buildVoiceTargetFromExtracted(text, 0, text.length, text.length)!!
        val pre = read("WE GO ")
        assertEquals(ReplacementOutcome.APPLIED, TextEditPlanner.judgeVoiceInsert(pre, "to work", read("WE GO TO WORK")))
        assertEquals(ReplacementOutcome.MISMATCH, TextEditPlanner.judgeVoiceInsert(pre, "to work", read("WE GO TO WO")))
        assertNotNull(TextEditPlanner.voiceInsertUndo(pre, "to work", read("WE GO TO WORK")))
    }

    @Test
    fun theWordTypedIsTheOneInTheField() {
        assertTrue(TypingShadow.matchesLiveText("teh", " TEH", "", PersonalFormIndex.EMPTY))
        assertFalse(TypingShadow.matchesLiveText("teh", " THE", "", PersonalFormIndex.EMPTY))
        val typed = TapStreamBuffer().apply { "teh".forEach { recordChar(it, SwipePoint(1f, 1f)) } }
        assertEquals(listOf(true, true, true), typed.pressesOf("TEH").map { it.typed })
        assertEquals("the letters are those in the field", "TEH", typed.pressesOf("TEH").joinToString("") { it.ch.toString() })
        typed.resumeWord("TEH")
        assertEquals("the touches stay known", 3, typed.pressesOf("TEH").count { it.point != null })
    }

    @Test
    fun aChipAndAnUndoFindTheirWord() {
        val binding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = "teh", charsBeforeCursor = 3, charsAfterCursor = 0, caret = 7,
            expectedBeforeSuffix = "see ", generation = 5, offeredWords = listOf("the"),
        )
        fun accepts(liveWord: String, before: String) = binding.verifyForAcceptance(
            clickedGeneration = 5, currentGeneration = 5, liveWord = liveWord, liveCharsBeforeCursor = 3, liveCharsAfterCursor = 0,
            liveBeforePrefix = before, liveCaret = 7, liveHasSelection = false, candidateWord = "the",
        )
        assertTrue(accepts("TEH", "SEE "))
        assertFalse(accepts("THE", "SEE "))
        assertFalse(accepts("TEH", "SAW "))
        val correction = TextEditPlanner.postEditAnchor(
            preCaret = 7, deletedBefore = 3, insertedText = "the ", lastReportedCaret = 7, inFlight = emptySet(),
            expectedPrecedingText = "the ", nowMs = 0L, echoGraceMs = 600L,
        )!!
        assertTrue(correction.verifyAtExecution(liveCaret = 8, textBeforeCursor = "SEE THE ", nowMs = 10L))
        assertFalse(correction.verifyAtExecution(liveCaret = 8, textBeforeCursor = "SEE TOE ", nowMs = 10L))
        assertEquals("SEE ", TextEditPlanner.revertPrecedingText("SEE THE ", "the ", "teh"))
        assertTrue(TextEditPlanner.SuppressedReSuggest("the").shouldSuppress("THE", charsAfterCursor = 0, liveCaret = null))
    }

    @Test
    fun aSwipedWordKeepsItsOtherReadings() {
        assertEquals(4..6, TextEditPlanner.spanBeforeCaret("SEE THE", 7, 7, "the"))
        assertEquals(4..6, TextEditPlanner.spanBeforeCaret("see the cat", 7, 7, "the"))
        assertNull("another word", TextEditPlanner.spanBeforeCaret("SEE TOE", 7, 7, "the"))
        assertNull("a selection", TextEditPlanner.spanBeforeCaret("SEE THE", 4, 7, "the"))
        assertNull("longer than the text", TextEditPlanner.spanBeforeCaret("HE", 2, 2, "the"))
        // The other reading replaces it, and Backspace takes it away, as the field shows it.
        assertNotNull(TextEditPlanner.planReplacement("SEE THE", 7, 7, start = 4, end = 7, expectedOriginal = "the", replacement = "tie"))
        assertNull(TextEditPlanner.planReplacement("SEE TOE", 7, 7, start = 4, end = 7, expectedOriginal = "the", replacement = "tie"))
        val swipe = ServiceSource.function("onSwipeGesture")
        assertTrue("TextEditPlanner.spanBeforeCaret(" in swipe)
        assertTrue("textBefore.endsWith(swiped, ignoreCase = true)" in ServiceSource.function("handleDelete"))
        assertTrue("before.equals(state.committedWord, ignoreCase = true)" in ServiceSource.function("onSwipeAlternativeClicked"))
    }
}
