package com.fuseki.mcpheekeyboard

import android.speech.SpeechRecognizer
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTextFormatterTest {

    @Test
    fun formatsDictationWithSmartSpacingAndSentenceCapitalization() {
        assertEquals("Hello world ", VoiceTextFormatter.formatDictationInsertion("hello world", ""))
        assertEquals(" Hello world ", VoiceTextFormatter.formatDictationInsertion("hello world", "Great."))
        assertEquals("Hello world ", VoiceTextFormatter.formatDictationInsertion("hello world", "Great! "))
        assertEquals(" Hello", VoiceTextFormatter.formatDictationInsertion("hello", "Great.", appendTrailingSpace = false))
        assertEquals(" world ", VoiceTextFormatter.formatDictationInsertion("world", "hello"))
        assertEquals("world ", VoiceTextFormatter.formatDictationInsertion("world", "hello "))
        assertEquals("world ", VoiceTextFormatter.formatDictationInsertion("world", "(\""))
        assertEquals("", VoiceTextFormatter.formatDictationInsertion("   ", "hello"))

        assertTrue(VoiceTextFormatter.shouldCapitalizeAfter(""))
        assertTrue(VoiceTextFormatter.shouldCapitalizeAfter("Done. "))
        assertTrue(VoiceTextFormatter.shouldCapitalizeAfter("Really?\n"))
        assertFalse(VoiceTextFormatter.shouldCapitalizeAfter("hello "))
        assertFalse(VoiceTextFormatter.shouldCapitalizeAfter("hello, "))
    }

    @Test
    fun mapsSpeechRecognizerErrorsToStructuredCodes() {
        val (permCode, permMsg) = VoiceTextFormatter.describeError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        assertEquals("VOICE_PERMISSION", permCode)
        assertTrue(permMsg.contains("permission", ignoreCase = true))

        val (noMatchCode, _) = VoiceTextFormatter.describeError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("VOICE_NO_MATCH", noMatchCode)

        val (packCode, packMsg) = VoiceTextFormatter.describeError(13)
        assertEquals("VOICE_LANGUAGE_UNAVAILABLE", packCode)
        assertTrue(packMsg.contains("voice pack", ignoreCase = true))
    }
}
