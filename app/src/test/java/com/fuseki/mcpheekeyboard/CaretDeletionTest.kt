package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaretDeletionTest {

    @Test
    fun oneDeletionRemovesOneWholeCodePointBeforeTheCaret() {
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("say"))
        assertEquals(2, TextEditPlanner.utf16LengthOfLastCodePoint("ok 😀"))
        assertEquals(2, TextEditPlanner.utf16LengthOfLastCodePoint("😀"))
        // A letter after an emoji, a lone low surrogate, and nothing readable are one unit each.
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("😀a"))
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint("a\uDE00"))
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint(""))
        assertEquals(1, TextEditPlanner.utf16LengthOfLastCodePoint(null))
    }

    @Test
    fun oneDeletionRemovesOneWholeCodePointAfterTheCaret() {
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("say"))
        assertEquals(2, TextEditPlanner.utf16LengthOfFirstCodePoint("😀 ok"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("a😀"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint("\uD83Da"))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint(""))
        assertEquals(1, TextEditPlanner.utf16LengthOfFirstCodePoint(null))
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
            .filter { it.isFile && it.extension == "kt" && it.readText().contains(".deleteSurroundingTextInCodePoints(") }
            .map { it.name }
            .toList()
        assertTrue("deleteSurroundingTextInCodePoints is called in $callers", callers.isEmpty())
    }
}
