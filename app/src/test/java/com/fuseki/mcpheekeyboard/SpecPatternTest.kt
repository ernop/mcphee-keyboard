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
    fun aClassThatMeansOtherCharactersOnOtherEnginesFails() {
        assertEquals("[^${McPheeSpec.JS_WHITESPACE}<>()]", McPheeSpec.jsPattern("[^\\s<>()]"))
        assertEquals("a[${McPheeSpec.JS_WHITESPACE}]b", McPheeSpec.jsPattern("a\\sb"))
        assertThrows(IllegalStateException::class.java) { McPheeSpec.jsPattern("[@#][\\w']+") }
    }
}
