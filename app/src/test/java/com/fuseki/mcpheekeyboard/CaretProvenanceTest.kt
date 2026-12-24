package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.FieldEditClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The caret the keyboard tracks (and anchors corrections to) comes only from a field read, the
 * editor's initial caret, or its own keystrokes. A selection report may be the late echo of an edit
 * made before one of the keyboard's own that it did not track: "th|" reported at 2, "e" typed, a
 * paste of " teh", then the late report of 3 arrives while the caret is at 7. Taking 3 would anchor
 * Space's correction of "teh" at 4 instead of 8, and a reported move to "the |the " would then let
 * Backspace revert the first "the".
 */
class CaretProvenanceTest {
    @Test
    fun theTrackedCaretIsNeverTakenFromASelectionReport() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val service = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val assignments = Regex("""expectedSelPos = ([^\n]+)""").findAll(service).map { it.groupValues[1].trim() }.toList()
        assertEquals(
            listOf(
                // A new field: the editor's initial caret, before any edit of the keyboard's there.
                "if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) lastSelectionStart else -1",
                "-1",
                "-1",
                "next",
                "syncCaret",
            ),
            assignments,
        )
    }

    private fun service(): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
    }

    private fun body(text: String, signature: String): String {
        val start = text.indexOf(signature)
        check(start >= 0) { signature }
        return text.substring(start, text.indexOf("\n    }\n", start))
    }

    @Test
    fun aReadOvertakenByAPasteOrAKeystrokeIsNotApplied() {
        // "teh|" read at 3 while " teh" is pasted (the paste drops the tracked caret) or a letter is
        // typed (it moves it): the read may not show the edit, so it must not sync typing.
        val clock = FieldEditClock()
        val beforePaste = clock.mark()
        clock.edited()
        assertFalse(clock.unchangedSince(beforePaste))
        val beforeKey = clock.mark()
        clock.edited()
        assertFalse(clock.unchangedSince(beforeKey))
        assertTrue(clock.unchangedSince(clock.mark()))
    }

    @Test
    fun everyEditTicksTheClockAndTheRefreshChecksItAfterEachWait() {
        val text = service()
        // Every edit either drops the tracked caret or moves it, and both tick the clock.
        assertTrue(body(text, "private fun invalidateLocalTypingState()").contains("fieldEdits.edited()"))
        assertTrue(body(text, "private fun recordExpectedSelectionDelta(").lines()[1].trim() == "fieldEdits.edited()")
        val refresh = body(text, "private suspend fun runSuggestionRefresh()")
        val mark = refresh.indexOf("fieldEdits.mark()")
        val read = refresh.indexOf("withContext(icReadDispatcher)")
        assertTrue(mark in 0 until read)
        // Checked after the read and after the scoring wait, before anything is applied.
        val checks = Regex("""if \(gen != inputGeneration \|\| !fieldEdits\.unchangedSince\(editMark\)\) return""")
            .findAll(refresh).map { it.range.first }.toList()
        val waits = Regex("""withContext\(""").findAll(refresh).map { it.range.first }.toList()
        assertEquals(waits.size, checks.size)
        waits.zip(checks).forEach { (wait, check) -> assertTrue(check > wait) }
        // A running refresh stays cancellable by the next edit's schedule.
        assertFalse(refresh.contains("refreshJob = null"))
    }
}
