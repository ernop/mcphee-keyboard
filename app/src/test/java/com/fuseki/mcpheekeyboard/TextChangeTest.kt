package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.TextChange
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class TextChangeTest {

    private fun change(old: String, new: String, caret: Int = new.length) = shown(old, TextChange.between(old, new, caret))

    private fun shown(old: String, change: TextChange) =
        "${old.take(change.prefixLen)}[${change.removed}>${change.inserted}]${old.takeLast(change.suffixLen)}"

    @Test
    fun findsTheChangedMiddle() {
        assertEquals("[>new]", change("", "new"))
        assertEquals("[old>]", change("old", ""))
        assertEquals("same[>]", change("same", "same"))
        assertEquals("one [two>2] three", change("one two three", "one 2 three"))
        assertEquals("one two[> three]", change("one two", "one two three"))
        assertEquals("[one >]two", change("one two", "two"))
        assertEquals("[abc>xyz]", change("abc", "xyz"))
    }

    @Test
    fun theCaretSaysWhichOfSeveralEqualLettersWasEdited() {
        assertEquals("he[>l]lo", change("helo", "hello", caret = 3))
        assertEquals("hel[>l]o", change("helo", "hello", caret = 4))
        assertEquals("he[l>]lo", change("hello", "helo", caret = 2))
        assertEquals("hel[l>]o", change("hello", "helo", caret = 3))
        assertEquals("[>ab ]ab ab", change("ab ab", "ab ab ab", caret = 3))
        assertEquals("ab ab[> ab]", change("ab ab", "ab ab ab", caret = 8))
        // A caret somewhere else cannot move the change to where the texts differ.
        assertEquals("hel[>l]o", change("helo", "hello", caret = 5))
        assertEquals("he[>l]lo", change("helo", "hello", caret = 0))
    }

    @Test
    fun aChangeAwayFromTheCaretCutsNoWordWhereItsPlaceIsOpen() {
        fun change(old: String, new: String) = shown(old, TextChange.betweenWords(old, new))
        assertEquals("one [two >]three", change("one two three", "one three"))
        assertEquals("one [>two ]three", change("one three", "one two three"))
        assertEquals("one [>the ]three", change("one three", "one the three"))
        assertEquals("ab ab[ ab>]", change("ab ab ab", "ab ab"))
        assertEquals("a letter inside a word has no such place", "hel[>l]o", change("helo", "hello"))
        assertEquals("a place that is not open stays", "a [cat>dog] sat", change("a cat sat", "a dog sat"))
        assertEquals("same[>]", change("same", "same"))
    }

    @Test
    fun neverSplitsACharacterOfTwoUnits() {
        val smile = "\uD83D\uDE00"
        val grin = "\uD83D\uDE01"
        val otherPlane = "\uD83E\uDE00"
        assertEquals("[$smile>$grin]", change(smile, grin))
        assertEquals("[$smile>$otherPlane]", change(smile, otherPlane))
        assertEquals("a[$smile>$grin]b", change("a${smile}b", "a${grin}b"))
        assertEquals("$smile[>$smile]", change(smile, smile + smile))
    }

    /** Most emoji share their first unit, some their second, so the texts agree inside the characters that changed. */
    @Test
    fun aCharacterNextToOneThatSharesAUnitWithItStays() {
        val smile = "\uD83D\uDE00"
        val grin = "\uD83D\uDE01"
        val otherPlane = "\uD83E\uDE00"
        for (caret in 0..4) {
            assertEquals("[>$grin]$smile", change(smile, grin + smile, caret))
            assertEquals("$smile[>$grin]", change(smile, smile + grin, caret))
            assertEquals("$smile[>$otherPlane]", change(smile, smile + otherPlane, caret))
            assertEquals("[$grin>]$smile", change(grin + smile, smile, caret))
        }
        assertEquals("[>$grin]$smile", shown(smile, TextChange.betweenWords(smile, grin + smile)))
        assertEquals("[$otherPlane>]$smile", shown(otherPlane + smile, TextChange.betweenWords(otherPlane + smile, smile)))
    }

    @Test
    fun rebuildsTheNewTextFromTheOldOne() {
        val random = Random(7)
        val letters = listOf("a", "b", " ", "\n", "\uD83D\uDE00", "\uD83D\uDE01", "\uD83E\uDE00")
        fun text() = (0 until random.nextInt(7)).joinToString("") { letters.random(random) }
        repeat(20_000) {
            val old = text()
            val new = text()
            for (c in listOf(TextChange.between(old, new, random.nextInt(new.length + 1)), TextChange.betweenWords(old, new))) {
                assertEquals(new, old.take(c.prefixLen) + c.inserted + old.takeLast(c.suffixLen))
                assertEquals(old, old.take(c.prefixLen) + c.removed + old.takeLast(c.suffixLen))
                for (part in listOf(c.removed, c.inserted)) {
                    assertEquals(part, String(part.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
                }
                assertEquals("the most that can stay of $old in $new", mostThatStays(old, new), c.prefixLen + c.suffixLen)
            }
        }
    }

    /** Found by trying every start and end made of whole characters. */
    private fun mostThatStays(old: String, new: String): Int {
        fun ends(text: String) = (0..text.length).filter { it == 0 || it == text.length || !text[it].isLowSurrogate() }
        val starts = ends(old).filter { new.startsWith(old.take(it)) }
        val tails = ends(old).map { old.length - it }.filter { new.endsWith(old.takeLast(it)) }
        return starts.maxOf { start -> start + tails.filter { start + it <= minOf(old.length, new.length) }.max() }
    }
}
