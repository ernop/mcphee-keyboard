package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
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
}
