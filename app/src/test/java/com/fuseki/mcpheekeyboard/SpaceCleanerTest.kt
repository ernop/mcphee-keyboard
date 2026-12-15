package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.SpaceCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceCleanerTest {

    @Test
    fun cleansRepeatedSpacesNbspStrayAndMissingPunctuationSpaces() {
        val messy = "  Hello\u00A0\u00A0,   world ! This  is ( nice ) .Next line,here\u200B  \n  Second\t\tline . "
        val res = SpaceCleaner.clean(messy)
        assertEquals(
            "Hello, world! This is (nice). Next line, here\nSecond line.",
            res.text,
        )
        assertTrue("Expected positive changeCount, got ${res.changeCount}", res.changeCount > 0)
    }

    @Test
    fun preservesUrlsEmailsDecimalsEllipsesAndFilenames() {
        val clean = "Check https://github.com/ernop/mcphee-keyboard and KeyboardView.kt or test@example.com for 3.14 ... ok."
        val res = SpaceCleaner.clean(clean)
        assertEquals(clean, res.text)
        assertEquals(0, res.changeCount)
    }

    @Test
    fun preservesZwjEmojiAndZwnjWhileStrippingZwspAndBom() {
        val withEmojiAndZwnj = "\uFEFFHello  \uD83D\uDC69\u200D\uD83D\uDCBB and \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66 and \u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645\u200B !"
        val res = SpaceCleaner.clean(withEmojiAndZwnj)
        assertEquals(
            "Hello \uD83D\uDC69\u200D\uD83D\uDCBB and \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66 and \u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645!",
            res.text,
        )
        assertTrue(res.changeCount > 0)
    }
}
