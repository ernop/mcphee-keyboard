package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** How the keyboard service uses the dictation parts that the other voice tests cover, read from its source. */
class VoiceServiceWiringTest {

    private val service: String = File(
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory },
        "com/fuseki/mcpheekeyboard/KeyboardService.kt",
    ).readText()

    /** Every member function by name, with its body. */
    private val functions: Map<String, String> = run {
        val starts = Regex("""(?m)^    (?:override |private |internal )*fun (\w+)\(""").findAll(service).toList()
        starts.mapIndexed { i, match ->
            match.groupValues[1] to service.substring(match.range.first, starts.getOrNull(i + 1)?.range?.first ?: service.length)
        }.toMap()
    }

    private fun body(name: String): String = functions.getValue(name)

    private fun String.count(part: String) = split(part).size - 1

    /** Where [parts] stand in the text, which must be in this order. */
    private fun assertInOrder(text: String, vararg parts: String) {
        val at = parts.map { part -> text.indexOf(part).also { assertTrue("missing: $part", it >= 0) } }
        assertEquals("order of ${parts.toList()}", at.sorted(), at)
    }

    @Test
    fun theFieldIsReadOnceAfterTheWordsAreCommitted() {
        val commit = body("commitVoiceDictation")
        assertEquals(1, commit.count("ic.commitText("))
        val after = commit.substringAfter("ic.commitText(")
        assertEquals(1, after.count("readVoiceTargetSnapshot(ic)"))
        assertInOrder(after, "readVoiceTargetSnapshot(ic)", "TextEditPlanner.judgeVoiceInsert(target, formatted, post)", "keepOnDeck(", "moveDraftToLast(spoken)")
        // Only a refused commit or an unchanged field keeps the words on the deck.
        assertEquals(1, after.count("keepOnDeck("))
        assertTrue("if (!accepted || outcome == TextEditPlanner.ReplacementOutcome.NO_OP) {" in after)
    }

    @Test
    fun theWordsReachOnlyTheFieldAndCursorTheyWereAnchoredTo() {
        val commit = body("commitVoiceDictation")
        assertInOrder(
            commit,
            "if (isSensitiveFieldSession()) return abort(",
            "currentInputConnection ?: return abort(",
            "if (!sameField) return abort(",
            "readVoiceTargetSnapshot(ic)",
            "TextEditPlanner.verifyVoiceCommitTarget(anchor.target, live)",
            "ic.commitText(",
        )
        assertFalse("an unanchored commit would accept any live cursor", "verifyVoiceStartTarget(" in commit)
    }

    @Test
    fun onlyCancelDiscardsDictatedWords() {
        fun callers(call: Regex) = functions.filterValues { call.containsMatchIn(it) }.keys
        assertEquals(setOf("onCancelVoiceInput"), callers(Regex("""(?:voiceController\?|vc)\.cancel\(\)""")))
        assertEquals("the draft in storage goes with the session that held it", setOf("onVoiceEnded"), Regex("""saveVoiceDraft\(null\)""").findAll(service).map {
            service.substring(0, it.range.first).substringAfterLast(" fun ").substringBefore("(")
        }.toSet())
        for (name in listOf("onKeyPress", "onSwipeGesture", "onOpenFullScreenWriter", "onOpenSettings", "onStartInput", "markSensitivePasteForCurrentField")) {
            assertTrue("$name sets the draft aside", "setAsideVoiceDictation()" in body(name))
        }
    }

    @Test
    fun aPrivateFieldNeverShowsTheDraft() {
        assertTrue("if (isSensitiveFieldSession()) VoiceSessionSnapshot() else voiceSession" in body("shownVoiceSession"))
        assertTrue("voiceSession = shownVoiceSession()," in body("renderStrip"))
        assertTrue("shownVoiceSession()" in body("voiceDeckMode"))
        // The Mic key, which would open a stored draft, stops before it in such fields.
        assertInOrder(body("onToggleVoiceInput"), "if (currentFieldIsPassword) {", "if (currentFieldIsIncognito || currentFieldSawSensitivePaste) {", "voiceDraftStore.draft")
    }

    @Test
    fun dictationsAreCountedOnlyWhereTypingIsRecorded() {
        val record = body("recordVoiceDictation")
        assertInOrder(record, "if (!shouldRecordTelemetry() || currentFieldPolicy.isNumericOrCodeField) return", "telemetryRepository?.recordVoiceDictation(")
        assertEquals("one place writes the row", 1, service.count("telemetryRepository?.recordVoiceDictation("))
    }
}
