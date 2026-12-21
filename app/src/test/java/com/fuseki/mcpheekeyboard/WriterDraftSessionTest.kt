package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.writing.WriterDraftSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WriterDraftSessionTest {

    @Test fun undoAfterOpeningAnEntryReturnsTheEarlierTextToItsOwnEntry() {
        val draft = WriterDraftSession(draftId = 11L)
        // Open archived entry 22 over draft 11.
        draft.replace(previousText = "draft A", newText = "entry B", newDraftId = 22L)
        assertEquals(22L, draft.draftId)
        val savingB = draft.ticket()
        assertEquals("draft A", draft.undo())
        assertEquals(11L, draft.draftId)
        // A save of entry B finishing late cannot point the restored draft at entry 22.
        draft.saved(savingB, 22L)
        assertEquals(11L, draft.draftId)
        assertEquals(11L, draft.ticket().draftId)
        assertNull(draft.undo())
    }

    @Test fun aSaveStillInFlightNeverAttachesToTheDraftThatReplacedIt() {
        val draft = WriterDraftSession()
        val firstSave = draft.ticket()
        draft.replace(previousText = "unsent reply", newText = "text from another field", newDraftId = null)
        draft.saved(firstSave, 5L)
        assertNull(draft.draftId)
        // The earlier draft comes back without an entry; its next save makes one.
        assertEquals("unsent reply", draft.undo())
        assertNull(draft.draftId)
        val saveAfterUndo = draft.ticket()
        draft.saved(saveAfterUndo, 6L)
        assertEquals(6L, draft.draftId)
    }

    @Test fun anEditWithinTheDraftKeepsItsEntryAndAFirstSaveInFlight() {
        val draft = WriterDraftSession()
        val firstSave = draft.ticket()
        draft.recordUndo("before cleanup")
        assertEquals("before cleanup", draft.undo())
        draft.saved(firstSave, 9L)
        assertEquals(9L, draft.draftId)
    }

    @Test fun blankOrUnchangedTextIsNotKeptAndDeletedEntriesAreForgotten() {
        val draft = WriterDraftSession(draftId = 3L)
        draft.replace(previousText = " \n", newText = "new", newDraftId = null)
        assertNull(draft.undoText)
        draft.replace(previousText = "same", newText = "same", newDraftId = 4L)
        assertNull(draft.undoText)
        draft.replace(previousText = "kept", newText = "other", newDraftId = 7L)
        draft.deleted(4L)
        draft.deleted(7L)
        assertNull(draft.draftId)
        assertNull(draft.undoDraftId)
        assertEquals("kept", draft.undo())
        assertNull(draft.draftId)
    }
}
