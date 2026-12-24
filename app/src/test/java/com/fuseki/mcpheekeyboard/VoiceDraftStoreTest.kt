package com.fuseki.mcpheekeyboard

import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftStoreTest {

    /** Strings in memory; every write goes through [commits], one entry per commit. */
    private class FakePrefs : SharedPreferences {
        val stored = HashMap<String, String?>()
        var writable = true
        var commits = 0

        override fun getString(key: String, defValue: String?): String? = stored[key] ?: defValue
        override fun contains(key: String) = key in stored
        override fun getAll(): MutableMap<String, *> = stored
        override fun edit(): SharedPreferences.Editor = FakeEditor()

        private inner class FakeEditor : SharedPreferences.Editor {
            private val changes = LinkedHashMap<String, String?>()
            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun remove(key: String) = apply { changes[key] = null }
            override fun commit(): Boolean {
                commits++
                if (!writable) return false
                for ((key, value) in changes) if (value == null) stored.remove(key) else stored[key] = value
                return true
            }

            override fun apply() = throw UnsupportedOperationException("a write must be acknowledged")
            override fun clear() = throw UnsupportedOperationException()
            override fun putStringSet(key: String, values: MutableSet<String>?) = throw UnsupportedOperationException()
            override fun putInt(key: String, value: Int) = throw UnsupportedOperationException()
            override fun putLong(key: String, value: Long) = throw UnsupportedOperationException()
            override fun putFloat(key: String, value: Float) = throw UnsupportedOperationException()
            override fun putBoolean(key: String, value: Boolean) = throw UnsupportedOperationException()
        }

        override fun getStringSet(key: String, defValues: MutableSet<String>?) = throw UnsupportedOperationException()
        override fun getInt(key: String, defValue: Int) = throw UnsupportedOperationException()
        override fun getLong(key: String, defValue: Long) = throw UnsupportedOperationException()
        override fun getFloat(key: String, defValue: Float) = throw UnsupportedOperationException()
        override fun getBoolean(key: String, defValue: Boolean) = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    }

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
    fun anInsertedDraftBecomesTheLastDictationInOneWrite() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.save(marked)
        val before = prefs.commits
        assertTrue(store.moveDraftToLast(VoiceSegment(marked.text)))
        assertEquals("no moment without the words in storage", 1, prefs.commits - before)
        for (s in listOf(store, VoiceDraftStore(prefs))) {
            assertNull(s.draft)
            assertEquals(VoiceSegment(marked.text), s.lastDictation)
        }

        // The next draft, and discarding it, leave the last dictation alone; the next insert replaces it.
        store.save(VoiceDraft("next"))
        store.save(null)
        assertEquals(VoiceSegment(marked.text), VoiceDraftStore(prefs).lastDictation)
        store.save(VoiceDraft("next"))
        store.moveDraftToLast(VoiceSegment("next"))
        assertEquals(VoiceSegment("next"), VoiceDraftStore(prefs).lastDictation)
    }

    @Test
    fun aWithheldDictationIsTheLastOneWithoutReachingStorage() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.moveDraftToLast(VoiceSegment("said before"))
        store.save(VoiceDraft("one two"))
        val code = VoiceSegment("forty two", withheld = true)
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
        assertFalse(store.moveDraftToLast(VoiceSegment("one two")))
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
