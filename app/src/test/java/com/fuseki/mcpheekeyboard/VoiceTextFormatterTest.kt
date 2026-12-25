package com.fuseki.mcpheekeyboard

import android.speech.SpeechRecognizer
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.voice.HeardWord
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun segmentsJoinAsOneTextThatKeepsTheMarksOfUnconfirmedWords() {
        val draft = VoiceTextFormatter.joinSegments(
            listOf(
                VoiceSegment("First sentence."),
                VoiceSegment(" Very very good ", confirmed = false),
                VoiceSegment("  "),
                VoiceSegment(", and more"),
                VoiceSegment("last bit", confirmed = false),
            ),
        )
        assertEquals("First sentence. Very very good, and more last bit", draft.text)
        assertEquals(listOf("Very very good", "last bit"), draft.unconfirmed.map { draft.text.substring(it) })
        assertEquals(9, draft.wordCount)
        assertEquals("the word that a confirmed comma follows too", listOf(2, 3, 4, 7, 8), draft.unconfirmedPlaces)
        assertEquals(
            listOf(
                VoiceSegment("First sentence."),
                VoiceSegment("Very very good", confirmed = false),
                VoiceSegment(", and more"),
                VoiceSegment("last bit", confirmed = false),
            ),
            draft.toSegments(),
        )
        assertEquals("splitting and joining again changes nothing", draft, VoiceTextFormatter.joinSegments(draft.toSegments()))

        val heard = VoiceTextFormatter.joinSegments(
            listOf(
                VoiceSegment("Very good", words = listOf(HeardWord(5, 100), HeardWord(3, 200))),
                VoiceSegment(", and more", words = listOf(HeardWord(4, 300), HeardWord(5, 400), HeardWord(2, 500))),
                VoiceSegment("last (", words = listOf(HeardWord(5, 600), HeardWord(5, 700))),
                VoiceSegment("bit"),
            ),
        )
        assertEquals("Very good, and more last (bit", heard.text)
        assertEquals("a word made of two is as sure as both are", listOf(5, 3, 5, 2, 5, null), heard.words.map { it.certainty })
        assertEquals(listOf<Long?>(100, 200, 400, 500, 600, 700), heard.words.map { it.startMs })

        val oneWordTwice = VoiceTextFormatter.joinSegments(listOf(VoiceSegment("so (", confirmed = false), VoiceSegment("they say)", confirmed = false)))
        assertEquals("a word made of two counts once", listOf(0, 1, 2), oneWordTwice.unconfirmedPlaces)

        val confirmed = VoiceTextFormatter.joinSegments(listOf(VoiceSegment("all of it")))
        assertEquals(VoiceDraft("all of it"), confirmed)
        assertEquals(listOf(VoiceSegment("all of it")), confirmed.toSegments())
        assertEquals(VoiceDraft(""), VoiceTextFormatter.joinSegments(emptyList()))
        assertEquals(emptyList<Int>(), confirmed.unconfirmedPlaces)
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
}
