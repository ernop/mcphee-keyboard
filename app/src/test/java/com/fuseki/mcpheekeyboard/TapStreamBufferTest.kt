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
        buf.clear()
        assertEquals("Space before the field was read again", "Hot", chosenIn("hot", buf.pressesOf("hot")))
        assertEquals("a word typed elsewhere", "cold", chosenIn("cold", buf.pressesOf("cold")))
        buf.resumeWord("hot")
        assertEquals("Hot", chosenIn("hot", buf.pressesOf("hot")))
        assertEquals("the touches are back too", listOf(1f, 2f, 3f), buf.traceForWord("hot")?.map { it.x })
        // Deleting and typing on goes on from there.
        buf.popLast()
        buf.recordChar('p', at(4f), chosen = true)
        assertEquals("HoP", chosenIn("hop", buf.pressesOf("hop")))
        buf.resumeWord("hop")
        assertEquals("HoP", chosenIn("hop", buf.pressesOf("hop")))
        buf.clear()
        assertEquals("the word was given a capital since", listOf(true, false, false), buf.pressesOf("Hot").map { it.chosen })
        assertEquals("HoP", chosenIn("hop", buf.pickedPressesOf("hop")))
        buf.recordChar('h', at(8f), chosen = true)
        assertEquals("the word being typed", "H", chosenIn("h", buf.pickedPressesOf("h")))
        buf.recordChar('i', at(9f))
        assertEquals("no word of its own", emptyList<TapStreamBuffer.Entry>(), buf.pickedPressesOf("h"))
        buf.enterField("another")
        assertEquals("another field", "hot", chosenIn("hot", buf.pressesOf("hot")))
        assertEquals(emptyList<TapStreamBuffer.Entry>(), buf.pickedPressesOf("hot"))
    }

    @Test
    fun aPickedLetterStaysKnownThroughEveryEditInsideItsWord() {
        val buf = TapStreamBuffer()
        /** The editor reports each edit made inside a word as a caret move; then the field is read again. */
        fun fieldRead(word: String, caret: Int) {
            buf.clear()
            buf.resumeWord(word, caret)
        }
        buf.recordChar('h', at(1f), chosen = true)
        buf.recordChar('a', at(2f))
        buf.recordChar('t', at(3f), chosen = true)
        // The caret goes back before the `t`; the `a` is deleted, an `x` picked and an `e` tapped.
        fieldRead("hat", 2)
        assertEquals("also after the caret", "HaT", chosenIn("hat", buf.pressesOf("hat", caret = 2)))
        buf.popLast()
        fieldRead("ht", 1)
        buf.recordChar('x', at(5f), chosen = true)
        fieldRead("hxt", 2)
        assertEquals("HXT", chosenIn("hxt", buf.pressesOf("hxt", caret = 2)))
        buf.recordChar('e', at(6f))
        fieldRead("hxet", 3)
        assertEquals("HXeT", chosenIn("hxet", buf.pressesOf("hxet", caret = 3)))
        fieldRead("hxet", 4)
        assertEquals("HXeT", chosenIn("hxet", buf.pressesOf("hxet")))
        // Del takes the `e`, the letter after the caret, which stays where it is.
        fieldRead("hxet", 2)
        buf.deleteAfterCaret()
        assertEquals("HXT", chosenIn("hxt", buf.pressesOf("hxt", caret = 2)))
        // A letter picked at the end of a word that was there before belongs to the whole word.
        fieldRead("hex", 3)
        buf.recordChar('a', at(7f), chosen = true)
        buf.recordSpace()
        buf.clear()
        assertEquals("hexA", chosenIn("hexa", buf.pressesOf("hexa")))
    }

    @Test
    fun aWordPutInWholeStaysOneWhenTheCaretComesBack() {
        val buf = TapStreamBuffer()
        fun whole(word: String) = buf.pressesOf(word).map { it.whole }
        buf.recordChar('h', at(1f))
        buf.recordChar('o', at(2f))
        // A chip finished the word; the editor reports that, and the field is read again.
        buf.putWhole("Hole")
        buf.clear()
        buf.resumeWord("Hole")
        assertEquals(List(4) { true }, whole("Hole"))
        assertNull("it has no touches", buf.traceForWord("Hole"))
        // A letter typed after it is a tap like any other, and Backspace leaves the rest as it was.
        buf.recordChar('s', at(3f))
        assertEquals(listOf(true, true, true, true, false), whole("Holes"))
        buf.popLast()
        buf.popLast()
        assertEquals(List(3) { true }, whole("Hol"))
        // Each word of a chip with two, and of a dictated text.
        buf.putWhole("a lot")
        assertEquals(List(3) { true }, whole("lot"))
        buf.putWhole("Say it's late, too. ")
        for (word in listOf("Say", "it's", "late", "too")) assertEquals(word, List(word.length) { true }, whole(word))
        // The same letters tapped are only tapped.
        buf.clear()
        "hole".forEachIndexed { i, ch -> buf.recordChar(ch, at(i.toFloat())) }
        assertEquals(List(4) { false }, whole("hole"))
        buf.enterField("another")
        assertEquals("another field", List(4) { false }, whole("hole"))
    }

    @Test
    fun aTappedWordStaysKnownAsTypedWithoutItsTouches() {
        val buf = TapStreamBuffer()
        buf.recordChar('h', at(1f))
        buf.recordChar('i', at(2f))
        buf.recordSpace()
        assertEquals(emptyList<TapStreamBuffer.Entry>(), buf.pickedPressesOf("hi"))
        buf.clear()
        buf.resumeWord("hi")
        assertEquals(listOf(true, true), buf.pressesOf("hi").map { it.typed })
        assertNull("no touches", buf.traceForWord("hi"))
        assertEquals("no picked letter either", emptyList<TapStreamBuffer.Entry>(), buf.pickedPressesOf("hi"))
        // Tapping the letters of a word that was spelled out does not undo its picks, nor take them over.
        buf.clear()
        buf.recordChar('h', at(3f), chosen = true)
        buf.recordChar('i', at(4f))
        buf.recordSpace()
        buf.recordChar('h', at(5f))
        buf.recordChar('i', at(6f))
        assertEquals("hi", chosenIn("hi", buf.pressesOf("hi")))
        buf.clear()
        assertEquals("Hi", chosenIn("hi", buf.pressesOf("hi")))
    }

    @Test
    fun eachFieldHasItsOwnWordsAndAPrivateOneHasNoneOnceItIsLeft() {
        val buf = TapStreamBuffer()
        fun typed(word: String) = buf.pressesOf(word).map { it.typed }
        fun type(word: String) = word.forEachIndexed { i, ch -> buf.recordChar(ch, at(i.toFloat())) }
        buf.enterField("chat")
        type("lost")
        buf.enterField("search")
        assertEquals(List(4) { false }, typed("lost"))
        type("cake")
        buf.enterField("chat")
        assertEquals("the word left unfinished", List(4) { true }, typed("lost"))
        assertEquals(List(4) { false }, typed("cake"))
        buf.resumeWord("lost")
        type("s")
        assertEquals(List(5) { true }, typed("losts"))
        buf.enterField("password")
        type("secret")
        buf.forgetWords()
        assertEquals(List(6) { false }, typed("secret"))
        buf.enterField("chat")
        buf.enterField("password")
        assertEquals(List(6) { false }, typed("secret"))
    }

    @Test
    fun pressesOfAReplacedWordAreNotThoseOfItsReplacement() {
        val buf = TapStreamBuffer()
        "heah".forEachIndexed { i, ch -> buf.recordChar(ch, at(i.toFloat())) }
        // Space wrote `yeah`; Backspace took the Space back.
        buf.recordSpace()
        buf.popLast()
        assertEquals(List(4) { false }, buf.pressesOf("yeah").map { it.isKnown })
        buf.resumeWord("yeah")
        buf.recordChar('s', at(9f))
        assertEquals(listOf(false, false, false, false, true), buf.pressesOf("yeahs").map { it.isKnown })
    }

    @Test
    fun undoingACorrectionBringsBackThePressesOfTheTypedWord() {
        val buf = TapStreamBuffer()
        buf.recordChar('h', at(1f), chosen = true)
        buf.recordChar('o', at(2f))
        // Space changed the word, and the undo took the Space away with the change.
        buf.recordSpace()
        buf.resumeWord("ho")
        assertEquals("Ho", chosenIn("ho", buf.pressesOf("ho")))
        assertEquals(listOf(1f, 2f), buf.traceForWord("ho")?.map { it.x })
        buf.recordChar('t', at(3f))
        assertEquals("Hot", chosenIn("hot", buf.pressesOf("hot")))
        // The same after a comma or Enter, and when the editor reported the change in between.
        buf.clear()
        buf.resumeWord("hot")
        assertEquals("Hot", chosenIn("hot", buf.pressesOf("hot")))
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
