package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.Deletion
import com.fuseki.mcpheekeyboard.mcphee.WordDeleteMode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaretDeletionTest {

    private val thumb = "\uD83D\uDC4D"
    private val brownThumb = "$thumb\uD83C\uDFFD"
    private val heart = "\u2764\uFE0F"
    private val keycap = "1\uFE0F\u20E3"
    private val flag = "\uD83C\uDDF8\uD83C\uDDEA"
    private val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
    private val coupleOfTwoColours = "\uD83E\uDDD1\uD83C\uDFFB\u200D\u2764\uFE0F\u200D\uD83D\uDC8B\u200D\uD83E\uDDD1\uD83C\uDFFF"
    private val doubleMark = "\u203C\uFE0F"
    private val emoji = listOf(thumb, brownThumb, heart, keycap, flag, family, coupleOfTwoColours, doubleMark)

    @Test
    fun oneDeletionTakesAWholeEmoji() {
        for (sign in emoji) {
            for (beside in listOf("", "ok ", "a", "$thumb", "$flag", ". ")) {
                assertEquals("$beside|$sign", sign.length, Deletion.lastSign(beside + sign))
                assertEquals("$sign|$beside", sign.length, Deletion.firstSign(sign + beside))
            }
        }
        // Between two flags, and in a read that shows nothing but flags.
        assertEquals(4, Deletion.lastSign(flag.repeat(3)))
        assertEquals(4, Deletion.lastSign(flag.repeat(40).takeLast(Deletion.SIGN_WINDOW)))
        assertTrue(emoji.maxOf { it.length } * 3 < Deletion.SIGN_WINDOW)
    }

    @Test
    fun oneDeletionTakesOneCodePointOfOtherText() {
        assertEquals(1, Deletion.lastSign("say"))
        assertEquals(1, Deletion.lastSign("${thumb}a"))
        assertEquals("the accent first, then its letter", 1, Deletion.lastSign("cafe\u0301"))
        assertEquals(1, Deletion.lastSign("a\r\n"))
        // Two letters of a script that joins them with the sign that joins people to a family.
        assertEquals(1, Deletion.lastSign("\u0915\u094D\u200D\u0937"))
        assertEquals(1, Deletion.lastSign("12"))
        // A lone low surrogate after a letter is removed alone; nothing before the caret is one unit.
        assertEquals(1, Deletion.lastSign("a\uDE00"))
        assertEquals(1, Deletion.lastSign(""))
        assertEquals(1, Deletion.firstSign("sa"))
        assertEquals(1, Deletion.firstSign("a\uD83D"))
        assertEquals(1, Deletion.firstSign("\uD83Da"))
        assertEquals(1, Deletion.firstSign(""))
        // A failed read, or half a surrogate pair whose partner the read does not show, deletes nothing.
        assertNull(Deletion.lastSign(null))
        assertNull(Deletion.lastSign("\uDE00"))
        assertNull(Deletion.firstSign(null))
        assertNull(Deletion.firstSign("\uD83D"))
    }

    /** `|` is the caret. */
    private fun left(text: String, mode: WordDeleteMode): String {
        val (before, after) = text.split("|")
        val (left, right) = mode.lengths(before, after)
        return before.dropLast(left) + "|" + after.drop(right)
    }

    @Test
    fun aWordDeleteTakesTheWordAtTheCaret() {
        for (text in listOf("we saw the boats| here", "we saw the bo|ats here", "we saw the |boats here")) {
            assertEquals("we saw the | here", left(text, WordDeleteMode.WHOLE))
        }
        assertEquals("we saw the |ats here", left("we saw the bo|ats here", WordDeleteMode.BEFORE_CURSOR))
        assertEquals("we saw the bo| here", left("we saw the bo|ats here", WordDeleteMode.AFTER_CURSOR))
        assertEquals("we saw the boats| here", left("we saw the boats| here", WordDeleteMode.AFTER_CURSOR))
        assertEquals("room |", left("room 4815|", WordDeleteMode.WHOLE))
    }

    @Test
    fun aWordDeleteTakesTheLastThingWhereNoWordIsAtTheCaret() {
        val steps = listOf(
            "we saw boats, $brownThumb \n  it's $thumb$heart... (yes!)  |",
            "we saw boats, $brownThumb \n  it's $thumb$heart... (|",
            "we saw boats, $brownThumb \n  it's $thumb$heart... |",
            "we saw boats, $brownThumb \n  it's $thumb$heart|",
            "we saw boats, $brownThumb \n  it's $thumb|",
            "we saw boats, $brownThumb \n  it's |",
            "we saw boats, $brownThumb \n  |",
            "we saw boats, $brownThumb \n|",
            "we saw boats, $brownThumb |",
            "we saw boats, |",
            "we saw |",
            "we |",
            "|",
            "|",
        )
        for (mode in listOf(WordDeleteMode.WHOLE, WordDeleteMode.BEFORE_CURSOR)) {
            for ((text, next) in steps.zipWithNext()) assertEquals(next, left(text, mode))
        }
        assertEquals("a picture in the text", "see |", left("see \uFFFC|", WordDeleteMode.WHOLE))
        assertEquals("well|", left("well\r\n|", WordDeleteMode.WHOLE))
        assertEquals("$family|", left("$family - |", WordDeleteMode.WHOLE).replace(" |", "|"))
    }

    /** A selection is what any delete key takes, and both the button and the swipe from Backspace delete a word. */
    @Test
    fun aWordDeleteTakesASelection() {
        val body = ServiceSource.function("handleWordDelete")
        assertTrue("live.low to live.high" in body)
        assertTrue(Regex("""caretStart = scrub\?\.original\?\.start \?: anchor,\n\s*caretEnd = scrub\?\.original\?\.end \?: caret,\n\s*start = delStart,\n\s*end = delEnd,""").containsMatchIn(body))
        assertTrue(Regex("""if \(hasSelection \|\| .*\n.*\n\s*hasSelection = true\n\s*handleDelete\(ic, tapMetrics = tapMetrics\)\n\s*return""").containsMatchIn(body))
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
