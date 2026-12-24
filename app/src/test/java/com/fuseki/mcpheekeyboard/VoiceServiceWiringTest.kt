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
            "isSensitiveFieldSession()",
            "currentInputConnection ?: return abort(",
            "if (!sameField) return abort(",
            "readVoiceTargetSnapshot(ic)",
            "TextEditPlanner.verifyVoiceCommitTarget(anchor.target, live)",
            "ic.commitText(",
        )
        assertFalse("an unanchored commit would accept any live cursor", "verifyVoiceStartTarget(" in commit)
    }
}
