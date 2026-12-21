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
        // The earlier draft comes back with the entry its own save made.
        assertEquals("unsent reply", draft.undo())
        assertEquals(5L, draft.draftId)
    }

    @Test fun undoBetweenTwoUnsavedDraftsKeepsEachSaveWithItsOwnDraft() {
        val draft = WriterDraftSession()
        draft.replace(previousText = "draft A", newText = "draft B", newDraftId = null)
        val savingB = draft.ticket()
        assertEquals("draft A", draft.undo())
        // B's save finishing after Undo cannot become A's entry, so A's next save cannot overwrite B.
        draft.saved(savingB, 8L)
        assertNull(draft.draftId)
        assertNull(draft.ticket().draftId)
    }

    @Test fun anEditWithinTheDraftKeepsItsEntryAndAFirstSaveInFlight() {
        val draft = WriterDraftSession()
        val firstSave = draft.ticket()
        draft.recordUndo("before cleanup")
        assertEquals("before cleanup", draft.undo())
        draft.saved(firstSave, 9L)
        assertEquals(9L, draft.draftId)

        // The first save finishing between the edit and its Undo keeps the draft on that entry.
        val fresh = WriterDraftSession()
        val save = fresh.ticket()
        fresh.recordUndo("before correction")
        fresh.saved(save, 12L)
        assertEquals("before correction", fresh.undo())
        assertEquals(12L, fresh.draftId)
    }

    @Test fun aRestoredUndoKeepsWhetherItBelongsToAnotherDraft() {
        val other = WriterDraftSession(draftId = 2L)
        other.restoreUndo("older draft", id = 1L, otherDraft = true)
        val savingCurrent = other.ticket()
        assertEquals("older draft", other.undo())
        assertEquals(1L, other.draftId)
        other.saved(savingCurrent, 2L)
        assertEquals(1L, other.draftId)

        val same = WriterDraftSession(draftId = 2L)
        same.restoreUndo("before cleanup", id = 2L, otherDraft = false)
        assertEquals("before cleanup", same.undo())
        assertEquals(2L, same.draftId)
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
