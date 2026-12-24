package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class TapStreamBufferTest {

    @Test
    fun retainsTapTraceAcrossSpaceWhenBackspacingBackIntoWord() {
        val buf = TapStreamBuffer(capacity = 16)
        val word = "hellp"
        val pts = word.map { ch ->
            val idx = ch - 'a'
            SwipePoint(SwipeGeometry.keyX(idx) + 0.1f, SwipeGeometry.keyY(idx))
        }
        for (i in word.indices) {
            buf.recordChar(word[i], pts[i])
        }
        // Commit a Space; trace for "hellp" doesn't match while trailing Space is at tail.
        buf.recordSpace()
        assertNull(buf.traceForWord("hellp"))

        // Backspace across the Space restores all 5 exact tap coordinates for "hellp".
        buf.popLast()
        val restored = buf.traceForWord("hellp")
        assertNotNull("Expected tap coordinates preserved after backspacing Space", restored)
        assertEquals(pts, restored)
    }

    private fun at(x: Float) = SwipePoint(x, 0f)

    private fun chosenIn(word: String, presses: List<TapStreamBuffer.Entry>): String {
        assertEquals("one press per letter", word, presses.joinToString("") { it.ch.toString() })
        return presses.joinToString("") { if (it.chosen) it.ch.uppercase() else it.ch.toString() }
    }

    @Test
    fun pressesBeforeTheCaretAreKnownWhileTheyMatchTheWord() {
        val buf = TapStreamBuffer()
        buf.recordChar('x', at(1f), chosen = true)
        buf.recordChar('a', at(2f))
        assertEquals("the word began before these presses", "heXa", chosenIn("hexa", buf.pressesOf("hexa")))
        assertEquals(listOf(false, false, true, true), buf.pressesOf("hexa").map { it.isKnown })
        assertEquals("the caret is inside the word", "heXagon", chosenIn("hexagon", buf.pressesOf("hexagon", caret = 4)))
        assertEquals("another word", "hexb", chosenIn("hexb", buf.pressesOf("hexb")))
        buf.recordSpace()
        assertEquals("a word typed before the last Space", "hexa", chosenIn("hexa", buf.pressesOf("hexa")))
        buf.popLast()
        buf.popLast()
        assertEquals("the last letter was deleted", "heX", chosenIn("hex", buf.pressesOf("hex")))
    }

    @Test
    fun aLetterPickedFromAPopupStaysKnownWhenTheCaretComesBack() {
        val buf = TapStreamBuffer()
        buf.recordChar('h', at(1f), chosen = true)
        buf.recordChar('o', at(2f))
        buf.recordChar('t', at(3f))
        buf.keepWord("hot")
        buf.clear()
        assertEquals("the caret is elsewhere", "hot", chosenIn("hot", buf.pressesOf("hot")))
        buf.resumeWord("cold")
        assertEquals("a word that was tapped", 0, buf.size)
        buf.resumeWord("hot")
        assertEquals("Hot", chosenIn("hot", buf.pressesOf("hot")))
        assertEquals("the touches are back too", listOf(1f, 2f, 3f), buf.traceForWord("hot")?.map { it?.x })
        // Deleting and typing on goes on from there.
        buf.popLast()
        buf.recordChar('p', at(4f), chosen = true)
        assertEquals("HoP", chosenIn("hop", buf.pressesOf("hop")))
        // Presses typed since are not replaced by kept ones.
        buf.resumeWord("hot")
        assertEquals("HoP", chosenIn("hop", buf.pressesOf("hop")))
        buf.clear()
        buf.resumeWord("Hot")
        assertEquals("the word was given a capital since", listOf(true, false, false), buf.pressesOf("Hot").map { it.chosen })
        buf.forgetWords()
        buf.clear()
        buf.resumeWord("hot")
        assertEquals("another field", 0, buf.size)
    }

    @Test
    fun aLetterPickedInTheMiddleOfAWordIsKeptWithTheWord() {
        val buf = TapStreamBuffer()
        buf.recordChar('h', at(1f), chosen = true)
        buf.recordChar('a', at(2f))
        buf.recordChar('t', at(3f))
        buf.keepWord("hat")
        // The caret goes back before the `t`; the `a` is deleted and an `x` picked.
        buf.clear()
        buf.resumeWord("hat", caret = 2)
        buf.popLast()
        buf.recordChar('x', at(5f), chosen = true)
        buf.keepWord("hxt", caret = 2)
        buf.clear()
        buf.resumeWord("hxt")
        assertEquals("HXt", chosenIn("hxt", buf.pressesOf("hxt")))
        // Back in the middle, the letters after the caret keep what was known of them.
        buf.recordChar('s', at(6f), chosen = true)
        buf.keepWord("hxts")
        buf.clear()
        buf.resumeWord("hxts", caret = 1)
        buf.keepWord("hxts", caret = 1)
        assertEquals("HXtS", chosenIn("hxts", buf.keptPressesOf("hxts")))
    }

    @Test
    fun aWordOfTappedLettersIsNotKept() {
        val buf = TapStreamBuffer()
        buf.recordChar('h', at(1f))
        buf.recordChar('i', at(2f))
        buf.keepWord("hi")
        assertEquals(emptyList<TapStreamBuffer.Entry>(), buf.keptPressesOf("hi"))
        buf.clear()
        buf.resumeWord("hi")
        assertEquals(0, buf.size)
    }

    @Test
    fun detectsLiveCrossSpaceMergesWithoutMergingCommonWordPairs() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )

        assertEquals("beautiful", suggester.suggestCrossSpaceMerge("beauti", "ful"))
        assertEquals("tomorrow", suggester.suggestCrossSpaceMerge("tomor", "row"))
        assertEquals("Beautiful", suggester.suggestCrossSpaceMerge("Beauti", "ful"))

        // Ordinary two-word pairs must never be falsely merged.
        assertNull(suggester.suggestCrossSpaceMerge("in", "to"))
        assertNull(suggester.suggestCrossSpaceMerge("to", "day"))
        assertNull(suggester.suggestCrossSpaceMerge("the", "cat"))
    }
}
