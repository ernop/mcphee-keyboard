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

    private fun extracted(text: String, start: Int, end: Int = start, partial: Boolean = false) =
        TextEditPlanner.buildVoiceTargetFromExtracted(text, 0, start, end, isPartialWindow = partial)!!

    /** What `getTextBeforeCursor(inserted.length + pre.beforeSnippet.length)` returns from [field] at [caret]. */
    private fun before(field: String, caret: Int, pre: TextEditPlanner.VoiceTargetSnapshot, inserted: String): String {
        val n = inserted.length + pre.beforeSnippet.length
        return field.substring((caret - n).coerceAtLeast(0), caret)
    }

    /** [field] is the field after the insert. */
    private fun judge(
        pre: TextEditPlanner.VoiceTargetSnapshot,
        inserted: String,
        field: String,
        post: TextEditPlanner.VoiceTargetSnapshot,
    ) = TextEditPlanner.classifyVoiceInsert(pre, inserted, post, before(field, post.selStart, pre, inserted))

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
    fun extractedPathConfirmsOnlyACursorTheWordsMoved() {
        // Replacing a selection mid-text.
        val sel = extracted("one two three", 4, 7)
        assertEquals(VoiceInsertReadback.INSERTED, judge(sel, "2", "one 2 three", extracted("one 2 three", 5)))
        // Ignored with the selection still in place: the window reads as before.
        val cat = extracted("Cat ", 0, 4)
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(cat, "Dog ", "Cat ", extracted("Cat ", 0, 4)))
        // A cursor at the words' end over text that is not the words.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(cat, "Dog ", "Cat ", extracted("Cat ", 4)))
        val mid = extracted("abc defgh ijk", 4)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(mid, "xy ", "abc defgh ijk", extracted("abc defgh ijk", 7)))
        // Words inserted in front of the same words read as a cursor moved over the old ones: kept.
        val text = "Hello world. Hello world. "
        val doubled = text + text
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, doubled, extracted(doubled, 0)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, doubled, extracted(doubled, text.length)))
        // Rewritten, shortened, or read only through the bounded fallback afterwards.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("", 0), "Don't ", "Don’t ", extracted("Don’t ", 6)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("ab", 2), " hello ", "ab he", extracted("ab he", 5)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted("ab", 2), " hello ", "ab hello ", surrounding("ab hello ", 9)))
    }

    @Test
    fun aWindowThatEndsBeforeTheFieldDoesIsJudgedByTheCursor() {
        // The editor returns text only through the caret: the field holds `say hello `, the window `say `.
        val window = extracted("say ", 4)
        // The insert is ignored: the cursor stays where the selection put it, whatever a later read
        // shows, also when the cursor had moved to 7 before the insert.
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(window, "hello ", "say hello ", extracted("say ", 4)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(window, "hello ", "say hello ", extracted("say hello ", 4)))
        // The words arrived, at the field's end or in front of the same words.
        assertEquals(VoiceInsertReadback.INSERTED, judge(window, "hello ", "say hello ", extracted("say hello ", 10)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(window, "hello ", "say hello hello ", extracted("say hello ", 10)))
    }

    @Test
    fun aLongNoteIsConfirmedAndAShorterReplacementMatchingTheOldTextIsKept() {
        val note = "abc defgh " + "z".repeat(300)
        val pre = extracted(note, 4)
        val inserted = "xy "
        val field = note.substring(0, 4) + inserted + note.substring(4)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, inserted, field, extracted(field, 7)))
        // `hello hello ` selected and replaced with `hello `: the result matches the start of the old
        // text, and a read ending sooner may be a short read, so the draft is kept.
        val sel = extracted("say hello hello ", 4, 16)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(sel, "hello ", "say hello ", extracted("say hello ", 10)))
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(sel, "hello ", "say hello hello ", extracted("say hello hello ", 4, 16)))
    }

    @Test
    fun anUnreadableOrCappedReadIsUnconfirmed() {
        val pre = surrounding("ab", 2)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", null, "ab hello "))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", surrounding("ab hello ", 9), null))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, " hello ", surrounding("ab hello ", 9), "llo "))
    }

    @Test
    fun aReadCappedInsideTheTextBeforeStillConfirms() {
        val prefix = "x".repeat(40) + " and then "
        val pre = surrounding(prefix, prefix.length)
        val inserted = "more words "
        val field = prefix + inserted
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(field, field.length), field.takeLast(inserted.length + 5)),
        )
        // But not when the text before the insertion point changed.
        val changed = "y".repeat(40) + " and them " + inserted
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, inserted, changed, surrounding(changed, changed.length)))
    }

    @Test
    fun aCursorMovedOverRepeatedWordsWithoutTheTextChangingIsNotAnInsert() {
        val field = "say " + "hello ".repeat(5)
        val grown = "say " + "hello ".repeat(6)
        // The editor keeps the text and reports the cursor 6 further on: every read near the cursor
        // matches an insert of `hello `, but the field reads as before from the insertion point on.
        for ((pre, post) in listOf(
            extracted(field, 4) to extracted(field, 10),
            surrounding(field, 4) to surrounding(field, 10),
        )) {
            assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", field, post))
        }
        // The editor returns only `hello ` after the moved cursor: a short read, not a change.
        val cut = surrounding("say hello hello ", 10)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 4), "hello ", field, cut))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(surrounding(field, 4), "hello ", field, cut))
        // A real insert there reads the same, so it is kept too.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 4), "hello ", grown, extracted(grown, 10)))
        // Different words, or the same words in front of other text, show the change.
        val other = "say goodbye " + "hello ".repeat(5)
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted(field, 4), "goodbye ", other, extracted(other, 12)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(surrounding(field, 4), "goodbye ", other, surrounding(other, 12)))
        val note = "say there"
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted(note, 4), "hello ", "say hello there", extracted("say hello there", 10)))
    }


    @Test
    fun aCutShortReadAfterAMovedCursorIsNotAChange() {
        val field = "say " + "hello ".repeat(5)
        // The editor keeps the text, moves the cursor over `hello ` and returns only `hell` after it,
        // from a bounded read or a partial extracted window.
        for (pre in listOf(surrounding(field, 4), extracted(field, 4))) {
            for (post in listOf(surrounding("say hello hell", 10), extracted("say hello hell", 10, partial = true))) {
                assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", field, post))
            }
        }
    }

    @Test
    fun anExtractedReadShowsAChangePastTheSnippet() {
        // The old text repeats the words for longer than the 16-character snippet after the cursor,
        // then differs: only the whole extracted window shows the field grew.
        val field = "say " + "hello ".repeat(4) + "world"
        val grown = "say " + "hello ".repeat(5) + "world"
        val pre = extracted(field, 4)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, "hello ", grown, extracted(grown, 10)))
        // Unchanged with the cursor moved: the whole window reads as before.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", field, extracted(field, 10)))
        // A bounded read after the insert shows only the snippet, which matches the old text.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", grown, surrounding(grown, 10)))
    }

}
