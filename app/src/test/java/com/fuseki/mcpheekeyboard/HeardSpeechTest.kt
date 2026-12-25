package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.voice.HeardPart
import com.fuseki.mcpheekeyboard.voice.HeardSpeech
import com.fuseki.mcpheekeyboard.voice.HeardStretch
import com.fuseki.mcpheekeyboard.voice.HeardWord
import com.fuseki.mcpheekeyboard.voice.heardSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is made of a recognizer's result. The parts come as Google's recognizers send them: a word with its marks each. */
class HeardSpeechTest {

    private fun heard(text: String, vararg parts: HeardPart): HeardSpeech = heardSpeech(listOf(text), parts.asList(), stretches = null)!!
    private val HeardSpeech.certainties: List<Int?> get() = words.map { it.certainty }
    private val HeardSpeech.times: List<Long?> get() = words.map { it.startMs }

    @Test
    fun everyWordHasItsCertaintyAndTime() {
        val heard = heard(" We need bricks, today. ", HeardPart("We", 5, 120), HeardPart("need", 4, 400), HeardPart("bricks,", 1, 700), HeardPart("today.", 3, 1_300))
        assertEquals("We need bricks, today.", heard.text)
        assertEquals(listOf(HeardWord(5, 120), HeardWord(4, 400), HeardWord(1, 700), HeardWord(3, 1_300)), heard.words)
    }

    @Test
    fun withoutCertaintyItIsUnknown() {
        assertEquals("no parts at all", listOf(HeardWord(), HeardWord()), heard("two words").words)
        for (none in listOf(0, -1, 6)) {
            val heard = heard("two words", HeardPart("two", none, 100), HeardPart("words", 2, 0))
            assertEquals("$none is no certainty", listOf(null, 2), heard.certainties)
            assertEquals("0 is no time", listOf(100L, null), heard.times)
        }
    }

    @Test
    fun wordsWithoutAPartOfTheirOwnStayUnknown() {
        assertEquals("the first is missing", listOf(null, 4, 3), heard("we need bricks", HeardPart("need", 4, 1), HeardPart("bricks", 3, 1)).certainties)
        assertEquals("one in the middle", listOf(5, null, 3), heard("we need bricks", HeardPart("we", 5, 1), HeardPart("bricks", 3, 1)).certainties)
        assertEquals(
            "written as a number, which none of the parts is",
            listOf(5, null, 3),
            heard("need 25 bricks", HeardPart("need", 5, 1), HeardPart("twenty", 4, 1), HeardPart("five", 4, 1), HeardPart("bricks", 3, 1)).certainties,
        )
        assertEquals("of the same word twice, which one it is", listOf(null, null, 3), heard("no no bricks", HeardPart("no", 5, 1), HeardPart("bricks", 3, 1)).certainties)
        assertEquals("both are there", listOf(5, 2, 3), heard("no no bricks", HeardPart("no", 5, 1), HeardPart("no", 2, 1), HeardPart("bricks", 3, 1)).certainties)
    }

    @Test
    fun marksAndCapitalsDoNotMatter() {
        val heard = heard("Well-known \u2014 \u201cYes!\u201d", HeardPart("well-known", 5, 10), HeardPart("\u2014", 1, 20), HeardPart("yes", 4, 30))
        assertEquals(listOf(HeardWord(5, 10), HeardWord(1, 20), HeardWord(4, 30)), heard.words)
    }

    @Test
    fun aPartOfSeveralWordsSaysTheSameAboutEachAndWhenTheFirstBegan() {
        val heard = heard("in New York", HeardPart("in", 5, 10), HeardPart("New York", 2, 300))
        assertEquals(listOf(HeardWord(5, 10), HeardWord(2, 300), HeardWord(2, null)), heard.words)
    }

    @Test
    fun otherReadingsAreCountedForEachStretch() {
        val text = "we need the bricks"
        fun readings(vararg stretches: HeardStretch) = heardSpeech(listOf(text), emptyList(), listOf(stretches.asList()))!!.otherReadings
        assertEquals(listOf(1, 3), readings(HeardStretch(3, 7, listOf("knead")), HeardStretch(12, 18, listOf("bridge", "brick", "brigs"))))
        assertEquals("the text itself is no other reading", listOf(1), readings(HeardStretch(3, 7, listOf("need")), HeardStretch(12, 18, listOf("bricks", "bridge"))))
        assertEquals("there are none", emptyList<Int>(), readings())
        assertNull("it does not say", heard(text).otherReadings)
        assertEquals("a place outside the text", listOf(2), readings(HeardStretch(-1, 90, listOf("knead", "need"))))
    }

    @Test
    fun theFirstTextWithWordsCounts() {
        val stretches = listOf(emptyList(), listOf(HeardStretch(0, 3, listOf("to"))))
        val heard = heardSpeech(listOf(" ", "two words", "2 words"), listOf(HeardPart("two", 5, 1)), stretches)!!
        assertEquals("two words", heard.text)
        assertEquals("with the stretches that are its own", listOf(1), heard.otherReadings)
        for (nothing in listOf(emptyList(), listOf(""), listOf("  ", ""))) assertNull("$nothing", heardSpeech(nothing, listOf(HeardPart("two", 5, 1)), stretches))
    }
}
