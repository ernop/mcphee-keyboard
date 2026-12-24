package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The spec's patterns are written for JavaScript, and the phone matches what they match there. */
class SpecPatternTest {
    private val exclusions = McPheeSpec.get().coreExclusionRegex

    @Test
    fun aLinkEndsAtEachCharacterJavaScriptCallsASpace() {
        for (space in listOf(' ', '\t', '\u000b', ' ', ' ', ' ', '　', '﻿')) {
            assertEquals("U+%04X".format(space.code), "https://x.example/a", exclusions.find("see https://x.example/a${space}now")?.value)
        }
        // Spaces to some engines, not to JavaScript.
        for (other in listOf('\u001c', '\u0085', '​')) {
            assertEquals("U+%04X".format(other.code), "https://x.example/a${other}now", exclusions.find("see https://x.example/a${other}now")?.value)
        }
    }

    @Test
    fun anAsciiLetterMatchesItsTwoCasesAndNoOtherLetter() {
        assertEquals("HTTPS://X.example/a", exclusions.find("see HTTPS://X.example/a now")?.value)
        assertEquals("a@b.Co", exclusions.find("mail a@b.Co ok")?.value)
        // Letters other engines fold to s and k when ignoring case; JavaScript does not.
        assertEquals(null, exclusions.find("see http\u017f://x.example/a now")?.value)
        assertEquals(null, exclusions.find("mail a@b.\u212ao ok")?.value)
    }

    @Test
    fun aPatternIsSpelledOutOrFails() {
        val ws = McPheeSpec.JS_WHITESPACE
        assertEquals("[^$ws<>()]", McPheeSpec.jsPattern("[^\\s<>()]"))
        assertEquals("[aA][$ws][bB]", McPheeSpec.jsPattern("a\\sb"))
        assertEquals("[A-Za-z0-9.-]", McPheeSpec.jsPattern("[A-Z0-9.-]"))
        assertEquals("\\u000b\\.", McPheeSpec.jsPattern("\\v\\."))
        for (pattern in listOf("[@#][\\w']+", "\\d", "[0-z]", "\u00e9", "(?<n>a)", "(?i)a")) {
            assertThrows(pattern, IllegalStateException::class.java) { McPheeSpec.jsPattern(pattern) }
        }
    }
}
