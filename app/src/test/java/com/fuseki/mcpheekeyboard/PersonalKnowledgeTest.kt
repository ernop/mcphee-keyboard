package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalSnippet
import com.fuseki.mcpheekeyboard.telemetry.TelemetryIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PersonalKnowledgeTest {

    @Test
    fun aRemovedWordIsRememberedUntilItIsSavedAgain() {
        val store = InMemoryPersonalKnowledge()
        store.addCustomWord("Zorblax")
        store.addCustomWord("Quixblot")
        assertTrue(store.removeCustomWord(" zorblax"))
        assertEquals(setOf("zorblax"), store.snapshot().removedWords)
        assertEquals(setOf("quixblot"), store.snapshot().customWords.keys)
        assertFalse("removed already", store.removeCustomWord("Zorblax"))
        assertTrue("known without a save, so there is something to remember", store.removeCustomWord("florpix"))
        assertEquals(setOf("zorblax", "florpix"), store.snapshot().removedWords)
        assertTrue(store.addCustomWord("Zorblax"))
        assertEquals(setOf("florpix"), store.snapshot().removedWords)
        assertFalse(store.removeCustomWord(" "))
    }

    @Test
    fun storesDistinctConceptsWithoutOverloadingAndEnforcesPrivateSnippetIsolation() {
        val store = InMemoryPersonalKnowledge()
        assertTrue(store.addCustomWord("Kowalski"))
        assertTrue(store.addContactName("Zhiwei"))
        assertTrue(store.ignoreWord("foobar"))
        assertTrue(store.markNotRare("utilitarianisms"))
        assertTrue(store.markRepeatExempt("workflows"))
        assertTrue(store.setPersonalTypo("privelege", "privilege"))
        assertTrue(
            store.upsertSnippet(
                trigger = "workmail",
                expansion = "alice.example@company.test",
                label = "Work email",
                isPrivate = true,
                pinned = true,
            ),
        )
        assertTrue(
            store.upsertSnippet(
                trigger = "worksign",
                expansion = "Best regards, Alice",
                label = "Sign-off",
                isPrivate = false,
                pinned = false,
            ),
        )

        val snap = store.snapshot()
        assertEquals("Kowalski", snap.customWords["kowalski"])
        assertEquals("Zhiwei", snap.contactNames["zhiwei"])
        assertTrue("foobar" in snap.ignoredWords)
        assertTrue("utilitarianism" in snap.notRareWords)
        assertTrue("workflow" in snap.repeatExemptWords)
        assertEquals("privilege", snap.personalTypos["privelege"])

        // Normal field: both private and non-private snippets match, pinned first.
        val normalMatches = snap.matchSnippets("work", allowPrivate = true, limit = 3)
        assertEquals(listOf("workmail", "worksign"), normalMatches.map { it.trigger })

        // Password / incognito / no-personalized-learning field: private snippets MUST NOT surface.
        val privateBlocked = snap.matchSnippets("work", allowPrivate = false, limit = 3)
        assertEquals(listOf("worksign"), privateBlocked.map { it.trigger })
        assertFalse(privateBlocked.any { it.isPrivate })

        // Prefix shorter than 2 chars never fires snippet matches.
        assertTrue(snap.matchSnippets("w", allowPrivate = true, limit = 3).isEmpty())

        // Masking helper hides full email local-part when no explicit label is provided.
        val unlabeledPrivate = PersonalSnippet(
            trigger = "pmail",
            expansion = "person@example.org",
            label = "",
            isPrivate = true,
        )
        assertEquals("pe\u2026@example.org", unlabeledPrivate.chipDisplayLabel())
    }

    @Test
    fun snippetMadePrivateOrRemovedThroughShorthandsNeverResurfaces() {
        val store = InMemoryPersonalKnowledge()
        assertTrue(store.upsertSnippet(trigger = "homeaddr", expansion = "1 Example Road"))
        val migrated = store.snapshot().shorthands.single()
        assertEquals("sn:homeaddr", migrated.id)

        // Settings edits a snippet through its shorthand id; nothing else may keep the public copy.
        assertTrue(store.upsertShorthand(migrated.copy(isPrivate = true)).valid)
        val privateSnap = store.snapshot()
        assertTrue(privateSnap.matchSnippets("home", allowPrivate = false).isEmpty())
        assertEquals(listOf(true), privateSnap.matchSnippets("home", allowPrivate = true).map { it.isPrivate })

        assertTrue(store.removeShorthand("sn:homeaddr"))
        assertTrue(store.snapshot().matchSnippets("home", allowPrivate = true).isEmpty())
    }

    @Test
    fun legacySnippetsTableIsOnlyCopiedAndDropped() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val text = File(src, "com/fuseki/mcpheekeyboard/knowledge/PersonalKnowledgeStore.kt").readText()
        val uses = Regex("""\${'$'}TABLE_SNIPPETS\b""").findAll(text).map { m ->
            text.substring(text.lastIndexOf('\n', m.range.first) + 1, text.indexOf('\n', m.range.first)).trim()
        }.toList()
        assertEquals(listOf("FROM \$TABLE_SNIPPETS", "db.execSQL(\"DROP TABLE IF EXISTS \$TABLE_SNIPPETS\")"), uses)
    }

    @Test
    fun operationIdsAreUniqueAndPrefixed() {
        val a = TelemetryIds.newOperationId("ac")
        val b = TelemetryIds.newOperationId("ac")
        assertTrue(a.startsWith("ac_"))
        assertNotEquals(a, b)
    }
}
