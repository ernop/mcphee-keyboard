package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.voice.PastDictation
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftStoreTest {

    private val marked = VoiceDraft("one two three four five", listOf(4..6, 14..22))

    private fun of(id: String, text: String) = PastDictation(VoiceDraft(text), id)

    private val VoiceDraftStore.texts: List<String> get() = past.map { it.words.text }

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
    fun wordsThatLeaveTheDeckAreKeptInTheWriteThatDeletesTheDraft() {
        val leaves = listOf<VoiceDraftStore.(PastDictation) -> Boolean>(
            { closeWithoutInsert(it) },
            { closeInserted(it, again = false, fieldWithheld = false) },
        )
        for (leave in leaves) {
            val prefs = FakePrefs()
            val store = VoiceDraftStore(prefs)
            store.save(marked)
            val before = prefs.commits
            assertTrue(store.leave(PastDictation(marked, "a")))
            assertEquals("no moment without the words in storage", 1, prefs.commits - before)
            for (s in listOf(store, VoiceDraftStore(prefs))) {
                assertNull(s.draft)
                assertEquals("with the marks of its unconfirmed words", listOf(marked), s.past.map { it.words })
            }

            // The next draft changes nothing about them, also when nothing is left of it in the end.
            store.save(VoiceDraft("next"))
            assertTrue(store.closeWithoutInsert(of("b", "")))
            assertNull(VoiceDraftStore(prefs).draft)
            assertEquals(listOf(marked), VoiceDraftStore(prefs).past.map { it.words })
        }
    }

    @Test
    fun pastWordsStayTheNewestFirstUntilTheNextDictationIsInserted() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        fun assertTexts(vararg texts: String) {
            assertEquals(texts.toList(), store.texts)
            assertEquals("after a restart", store.past, VoiceDraftStore(prefs).past)
        }
        store.closeInserted(of("a", "sent"), again = false, fieldWithheld = false)
        store.closeWithoutInsert(of("b", "all of it"))
        store.closeWithoutInsert(of("c", "uh"))
        store.closeWithoutInsert(of("d", "uh"))
        assertTexts("uh", "all of it", "sent")
        assertEquals("the one inserted goes by another name", listOf("d", "b"), store.past.map { it.id }.filter { it in listOf("a", "b", "c", "d") })

        // One of them shown again moves in front, inserted or not.
        store.closeWithoutInsert(of("a", "sent"))
        assertTexts("sent", "uh", "all of it")
        store.closeInserted(of("b", "all of it"), again = true, fieldWithheld = false)
        assertTexts("all of it", "sent", "uh")

        // Before each Undo the whole is kept, and the draft goes on.
        store.save(VoiceDraft("one two three"))
        store.keepBeforeUndo(of("e", "one two three"))
        assertEquals(VoiceDraft("one two three"), VoiceDraftStore(prefs).draft)
        store.save(VoiceDraft("one two"))
        store.keepBeforeUndo(of("e", "one two"))
        assertTexts("one two", "one two three", "all of it", "sent", "uh")

        // The next one inserted takes the place of the others, but not of its own earlier states.
        store.closeInserted(of("e", "one four"), again = false, fieldWithheld = false)
        assertTexts("one four", "one two", "one two three")
        store.closeInserted(of("f", "next"), again = false, fieldWithheld = false)
        assertTexts("next")
    }

    @Test
    fun theLastDictationOfAnEarlierBuildIsStillFound() {
        val prefs = FakePrefs()
        prefs.stored["voice_last_dictation"] = "kept by an earlier build"
        prefs.stored["voice_last_unconfirmed"] = "0-3"
        val store = VoiceDraftStore(prefs)
        assertEquals(VoiceDraft("kept by an earlier build", listOf(0..3)), store.past.single().words)
        store.closeWithoutInsert(of("a", "next"))
        assertEquals(listOf("next", "kept by an earlier build"), VoiceDraftStore(prefs).texts)
        assertEquals("in one place", setOf("voice_past_dictations"), prefs.stored.keys)
        store.closeInserted(of("b", "sent"), again = false, fieldWithheld = false)
        assertEquals(listOf("sent"), VoiceDraftStore(prefs).texts)
    }

    @Test
    fun wordsThatMayNotBeStoredAreKnownToThisProcessOnly() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        fun stored() = VoiceDraftStore(prefs).texts
        store.closeWithoutInsert(of("a", "said before"))
        val code = PastDictation(VoiceDraft("forty two", withheld = listOf(0..8)), "b")
        for (leave in listOf<() -> Boolean>({ store.closeWithoutInsert(code) }, { store.closeInserted(code, again = false, fieldWithheld = true) })) {
            assertTrue(leave())
            assertEquals(code.words, store.past.first().words)
            assertEquals("the others stay", listOf("said before"), stored())
        }

        // Of a dictation that went on in another field, the rest is stored.
        val mixed = PastDictation(VoiceDraft("bring the bricks. forty two. Then call", listOf(29..37), listOf(18..27)), "c")
        store.keepBeforeUndo(mixed)
        assertEquals(mixed, store.past.first())
        assertEquals(listOf("bring the bricks. Then call", "said before"), stored())
        assertEquals(listOf("Then call"), VoiceDraftStore(prefs).past.first().words.let { w -> w.unconfirmed.map { w.text.substring(it) } })

        // Inserted into a field whose content is withheld, all of it is, its earlier states too.
        store.save(VoiceDraft("bring the bricks."))
        store.closeInserted(of("c", "bring the bricks."), again = false, fieldWithheld = true)
        assertEquals(listOf("said before"), stored())
        assertNull(VoiceDraftStore(prefs).draft)
        assertEquals(listOf("bring the bricks.", mixed.words.text, "forty two", "said before"), store.texts)
        // Also one that was stored before.
        store.closeInserted(of("a", "said before"), again = true, fieldWithheld = true)
        assertEquals(emptyList<String>(), stored())
        assertEquals("said before", store.texts.first())
    }

    @Test
    fun aRefusedWriteIsReportedAndTriedAgainNextTime() {
        val prefs = FakePrefs()
        val store = VoiceDraftStore(prefs)
        store.save(VoiceDraft("one"))
        prefs.writable = false
        assertFalse(store.save(VoiceDraft("one two")))
        assertFalse(store.keepBeforeUndo(of("a", "one two")))
        assertFalse(store.closeWithoutInsert(of("a", "one two")))
        assertFalse(store.closeInserted(of("a", "one two"), again = false, fieldWithheld = false))
        assertEquals("what storage holds, not what was asked of it", VoiceDraft("one"), store.draft)
        assertEquals(emptyList<PastDictation>(), store.past)
        prefs.writable = true
        assertTrue(store.save(VoiceDraft("one two")))
        assertEquals(VoiceDraft("one two"), VoiceDraftStore(prefs).draft)

        // Saving what is stored already writes nothing.
        val commits = prefs.commits
        assertTrue(store.save(VoiceDraft("one two")))
        assertEquals(commits, prefs.commits)
    }
}
