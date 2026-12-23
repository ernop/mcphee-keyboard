package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.VoiceInsertReadback
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The field read after a voice insert decides whether its draft is deleted (INSERTED) or kept
 * marked as possibly inserted (WINDOW_UNCHANGED, UNCONFIRMED).
 */
class VoiceInsertReadbackTest {

    private fun surrounding(text: String, caret: Int) =
        TextEditPlanner.buildVoiceTargetFromSurrounding(text, 0, caret, caret)!!

    private fun extracted(text: String, start: Int, end: Int = start) =
        TextEditPlanner.buildVoiceTargetFromExtracted(text, 0, start, end)!!

    /** What `getTextBeforeCursor(inserted.length + pre.beforeSnippet.length)` returns from [field] at [caret]. */
    private fun before(field: String, caret: Int, pre: TextEditPlanner.VoiceTargetSnapshot, inserted: String): String {
        val n = inserted.length + pre.beforeSnippet.length
        return field.substring((caret - n).coerceAtLeast(0), caret)
    }

    /**
     * What `getTextAfterCursor(voiceFollowingTextLength(pre, inserted))` returns from [preField], the
     * field before the insert, for an extracted window; null for the bounded fallback, which does not read it.
     */
    private fun following(pre: TextEditPlanner.VoiceTargetSnapshot, inserted: String, preField: String?): String? {
        if (pre.source != TextEditPlanner.VoiceTargetSource.EXTRACTED) return null
        val field = preField ?: pre.fullText!!
        return field.substring(pre.selEnd).take(TextEditPlanner.voiceFollowingTextLength(pre, inserted))
    }

    /** [field] is the field after the insert; [preField] the field before it, when the window [pre] shows less. */
    private fun judge(
        pre: TextEditPlanner.VoiceTargetSnapshot,
        inserted: String,
        field: String,
        post: TextEditPlanner.VoiceTargetSnapshot,
        preField: String? = null,
    ) = TextEditPlanner.classifyVoiceInsert(pre, inserted, post, before(field, post.selStart, pre, inserted), following(pre, inserted, preField))

    @Test
    fun commitTextPathConfirmsOnlyACursorMovedOverTheWords() {
        val pre = surrounding("Say hello ", 10)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, "hello ", "Say hello hello ", surrounding("Say hello hello ", 16)))
        // Ignored, though the field already ends with the words: not deleted, and not called safe either,
        // since a bounded read cannot see the whole field.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", "Say hello ", surrounding("Say hello ", 10)))
        // Rewritten by the editor (smart quotes): kept, marked.
        val start = surrounding("", 0)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(start, "Don't ", "Don’t ", surrounding("Don’t ", 6)))
    }

    @Test
    fun anInsertedDuplicateWithTheCursorLeftInPlaceIsNotCalledUntouched() {
        val text = "Hello world. Hello world. "
        val pre = surrounding(text, 0)
        val doubled = text + text
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, text, doubled, surrounding(doubled, 0)))
    }

    @Test
    fun extractedPathDecidesFromTheWholeText() {
        // Replacing a selection mid-text.
        val sel = extracted("one two three", 4, 7)
        assertEquals(VoiceInsertReadback.INSERTED, judge(sel, "2", "one 2 three", extracted("one 2 three", 5)))
        // Ignored: the keyboard moved the cursor past an unchanged selection of the same length.
        val cat = extracted("Cat ", 0, 4)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(cat, "Dog ", "Cat ", extracted("Cat ", 4)))
        // Ignored with the selection still in place: the window reads as before (still kept marked,
        // since a window cannot show the rest of the field).
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(cat, "Dog ", "Cat ", extracted("Cat ", 0, 4)))
        // Ignored with the cursor moved inside text that differs from the words.
        val mid = extracted("abc defgh ijk", 4)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(mid, "xy ", "abc defgh ijk", extracted("abc defgh ijk", 7)))
        // Words inserted in front of the same words: a field that went on with them would read the
        // same, and a read that stops short does not show where the field ends, so the draft is kept.
        val text = "Hello world. Hello world. "
        val doubled = text + text
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, doubled, extracted(doubled, 0)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, doubled, extracted(doubled, text.length)))
        // Rewritten, shortened, or read only through the bounded fallback: kept, marked.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("", 0), "Don't ", "Don’t ", extracted("Don’t ", 6)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("ab", 2), " hello ", "ab he", extracted("ab he", 5)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("ab", 2), " hello ", "ab hello ", surrounding("ab hello ", 9)))
    }

    @Test
    fun anUnreadableOrCappedReadIsUnconfirmed() {
        val pre = surrounding("ab", 2)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", null, "ab hello ", null))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", surrounding("ab hello ", 9), null, null))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", surrounding("ab hello ", 9), "llo ", null))
    }

    @Test
    fun aReadCappedInsideTheTextBeforeStillConfirms() {
        val prefix = "x".repeat(40) + " and then "
        val pre = surrounding(prefix, prefix.length)
        val inserted = "more words "
        val field = prefix + inserted
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(field, field.length), field.takeLast(inserted.length + 5), null),
        )
        // But not when the text before the insertion point changed.
        val changed = "y".repeat(40) + " and them " + inserted
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, inserted, changed, surrounding(changed, changed.length)))
    }

    @Test
    fun aWindowThatEndedBeforeTheFieldDidCannotConfirmAnInsert() {
        // The editor returns text only through the caret: the field holds `say hello `, the window `say `.
        val window = extracted("say ", 4)
        // The insert is ignored, and the planned replacement's caret move shows the old `hello `.
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            judge(window, "hello ", "say hello ", extracted("say hello ", 10), preField = "say hello "),
        )
        // Nothing followed the caret: the same read is the words arriving.
        assertEquals(VoiceInsertReadback.INSERTED, judge(window, "hello ", "say hello ", extracted("say hello ", 10), preField = "say "))
        // The words arrived in front of the same words: the read cannot tell, so the draft is kept.
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            judge(window, "hello ", "say hello hello ", extracted("say hello ", 10), preField = "say hello "),
        )
        // No read of what follows, or one that disagrees with the window: kept.
        val pre = extracted("say ", 4)
        val post = extracted("say hello ", 10)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, "hello ", post, "say hello ", null))
        val mid = extracted("say now", 4)
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            TextEditPlanner.classifyVoiceInsert(mid, "hello ", extracted("say hello now", 10), "say hello ", "later"),
        )
    }


    @Test
    fun aShortReadOfWhatFollowsLeavesTheRestUnknownAndAVisibleDifferenceConfirms() {
        val window = extracted("say ", 4)
        val post = extracted("say hello ", 10)
        // The field holds `say hello ` and the editor returns only `hel` of the six characters asked
        // for: that is not the field's end, so an ignored insert is not taken for the words arriving.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(window, "hello ", post, "say hello ", "hel"))
        // Nothing after the selection in the window or the read: the field ended, and the words arrived.
        assertEquals(VoiceInsertReadback.INSERTED, TextEditPlanner.classifyVoiceInsert(window, "hello ", post, "say hello ", ""))
        // A long note whose read after the cursor is capped: the insert shows in text already seen,
        // which an unchanged field would not read as, so it is confirmed.
        val note = "abc defgh " + "z".repeat(300)
        val pre = extracted(note, 4)
        val inserted = "xy "
        val field = note.substring(0, 4) + inserted + note.substring(4)
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, extracted(field, 7), "abc xy ", note.substring(4, 20)),
        )
    }

}
