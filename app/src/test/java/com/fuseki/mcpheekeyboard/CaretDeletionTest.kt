package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaretDeletionTest {

    @Test
    fun oneDeletionRemovesOneWholeCodePointBeforeTheCaret() {
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("say"))
        assertEquals(2, TextEditPlanner.utf16LengthOfLastCodePoint("ok \uD83D\uDE00".takeLast(2)))
        assertEquals(2, TextEditPlanner.utf16LengthOfLastCodePoint("\uD83D\uDE00"))
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("\uD83D\uDE00a".takeLast(2)))
        // A lone low surrogate after a letter is removed alone; nothing before the caret is one unit.
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("a\uDE00"))
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint(""))
        // A failed read, or a low surrogate whose partner the read does not show, deletes nothing.
        assertNull(TextEditPlanner.utf16LengthOfLastCodePoint(null))
        assertNull(TextEditPlanner.utf16LengthOfLastCodePoint("\uDE00"))
    }

    @Test
    fun oneDeletionRemovesOneWholeCodePointAfterTheCaret() {
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("sa"))
        assertEquals(2, TextEditPlanner.utf16LengthOfFirstCodePoint("\uD83D\uDE00"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("a\uD83D"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("\uD83Da"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint(""))
        assertNull(TextEditPlanner.utf16LengthOfFirstCodePoint(null))
        assertNull(TextEditPlanner.utf16LengthOfFirstCodePoint("\uD83D"))
    }

    /**
     * Google Docs reports success from `deleteSurroundingTextInCodePoints` and keeps the text
     * (sessions 13792 and 15369: about 40 Backspace presses and two replacements changed nothing),
     * while typing and replacing a composing word work there. Deletions use `deleteSurroundingText`.
     */
    @Test
    fun noEditorDeletionCountsCodePoints() {
        val mainDir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val callers = mainDir.walkTopDown()
            // The metered connection passes on what it is given; it starts no deletion itself.
            .filter { it.isFile && it.extension == "kt" && it.name != "MeteredInputConnection.kt" }
            .filter { it.readText().contains(".deleteSurroundingTextInCodePoints(") }
            .map { it.name }
            .toList()
        assertTrue("deleteSurroundingTextInCodePoints is called in $callers", callers.isEmpty())
    }
}
