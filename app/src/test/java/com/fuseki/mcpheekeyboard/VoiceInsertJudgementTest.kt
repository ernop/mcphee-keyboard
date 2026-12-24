package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.VoiceTargetSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One read after a voice insert decides: only a field that reads exactly as before keeps the draft on the deck. */
class VoiceInsertJudgementTest {

    private fun extracted(text: String, start: Int, end: Int = start, offset: Int = 0) =
        TextEditPlanner.buildVoiceTargetFromExtracted(text, offset, start, end)!!

    private fun surrounding(text: String, caret: Int, offset: Int = 0) =
        TextEditPlanner.buildVoiceTargetFromSurrounding(text, offset, caret, caret)!!

    private fun judge(pre: VoiceTargetSnapshot, inserted: String, post: VoiceTargetSnapshot?) =
        TextEditPlanner.judgeVoiceInsert(pre, inserted, post)

    @Test
    fun anInsertIntoAnEmptyWebBoxIsAppliedWhateverLineBreakTheBoxReports() {
        // An empty web box reads as nothing or as a lone line break, and may gain or lose one with the
        // first words; the space after them can become a no-break space or go.
        val empty = listOf("", "\n")
        val filled = listOf("Hello there. ", "Hello there. \n", "Hello there.", "Hello there.\n", "Hello there.\u00a0", "Hello there.\u00a0\n")
        for (before in empty) for (after in filled) {
            val caret = after.trimEnd('\n').length
            assertEquals("extracted $before -> $after", ReplacementOutcome.APPLIED, judge(extracted(before, 0), "Hello there. ", extracted(after, caret)))
            assertEquals("surrounding $before -> $after", ReplacementOutcome.APPLIED, judge(surrounding(before, 0), "Hello there. ", surrounding(after, caret)))
        }
    }

    @Test
    fun onlyAFieldThatReadsExactlyAsBeforeKeepsTheDraft() {
        val unchanged = listOf(
            extracted("", 0) to extracted("", 0),
            extracted("\n", 0) to extracted("\n", 0),
            extracted("Say hello ", 10) to extracted("Say hello ", 10),
            extracted("one two three", 4, 7) to extracted("one two three", 4, 7),
            surrounding("Say hello ", 10) to surrounding("Say hello ", 10),
        )
        for ((pre, post) in unchanged) assertEquals("$pre", ReplacementOutcome.NO_OP, judge(pre, "hello ", post))

        // The same words said twice are inserted twice.
        assertEquals(ReplacementOutcome.APPLIED, judge(extracted("Say hello ", 10), "hello ", extracted("Say hello hello ", 16)))
        assertEquals(ReplacementOutcome.APPLIED, judge(surrounding("Say hello ", 10), "hello ", surrounding("Say hello hello ", 16)))
        // So are words that stand after the cursor already.
        val repeated = "hello ".repeat(5)
        assertEquals(ReplacementOutcome.APPLIED, judge(extracted(repeated, 0), "hello ", extracted("hello $repeated", 6)))
    }

    @Test
    fun wordsAreAppliedAmidOtherTextAndOverASelection() {
        assertEquals(ReplacementOutcome.APPLIED, judge(extracted("Say to me", 4), "hello ", extracted("Say hello to me", 10)))
        assertEquals(ReplacementOutcome.APPLIED, judge(extracted("one two three", 4, 7), "2", extracted("one 2 three", 5)))
        assertEquals(ReplacementOutcome.APPLIED, judge(surrounding("line one\n", 9), "Line two. ", surrounding("line one\nLine two. ", 19)))
        // The rest of the field may change with the insert, as when an editor drops the line break at its end.
        assertEquals(ReplacementOutcome.APPLIED, judge(extracted("Say \n", 4), "hello ", extracted("Say hello ", 10)))
    }

    @Test
    fun aReadThatEndsInsideALongDictationStillShowsIt() {
        val words = (1..40).joinToString(" ") { "word$it" } + ". "
        val field = "Notes: $words"
        val post = surrounding(field, field.length)
        assertEquals("the read is shorter than the words", TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS, post.beforeSnippet.length)
        assertEquals(ReplacementOutcome.APPLIED, judge(surrounding("Notes: ", 7), words, post))
        // An editor that returns less than it was asked for.
        assertEquals(ReplacementOutcome.APPLIED, judge(surrounding("ab", 2), " hello ", surrounding("llo ", 4, offset = 5)))
    }

    @Test
    fun aFieldThatChangedOtherwiseLetsTheDraftLeaveUnverified() {
        val changed = listOf(
            // Smart quotes, a shortened insert, and words put behind the cursor.
            Triple(extracted("", 0), "Don't ", extracted("Don\u2019t ", 6)),
            Triple(extracted("ab", 2), " hello ", extracted("ab he", 5)),
            // A field that keeps only so many letters, of words that repeat: its end reads like theirs.
            Triple(extracted("", 0), "no no no no ", extracted("no no", 5)),
            Triple(surrounding("", 0), "no no no no ", surrounding("no no", 5)),
            Triple(extracted("Say ", 4), "no no no no ", extracted("Say no no", 9)),
            Triple(extracted("", 0), "hello ", extracted("hello ", 0)),
            // The cursor moved over words that stood there before.
            Triple(extracted("say hello hello ", 4), "hello ", extracted("say hello hello ", 10)),
            // Other text arrived.
            Triple(extracted("", 0), "hello ", extracted("something else", 14)),
        )
        for ((pre, inserted, post) in changed) {
            assertEquals("$post", ReplacementOutcome.MISMATCH, judge(pre, inserted, post))
        }
        assertEquals(ReplacementOutcome.UNREADABLE, judge(extracted("", 0), "hello ", null))
        assertEquals("two kinds of read cannot be compared", ReplacementOutcome.UNREADABLE, judge(extracted("", 0), "hello ", surrounding("", 0)))
    }

    private fun undone(pre: VoiceTargetSnapshot, inserted: String, post: VoiceTargetSnapshot): Triple<String, Int, Int> {
        val undo = TextEditPlanner.voiceInsertUndo(pre, inserted, post)!!
        val plan = TextEditPlanner.planUndo(post.fullText!!, undo, currentBaseOffset = post.baseOffset)!!
        return Triple(plan.newText, plan.newCaretStart, plan.newCaretEnd)
    }

    @Test
    fun undoTakesBackExactlyWhatTheInsertPutIn() {
        assertEquals(Triple("Say .", 4, 4), undone(extracted("Say .", 4), "hello", extracted("Say hello.", 9)))
        assertEquals("the selection returns", Triple("one two three", 4, 7), undone(extracted("one two three", 4, 7), "2", extracted("one 2 three", 5)))
        assertEquals("a dropped space", Triple("", 0, 0), undone(extracted("", 0), "Hello there. ", extracted("Hello there.", 12)))
        // Line breaks the web box adds or drops around the words are its own.
        assertEquals(Triple("", 0, 0), undone(extracted("\n", 0), "Hello there. ", extracted("Hello there. ", 13)))
        assertEquals(Triple("\n", 0, 0), undone(extracted("", 0), "Hello there. ", extracted("Hello there. \n", 13)))

        // Text typed since then is never overwritten.
        val undo = TextEditPlanner.voiceInsertUndo(extracted("", 0), "hello ", extracted("hello ", 6))!!
        assertNull(TextEditPlanner.planUndo("hello you", undo))
    }

    @Test
    fun undoIsOfferedOnlyWhenBothReadsShowTheWholeEdit() {
        val pre = extracted("Say ", 4)
        val post = extracted("Say hello ", 10)
        assertNotEquals(null, TextEditPlanner.voiceInsertUndo(pre, "hello ", post))
        assertNull("no read", TextEditPlanner.voiceInsertUndo(pre, "hello ", null))
        assertNull("bounded reads", TextEditPlanner.voiceInsertUndo(surrounding("Say ", 4), "hello ", surrounding("Say hello ", 10)))
        assertNull("another window", TextEditPlanner.voiceInsertUndo(pre, "hello ", extracted("Say hello ", 10, offset = 3)))
        assertNull("other words", TextEditPlanner.voiceInsertUndo(pre, "hello ", extracted("Say hullo ", 10)))
        assertNull("the text before changed", TextEditPlanner.voiceInsertUndo(pre, "hello ", extracted("say hello ", 10)))
        assertNull("the cursor went back", TextEditPlanner.voiceInsertUndo(pre, "hello ", extracted("Say hello ", 2)))
    }
}
