package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.writing.WriterDraftSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WriterDraftSessionTest {

    @Test fun undoAfterOpeningAnEntryReturnsTheEarlierTextToItsOwnEntry() {
        val draft = WriterDraftSession(WriterDraftSession.Entry(id = 11L))
        // Open archived entry 22 over draft 11.
        draft.replace(previousText = "draft A", newText = "entry B", newDraftId = 22L)
        assertEquals(22L, draft.draftId)
        val savingB = draft.entry
        assertEquals("draft A", draft.undo())
        assertEquals(11L, draft.draftId)
        // A save of entry B finishing late records only B's entry.
        savingB.id = 22L
        assertEquals(11L, draft.draftId)
        assertNull(draft.undo())
    }

    @Test fun undoBetweenTwoUnsavedDraftsKeepsEachSaveWithItsOwnDraft() {
        val draft = WriterDraftSession()
        val a = draft.entry
        draft.replace(previousText = "draft A", newText = "draft B", newDraftId = null)
        val b = draft.entry
        assertEquals("draft A", draft.undo())
        assertSame(a, draft.entry)
        // B's first save finishing after Undo makes B's entry, never A's.
        b.id = 8L
        assertNull(draft.draftId)
        a.id = 9L
        assertEquals(9L, draft.draftId)
    }

    @Test fun aFirstSaveFinishingBetweenAnEditAndItsUndoKeepsTheDraftOnThatEntry() {
        val draft = WriterDraftSession()
        val saving = draft.entry
        draft.recordUndo("before correction")
        assertFalse(draft.undoIsOtherDraft)
        saving.id = 12L
        assertEquals(12L, draft.undoEntry?.id)
        assertEquals("before correction", draft.undo())
        assertEquals(12L, draft.draftId)
    }

    @Test fun aSentBackDraftIsKeptOneUndoAwayWhenUndoIsFreeAndItDiffers() {
        val sent = WriterDraftSession.Entry(id = 40L)
        val draft = WriterDraftSession()
        assertFalse(draft.offerOtherDraft(" \n", sent, shownText = "host text"))
        assertFalse(draft.offerOtherDraft("host text", sent, shownText = "host text"))
        assertTrue(draft.offerOtherDraft("unsent reply", sent, shownText = "host text"))
        assertTrue(draft.undoIsOtherDraft)
        assertEquals(40L, draft.undoEntry?.id)
        assertFalse(draft.offerOtherDraft("another", WriterDraftSession.Entry(), shownText = "host text"))
        assertEquals("unsent reply", draft.undo())
        // The draft keeps updating its own archive entry.
        assertSame(sent, draft.entry)

        val editing = WriterDraftSession()
        editing.recordUndo("before cleanup")
        assertFalse(editing.offerOtherDraft("unsent reply", sent, shownText = "after cleanup"))
        assertEquals("before cleanup", editing.undoText)
    }

    @Test fun aRestoredUndoKeepsWhetherItBelongsToAnotherDraft() {
        val other = WriterDraftSession(WriterDraftSession.Entry(id = 2L))
        val saved = WriterDraftSession.Entry(id = 1L)
        other.restoreUndo("older draft", owner = WriterDraftSession.Entry(key = saved.key, id = saved.id))
        val current = other.entry
        assertTrue(other.undoIsOtherDraft)
        assertEquals("older draft", other.undo())
        assertEquals(1L, other.draftId)
        // The restored draft keeps its key, so its archive row is found by key as well as by id.
        assertEquals(saved.key, other.entry.key)
        current.id = 2L
        assertEquals(1L, other.draftId)

        val same = WriterDraftSession(WriterDraftSession.Entry(id = 2L))
        same.restoreUndo("before cleanup", owner = null)
        assertFalse(same.undoIsOtherDraft)
        assertEquals("before cleanup", same.undo())
        assertEquals(2L, same.draftId)
    }

    @Test fun eachNewDraftHasItsOwnKey() {
        val draft = WriterDraftSession()
        val first = draft.entry.key
        draft.replace(previousText = "a", newText = "b", newDraftId = null)
        assertFalse(first == draft.entry.key)
        assertEquals(first, draft.undoEntry?.key)
    }

    @Test fun blankOrUnchangedTextIsNotKeptAndDeletedEntriesAreForgotten() {
        val draft = WriterDraftSession(WriterDraftSession.Entry(id = 3L))
        draft.replace(previousText = " \n", newText = "new", newDraftId = null)
        assertNull(draft.undoText)
        draft.replace(previousText = "same", newText = "same", newDraftId = 4L)
        assertNull(draft.undoText)
        draft.replace(previousText = "kept", newText = "other", newDraftId = 7L)
        draft.deleted(4L)
        draft.deleted(7L)
        assertNull(draft.draftId)
        assertNull(draft.undoEntry?.id)
        assertEquals("kept", draft.undo())
        assertNull(draft.draftId)
    }
}
