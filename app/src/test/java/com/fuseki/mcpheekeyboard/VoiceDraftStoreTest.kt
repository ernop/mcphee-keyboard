package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftStoreTest {

    private val marked = VoiceDraft("one two three four five", listOf(4..6, 14..22))

    @Test
    fun aRestartFindsTheDraftWithItsUnconfirmedWords() {
        val prefs = FakePrefs()
        assertTrue(VoiceDraftStore(prefs).save(marked))
        assertEquals(marked, VoiceDraftStore(prefs).draft)
        assertEquals(listOf("two", "four five"), VoiceDraftStore(prefs).draft!!.unconfirmed.map { marked.text.substring(it) })

        // A later draft without unconfirmed words leaves none of the old marks behind.
        val store = VoiceDraftStore(prefs)
        assertTrue(store.save(VoiceDraft("other words entirely, none in doubt")))
        assertEquals(VoiceDraft("other words entirely, none in doubt"), VoiceDraftStore(prefs).draft)
        assertTrue(store.save(null))
        assertNull(VoiceDraftStore(prefs).draft)
    }

    @Test
    fun aDraftAnEarlierBuildStoredIsStillFound() {
        val prefs = FakePrefs()
        prefs.stored["voice_draft_text"] = "kept by an earlier build"
        assertEquals(VoiceDraft("kept by an earlier build"), VoiceDraftStore(prefs).draft)

        // Installed again over a newer one, it replaces the words and leaves the marks of the old ones.
        VoiceDraftStore(prefs).save(marked)
        prefs.stored["voice_draft_text"] = "short"
        assertEquals(VoiceDraft("short"), VoiceDraftStore(prefs).draft)
    }

    @Test
    fun wordsThatLeaveTheDeckBecomeTheLastDictationInOneWrite() {
        for (leave in listOf(VoiceDraftStore::moveDraftToLast, VoiceDraftStore::closeWithoutInsert)) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            store.save(marked)
            val before = prefs.commits
            assertTrue(leave(store, marked))
            assertEquals("no moment without the words in storage", 1, prefs.commits - before)
            for (s in listOf(store, VoiceDraftStore(prefs))) {
                assertNull(s.draft)
                assertEquals("with the marks of its unconfirmed words", marked, s.lastDictation)
            }

            // The next draft leaves the last dictation alone, also when nothing is left of it in the end.
            store.save(VoiceDraft("next"))
            assertTrue(store.closeWithoutInsert(VoiceDraft("")))
            assertNull(VoiceDraftStore(prefs).draft)
            assertEquals(marked, VoiceDraftStore(prefs).lastDictation)
            store.save(VoiceDraft("next"))
            assertTrue(leave(store, VoiceDraft("next")))
            assertEquals(VoiceDraft("next"), VoiceDraftStore(prefs).lastDictation)
        }
    }

    @Test
    fun aLastDictationAnEarlierBuildStoredIsStillFound() {
        val prefs = FakePrefs()
        prefs.stored["voice_last_dictation"] = "kept by an earlier build"
        assertEquals(VoiceDraft("kept by an earlier build"), VoiceDraftStore(prefs).lastDictation)
    }

    @Test
    fun aWithheldDictationIsTheLastOneWithoutReachingStorage() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.moveDraftToLast(marked)
        store.save(VoiceDraft("one two"))
        val code = VoiceDraft("forty two", withheld = true)
        assertTrue(store.moveDraftToLast(code))
        assertEquals(code, store.lastDictation)
        // It took the place of the one before, which is no longer the last.
        assertEquals(emptyMap<String, String?>(), prefs.stored)
        assertNull(VoiceDraftStore(prefs).lastDictation)
    }

    @Test
    fun aRefusedWriteIsReportedAndTriedAgainNextTime() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.save(VoiceDraft("one"))
        prefs.writable = false
        assertFalse(store.save(VoiceDraft("one two")))
        assertFalse(store.moveDraftToLast(VoiceDraft("one two")))
        assertFalse(store.closeWithoutInsert(VoiceDraft("one two")))
        assertEquals("what storage holds, not what was asked of it", VoiceDraft("one"), store.draft)
        assertNull(store.lastDictation)
        prefs.writable = true
        assertTrue(store.save(VoiceDraft("one two")))
        assertEquals(VoiceDraft("one two"), VoiceDraftStore(prefs).draft)

        // Saving what is stored already writes nothing.
        val commits = prefs.commits
        assertTrue(store.save(VoiceDraft("one two")))
        assertEquals(commits, prefs.commits)
    }
}
