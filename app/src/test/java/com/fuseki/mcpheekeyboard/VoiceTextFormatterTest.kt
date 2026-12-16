package com.fuseki.mcpheekeyboard

import android.speech.SpeechRecognizer
import com.fuseki.mcpheekeyboard.voice.VoiceDictationController
import com.fuseki.mcpheekeyboard.voice.VoiceEngineFactory
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerAdapter
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerListener
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTextFormatterTest {

    private class FakeRecognizer(
        val listener: VoiceRecognizerListener,
        val stopError: Throwable? = null,
        val emitClientErrorOnCancel: Boolean = false,
    ) : VoiceRecognizerAdapter {
        var started = 0
        var stopped = 0
        var canceled = 0
        var destroyed = 0
        override fun startListening() { started++ }
        override fun stopListening() {
            stopped++
            stopError?.let { throw it }
        }
        override fun cancel() {
            canceled++
            if (emitClientErrorOnCancel) {
                listener.onError(SpeechRecognizer.ERROR_CLIENT)
            }
        }
        override fun destroy() { destroyed++ }
    }

    private class FakeVoiceFactory(
        var hasPermission: Boolean = true,
        var available: Boolean = true,
        var stopError: Throwable? = null,
        var emitClientErrorOnCancel: Boolean = false,
    ) : VoiceEngineFactory {
        val created = mutableListOf<FakeRecognizer>()
        override fun hasRecordAudioPermission(): Boolean = hasPermission
        override fun isServiceAvailable(): Boolean = available
        override fun create(listener: VoiceRecognizerListener): VoiceRecognizerAdapter? {
            if (!available) return null
            return FakeRecognizer(listener, stopError, emitClientErrorOnCancel).also { created.add(it) }
        }
    }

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

    @Test
    fun stopWithoutPartialRequestsFinalRecognitionInsteadOfCanceling() {
        val factory = FakeVoiceFactory()
        val finals = mutableListOf<Pair<Long, String>>()
        val errors = mutableListOf<Pair<String, String>>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
                override fun onVoiceFinalText(sessionId: Long, spokenText: String) {
                    finals.add(sessionId to spokenText)
                }
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode to userMessage)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = {},
        )

        assertTrue(controller.start())
        val sid = controller.activeSessionId
        val rec = factory.created.single()

        // Press Stop before any partial transcript arrives: must call stopListening(), not cancel().
        controller.stop()
        assertEquals(1, rec.stopped)
        assertEquals(0, rec.canceled)
        assertTrue(controller.isListening)

        rec.listener.onFinalText("quick phrase")
        assertEquals(listOf(sid to "quick phrase"), finals)
        assertTrue(errors.isEmpty())
        assertFalse(controller.isListening)
    }

    @Test
    fun emptyFinalResultNeverCommitsUnconfirmedPartial() {
        val factory = FakeVoiceFactory()
        val finals = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
                override fun onVoiceFinalText(sessionId: Long, spokenText: String) {
                    finals.add(spokenText)
                }
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = {},
        )

        assertTrue(controller.start())
        val rec = factory.created.single()
        rec.listener.onPartialText("provisional guess")
        rec.listener.onFinalText("   ")

        assertTrue("Empty final result must not commit provisional partial", finals.isEmpty())
        assertEquals(listOf("VOICE_NO_MATCH"), errors)
        assertFalse(controller.isListening)
    }

    @Test
    fun staleRecognizerCallbacksFromPriorSessionAreIgnored() {
        val factory = FakeVoiceFactory()
        val finals = mutableListOf<Pair<Long, String>>()
        val errors = mutableListOf<String>()
        val states = mutableListOf<Pair<Boolean, String?>>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {
                    states.add(listening to partialText)
                }
                override fun onVoiceFinalText(sessionId: Long, spokenText: String) {
                    finals.add(sessionId to spokenText)
                }
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = {},
        )

        assertTrue(controller.start())
        val firstRec = factory.created[0]
        controller.cancel()

        // Start a second session; late callbacks from firstRec must be completely ignored.
        assertTrue(controller.start())
        val secondSid = controller.activeSessionId
        val secondRec = factory.created[1]

        firstRec.listener.onPartialText("stale partial")
        firstRec.listener.onFinalText("stale final")
        firstRec.listener.onError(SpeechRecognizer.ERROR_SERVER)

        assertTrue(controller.isListening)
        assertTrue(finals.isEmpty())
        assertTrue(errors.isEmpty())

        secondRec.listener.onFinalText("fresh final")
        assertEquals(listOf(secondSid to "fresh final"), finals)
        assertFalse(controller.isListening)
    }

    @Test
    fun activeSessionClientErrorIsReportedWhileCancelClientErrorIsIgnored() {
        val factory = FakeVoiceFactory(emitClientErrorOnCancel = true)
        val errors = mutableListOf<Pair<String, String>>()
        val warnings = mutableListOf<String>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
                override fun onVoiceFinalText(sessionId: Long, spokenText: String) {}
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode to userMessage)
                }
            },
            logInfo = {},
            logWarn = { warnings.add(it) },
            logError = {},
        )

        // Explicit cancel() bumps currentSessionId before invoking rec.cancel(), so self-triggered ERROR_CLIENT is silent.
        assertTrue(controller.start())
        controller.cancel()
        assertFalse(controller.isListening)
        assertTrue(errors.isEmpty())

        // Unexpected ERROR_CLIENT on an active session must surface to the user and log.
        assertTrue(controller.start())
        val activeRec = factory.created[1]
        activeRec.listener.onError(SpeechRecognizer.ERROR_CLIENT)
        assertFalse(controller.isListening)
        assertEquals(listOf("VOICE_CLIENT" to "Voice input canceled"), errors)
        assertTrue(warnings.any { it.contains("VOICE_ERROR code=VOICE_CLIENT") })
    }

    @Test
    fun stopListeningFailureLogsAndSurfacesUserError() {
        val factory = FakeVoiceFactory(stopError = IllegalStateException("binder dead"))
        val errors = mutableListOf<Pair<String, String>>()
        val errorLogs = mutableListOf<String>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
                override fun onVoiceFinalText(sessionId: Long, spokenText: String) {}
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode to userMessage)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = { errorLogs.add(it) },
        )

        assertTrue(controller.start())
        controller.stop()
        assertFalse(controller.isListening)
        assertEquals(1, errors.size)
        assertEquals("VOICE_STOP_FAILED", errors.single().first)
        assertTrue(errorLogs.any { it.contains("VOICE_STOP_FAILED err=IllegalStateException") })
    }
}
