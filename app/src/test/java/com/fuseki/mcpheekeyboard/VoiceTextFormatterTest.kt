package com.fuseki.mcpheekeyboard

import android.speech.SpeechRecognizer
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.voice.VoiceDictationController
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceEngineFactory
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerAdapter
import com.fuseki.mcpheekeyboard.voice.VoiceRecognizerListener
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /** As the keyboard inserts it: with the word list deciding which first words are ordinary. */
    private fun inserted(spoken: String, before: String) =
        VoiceTextFormatter.formatDictationInsertion(spoken, before) {
            VoiceTextFormatter.isOrdinaryWord(it, TestLexiconAssets.dict2026Hunspell)
        }

    @Test
    fun aTranscriptsFirstCapitalIsTakenBackOnlyInsideASentence() {
        // The recognizer starts every transcript with a capital, also when it continues a sentence.
        for (before in listOf("we met ", "first, ", "it rained; ", "at 5 ", "the \"door\" ", "(as planned) ", "well \u2014 ", "go home - ")) {
            assertEquals(before, "then we left. ", inserted("Then we left.", before))
        }
        // A new sentence, paragraph, list item or quotation keeps or gets it.
        for (before in listOf("", "Done. ", "Really? ", "Stop! ", "Done.\n", "a line\n", "- ", "Note: ", "he said \"", "he said \u201c", "he said \"stop.\" ")) {
            assertEquals(before, "Then we left. ", inserted("Then we left.", before))
        }
        for (before in listOf("", "Done. ", "a line\n")) {
            assertEquals(before, "Then we left. ", inserted("then we left.", before))
        }
    }

    @Test
    fun wordsWithACapitalOfTheirOwnKeepItInsideASentence() {
        for (spoken in listOf("Paris is far", "I think so", "I'm late", "I\u2019ll go", "Monday works", "NASA said so", "McDonald's is open", "Mark it down", "3 of them", "\"Yes\" was all")) {
            assertEquals("$spoken ", inserted(spoken, "and "))
        }
        // Function words are also names or months, and mean the ordinary word at a sentence start.
        for ((spoken, expected) in listOf("Will you come" to "will you come ", "It's late" to "it's late ", "Don\u2019t go" to "don\u2019t go ")) {
            assertEquals(expected, inserted(spoken, "and "))
        }
        // Until the word list has loaded no word counts as ordinary, so the capital stays.
        assertEquals("Then we left ", VoiceTextFormatter.formatDictationInsertion("Then we left", "and "))
    }

    @Test
    fun aSpaceSeparatesDictationFromAWordAMarkOrAClosingQuote() {
        for (before in listOf("word", "word,", "word.", "word)", "\"word\"", "\"word.\"", "the dogs'", "\u201cword\u201d", "50%", "-", "word -", "word \u2014")) {
            assertTrue(before, inserted("next", before).startsWith(" "))
        }
        for (before in listOf("", "word ", "word\n", "(", "\"", "(\"", "say \"", "say '", "\u201c", "well-", "word\u2014", "and/", "@", "#")) {
            assertFalse(before, inserted("next", before).startsWith(" "))
        }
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
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                    finals.add(sessionId to draft.text)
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
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                    finals.add(draft.text)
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
        rec.listener.onReadyForSpeech()
        rec.listener.onPartialText("provisional guess")
        controller.stop()
        rec.listener.onFinalText("   ")

        assertTrue("Empty final result must not commit provisional partial", finals.isEmpty())
        assertEquals("The shown words were lost, and that is said", listOf("VOICE_TAIL_LOST"), errors)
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
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                    finals.add(sessionId to draft.text)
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
        firstRec.listener.onSegmentText("stale segment")
        firstRec.listener.onFinalText("stale final")
        firstRec.listener.onError(SpeechRecognizer.ERROR_SERVER)

        assertTrue(controller.isListening)
        assertTrue(finals.isEmpty())
        assertTrue(errors.isEmpty())

        secondRec.listener.onReadyForSpeech()
        controller.stop()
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
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {}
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
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {}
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

    @Test
    fun voiceTargetSnapshotsFailClosedOnMissingOrInvalidEvidence() {
        // Missing/negative/out-of-bounds offsets or selection coordinates must be rejected at build time.
        assertNull(TextEditPlanner.buildVoiceTargetFromExtracted(null, 0, 0, 0))
        assertNull(TextEditPlanner.buildVoiceTargetFromExtracted("hello", -1, 0, 0))
        assertNull(TextEditPlanner.buildVoiceTargetFromExtracted("hello", 0, -1, 0))
        assertNull(TextEditPlanner.buildVoiceTargetFromExtracted("hello", 0, 0, 6))
        assertNull(TextEditPlanner.buildVoiceTargetFromSurrounding(null, 0, 0, 0))
        assertNull(TextEditPlanner.buildVoiceTargetFromSurrounding("hello", -1, 0, 0))
        assertNull(TextEditPlanner.buildVoiceTargetFromSurrounding("hello", 0, -1, 2))
        assertNull(TextEditPlanner.buildVoiceTargetFromSurrounding("hello", 0, 0, 9))

        // Split UTF-16 surrogate pair boundary must be rejected.
        val emoji = "\uD83D\uDE00"
        assertNull(TextEditPlanner.buildVoiceTargetFromExtracted(emoji, 0, 1, 1))
        assertNull(TextEditPlanner.buildVoiceTargetFromSurrounding(emoji, 0, 1, 1))

        // Start verification rejects null targets, non-empty selections without ExtractedText, and empty before at offset > 0.
        assertTrue(TextEditPlanner.verifyVoiceStartTarget(null) is TextEditPlanner.VoiceTargetVerification.Rejected)
        val surroundingWithSel = TextEditPlanner.buildVoiceTargetFromSurrounding("hello world", 0, 6, 11)!!
        val startSelCheck = TextEditPlanner.verifyVoiceStartTarget(surroundingWithSel)
        assertTrue(startSelCheck is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("selection_without_extracted", (startSelCheck as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        val windowAtCaret = TextEditPlanner.buildVoiceTargetFromExtracted("tail", startOffset = 50, selectionStart = 0, selectionEnd = 0)!!
        val startWindowCheck = TextEditPlanner.verifyVoiceStartTarget(windowAtCaret)
        assertTrue(startWindowCheck is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("missing_before_context", (startWindowCheck as TextEditPlanner.VoiceTargetVerification.Rejected).reason)
    }

    @Test
    fun voiceCommitVerificationRejectsDriftAndUnavailableSnapshots() {
        val anchor = TextEditPlanner.buildVoiceTargetFromSurrounding("foo bar", offset = 0, selectionStart = 3, selectionEnd = 3)!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceStartTarget(anchor))

        // Unavailable live snapshot fails closed (never treats null selection/context as safe).
        val nullLive = TextEditPlanner.verifyVoiceCommitTarget(anchor, null)
        assertTrue(nullLive is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("unverified_target", (nullLive as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Matching preceding text at another occurrence fails on cursor coordinate and trailing text.
        val secondOccurrence = TextEditPlanner.buildVoiceTargetFromSurrounding("foo bar foo", offset = 0, selectionStart = 11, selectionEnd = 11)!!
        val moved = TextEditPlanner.verifyVoiceCommitTarget(anchor, secondOccurrence)
        assertTrue(moved is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("cursor_moved", (moved as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Same cursor offset + same before text, but trailing text changed: must reject.
        val changedAfter = TextEditPlanner.buildVoiceTargetFromSurrounding("foo baz", offset = 0, selectionStart = 3, selectionEnd = 3)!!
        val afterMismatch = TextEditPlanner.verifyVoiceCommitTarget(anchor, changedAfter)
        assertTrue(afterMismatch is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("unverified_live_after", (afterMismatch as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Trailing text appended beyond a complete ExtractedText anchor snippet: must reject.
        val extractedAnchor = TextEditPlanner.buildVoiceTargetFromExtracted("foo bar", startOffset = 0, selectionStart = 3, selectionEnd = 3)!!
        val appendedAfter = TextEditPlanner.buildVoiceTargetFromSurrounding(
            "foo bar and much more trailing text",
            offset = 0,
            selectionStart = 3,
            selectionEnd = 3,
        )!!
        assertTrue(TextEditPlanner.verifyVoiceCommitTarget(extractedAnchor, appendedAfter) is TextEditPlanner.VoiceTargetVerification.Rejected)

        // Shorter/longer SurroundingText windows of the same unchanged document must not falsely reject.
        val shorterWindow = TextEditPlanner.buildVoiceTargetFromSurrounding("foo b", offset = 0, selectionStart = 3, selectionEnd = 3)!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(shorterWindow, anchor))
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(anchor, shorterWindow))

        // Truncated live beforeSnippet must fail closed so an earlier edit ("hello" -> "xello") cannot slip past.
        val fullPrefixAnchor = TextEditPlanner.buildVoiceTargetFromExtracted("hello world", startOffset = 0, selectionStart = 5, selectionEnd = 5)!!
        val truncatedLiveWindow = TextEditPlanner.buildVoiceTargetFromSurrounding("o world", offset = 4, selectionStart = 1, selectionEnd = 1)!!
        val truncatedPrefixCheck = TextEditPlanner.verifyVoiceCommitTarget(fullPrefixAnchor, truncatedLiveWindow)
        assertTrue(truncatedPrefixCheck is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("unverified_live_before", (truncatedPrefixCheck as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Same cursor offset + same after text, but preceding text replaced with equal length: must reject.
        val changedBefore = TextEditPlanner.buildVoiceTargetFromSurrounding("qux bar", offset = 0, selectionStart = 3, selectionEnd = 3)!!
        val beforeMismatch = TextEditPlanner.verifyVoiceCommitTarget(anchor, changedBefore)
        assertTrue(beforeMismatch is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("unverified_live_before", (beforeMismatch as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Selected text replaced in place with equal length: must reject.
        val selAnchor = TextEditPlanner.buildVoiceTargetFromExtracted("hello world!", 0, 6, 11)!!
        val selMutated = TextEditPlanner.buildVoiceTargetFromExtracted("hello earth!", 0, 6, 11)!!
        val selMismatch = TextEditPlanner.verifyVoiceCommitTarget(selAnchor, selMutated)
        assertTrue(selMismatch is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("selection_changed", (selMismatch as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Anchor had ExtractedText selection, live only has SurroundingText: must reject.
        val liveSurroundingSel = TextEditPlanner.buildVoiceTargetFromSurrounding("hello world!", 0, 6, 11)!!
        val degradedSel = TextEditPlanner.verifyVoiceCommitTarget(selAnchor, liveSurroundingSel)
        assertTrue(degradedSel is TextEditPlanner.VoiceTargetVerification.Rejected)
        assertEquals("selection_without_extracted", (degradedSel as TextEditPlanner.VoiceTargetVerification.Rejected).reason)

        // Exact matches pass: empty field, collapsed SurroundingText, ExtractedText selection, and long truncated document.
        val emptyA = TextEditPlanner.buildVoiceTargetFromSurrounding("", 0, 0, 0)!!
        val emptyB = TextEditPlanner.buildVoiceTargetFromSurrounding("", 0, 0, 0)!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(emptyA, emptyB))

        val exactSurrounding = TextEditPlanner.buildVoiceTargetFromSurrounding("foo bar", 0, 3, 3)!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(anchor, exactSurrounding))

        val exactExtracted = TextEditPlanner.buildVoiceTargetFromExtracted("hello world!", 0, 6, 11)!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(selAnchor, exactExtracted))

        val longDoc = "a".repeat(90) + "target" + "b".repeat(40)
        val longAnchor = TextEditPlanner.buildVoiceTargetFromExtracted(longDoc, 0, 96, 96)!!
        val longLive = TextEditPlanner.buildVoiceTargetFromSurrounding(
            text = longDoc.substring(32, 112),
            offset = 32,
            selectionStart = 64,
            selectionEnd = 64,
        )!!
        assertEquals(TextEditPlanner.VoiceTargetVerification.Verified, TextEditPlanner.verifyVoiceCommitTarget(longAnchor, longLive))
    }

    @Test
    fun errorCodes10Through15MapToOfficialAndroidSpeechConstants() {
        assertEquals("VOICE_TOO_MANY_REQUESTS", VoiceTextFormatter.describeError(10).first)
        assertEquals("VOICE_SERVER_DISCONNECTED", VoiceTextFormatter.describeError(11).first)
        assertEquals("VOICE_LANGUAGE_NOT_SUPPORTED", VoiceTextFormatter.describeError(12).first)
        assertEquals("VOICE_LANGUAGE_UNAVAILABLE", VoiceTextFormatter.describeError(13).first)
        assertEquals("VOICE_CANNOT_CHECK_SUPPORT", VoiceTextFormatter.describeError(14).first)
        assertEquals("VOICE_DOWNLOAD_EVENTS_UNAVAILABLE", VoiceTextFormatter.describeError(15).first)
    }

    @Test
    fun stopFinalizationTimeoutResetsStuckListeningState() {
        val factory = FakeVoiceFactory()
        val errors = mutableListOf<String>()
        var scheduled: Runnable? = null
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceStateChanged(listening: Boolean, partialText: String?) {}
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {}
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = {},
            scheduleDelay = { _, r -> scheduled = r },
            cancelDelay = { r -> if (scheduled === r) scheduled = null },
        )

        assertTrue(controller.start())
        controller.stop()
        assertTrue(controller.isListening)
        assertTrue(scheduled != null)

        // Simulate recognizer never firing onResults/onError after stopListening().
        scheduled!!.run()
        assertFalse(controller.isListening)
        assertEquals(listOf("VOICE_STOP_TIMEOUT"), errors)
    }

    @Test
    fun persistentSessionStitchesSegmentsRearmsOnSilenceAndCommitsOnlyOnInsert() {
        val factory = FakeVoiceFactory()
        val finals = mutableListOf<Pair<Long, String>>()
        val errors = mutableListOf<String>()
        val snapshots = mutableListOf<VoiceSessionSnapshot>()
        val scheduledTasks = ArrayDeque<Runnable>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
                    snapshots.add(snapshot)
                }
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                    finals.add(sessionId to draft.text)
                }
                override fun onVoiceError(errorCode: String, userMessage: String) {
                    errors.add(errorCode)
                }
            },
            logInfo = {},
            logWarn = {},
            logError = {},
            scheduleDelay = { _, r -> scheduledTasks.addLast(r) },
            cancelDelay = { r -> scheduledTasks.remove(r) },
        )

        assertTrue(controller.start())
        val sid = controller.activeSessionId
        val rec1 = factory.created[0]
        rec1.listener.onReadyForSpeech()
        rec1.listener.onSegmentText("First sentence.")
        rec1.listener.onSegmentText("very very good")
        assertTrue("Segmented speech stays listening without auto-committing", finals.isEmpty())
        assertEquals("First sentence. Very very good", controller.snapshot().finalizedText)

        // Long silence triggers ERROR_SPEECH_TIMEOUT after ready: must rearm instead of ending session.
        rec1.listener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(VoiceSessionState.REARMING, controller.snapshot().state)
        assertTrue(finals.isEmpty())
        assertTrue(errors.isEmpty())

        scheduledTasks.removeFirst().run()
        assertEquals(2, factory.created.size)
        val rec2 = factory.created[1]
        rec2.listener.onReadyForSpeech()
        rec2.listener.onFinalText("third part")
        assertEquals(VoiceSessionState.REARMING, controller.snapshot().state)
        assertEquals(3, controller.snapshot().finalizedSegments.size)

        // Undo removes only the last finalized segment.
        assertTrue(controller.undoLastSegment())
        assertEquals(listOf("First sentence.", "very very good"), controller.snapshot().finalizedSegments)

        // Pause preserves buffered text; Resume continues appending; explicit stop() commits once.
        controller.pause()
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertTrue(controller.resume())
        val rec3 = factory.created[2]
        rec3.listener.onReadyForSpeech()
        controller.stop()
        rec3.listener.onFinalText("final thought.")

        assertEquals(listOf(sid to "First sentence. Very very good final thought."), finals)
        assertTrue(errors.isEmpty())
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)
    }

    @Test
    fun errorBeforeReadyEntersInterruptedWithoutLoopingAndPreservesBufferedText() {
        val factory = FakeVoiceFactory()
        val finals = mutableListOf<String>()
        val scheduledTasks = ArrayDeque<Runnable>()
        val controller = VoiceDictationController(
            factory = factory,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                    finals.add(draft.text)
                }
                override fun onVoiceError(errorCode: String, userMessage: String) {}
            },
            logInfo = {},
            logWarn = {},
            logError = {},
            scheduleDelay = { _, r -> scheduledTasks.addLast(r) },
            cancelDelay = { r -> scheduledTasks.remove(r) },
        )

        assertTrue(controller.start())
        val rec1 = factory.created[0]
        rec1.listener.onReadyForSpeech()
        rec1.listener.onFinalText("kept text")
        scheduledTasks.removeFirst().run()

        // Second pass fails BEFORE onReadyForSpeech(): must enter INTERRUPTED, NOT schedule a tight retry loop.
        val rec2 = factory.created[1]
        rec2.listener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertTrue("No auto-rearm allowed on error before ready", scheduledTasks.isEmpty())
        assertEquals("kept text", controller.snapshot().finalizedText)

        // Explicit Insert while interrupted commits the preserved text cleanly.
        controller.stop()
        assertEquals(listOf("kept text"), finals)
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)
    }

    private class Recorder {
        val finals = mutableListOf<String>()
        val finalDrafts = mutableListOf<VoiceDraft>()
        val errors = mutableListOf<String>()
        val scheduled = mutableListOf<Runnable>()
        val saved = mutableListOf<VoiceDraft?>()
        var last = VoiceSessionSnapshot()
    }

    /** Timers are recorded and never removed, as when a timeout has already been dequeued. */
    private fun controllerWith(factory: FakeVoiceFactory, rec: Recorder) = VoiceDictationController(
        factory = factory,
        callback = object : VoiceDictationController.Callback {
            override fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
                rec.last = snapshot
                rec.saved.add(snapshot.persistableDraft)
            }
            override fun onVoiceFinalText(sessionId: Long, draft: VoiceDraft) {
                rec.finals.add(draft.text)
                rec.finalDrafts.add(draft)
            }
            override fun onVoiceError(errorCode: String, userMessage: String) { rec.errors.add(errorCode) }
        },
        logInfo = {},
        logWarn = {},
        logError = {},
        scheduleDelay = { _, r -> rec.scheduled.add(r) },
        cancelDelay = {},
    )

    @Test
    fun pauseKeepsTheLastWordsTheRecognizerIsStillFinalizing() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        val r1 = factory.created[0]
        r1.listener.onReadyForSpeech()
        r1.listener.onSegmentText("first part")
        r1.listener.onPartialText("second pa")

        controller.pause()
        assertEquals("Pause asks for the last words instead of canceling", 1, r1.stopped)
        assertEquals(0, r1.canceled)
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)

        r1.listener.onFinalText("second part")
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertEquals(listOf("first part", "second part"), controller.snapshot().finalizedSegments)
        assertTrue("Pausing never inserts", rec.finals.isEmpty())

        // A segmented session ends with its last segment, then the session end.
        assertTrue(controller.resume())
        val r2 = factory.created[1]
        r2.listener.onReadyForSpeech()
        controller.pause()
        r2.listener.onSegmentText("third part")
        r2.listener.onEndOfSegmentedSession()
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertEquals("first part second part third part", controller.snapshot().finalizedText)

        // Silence while finalizing for a pause still pauses; nothing was lost.
        assertTrue(controller.resume())
        val r3 = factory.created[2]
        r3.listener.onReadyForSpeech()
        controller.pause()
        r3.listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertNull(controller.snapshot().errorCode)
        assertTrue(rec.finals.isEmpty())
        assertTrue(rec.errors.isEmpty())
    }

    @Test
    fun pausingBeforeTheRecognizerIsReadyPausesAtOnce() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        controller.pause()
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertEquals(0, factory.created[0].stopped)
        assertEquals(1, factory.created[0].canceled)
    }

    @Test
    fun aFinalizationTimeoutKeepsTheDraftUnsentAndSaysTheLastWordsWereLost() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("kept words")

        controller.stop()
        rec.scheduled.last().run()
        assertTrue("Nothing is inserted without the last words", rec.finals.isEmpty())
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_STOP_TIMEOUT", controller.snapshot().errorCode)
        assertEquals("kept words", controller.snapshot().finalizedText)

        // Insert from the interrupted state inserts what was kept.
        controller.stop()
        assertEquals(listOf("kept words"), rec.finals)

        // The same holds when finalizing for a pause.
        assertTrue(controller.start())
        factory.created[1].listener.onReadyForSpeech()
        factory.created[1].listener.onSegmentText("more words")
        controller.pause()
        rec.scheduled.last().run()
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_STOP_TIMEOUT", controller.snapshot().errorCode)
        assertEquals("more words", controller.snapshot().finalizedText)
        assertEquals(listOf("kept words"), rec.finals)
    }

    @Test
    fun aStaleFinalizationTimeoutCannotEndALaterAttemptInTheSameSession() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        val sid = controller.activeSessionId
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("one")

        // Insert, then Pause while finalizing, then Resume and Insert again: one session throughout.
        controller.stop()
        val firstTimeout = rec.scheduled.last()
        controller.pause()
        factory.created[0].listener.onFinalText("two")
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertTrue(controller.resume())
        factory.created[1].listener.onReadyForSpeech()
        controller.stop()
        assertEquals(sid, controller.activeSessionId)
        val secondTimeout = rec.scheduled.last()
        assertTrue(firstTimeout !== secondTimeout)

        firstTimeout.run()
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)
        assertTrue(rec.finals.isEmpty())

        factory.created[1].listener.onFinalText("three")
        assertEquals(listOf("one two three"), rec.finals)
        secondTimeout.run()
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)
        assertEquals(listOf("one two three"), rec.finals)
    }

    @Test
    fun insertWhileFinalizingForAPauseWaitsForTheLastWords() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("start")
        controller.pause()
        controller.stop()
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)
        assertTrue(rec.finals.isEmpty())
        factory.created[0].listener.onFinalText("end")
        assertEquals(listOf("start end"), rec.finals)
    }

    @Test
    fun aFieldChangeWhileInsertingPausesWithTheLastWordsInsteadOfDroppingThem() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("start")
        controller.stop()
        controller.markHostTargetChanged()
        assertEquals(0, factory.created[0].canceled)
        factory.created[0].listener.onFinalText("end")
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertTrue(controller.snapshot().targetChanged)
        assertEquals("start end", controller.snapshot().finalizedText)
        assertTrue("Nothing reaches the new field without Insert here", rec.finals.isEmpty())
    }

    @Test
    fun speechSetAsideBeforeItsFirstWordsArriveIsKept() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        assertFalse(controller.snapshot().hasAnyText)
        controller.markHostTargetChanged()
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)
        assertEquals(0, factory.created[0].canceled)
        factory.created[0].listener.onFinalText("words said before the key")
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertTrue(controller.snapshot().targetChanged)
        assertEquals("words said before the key", controller.snapshot().finalizedText)
        assertTrue(rec.finals.isEmpty())

        // Nothing came back: the session ends without a draft or an error.
        controller.cancel()
        assertTrue(controller.start())
        factory.created[1].listener.onReadyForSpeech()
        controller.markHostTargetChanged()
        factory.created[1].listener.onFinalText("")
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)
        assertTrue(rec.errors.isEmpty())
        assertTrue(rec.finals.isEmpty())

        // A partial that no final replaced is reported, not dropped quietly.
        assertTrue(controller.start())
        factory.created[2].listener.onReadyForSpeech()
        factory.created[2].listener.onPartialText("half heard")
        controller.markHostTargetChanged()
        factory.created[2].listener.onFinalText("")
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)

        // Words an earlier pass dropped are reported though the set-aside pass brings none back.
        controller.cancel()
        assertTrue(controller.start())
        factory.created[3].listener.onReadyForSpeech()
        factory.created[3].listener.onPartialText("dropped")
        factory.created[3].listener.onFinalText("")
        assertTrue(controller.snapshot().wordsLost)
        rec.scheduled.last().run()
        factory.created[4].listener.onReadyForSpeech()
        controller.markHostTargetChanged()
        factory.created[4].listener.onFinalText("")
        assertEquals(listOf("VOICE_TAIL_LOST"), rec.errors)
        assertTrue(rec.finals.isEmpty())
    }

    @Test
    fun aRecoveredDraftOpensPausedWithoutTheMicrophone() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.restorePausedDraft(VoiceDraft("words from before"), recovered = true))
        val snap = controller.snapshot()
        assertEquals(VoiceSessionState.PAUSED, snap.state)
        assertTrue(snap.recoveredDraft)
        assertTrue(snap.targetChanged)
        assertTrue(factory.created.isEmpty())
        assertTrue(rec.finals.isEmpty())

        // A draft kept after a failed insert is not a recovered one.
        controller.cancel()
        assertTrue(controller.restorePausedDraft(VoiceDraft("kept")))
        assertFalse(controller.snapshot().recoveredDraft)

        // A fresh start never carries the flag.
        controller.cancel()
        assertTrue(controller.start())
        assertFalse(controller.snapshot().recoveredDraft)
        assertTrue(controller.snapshot().finalizedSegments.isEmpty())
    }

    @Test
    fun thePersistedDraftIsExactlyTheActiveSessionsFinalizedText() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertNull(controller.snapshot().persistableDraft)
        assertTrue(controller.start())
        assertNull("A session with nothing finalized clears the saved draft", rec.last.persistableDraft)
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onPartialText("not final")
        assertNull(rec.last.persistableDraft)
        factory.created[0].listener.onSegmentText("only segment")
        assertEquals(VoiceDraft("only segment"), rec.last.persistableDraft)

        // Undoing the only segment clears it from storage too.
        assertTrue(controller.undoLastSegment())
        assertNull(rec.last.persistableDraft)

        factory.created[0].listener.onSegmentText("again")
        assertEquals(VoiceDraft("again"), rec.last.persistableDraft)
        controller.cancel()
        assertNull(rec.last.persistableDraft)
    }

    @Test
    fun aSecondInsertWhileFinalizingWaitsForTheSameLastWords() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        val r = factory.created[0]
        r.listener.onReadyForSpeech()
        r.listener.onSegmentText("one")
        r.listener.onPartialText("tw")
        controller.stop()
        controller.stop()
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)
        assertEquals(0, r.canceled)
        assertTrue(rec.finals.isEmpty())
        r.listener.onFinalText("two")
        assertEquals(listOf("one two"), rec.finals)
    }

    @Test
    fun finalizingThatLosesWordsKeepsTheDraftAndSaysSo() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)

        // A recognizer error while inserting: nothing is inserted with words missing.
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("one")
        factory.created[0].listener.onPartialText("tw")
        controller.stop()
        factory.created[0].listener.onError(SpeechRecognizer.ERROR_AUDIO)
        assertTrue(rec.finals.isEmpty())
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_AUDIO", controller.snapshot().errorCode)
        assertEquals("one", controller.snapshot().finalizedText)
        controller.stop()
        assertEquals(listOf("one"), rec.finals)

        // Silence while a partial was showing, when pausing: the partial is reported lost.
        assertTrue(controller.start())
        factory.created[1].listener.onReadyForSpeech()
        factory.created[1].listener.onSegmentText("kept")
        factory.created[1].listener.onPartialText("never final")
        controller.pause()
        factory.created[1].listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_TAIL_LOST", controller.snapshot().errorCode)
        assertEquals("kept", controller.snapshot().finalizedText)
        controller.cancel()

        // An empty final result after a partial, when inserting with earlier words: kept, not inserted.
        assertTrue(controller.start())
        factory.created[2].listener.onReadyForSpeech()
        factory.created[2].listener.onSegmentText("first")
        factory.created[2].listener.onPartialText("second")
        controller.stop()
        factory.created[2].listener.onFinalText("")
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_TAIL_LOST", controller.snapshot().errorCode)
        assertEquals(listOf("one"), rec.finals)
        controller.cancel()

        // Silence with nothing pending while inserting: every word arrived, so it inserts.
        assertTrue(controller.start())
        factory.created[3].listener.onReadyForSpeech()
        factory.created[3].listener.onSegmentText("done")
        controller.stop()
        factory.created[3].listener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(listOf("one", "done"), rec.finals)
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)
    }

    @Test
    fun wordsDroppedWhileListeningHoldTheNextInsert() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)

        // Silence after a shown partial: dictation goes on, and the deck says words were lost.
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("one")
        factory.created[0].listener.onPartialText("two")
        factory.created[0].listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(VoiceSessionState.REARMING, controller.snapshot().state)
        assertTrue(controller.snapshot().wordsLost)
        controller.stop()
        assertTrue("Insert while rearming stops first", rec.finals.isEmpty())
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("VOICE_TAIL_LOST", controller.snapshot().errorCode)
        assertFalse(controller.snapshot().wordsLost)
        controller.stop()
        assertEquals(listOf("one"), rec.finals)

        // An empty final result after a partial, then more speech: the Insert still stops once,
        // after the words in flight arrive.
        assertTrue(controller.start())
        val r = factory.created[1]
        r.listener.onReadyForSpeech()
        r.listener.onSegmentText("first")
        r.listener.onPartialText("dropped")
        r.listener.onFinalText("")
        assertTrue(controller.snapshot().wordsLost)
        rec.scheduled.last().run()
        val r2 = factory.created[2]
        r2.listener.onReadyForSpeech()
        r2.listener.onPartialText("las")
        controller.stop()
        assertEquals(VoiceSessionState.FINISHING, controller.snapshot().state)
        r2.listener.onFinalText("last")
        assertEquals(VoiceSessionState.INTERRUPTED, controller.snapshot().state)
        assertEquals("first last", controller.snapshot().finalizedText)
        assertEquals(listOf("one"), rec.finals)
        controller.stop()
        assertEquals(listOf("one", "first last"), rec.finals)

        // Pausing keeps the mark; a session with nothing finalized ends with the error.
        assertTrue(controller.start())
        factory.created[3].listener.onReadyForSpeech()
        factory.created[3].listener.onPartialText("only partial")
        factory.created[3].listener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        controller.pause()
        assertEquals(VoiceSessionState.PAUSED, controller.snapshot().state)
        assertTrue(controller.snapshot().wordsLost)
        controller.stop()
        assertEquals(listOf("VOICE_TAIL_LOST"), rec.errors)
        assertEquals(VoiceSessionState.IDLE, controller.snapshot().state)

        // Words replaced by their final result are not lost.
        assertTrue(controller.start())
        factory.created[4].listener.onReadyForSpeech()
        factory.created[4].listener.onPartialText("fine")
        factory.created[4].listener.onFinalText("fine")
        assertFalse(controller.snapshot().wordsLost)
        controller.stop()
        assertEquals(listOf("one", "first last", "fine"), rec.finals)
    }

    @Test
    fun lostWordsSurviveARestartOfTheDraft() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("kept words")
        factory.created[0].listener.onPartialText("gone")
        factory.created[0].listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        val stored = rec.last.persistableDraft
        assertEquals(VoiceDraft("kept words", wordsLost = true), stored)

        // A new process restores the stored draft; its first Insert still stops to say so.
        val after = Recorder()
        val restarted = controllerWith(FakeVoiceFactory(), after)
        assertTrue(restarted.restorePausedDraft(stored!!, recovered = true))
        restarted.stop()
        assertTrue(after.finals.isEmpty())
        assertEquals("VOICE_TAIL_LOST", restarted.snapshot().errorCode)
        restarted.stop()
        assertEquals(listOf("kept words"), after.finals)
    }

    @Test
    fun theFinishedTranscriptIsSavedBeforeTheSessionEnds() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.start())
        factory.created[0].listener.onReadyForSpeech()
        factory.created[0].listener.onSegmentText("one")
        factory.created[0].listener.onPartialText("tw")
        controller.stop()
        factory.created[0].listener.onFinalText("two")
        assertEquals(listOf(VoiceDraft("one two")), rec.finalDrafts)
        // The last two snapshots: the whole transcript (saved), then the ended session (nothing).
        assertEquals(listOf(VoiceDraft("one two"), null), rec.saved.takeLast(2))

        // Words added to an unconfirmed draft keep its mark through to Insert.
        assertTrue(controller.restorePausedDraft(VoiceDraft("maybe sent", insertUnconfirmed = true)))
        assertTrue(controller.resume())
        factory.created[1].listener.onReadyForSpeech()
        factory.created[1].listener.onSegmentText("and more")
        assertEquals(VoiceDraft("maybe sent and more", insertUnconfirmed = true), rec.last.persistableDraft)
        controller.stop()
        factory.created[1].listener.onFinalText("words")
        assertEquals(VoiceDraft("maybe sent and more words", insertUnconfirmed = true), rec.finalDrafts.last())
        assertEquals(VoiceDraft("maybe sent and more words", insertUnconfirmed = true), rec.saved[rec.saved.size - 2])
    }

    @Test
    fun anUnconfirmedInsertMarkStaysWithItsDraftOnly() {
        val factory = FakeVoiceFactory()
        val rec = Recorder()
        val controller = controllerWith(factory, rec)
        assertTrue(controller.restorePausedDraft(VoiceDraft("maybe sent", insertUnconfirmed = true)))
        assertTrue(rec.last.insertUnconfirmed)
        assertEquals(VoiceDraft("maybe sent", insertUnconfirmed = true), rec.last.persistableDraft)
        controller.stop()
        assertEquals(listOf(VoiceDraft("maybe sent", insertUnconfirmed = true)), rec.finalDrafts)
        assertFalse(controller.snapshot().insertUnconfirmed)

        assertTrue(controller.restorePausedDraft(VoiceDraft("kept")))
        assertFalse(controller.snapshot().insertUnconfirmed)
        controller.cancel()
        assertTrue(controller.restorePausedDraft(VoiceDraft("again", insertUnconfirmed = true)))
        controller.cancel()
        assertTrue(controller.start())
        assertFalse(controller.snapshot().insertUnconfirmed)
    }

    @Test
    fun onlyCancelAndPrivateFieldsDiscardDictatedWords() {
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val text = java.io.File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val starts = Regex("""(?m)^    (?:override |private |internal )*fun """).findAll(text).map { it.range.first }.toList() + text.length
        val callers = starts.zipWithNext().map { (a, b) -> text.substring(a, b) }
            .filter { "cancelVoiceDictation()" in it && !it.contains("fun cancelVoiceDictation(") }
            .map { it.substringAfter("fun ").substringBefore("(") }
            .toSet()
        assertEquals(setOf("onCancelVoiceInput", "markSensitivePasteForCurrentField", "setAsideVoiceDictation"), callers)
        val setAside = text.substringAfter("private fun setAsideVoiceDictation(").substringBefore("\n    }\n")
        assertTrue("speech still being recognized is kept", "VoiceSessionState.LISTENING" in setAside)
        for (name in listOf("onKeyPress", "onSwipeGesture", "onOpenFullScreenWriter", "onOpenSettings")) {
            val body = text.substringAfter("override fun $name(").substringBefore("\n    override fun ")
            assertTrue("$name sets voice aside", "setAsideVoiceDictation()" in body)
        }
    }

    @Test
    fun theVoiceCommitHasNoPathIntoAFieldItWasNotAnchoredTo() {
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val text = java.io.File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val commit = text.substringAfter("private fun commitVoiceDictation(").substringBefore("\n    override fun ")
        assertFalse("an unanchored commit would accept any live cursor", "verifyVoiceStartTarget(" in commit)
        assertTrue("verifyVoiceCommitTarget(anchor!!.target, liveTarget)" in commit)
        // The transcript is saved before the editor is touched, and deleted only after a read shows it arrived.
        val saved = commit.indexOf("if (!saveVoiceDraft(unsent)) {")
        val marked = commit.indexOf("if (!saveVoiceDraft(attempted)) {")
        val firstEdit = minOf(commit.indexOf("commitPlannedReplacement("), commit.indexOf("ic.commitText("))
        assertTrue(saved in 0 until commit.indexOf("readVoiceTargetSnapshot(ic)"))
        assertTrue("the insert is marked unconfirmed on disk before the field is touched", marked in saved until firstEdit)
        // After the first editor call, every kept draft keeps that mark.
        assertFalse(commit.substring(firstEdit).contains("restorePausedDraft(unsent)"))
        val judged = commit.indexOf("TextEditPlanner.classifyVoiceInsert(")
        assertTrue(judged > firstEdit)
        // One read after the insert, reaching back over the words.
        val judgedCall = commit.substring(judged).substringBefore("\n        )")
        assertTrue("post = readVoiceInsertResult(" in judgedCall)
        assertTrue("insertionPoint = verifiedLive.selStart," in judgedCall)
        assertTrue("beforeChars = formatted.length + TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS," in judgedCall)
        assertFalse("getTextBefore" in judgedCall)
        assertEquals("only the private-field abort deletes before the read", 1, Regex("saveVoiceDraft\\(null\\)").findAll(commit.substring(0, judged)).count())
    }

    @Test
    fun theReadAfterAVoiceInsertTakesTheExtractedWindowOnlyWhenItShowsTheWords() {
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val text = java.io.File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val reader = text.substringAfter("private fun readVoiceInsertResult(").substringBefore("\n    private fun ")
        assertTrue("if (extracted != null && TextEditPlanner.voiceReadReachesBack(extracted, insertionPoint)) return extracted" in reader)
        assertTrue(reader.trimEnd().endsWith("return readSurroundingVoiceTarget(ic, beforeChars)\n    }"))
    }

    @Test
    fun theVoiceCursorIsLeftWhereTheCommitPutIt() {
        // classifyVoiceInsert takes a cursor after the words as the insert's doing; a cursor move after
        // commitText would put it there for an ignored insert too.
        val src = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val text = java.io.File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val helper = text.substringAfter("private fun commitPlannedReplacement(").substringBefore("\n    private fun ")
        val commit = helper.indexOf("ic.commitText(plan.replacement, 1)")
        assertTrue(commit >= 0)
        val after = helper.substring(commit)
        assertEquals(1, Regex("setSelection\\(").findAll(after).count())
        assertTrue("if (applied && !plan.caretFromCommit) {" in after)
    }
}
