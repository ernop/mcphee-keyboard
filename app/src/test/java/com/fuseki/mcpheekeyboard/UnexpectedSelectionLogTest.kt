package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.UnexpectedSelectionLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnexpectedSelectionLogTest {
    @Test
    fun positionsAreOffsetsFromTheCaretKnown() {
        val line = UnexpectedSelectionLog.line(
            knownCaret = 40, oldSelStart = 40, newSelStart = 38, newSelEnd = 38,
            candidatesStart = 36, candidatesEnd = 38, awaitedCarets = setOf(41, 39), composing = true,
        )
        assertEquals("UNEXPECTED_SELECTION start=-2 end=-2 old=0 span=-4,-2 awaited=[-1,1] composing=true", line)
    }

    @Test
    fun aPositionOfMinusOneIsNoneAndNeverAnOffset() {
        // The editor reports -1 for no selection or no span; -41 would read as a real place.
        val line = UnexpectedSelectionLog.line(
            knownCaret = 40, oldSelStart = -1, newSelStart = -1, newSelEnd = -1,
            candidatesStart = 36, candidatesEnd = -1, awaitedCarets = emptySet(), composing = false,
        )
        assertEquals("UNEXPECTED_SELECTION start=none end=none old=none span=none awaited=[] composing=false", line)
        // No known caret: nothing is an offset from it.
        val unknown = UnexpectedSelectionLog.line(
            knownCaret = -1, oldSelStart = 3, newSelStart = 5, newSelEnd = 7,
            candidatesStart = 2, candidatesEnd = 5, awaitedCarets = setOf(4), composing = false,
        )
        assertEquals("UNEXPECTED_SELECTION start=none end=none old=none span=none,none awaited=[none] composing=false", unknown)
    }

    @Test
    fun theLineIsLoggedOnlyWhereKeyRowsAreRecorded() {
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val service = java.io.File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val body = service.substringAfter("private fun recordUnqueuedSelection(").substringBefore("\n    }\n")
        // Not in a password or private field, after a sensitive paste, or with telemetry off.
        val guard = "if (selectionEvent == \"unexpected_selection\" && shouldRecordTelemetry()) {"
        val open = body.indexOf(guard) + guard.length - 1
        assertTrue(open >= guard.length - 1)
        var depth = 0
        var close = -1
        for (i in open until body.length) {
            if (body[i] == '{') depth++
            if (body[i] == '}' && --depth == 0) { close = i; break }
        }
        // The one log call sits inside the guard's block.
        val logs = Regex("""(?<![A-Za-z])Log\.""").findAll(body).map { it.range.first }.toList()
        assertEquals(1, logs.size)
        assertTrue(logs.single() in (open + 1) until close)
        assertTrue(body.contains("UnexpectedSelectionLog.line("))
        // The line comes from the helper alone, so the service spells none of it.
        assertEquals(0, Regex("""UNEXPECTED_SELECTION""").findAll(service).count())
        assertEquals(2, Regex("""recordUnqueuedSelection\(oldSelStart, newSelStart, newSelEnd, candidatesStart, candidatesEnd\)""").findAll(service).count())
    }
}
