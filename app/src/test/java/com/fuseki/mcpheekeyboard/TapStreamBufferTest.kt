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

    @Test
    fun detectsLiveCrossSpaceMergesWithoutMergingCommonWordPairs() {
        val wordfreqRoot = Path.of("src/main/assets/mcphee/vendor/wordfreq")
        val suggester = TapWordSuggester.fromAssets(
            Files.readString(wordfreqRoot.resolve("en-30k.txt")),
            Files.readString(wordfreqRoot.resolve("en-bigrams.txt")),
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
