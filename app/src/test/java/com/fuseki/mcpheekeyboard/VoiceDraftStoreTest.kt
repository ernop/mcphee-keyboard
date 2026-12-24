package com.fuseki.mcpheekeyboard

import android.content.SharedPreferences
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftStoreTest {

    /** Values in memory; every write goes through [commits], one entry per commit. */
    private class FakePrefs : SharedPreferences {
        val stored = HashMap<String, Any?>()
        var writable = true
        var commits = 0

        override fun getString(key: String, defValue: String?): String? = stored[key] as String? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = stored[key] as Boolean? ?: defValue
        override fun contains(key: String) = key in stored
        override fun getAll(): MutableMap<String, *> = stored
        override fun edit(): SharedPreferences.Editor = FakeEditor()

        private inner class FakeEditor : SharedPreferences.Editor {
            private val changes = LinkedHashMap<String, Any?>()
            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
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
        }

        override fun getStringSet(key: String, defValues: MutableSet<String>?) = throw UnsupportedOperationException()
        override fun getInt(key: String, defValue: Int) = throw UnsupportedOperationException()
        override fun getLong(key: String, defValue: Long) = throw UnsupportedOperationException()
        override fun getFloat(key: String, defValue: Float) = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    }

    private val marked = VoiceDraft("one two three four five", wordsLost = true)

    @Test
    fun aRestartFindsTheDraftWithItsMark() {
        val prefs = FakePrefs()
        assertTrue(VoiceDraftStore(prefs).save(marked))
        assertEquals(marked, VoiceDraftStore(prefs).draft)

        // A later draft does not inherit it.
        val store = VoiceDraftStore(prefs)
        assertTrue(store.save(VoiceDraft("other words entirely")))
        assertEquals(VoiceDraft("other words entirely"), VoiceDraftStore(prefs).draft)
        assertTrue(store.save(null))
        assertNull(VoiceDraftStore(prefs).draft)
    }

    @Test
    fun aDraftAnEarlierBuildStoredIsStillFound() {
        val prefs = FakePrefs()
        prefs.stored["voice_draft_text"] = "kept by an earlier build"
        assertEquals(VoiceDraft("kept by an earlier build"), VoiceDraftStore(prefs).draft)
    }

    @Test
    fun anInsertedDraftBecomesTheLastDictationInOneWrite() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.save(marked)
        val before = prefs.commits
        assertTrue(store.moveDraftToLast(marked.text))
        assertEquals("no moment without the words in storage", 1, prefs.commits - before)
        for (s in listOf(store, VoiceDraftStore(prefs))) {
            assertNull(s.draft)
            assertEquals(marked.text, s.lastDictation)
        }

        // The next draft, and discarding it, leave the last dictation alone; the next insert replaces it.
        store.save(VoiceDraft("next"))
        store.save(null)
        assertEquals(marked.text, VoiceDraftStore(prefs).lastDictation)
        store.save(VoiceDraft("next"))
        store.moveDraftToLast("next")
        assertEquals("next", VoiceDraftStore(prefs).lastDictation)
    }

    @Test
    fun aRefusedWriteIsReportedAndTriedAgainNextTime() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.save(VoiceDraft("one"))
        prefs.writable = false
        assertFalse(store.save(VoiceDraft("one two")))
        assertFalse(store.moveDraftToLast("one two"))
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
