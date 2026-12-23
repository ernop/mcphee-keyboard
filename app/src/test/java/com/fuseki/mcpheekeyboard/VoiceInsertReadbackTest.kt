package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.VoiceInsertReadback
import org.junit.Assert.assertEquals
import org.junit.Test

/** The field read after a voice insert decides whether its draft is deleted, kept, or marked unconfirmed. */
class VoiceInsertReadbackTest {

    private fun surrounding(text: String, caret: Int, offset: Int = 0) =
        TextEditPlanner.buildVoiceTargetFromSurrounding(text, offset, caret, caret)!!

    private fun extracted(text: String, start: Int, end: Int = start) =
        TextEditPlanner.buildVoiceTargetFromExtracted(text, 0, start, end)!!

    /** What `getTextBeforeCursor(inserted.length + pre.beforeSnippet.length)` returns from [field] at [caret]. */
    private fun before(field: String, caret: Int, pre: TextEditPlanner.VoiceTargetSnapshot, inserted: String): String {
        val n = inserted.length + pre.beforeSnippet.length
        return field.substring((caret - n).coerceAtLeast(0), caret)
    }

    @Test
    fun anIgnoredInsertIsNotTakenForTheWordsTheFieldAlreadyEndsWith() {
        val pre = surrounding("Say hello ", 10)
        val inserted = "hello "
        val result = TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding("Say hello ", 10), before("Say hello ", 10, pre, inserted))
        assertEquals(VoiceInsertReadback.NOT_APPLIED, result)
    }

    @Test
    fun anExactInsertIsConfirmed() {
        val pre = surrounding("Say hello ", 10)
        val inserted = "hello "
        val field = "Say hello hello "
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(field, 16), before(field, 16, pre, inserted)),
        )
        // Mid-text, through the extracted path that replaces a selection.
        val sel = extracted("one two three", 4, 7)
        val field2 = "one 2 three"
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(sel, "2", extracted(field2, 5), before(field2, 5, sel, "2")),
        )
    }

    @Test
    fun anEditorRewritingCharactersInPlaceStillCountsAsInserted() {
        val pre = surrounding("", 0)
        val inserted = "Don't "
        val field = "Don’t "
        assertEquals(
            VoiceInsertReadback.INSERTED_CHANGED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(field, 6), before(field, 6, pre, inserted)),
        )
    }

    @Test
    fun aCursorMovedWithoutTheTextIsNotAnInsert() {
        // The replacement path sets the caret itself after commitText, even if the editor dropped the text.
        val pre = extracted("abc defgh ijk", 4)
        val inserted = "xy "
        val field = "abc defgh ijk"
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, extracted(field, 7), before(field, 7, pre, inserted)),
        )
    }

    @Test
    fun aShortenedOrUnreadableInsertIsUnconfirmed() {
        val pre = extracted("ab", 2)
        val inserted = " hello "
        // A length-limited field kept three characters.
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, extracted("ab he", 5), "ab he"),
        )
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, inserted, null, "ab hello "))
        val field = "ab hello "
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, inserted, extracted(field, 9), null))
        // A read capped below the inserted length cannot show the words.
        assertEquals(VoiceInsertReadback.UNCONFIRMED, TextEditPlanner.classifyVoiceInsert(pre, inserted, extracted(field, 9), "llo "))
    }

    @Test
    fun aReadCappedInsideTheTextBeforeStillConfirms() {
        val prefix = "x".repeat(40) + " and then "
        val pre = surrounding(prefix, prefix.length)
        val inserted = "more words "
        val field = prefix + inserted
        val capped = field.takeLast(inserted.length + 5)
        assertEquals(
            VoiceInsertReadback.INSERTED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(field, field.length), capped),
        )
        // But not when the text before the insertion point changed.
        val changed = "y".repeat(40) + " and them " + inserted
        assertEquals(
            VoiceInsertReadback.UNCONFIRMED,
            TextEditPlanner.classifyVoiceInsert(pre, inserted, surrounding(changed, changed.length), before(changed, changed.length, pre, inserted)),
        )
    }
}
