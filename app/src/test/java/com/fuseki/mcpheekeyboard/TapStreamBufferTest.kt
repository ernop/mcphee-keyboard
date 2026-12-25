package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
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
        // After a Space the caret is no longer behind "hellp".
        buf.recordSpace()
        assertEquals(List(5) { null }, buf.pressesOf("hellp").map { it.point })

        // Backspace across the Space restores all 5 exact tap coordinates for "hellp".
        buf.popLast()
        assertEquals(pts, buf.pressesOf("hellp").map { it.point })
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
        assertEquals("the touches are back too", listOf(1f, 2f, 3f), buf.pressesOf("hot").map { it.point?.x })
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
        assertEquals("it has no touches", List(4) { null }, buf.pressesOf("Hole").map { it.point })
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
        // The same letters tapped are only tapped, and say nothing of the word that was put in.
        buf.clear()
        "hole".forEachIndexed { i, ch -> buf.recordChar(ch, at(i.toFloat())) }
        assertEquals(List(4) { false }, whole("hole"))
        buf.recordSpace()
        buf.clear()
        assertEquals(List(4) { true }, whole("hole"))
        buf.enterField("another")
        assertEquals("another field", List(4) { false }, whole("hole"))
    }

    /** How a word came to stand in the field the last time is what counts when the caret comes back to it. */
    @Test
    fun aWordSpelledOutAfterItWasPutInWholeIsSpelledOutAndTheOtherWayRound() {
        val buf = TapStreamBuffer()
        buf.putWhole("hole\nforms,\nn/a\tform")
        // Also a form with a mark, wherever it stands.
        for (word in listOf("forms", "n/a", "form")) assertEquals(word, List(word.length) { true }, buf.pressesOf(word).map { it.whole })
        buf.recordChar('h', at(1f), chosen = true)
        "ole".forEach { buf.recordChar(it, at(2f)) }
        buf.clear()
        assertEquals("Hole", chosenIn("hole", buf.pressesOf("hole")))
        buf.putWhole("hole")
        assertEquals(List(4) { true }, buf.pressesOf("hole").map { it.whole })
        assertEquals("nothing was picked", "hole", chosenIn("hole", buf.pickedPressesOf("hole")))
    }

    /** `p` for a letter whose place is known, `t` for one that is only known as typed here, `w` for one put in whole. */
    private fun TapStreamBuffer.known(word: String, caret: Int = word.length): String =
        pressesOf(word, caret).joinToString("") { if (it.point != null) "p" else if (it.typed) "t" else if (it.whole) "w" else "?" }

    /** Some apps report the caret after each letter, and late, so that more letters come before the keyboard has read the field. */
    @Test
    fun lettersTypedBeforeAReportOfTheCaretGoOnWithTheNextOnes() {
        val buf = TapStreamBuffer()
        "ho".forEach { buf.recordChar(it, at(1f)) }
        buf.loseCaret()
        buf.recordChar('l', at(2f))
        assertEquals("ttp", buf.known("hol"))
        buf.loseCaret()
        assertEquals("ttt", buf.known("hol"))
        buf.recordChar('e', at(3f))
        assertEquals("typed directly in front of another word", "tttp??", buf.known("holeso", caret = 4))
        // Backspace goes back past the last report.
        buf.popLast()
        buf.popLast()
        assertEquals("tt", buf.known("ho"))
        buf.recordChar('t', at(4f))
        assertEquals("ttp", buf.known("hot"))
        buf.resumeWord("hot")
        buf.recordChar('s', at(5f))
        assertEquals("ttpp", buf.known("hots"))
        buf.recordSpace()
        assertEquals("tttt", buf.known("hots"))
    }

    @Test
    fun aReportOfAnotherPlaceMakesNoOtherWordOneTypedHere() {
        val buf = TapStreamBuffer()
        "hot".forEach { buf.recordChar(it, at(1f)) }
        buf.loseCaret()
        assertEquals("it only ends in the same letters", "????", buf.known("shot"))
        buf.recordChar('s', at(2f))
        assertEquals("only what was typed there", "?p", buf.known("is"))
        assertEquals("another field", "????", buf.apply { loseCaret(); enterField("another") }.known("hots"))
        // A mark, a Space, a word put in, a read of the field and another field each end what could go on.
        val ends = listOf<TapStreamBuffer.() -> Unit>(
            { clear() }, { recordSpace() }, { putWhole("so") }, { beginWord() }, { enterField("another") }, { forgetWords() },
        )
        fun afterReports() = TapStreamBuffer().apply { "shot".forEach { recordChar(it, at(1f)); loseCaret() } }
        assertEquals("ttttp", afterReports().apply { recordChar('s', at(2f)) }.known("shots"))
        ends.forEachIndexed { i, end ->
            assertEquals("$i", "????p", afterReports().apply { end(); recordChar('s', at(2f)) }.known("shots"))
        }
        assertEquals("what was read there goes on", "???tp", afterReports().apply { resumeWord("t"); recordChar('s', at(2f)) }.known("shots"))
    }

    /** A word of which not every letter was known once is known in full after it was typed so. */
    @Test
    fun whatWasNotKnownOfALetterIsAddedTheNextTime() {
        val buf = TapStreamBuffer()
        buf.resumeWord("hol")
        buf.recordChar('e', at(1f), chosen = true)
        buf.recordSpace()
        buf.clear()
        assertEquals("???p", buf.known("hole"))
        "hole".forEach { buf.recordChar(it, at(2f)) }
        buf.recordSpace()
        buf.clear()
        assertEquals("tttp", buf.known("hole"))
        assertEquals("the pick is not undone", "holE", chosenIn("hole", buf.pressesOf("hole")))
    }

    /** Google Docs, for one, writes a curved apostrophe for the one typed. */
    @Test
    fun theLettersAreTheSameWithACurvedApostrophe() {
        val buf = TapStreamBuffer()
        "don't".forEach { buf.recordChar(it, at(1f)) }
        assertEquals("ppppp", buf.known("don\u2019t"))
        buf.recordSpace()
        assertEquals("ttttt", buf.known("Don\u2019t"))
        buf.putWhole("Zorbax\u2019s")
        assertEquals("wwwwwwww", buf.known("zorbax's"))
    }

    /** On another board the same letters lie elsewhere. */
    @Test
    fun placesAreForgottenAndNothingElse() {
        val buf = TapStreamBuffer()
        fun places(word: String, caret: Int = word.length) = buf.pressesOf(word, caret).map { it.point }
        buf.recordChar('h', at(1f), chosen = true)
        buf.recordChar('o', at(2f))
        buf.recordSpace()
        buf.recordChar('i', at(3f))
        buf.recordChar('n', at(4f), chosen = true)
        buf.clear()
        buf.resumeWord("in", 1)
        assertEquals(listOf(at(3f), at(4f)), places("in", 1))
        buf.forgetPlaces()
        assertEquals("before and behind the caret", listOf(null, null), places("in", 1))
        assertEquals("iN", chosenIn("in", buf.pressesOf("in", 1)))
        assertEquals("a word left before", "Ho", chosenIn("ho", buf.pressesOf("ho")))
        assertEquals(listOf(null, null), places("ho"))
        buf.clear()
        buf.recordChar('a', at(5f))
        assertEquals("letters typed since", listOf(at(5f)), places("a"))
        // Also in a field that is entered again only on the other board.
        buf.enterField("chat")
        buf.recordChar('h', at(6f), chosen = true)
        buf.recordChar('e', at(7f))
        buf.enterField("search")
        buf.forgetPlaces()
        buf.enterField("chat")
        assertEquals(listOf(null, null), places("he"))
        assertEquals("He", chosenIn("he", buf.pressesOf("he")))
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
        assertEquals("no touches", listOf(null, null), buf.pressesOf("hi").map { it.point })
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
        buf.recordSpace()
        buf.putWhole("zorbax")
        type("quill")
        buf.loseCaret()
        buf.forgetWords()
        fun assertForgotten() {
            for (word in listOf("secret", "zorbax", "quill")) assertEquals(word, List(word.length) { false }, buf.pressesOf(word).map { it.isKnown })
        }
        assertForgotten()
        buf.enterField("chat")
        buf.enterField("password")
        assertForgotten()
    }

    /** What stays in the field when it is left stays there on the way back. */
    @Test
    fun aWordThatIsRightAsItStandsCountsAsPutInWhole() {
        val buf = TapStreamBuffer()
        buf.enterField("chat")
        "teh".forEach { buf.recordChar(it, at(1f)) }
        buf.enterField("search", right = setOf("teh"))
        assertEquals("???", buf.known("teh"))
        buf.enterField("chat")
        assertEquals("www", buf.known("Teh"))
        "teh".forEach { buf.recordChar(it, at(2f)) }
        assertEquals("typed again", "ppp", buf.known("teh"))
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
        assertEquals(listOf(1f, 2f), buf.pressesOf("ho").map { it.point?.x })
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
            TestLexiconAssets.meantWordRule,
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
