package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** How the keyboard service uses the dictation parts that the other voice tests cover, read from its source. */
class VoiceServiceWiringTest {

    private fun source(path: String): String = File(
        listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory },
        "com/fuseki/mcpheekeyboard/$path",
    ).readText()

    private val service: String = source("KeyboardService.kt")

    /** Every member function by name, with its body. */
    private val functions: Map<String, String> = run {
        val starts = Regex("""(?m)^    (?:override |private |internal )*fun (\w+)\(""").findAll(service).toList()
        starts.mapIndexed { i, match ->
            match.groupValues[1] to service.substring(match.range.first, starts.getOrNull(i + 1)?.range?.first ?: service.length)
        }.toMap()
    }

    private fun body(name: String): String = functions.getValue(name)

    private fun String.count(part: String) = split(part).size - 1

    /** Where [parts] stand in the text, which must be in this order. */
    private fun assertInOrder(text: String, vararg parts: String) {
        val at = parts.map { part -> text.indexOf(part).also { assertTrue("missing: $part", it >= 0) } }
        assertEquals("order of ${parts.toList()}", at.sorted(), at)
    }

    @Test
    fun theFieldIsReadOnceAfterTheWordsAreCommitted() {
        val commit = body("commitVoiceDictation")
        assertEquals(1, commit.count("ic.commitText("))
        val after = commit.substringAfter("ic.commitText(")
        assertEquals(1, after.count("readVoiceTargetSnapshot(ic)"))
        assertInOrder(after, "readVoiceTargetSnapshot(ic)", "TextEditPlanner.judgeVoiceInsert(target, formatted, post)", "keepOnDeck(", "closeInserted(")
        // Only a refused commit or an unchanged field keeps the words on the deck.
        assertEquals(1, after.count("keepOnDeck("))
        assertTrue("val nothingInserted = !accepted || outcome == TextEditPlanner.ReplacementOutcome.NO_OP" in after)
        assertTrue("if (nothingInserted) {\n            keepOnDeck(" in after)
    }

    @Test
    fun theWordsReachOnlyTheFieldAndCursorTheyWereAnchoredTo() {
        val commit = body("commitVoiceDictation")
        assertInOrder(
            commit,
            "if (isContentWithheld()) return abort(",
            "currentInputConnection ?: return abort(",
            "if (!sameField) return abort(",
            "readVoiceTargetSnapshot(ic)",
            "TextEditPlanner.verifyVoiceCommitTarget(anchor.target, live)",
            "ic.commitText(",
        )
        assertFalse("an unanchored commit would accept any live cursor", "verifyVoiceStartTarget(" in commit)
    }

    /** So that Space leaves them as said (FieldTypingTest). */
    @Test
    fun dictatedWordsArePutInWhole() {
        assertInOrder(body("commitVoiceDictation"), "typing.putIn(formatted)", "ic.commitText(formatted, 1)", "refreshCursorWordContext(ic)")
    }

    @Test
    fun dictatedWordsLeaveTheDeckOnlyByInsertCancelOrUndo() {
        fun callers(call: Regex) = functions.filterValues { call.containsMatchIn(it) }.keys
        assertEquals(setOf("onCancelVoiceInput"), callers(Regex("""(?:voiceController\?|vc)\.cancel\(\)""")))
        assertEquals(setOf("onUndoVoiceSegment"), callers(Regex("""\.undoLastSegment\(\)""")))
        // VoiceDictationControllerTest: what these writes make of a dictation that was cancelled or taken back.
        val writes = listOf("save" to "onCreate", "keepBeforeUndo" to "onCreate", "closeWithoutInsert" to "onCreate", "closeInserted" to "commitVoiceDictation")
        for ((write, writer) in writes) {
            assertEquals(write, 1, service.count("voiceDraftStore.$write("))
            assertTrue("$write in $writer", "voiceDraftStore.$write(" in body(writer))
        }
        assertInOrder(
            body("onCreate"),
            "override fun onVoiceSessionChanged(",
            "if (snapshot.isActive && !voiceDraftStore.save(snapshot.persistableDraft)) {",
            "override fun onVoiceUndo(",
            "if (!voiceDraftStore.keepBeforeUndo(all.asPast)) reportVoiceDraftWriteFailure(deleting = false)",
            "override fun onVoiceEnded(",
            "if (!voiceDraftStore.closeWithoutInsert(ended.asPast)) reportVoiceDraftWriteFailure(deleting = true)",
        )
        assertTrue("voiceController?.showPast(voiceDraftStore.past)" in body("onOpenLastDictation"))
        assertTrue("hasLastDictation = voiceSession.isActive && voiceDraftStore.past.isNotEmpty()," in body("renderStrip"))
        assertTrue("voiceController?.putBack(finished)" in body("commitVoiceDictation"))
        val takesOver = listOf(
            "onKeyPress", "onKeyLongPressCommit", "onSwipeGesture", "onBackspaceScrubStart",
            "onOpenFullScreenWriter", "onOpenSettings", "onStartInput", "markSensitivePasteForCurrentField",
        )
        for (name in takesOver) assertTrue("$name sets the draft aside", "setAsideVoiceDictation()" in body(name))
    }

    @Test
    fun theMicKeyActsOnADictationOnlyWhileItIsShown() {
        // One set aside before any word shows nowhere, and must not take the tap for a new dictation.
        assertInOrder(
            body("onToggleVoiceInput"),
            "if (voiceDeckMode() != VoiceDeckMode.HIDDEN) {",
            "if (voiceSession.setAside) onShowVoiceDeck() else onToggleVoicePause()",
            "if (vc.start()) {",
        )
    }

    @Test
    fun aPrivateFieldNeverShowsTheDraft() {
        assertTrue("if (isContentWithheld()) VoiceSessionSnapshot() else voiceSession" in body("shownVoiceSession"))
        assertTrue("voiceSession = shownVoiceSession()," in body("renderStrip"))
        assertTrue("shownVoiceSession()" in body("voiceDeckMode"))
        // The Mic key, which would open a stored draft, stops before it in such fields.
        assertInOrder(body("onToggleVoiceInput"), "if (currentFieldIsPassword) {", "if (isContentWithheld()) {", "voiceDraftStore.draft")
    }

    /** Else a misheard word would teach the keyboard (WrittenWordsTest). */
    @Test
    fun theWordsThatTheRecognizerNeverFinishedAreRecordedAsInDoubt() {
        assertInOrder(body("commitVoiceDictation"), "kind = \"voice_commit\",", "afterWord = spoken,", "wordsInDoubt = finished.draft.unconfirmedPlaces,")
        assertTrue("val spoken = finished.draft.text" in body("commitVoiceDictation"))
        assertTrue("wordsInDoubt = wordsInDoubt," in body("recordCorrectionTelemetry"))
        assertTrue(
            "wordsInDoubt = wordsInDoubt?.let { Json.encodeToString(it) }," in
                source("telemetry/TelemetryRepository.kt").substringAfter("fun recordCorrectionEvent(").substringBefore("fun recordUiEvent("),
        )
        assertTrue("if (wordsInDoubt != null) put(\"words_in_doubt\", wordsInDoubt)" in source("telemetry/TelemetryStore.kt"))
    }

    /** VoiceDictationControllerTest: which one that is. An attempt that did nothing is an operation of its own. */
    @Test
    fun theCommitThatInsertsADictationHasItsName() {
        assertInOrder(
            body("commitVoiceDictation"),
            "val nothingInserted = !accepted || outcome == TextEditPlanner.ReplacementOutcome.NO_OP",
            "val operationId = if (nothingInserted) newDictationId() else finished.id",
            "kind = \"voice_commit\",",
            "operationId = operationId,",
            "if (nothingInserted) {\n            keepOnDeck(",
            "voiceDraftStore.closeInserted(finished.asPast,",
            "setUndoRecord(TextEditPlanner.voiceInsertUndo(target, formatted, post), operationId)",
        )
    }

    /** VoiceDictationControllerTest and VoiceDraftStoreTest: such words never reach storage. */
    @Test
    fun wordsSpokenOrInsertedWhereContentIsWithheldAreMarked() {
        assertTrue("isContentWithheld = ::voiceContentWithheld," in body("onCreate"))
        assertInOrder(
            body("commitVoiceDictation"),
            // Before the mark, after which the field withholds its content too.
            "val fieldWithheld = isContentWithheld()",
            "if (finished.draft.withheld.isNotEmpty() && !fieldWithheld) withholdFor(formatted, ",
            "val again = finished.origin == VoiceDraftOrigin.LAST_DICTATION",
            "val kept = voiceDraftStore.closeInserted(finished.asPast, again, fieldWithheld)",
            "if (!kept) reportVoiceDraftWriteFailure(deleting = true)",
        )
    }

    @Test
    fun cloudVoiceRechecksPrivacyBeforeSendingPersonalVocabularyAndFieldContext() {
        assertTrue("dictationWords = ::dictationWords," in body("onCreate"))
        assertInOrder(
            body("dictationWords"),
            "if (isContentWithheld()) return DictationWords()",
            "currentInputConnection?.let(::readVoiceTargetSnapshot)",
            "field?.let(::checkVoicePrivacy)",
            "DictationWordPicker(",
        )
        assertInOrder(body("voiceContentWithheld"), "if (isContentWithheld())", "currentInputConnection", "checkVoicePrivacy(target)", "return isContentWithheld()")
        assertInOrder(body("onToggleVoiceInput"), "checkVoicePrivacy(verifiedStart)", "if (isContentWithheld()) return", "vc.start()")
    }

    /** What was typed over a misheard word is read from the recording, where it stands once its text is written. */
    @Test
    fun theModelIsReadAgainOnceATextWithADictationIsRecorded() {
        assertTrue("recording.dictatedTexts.collect { refreshTouchCalibrationAsync(force = true) }" in body("startUnlockedServices"))
        val repository = source("telemetry/TelemetryRepository.kt")
        assertInOrder(
            repository.substringAfter("fun recordCorrectionEvent("),
            "store.insertCorrectionEvent(",
            "if (kind == PersonalTypingModel.DICTATED_KIND) dictatedMessageId = messageId",
            "fun recordDraftCommit(",
            "store.insertDraftCommit(",
            "if (messageId == dictatedMessageId) dictatedTextsRecorded.tryEmit(Unit)",
        )
        assertTrue("kind = \"${PersonalTypingModel.DICTATED_KIND}\"," in body("commitVoiceDictation"))
    }

    @Test
    fun aNoticeIsShownOnTheDeckBesideTheSuggestionsOrAsAToast() {
        assertInOrder(
            body("toastWithoutRow"),
            "!prefsStore.showSuggestionRow && voiceDeckMode() != VoiceDeckMode.DECK",
            "Toast.makeText(this, message,",
        )
        for (notice in listOf("showTransientNotice" to "noticeLine.answer(message)", "reportNotice" to "noticeLine.report(message)")) {
            assertInOrder(body(notice.first), "if (toastWithoutRow(message)) return", notice.second)
        }
        assertTrue("transientNotice = noticeLine.shown," in body("renderStrip"))
        val view = source("ui/UnifiedToolAreaView.kt")
        assertTrue("renderVoiceDeck(voiceSession, hasLastDictation, transientNotice)" in view.substringAfter("if (showVoiceBanner) {\n").substringBefore("} else"))
        assertTrue("setVis(noticeText, if (showVoiceBanner || transientNotice == null) View.GONE else View.VISIBLE)" in view)
    }

    @Test
    fun everyDictationIsCountedOnceHoweverItEnds() {
        // An insert that did nothing leaves the dictation on the deck, still to be counted.
        assertInOrder(
            body("commitVoiceDictation"),
            "keepOnDeck(\"Nothing inserted; dictation kept\")\n            return ",
            "val insertedAtMs = System.currentTimeMillis()",
            "val insertMs = finished.insertTappedAtMs?.let { SystemClock.uptimeMillis() - it }",
            "recordVoiceDictation(finished, outcome.code, outcome.errorCode, insertedAtMs, insertMs)",
        )
        assertTrue("the same clock", "private val elapsedMs: () -> Long = SystemClock::uptimeMillis," in source("voice/VoiceDictationController.kt"))
        assertEquals(1, service.count(" recordVoiceDictation(finished,"))
        assertEquals(1, service.count(" recordVoiceDictation(ended, outcome = how.code, errorCode = errorCode)"))
        assertEquals("one place writes the row", 1, service.count("telemetryRepository?.recordVoiceDictation("))
        assertInOrder(
            body("recordVoiceDictation"),
            "if (dictation.origin == VoiceDraftOrigin.LAST_DICTATION) return",
            "if (dictation.withheld || !shouldRecordTelemetry()) return",
            "telemetryRepository?.recordVoiceDictation(",
            "dictation = dictation.toRecord(outcome, errorCode, insertedAtMs, insertMs, effectiveQwertyDesign().id),",
        )
    }
}
