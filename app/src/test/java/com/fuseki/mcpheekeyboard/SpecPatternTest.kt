package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** The spec's patterns are written for JavaScript, and the Rust engine matches what they match there. */
class SpecPatternTest {
    private fun firstExcluded(text: String): String? =
        McPheeSpec.coreExclusionSpans(text).firstOrNull()?.let { (start, end) -> text.substring(start, end) }

    @Test
    fun aLinkEndsAtEachCharacterJavaScriptCallsASpace() {
        for (space in listOf(' ', '\t', '\u000b', ' ', ' ', ' ', '　', '﻿')) {
            assertEquals("U+%04X".format(space.code), "https://x.example/a", firstExcluded("see https://x.example/a${space}now"))
        }
        // Spaces to some engines, not to JavaScript.
        for (other in listOf('\u001c', '\u0085', '​')) {
            assertEquals("U+%04X".format(other.code), "https://x.example/a${other}now", firstExcluded("see https://x.example/a${other}now"))
        }
    }

    @Test
    fun anAsciiLetterMatchesItsTwoCasesAndNoOtherLetter() {
        assertEquals("HTTPS://X.example/a", firstExcluded("see HTTPS://X.example/a now"))
        assertEquals("a@b.Co", firstExcluded("mail a@b.Co ok"))
        // Letters other engines fold to s and k when ignoring case; JavaScript does not.
        assertEquals(null, firstExcluded("see http\u017f://x.example/a now"))
        assertEquals(null, firstExcluded("mail a@b.\u212ao ok"))
    }
}
