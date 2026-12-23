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

    private fun surrounding(text: String, caret: Int, offset: Int = 0, beforeChars: Int = TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS) =
        TextEditPlanner.buildVoiceTargetFromSurrounding(text, offset, caret, caret, beforeChars = beforeChars)!!

    private fun extracted(text: String, start: Int, end: Int = start, partial: Boolean = false) =
        TextEditPlanner.buildVoiceTargetFromExtracted(text, 0, start, end, isPartialWindow = partial)!!

    private fun judge(
        pre: TextEditPlanner.VoiceTargetSnapshot,
        inserted: String,
        post: TextEditPlanner.VoiceTargetSnapshot?,
    ) = TextEditPlanner.classifyVoiceInsert(pre, inserted, post)

    @Test
    fun commitTextPathConfirmsOnlyACursorMovedOverTheWords() {
        val pre = surrounding("Say hello ", 10)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, "hello ", surrounding("Say hello hello ", 16)))
        // Ignored, though the field already ends with the words: not deleted, and not called safe either,
        // since a bounded read cannot see the whole field.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", surrounding("Say hello ", 10)))
        // Rewritten by the editor (smart quotes): kept, marked.
        val start = surrounding("", 0)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(start, "Don't ", surrounding("Don’t ", 6)))
    }

    @Test
    fun anInsertedDuplicateWithTheCursorLeftInPlaceIsNotCalledUntouched() {
        val text = "Hello world. Hello world. "
        val pre = surrounding(text, 0)
        val doubled = text + text
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, text, surrounding(doubled, 0)))
    }

    @Test
    fun extractedPathConfirmsOnlyACursorTheWordsMoved() {
        // Replacing a selection mid-text.
        val sel = extracted("one two three", 4, 7)
        assertEquals(VoiceInsertReadback.INSERTED, judge(sel, "2", extracted("one 2 three", 5)))
        // Ignored with the selection still in place: the window reads as before.
        val cat = extracted("Cat ", 0, 4)
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(cat, "Dog ", extracted("Cat ", 0, 4)))
        // A cursor at the words' end over text that is not the words.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(cat, "Dog ", extracted("Cat ", 4)))
        val mid = extracted("abc defgh ijk", 4)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(mid, "xy ", extracted("abc defgh ijk", 7)))
        // Words inserted in front of the same words read as a cursor moved over the old ones: kept.
        val text = "Hello world. Hello world. "
        val doubled = text + text
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, extracted(doubled, 0)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(text, 0), text, extracted(doubled, text.length)))
        // Rewritten, shortened, or read only through the bounded fallback afterwards.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("", 0), "Don't ", extracted("Don’t ", 6)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted("ab", 2), " hello ", extracted("ab he", 5)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted("ab", 2), " hello ", surrounding("ab hello ", 9)))
    }

    @Test
    fun aWindowThatEndsBeforeTheFieldDoesIsJudgedByTheCursor() {
        // The editor returns text only through the caret: the field holds `say hello `, the window `say `.
        val window = extracted("say ", 4)
        // The insert is ignored: the cursor stays where the selection put it, whatever a later read
        // shows, also when the cursor had moved to 7 before the insert.
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(window, "hello ", extracted("say ", 4)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(window, "hello ", extracted("say hello ", 4)))
        // A read again ending at the cursor shows the words: they arrived, at the field's end or in
        // front of the same words.
        assertEquals(VoiceInsertReadback.INSERTED, judge(window, "hello ", extracted("say hello ", 10)))
    }

    @Test
    fun aLongNoteIsConfirmedAndAShorterReplacementMatchingTheOldTextIsKept() {
        val note = "abc defgh " + "z".repeat(300)
        val pre = extracted(note, 4)
        val inserted = "xy "
        val field = note.substring(0, 4) + inserted + note.substring(4)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, inserted, extracted(field, 7)))
        // `hello hello ` selected and replaced with `hello `: the result matches the start of the old
        // text, and a read ending sooner may be a short read, so the draft is kept.
        val sel = extracted("say hello hello ", 4, 16)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(sel, "hello ", extracted("say hello ", 10)))
        assertEquals(VoiceInsertReadback.WINDOW_UNCHANGED, judge(sel, "hello ", extracted("say hello hello ", 4, 16)))
    }

    @Test
    fun anUnreadableOrCappedReadIsUnconfirmed() {
        val pre = surrounding("ab", 2)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, " hello ", null))
        // The host returns `llo ` of the requested text before the cursor: the words are not all shown.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, " hello ", surrounding("llo ", 4, offset = 5)))
    }

    @Test
    fun aReadCappedInsideTheTextBeforeStillConfirms() {
        val prefix = "x".repeat(40) + " and then "
        val pre = surrounding(prefix, prefix.length)
        val inserted = "more words "
        val field = prefix + inserted
        // The host returns the words and five characters before them, less than was asked for.
        val cut = field.takeLast(inserted.length + 5)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, inserted, surrounding(cut, cut.length, offset = field.length - cut.length)))
        // But not when the text before the insertion point changed.
        val changed = "y".repeat(40) + " and them " + inserted
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, inserted, surrounding(changed, changed.length)))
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
            assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", post))
        }
        // The editor returns only `hello ` after the moved cursor: a short read, not a change.
        val cut = surrounding("say hello hello ", 10)
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 4), "hello ", cut))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(surrounding(field, 4), "hello ", cut))
        // A real insert there reads the same, so it is kept too.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 4), "hello ", extracted(grown, 10)))
        // Different words, or the same words in front of other text, show the change.
        val other = "say goodbye " + "hello ".repeat(5)
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted(field, 4), "goodbye ", extracted(other, 12)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(surrounding(field, 4), "goodbye ", surrounding(other, 12)))
        val note = "say there"
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted(note, 4), "hello ", extracted("say hello there", 10)))
    }


    @Test
    fun aCutShortReadAfterAMovedCursorIsNotAChange() {
        val field = "say " + "hello ".repeat(5)
        // The editor keeps the text, moves the cursor over `hello ` and returns only `hell` after it,
        // from a bounded read or a partial extracted window.
        for (pre in listOf(surrounding(field, 4), extracted(field, 4))) {
            for (post in listOf(surrounding("say hello hell", 10), extracted("say hello hell", 10, partial = true))) {
                assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", post))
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
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, "hello ", extracted(grown, 10)))
        // Unchanged with the cursor moved: the whole window reads as before.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", extracted(field, 10)))
        // A bounded read after the insert shows only the snippet, which matches the old text.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", surrounding(grown, 10)))
    }

    @Test
    fun aDifferenceOnlyOneReadReachesDoesNotConfirm() {
        val field = "say " + "hello ".repeat(4) + "world"
        val pre = extracted(field, 4)
        // Ignored, the cursor moved over `hello `, and `world` changed to `earth` further on.
        val distant = "say " + "hello ".repeat(4) + "earth"
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", extracted(distant, 10)))
        // Inserted, with the same change further on: the field does not read as the insert makes it.
        val both = "say " + "hello ".repeat(5) + "earth"
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, "hello ", extracted(both, 10)))
    }

    @Test
    fun theWordsMustShowInTheSameReadAsTheCursor() {
        // `Old ` selected and replaced by `New `; the editor drops it and collapses the selection to
        // where the words would end. The field ends with `New `, but before the cursor it reads `Old `.
        val field = "Old tail. New "
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 0, 4), "New ", extracted(field, 4)))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(extracted(field, 0, 4), "New ", surrounding(field, 4)))
        assertEquals(VoiceInsertReadback.INSERTED, judge(extracted(field, 0, 4), "New ", extracted("New tail. New ", 4)))
    }

    @Test
    fun aLongDictationIsCheckedFromAReadThatCoversIt() {
        val field = "Notes: "
        val inserted = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
        val grown = field + inserted
        val pre = surrounding(field, field.length)
        val asRead = surrounding(grown, grown.length, beforeChars = inserted.length + TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS)
        assertEquals(VoiceInsertReadback.INSERTED, judge(pre, inserted, asRead))
        // A read reaching back less far than the words cannot show them.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(pre, inserted, surrounding(grown, grown.length)))
    }

    @Test
    fun aReadStartingInsideTheWordsCannotShowThem() {
        // ` hello ` inserted after `ab`; the editor's extracted window starts at `llo `.
        val cropped = TextEditPlanner.buildVoiceTargetFromExtracted("llo ", startOffset = 5, selectionStart = 4, selectionEnd = 4)!!
        assertEquals(false, TextEditPlanner.voiceReadReachesBack(cropped, 2))
        assertEquals(VoiceInsertReadback.UNCONFIRMED, judge(surrounding("ab", 2), " hello ", cropped))
        // The bounded read asked to reach back over the words shows them and confirms.
        val asked = surrounding("ab hello ", 9, beforeChars = " hello ".length + TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS)
        assertEquals(true, TextEditPlanner.voiceReadReachesBack(asked, 2))
        assertEquals(VoiceInsertReadback.INSERTED, judge(surrounding("ab", 2), " hello ", asked))
        // A window from the field's start, or one whose cursor did not move, reaches back.
        assertEquals(true, TextEditPlanner.voiceReadReachesBack(extracted("ab hello ", 9), 2))
        assertEquals(true, TextEditPlanner.voiceReadReachesBack(TextEditPlanner.buildVoiceTargetFromExtracted("b", 1, 1, 1)!!, 2))
    }
}
