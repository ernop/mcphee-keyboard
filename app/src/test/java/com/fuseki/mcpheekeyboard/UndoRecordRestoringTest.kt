package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UndoRecordRestoringTest {

    private fun restoreVia(before: String, after: String, caret: Int = before.length): String? {
        val record = TextEditPlanner.undoRecordRestoring(before, after, caret, caret, baseOffset = 0)
            ?: return null
        return TextEditPlanner.planUndo(currentText = after, undoRecord = record)?.newText
    }

    @Test
    fun aPartialRevertCanBeUndoneToTheExactPreRevertText() {
        // Revert of "hello " -> "helo" where the host inserted without deleting.
        assertEquals("say hello world", restoreVia("say hello world", "say hello helo world"))
        // Host deleted part of the span and inserted elsewhere.
        assertEquals("say hello ", restoreVia("say hello ", "say helhelo"))
    }

    @Test
    fun theRestoreIsOfferedOnlyWhileTheFieldStillReadsWhatTheEditLeft() {
        val record = TextEditPlanner.undoRecordRestoring("say hello ", "say helhelo", 10, 10, baseOffset = 0)
        assertNotNull(record)
        assertNull(TextEditPlanner.planUndo(currentText = "say helhelo!", undoRecord = record!!))
        assertNull(TextEditPlanner.planUndo(currentText = "say helhelo", undoRecord = record, currentBaseOffset = 5))
    }

    @Test
    fun cutsNeverSplitASurrogatePair() {
        // U+1F600 and U+1F601 share their high surrogate; the swap must take the whole pair.
        val before = "a😀b"
        val after = "a😁b"
        val record = TextEditPlanner.undoRecordRestoring(before, after, 0, 0, baseOffset = 0)!!
        assertEquals("😀", record.beforeSlice)
        assertEquals(1, record.afterStart)
        assertEquals(3, record.afterEnd)
        assertEquals(before, restoreVia(before, after))
    }

    @Test
    fun identicalReadsNeedNoRestore() {
        assertNull(TextEditPlanner.undoRecordRestoring("same", "same", 0, 0, baseOffset = 0))
    }
}
