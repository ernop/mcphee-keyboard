package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What happens to the words of a field is FieldTyping's part, which FieldTypingTest tries. Here: the service tells it of
 * everything that happens to the text, and runs the steps of the end of a word in this order.
 */
class WordEndWiringTest {

    private fun functionsWith(part: String): Set<String> = ServiceSource.functions.filterValues { part in it }.keys

    private fun assertInOrder(function: String, vararg parts: String) {
        val body = ServiceSource.function(function)
        val places = parts.map { part -> body.indexOf(part).also { assertTrue("$function has no $part", it >= 0) } }
        assertEquals(parts.zip(places).joinToString("\n"), places.sorted(), places)
    }

    @Test
    fun spaceMarksAndEnterEndAWordInTheSamePlace() {
        val steps = listOf(
            "typing.atEnd(", "matchesLiveText(currentWord",
            "kind = \"auto_correct\"", "kind = \"suggestion_ignored\"",
        )
        for (step in steps) {
            assertEquals(step, setOf("handleBoundaryCommit"), functionsWith(step))
        }
        val press = ServiceSource.function("onKeyPress")
        for (key in listOf("enterOf(info)", "WordEnd.Typed(\" \")")) {
            assertTrue(key, "handleBoundaryCommit(ic, $key" in press)
        }
    }

    /** A mark ends the word and takes the place of an automatic space whether it was tapped or picked from a popup. */
    @Test
    fun aMarkDoesTheSameFromAKeyAndFromAPopup() {
        for (mark in listOf("tryCommitPunctuationWithAutoSpaceRetract(ic", "in AUTO_CORRECT_PUNCTUATION")) {
            assertEquals(mark, setOf("commitMark"), functionsWith(mark))
        }
        assertInOrder("commitMark", "tryCommitPunctuationWithAutoSpaceRetract(ic", "handleBoundaryCommit(ic, WordEnd.Typed(text), canonicalTap, tapMetrics, eventType)")
        // Before anything else is done with the text as a letter or a sign of its own.
        assertInOrder("onKeyPress", "if (commitMark(ic, text, keyCode, \"boundary\", canonicalTap, tapMetrics)) return", "commitTextWithUndoClear(ic, text)")
        assertInOrder("onKeyLongPressCommit", "if (commitMark(ic, charText, ", "commitTextWithUndoClear(ic, charText)")
    }

    /** The text kept while typing is checked against the field, and a word the caret is inside does not end. */
    @Test
    fun onlyTheWordThatTheFieldShowsIsChanged() {
        val body = ServiceSource.function("handleBoundaryCommit")
        assertInOrder(
            "handleBoundaryCommit", "if (slice != null) {\n                currentWord = slice.word\n", "typing.atEnd(end, it, ",
            "val candidate = decision?.change\n", "TypingShadow.matchesLiveText(currentWord, liveBefore, liveAfter.orEmpty(), rules.forms)\n",
            "                wordMatchesLive\n", "if (verifiedForAutoCorrect && candidate != null) {\n",
        )
        assertEquals("no other word", listOf("null", "shadowWord", "slice.word"), Regex("""currentWord(?:: String\?)? = (\S+)""").findAll(body).map { it.groupValues[1] }.toList())
    }

    /** What the row marks is what is written: both ask what FieldTyping makes of the settings and the field at this moment. */
    @Test
    fun theRowAndTheEndOfAWordAskTheSameQuestion() {
        val rows = setOf("updateActiveSuggestionsFromText", "scheduleLocalSuggestionRefresh", "runSuggestionRefresh")
        assertEquals(rows, functionsWith("typing.question("))
        assertEquals(rows, functionsWith(".decide(question, "))
        assertEquals("nothing else is decided", rows, functionsWith(".decide("))
        assertEquals("shown until the word changes or ends", rows + "clearActiveSuggestions", functionsWith("typing.shown = "))
        assertInOrder(
            "handleBoundaryCommit", "refreshJob?.cancel()", "inputGeneration++", "val rules = wordRules()", "typing.atEnd(end, ", "clearActiveSuggestions()",
        )
        assertEquals(setOf("wordRules"), functionsWith("WordRules(\n"))
        val rules = ServiceSource.function("wordRules")
        for (
            fact in listOf(
                "autoCorrects = prefsStore.autoCorrectEnabled,", "autoCapitalizes = prefsStore.autoCapEnabled,", "policy = currentFieldPolicy,",
                "contentWithheld = isContentWithheld(),", "isDrill = activeTrainerSpec != null,", "profile = currentProfile,",
                "forms = latestPersonalKnowledge.formIndex,",
            )
        ) assertTrue(fact, fact in rules)
    }

    /** Whoever writes into the field says what: letters by their keys, words put in whole, or the typed letters given back. */
    @Test
    fun everyEditOfTheTextIsReported() {
        val writes = Regex(
            """\b(commitText|commitTextWithUndoClear|replaceAroundCaretVerified|commitPlannedReplacement|rewriteWhole|appendChar)\(|android\.R\.id\.paste\b""",
        )
        val reports = mapOf(
            "onKeyPress" to "typing.typed(text, canonicalTap, tapToken)\n",
            "onKeyLongPressCommit" to "typing.typed(charText, canonicalTap, fromPopup = true)\n",
            "handleBoundaryCommit" to "typing.typed(boundaryText, place = null)\n",
            "tryCommitPunctuationWithAutoSpaceRetract" to "typing.typed(text, canonicalTap)\n",
            "handleDelete" to "if (ok) typing.deletedBeforeCaret()\n",
            "handleWordDelete" to "typing.deletedAround(before, after) else typing.caretMoved()\n",
            "handleForwardDelete" to "} else if (deleteSignAfterCaret(ic)) {\n            typing.deletedAfterCaret()\n",
            "revertAutoCorrectState" to "typing.tookBack(state.originalWord, state.correctedWord, atCaret = !keepsEnd)\n",
            "onActiveSuggestionClicked" to "typing.tapped(suggestion.word, trailing)\n",
            "onSwipeGesture" to "typing.putIn(insertion.committedWord)\n",
            "onSwipeAlternativeClicked" to "typing.putIn(word)\n",
            "onNextWordClicked" to "typing.putIn(commit)\n",
            "onCrossSpaceMergeClicked" to "typing.putIn(inserted)\n",
            "onPersonalSnippetClicked" to "typing.putIn(snippet.expansion)\n",
            "onPhraseShortcutClicked" to "typing.putIn(phrase.body)\n",
            "onInsertPhrase" to "typing.putIn(phrase.body)\n",
            "commitVoiceDictation" to "typing.putIn(formatted)\n",
            "pasteClipContent" to "typing.putIn(clip.content)\n",
            "pasteCurrent" to "repo.primaryClipText()?.let(typing::putIn)\n",
            "onApplyPendingWriterDraft" to "typing.rewritten(pending.editedText)\n",
            "maybeApplyPendingWriterReturn" to "typing.rewritten(pending.editedText)\n",
            "commitPlannedReplacement" to "if (plan.replacement.isNotEmpty()) typing.rewritten(plan.undoRecord.wordsPutIn)\n",
        )
        val withoutWords = setOf(
            "onCapitalizeActiveWord", // a capital says nothing about the letters
            "performEnter", // a line break behind a word that has ended
            "commitPngFile", "pasteImageClip",
            "commitTextWithUndoClear", "replaceAroundCaretVerified", "replacePlannedVerified", // for the functions above
        )
        assertEquals(reports.keys + withoutWords, ServiceSource.functions.filterValues(writes::containsMatchIn).keys)
        for ((function, report) in reports) assertTrue("$function: $report", report in ServiceSource.function(function))
        val swipeTakenBack = ServiceSource.function("handleDelete").substringAfter("kind = \"swipe_reverted\"").substringBefore("return\n")
        assertTrue("typing.caretMoved()\n" in swipeTakenBack)
        assertEquals("both ways Space goes on", 2, ServiceSource.function("handleBoundaryCommit").split("typing.typed(").size - 1)
        // The draft goes in after the screen has changed, and what is typed before that is not part of it.
        for (writer in listOf("onApplyPendingWriterDraft", "maybeApplyPendingWriterReturn")) {
            assertTrue(writer, "typing.rewritten(pending.editedText)\n        startWriterReturnJob {\n" in ServiceSource.function(writer))
        }
        for (moved in listOf("onStartInputView", "onUpdateSelection", "prepareForCaretMove", "clearFieldTransientStateAfterWipe")) {
            assertTrue(moved, "typing.caretMoved()\n" in ServiceSource.function(moved))
        }
        assertEquals("moved by the keyboard, and by anyone else", 2, ServiceSource.function("onUpdateSelection").split("typing.caretMoved()\n").size - 1)
        assertInOrder("onStartInput", "if (fieldChanged) {", "typing.startField(", "useBoard(activeDesign)")
    }

    /** What a tap was meant for is told once the field is known to show the word: after the key that ended it, or after the change of it. */
    @Test
    fun theLettersOfAWordAreToldOnceTheFieldShowsIt() {
        assertEquals(setOf("handleBoundaryCommit"), functionsWith("typing.stays()"))
        assertInOrder("handleBoundaryCommit", "val boundaryCommitted = ", "if (boundaryCommitted) {\n                typing.stays()\n")
        val shown = "== TextEditPlanner.ReplacementOutcome.APPLIED) typing.becomes("
        val changes = mapOf(
            "handleBoundaryCommit" to "if (autoEdit ${shown}currentWord, candidate.word)\n",
            "onActiveSuggestionClicked" to "if (editOutcome ${shown}slice.word, suggestion.word)\n",
            "replacePlannedVerified" to "typing.becomes(plan.undoRecord.wordsTakenOut, plan.undoRecord.wordsPutIn)\n",
            "undoCurrent" to "if (outcome == EditOutcome.APPLIED) typing.becomes(record.wordsPutIn, record.wordsTakenOut)\n",
        )
        assertEquals(changes.keys, functionsWith("typing.becomes("))
        for ((function, change) in changes) assertTrue(function, change in ServiceSource.function(function))
        assertInOrder("replacePlannedVerified", "if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {", "} else if (plan.replacement.isNotEmpty()) {", "typing.becomes(")
        assertInOrder("handleWordDelete", "if (edit == TextEditPlanner.ReplacementOutcome.APPLIED) typing.deletedAround(before, after)", "deleted(edit, before = caret - delStart, after = delEnd - caret)", "deleted(edit, before = beforeLen, after = afterLen)")
    }

    /** By its number in the session, so the session is open before a tap gets one, and what an earlier session counted is forgotten. */
    @Test
    fun aLetterGoesToTheRowOfItsTap() {
        assertInOrder(
            "onKeyPress", "if (shouldRecordTelemetry() && !telemetrySessionOpen) openTelemetrySessionIfNeeded()",
            "tapSurvivalTracker.recordCharTap(", "typing.typed(text, canonicalTap, tapToken)", "tapToken = tapToken,",
        )
        assertInOrder("openTelemetrySessionIfNeeded", "tapSurvivalTracker.resetSession()", "typing.startSession()", "telemetrySessionToken = ")
        assertInOrder(
            "recordMeantLetters", "if (!shouldRecordTelemetry() || !telemetrySessionOpen) return",
            "telemetryRepository?.markMeantLetters(telemetrySessionToken, letters)",
        )
        assertTrue("FieldTyping(::recordMeantLetters, " in ServiceSource.main.resolve("KeyboardService.kt").readText())
    }

    /** The places of the keys are those the words are found by, and a change of the layout in the settings works out the row anew. */
    @Test
    fun theLettersAreReadOnTheBoardTheyAreTypedOn() {
        assertEquals(setOf("useBoard"), functionsWith("updateLayoutGeometry("))
        assertInOrder("useBoard", "SwipeEngineHolder.updateLayoutGeometry(board)", "typing.useBoard(board)")
        assertEquals(setOf("onCreate", "onStartInput", "applyPrefsToViews"), functionsWith(" useBoard(") - "useBoard")
        assertInOrder("applyPrefsToViews", "val design = effectiveQwertyDesign()", "useBoard(design)", "setQwertyDesign(design)")
        assertInOrder("onStartInput", "val activeDesign = effectiveQwertyDesign()", "useBoard(activeDesign)", "kb.setQwertyDesign(activeDesign)")
        assertTrue("qwertyDesign = prefsStore.qwertyDesign," in ServiceSource.function("snapshotTelemetryConfig"))
        val listener = ServiceSource.main.resolve("KeyboardService.kt").readText().substringAfter("private val prefsChangeListener").substringBefore("\n    }\n")
        val steps = listOf("val configChanged = prevConfig != null && prevConfig != nextConfig\n", "applyPrefsToViews()\n", "if (fieldChanged || configChanged) scheduleSuggestionRefresh(delayMs = 0L)\n")
        assertEquals(steps, steps.filter { it in listener })
        assertEquals(steps.map(listener::indexOf).sorted(), steps.map(listener::indexOf))
    }

    /** Letters typed in front of another word are one of their own for the row, as for Space, and for a tap in the row. */
    @Test
    fun aTapReplacesTheWordTheRowIsAbout() {
        val tapped = setOf("onActiveSuggestionClicked", "onCapitalizeActiveWord", "onPersonalSnippetClicked", "onPhraseShortcutClicked")
        assertEquals(tapped + setOf("updateActiveSuggestionsFromText", "runSuggestionRefresh"), functionsWith("typing.wordAt("))
        assertEquals(
            "the key that ends a word, and two that only look", setOf("handleBoundaryCommit", "wordBeforeCaret", "scheduleAnalyze"),
            functionsWith("TapWordSuggester.extractActiveWord("),
        )
        // A tap on a merge is refused where a letter follows.
        assertInOrder("runSuggestionRefresh", "val afterBlocksWordEnd = ", "if (!afterBlocksWordEnd) nextMerge = crossSpaceMerge(")
    }

    /** `w/` ends in a character that Space does not write: the row marks what it stands for before Space writes it. */
    @Test
    fun theRowIsWorkedOutBehindEveryCharacter() {
        assertInOrder("onKeyPress", "if (isWordCharTap) {\n                        localShadow.type(text)", "scheduleLocalSuggestionRefresh(", "} else {\n                        localShadow.type(text)", "clearActiveSuggestions()")
        val behindACharacter = ServiceSource.function("onKeyPress").substringAfter("} else {\n                        localShadow.type(text)").substringBefore("} else {")
        assertTrue(behindACharacter, "scheduleLocalSuggestionRefresh(LOCAL_SUGGEST_DEBOUNCE_MS)\n" in behindACharacter)
    }

    @Test
    fun theWordReadFromTheFieldIsTheOneTheKeyEnds() {
        assertInOrder(
            "handleBoundaryCommit", "TapWordSuggester.extractActiveWord(snap.before, snap.after, rules.forms)", "typing.endedBy(end, it)",
            "currentWord = slice.word",
        )
    }

    @Test
    fun enterActsOnceTheWordStandsInTheField() {
        assertInOrder(
            "handleBoundaryCommit", "recordKeyTelemetry(", "publishTrainerWord(", "replaceAroundCaretVerified(",
            "onWordFinalizedIfApplied(", "kind = \"auto_correct\"", "end.actsAfter(autoEdit, currentWord, candidate.word) { ic.getTextBeforeCursor(it, 0)",
            "performEnterAfterChange(ic, end, candidate.word)",
            "lastAutoCorrectState = if (",
        )
        assertEquals(setOf("handleBoundaryCommit"), functionsWith("performEnter(ic, end)"))
    }

    /**
     * Some apps begin their input anew at every change of the text. That closes the connection, and an Enter sent
     * after the change of the word reaches no field.
     */
    @Test
    fun enterWaitsForAFieldThatBeganAnewAtTheChangeOfTheWord() {
        assertInOrder("performEnterAfterChange", "ic.getTextBeforeCursor(1, 0) != null) return performEnter(ic, enter)", "heldEnter = HeldEnter(")
        assertInOrder("onStartInput", "currentInputType = newInputType", "if (sameField) performHeldEnter() else heldEnter = null")
        assertInOrder("performHeldEnter", "getTextBeforeCursor(held.word.length, 0)?.toString() ?: return", "heldEnter = null", "performEnter(ic, held.enter)")
        // Neither a second Enter nor another field or a hidden keyboard leaves one behind that acts later.
        assertInOrder("performEnter", "heldEnter = null", "performEditorAction(")
        for (end in listOf("onFinishInput", "onFinishInputView")) assertTrue(end, "heldEnter = null" in ServiceSource.function(end))
    }

    @Test
    fun theWordsTheRowOfferedAreRecordedWithEveryKeyThatEndsAWord() {
        assertTrue("suggestions = offeredWords,\n" in ServiceSource.function("handleBoundaryCommit"))
    }

    /** An editor that garbles every change must not hold Enter back a second time. */
    @Test
    fun theNextEnterActsOnTheTextAsItIs() {
        assertInOrder(
            "handleBoundaryCommit", "!end.actsAfter(autoEdit, ", "?.let(typing::keep)", "Enter skipped",
            "scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)\n                return\n",
            "performEnterAfterChange(ic, end, candidate.word)",
        )
    }

    /** Backspace, Undo and a tap on the typed letters: each gives them back in one step, and none asks what kind of word they are. */
    @Test
    fun typedLettersThatWereGivenBackOrTappedStayInTheField() {
        assertEquals(setOf("handleDelete", "undoCurrent", "onOriginalWordClicked"), functionsWith("revertAutoCorrectState(ic, "))
        assertInOrder("revertAutoCorrectState", "if (!revertEdit.editorAccepted) {", "typing.tookBack(state.originalWord, ")
        assertInOrder("onActiveSuggestionClicked", "STALE_SUGGESTION_REJECTED", "typing.tapped(suggestion.word, trailing)\n", "clearActiveSuggestions()\n        val beforePart")
        assertEquals(setOf("revertAutoCorrectState"), functionsWith("typing.tookBack("))
        assertEquals("until another field starts", setOf("onStartInput"), functionsWith("typing.startField("))
    }

    /** Whether the text left behind is private is asked while the field, its rules and what was put into it are still known. */
    @Test
    fun aPrivateFieldIsForgottenBeforeAnotherOneStarts() {
        assertInOrder(
            "onStartInput", "if (isContentWithheld()) typing.forgetField()\n", "currentPackageName = newPkg\n", "currentFieldPolicy = newPolicy\n",
            "currentFieldSawSensitivePaste = false\n", "typing.startField(fieldName)\n",
        )
        val service = ServiceSource.main.resolve("KeyboardService.kt").readText()
        assertTrue("the number alone is not the field's", "val fieldName: String get() = \"\$currentPackageName/\$currentFieldId\"\n" in service)
        assertEquals(setOf("onStartInput"), functionsWith("typing.forgetField("))
    }

    /** Letters that only name keys are no word to save. */
    @Test
    fun theStripOffersNoKeyLettersForTheDictionary() {
        assertTrue("activeWordIsUndecided = typing.shownNamesKeys,\n" in ServiceSource.function("renderStrip"))
    }

    /** On the one row of the key or tap that ended the word, also where the rule left the letters. */
    @Test
    fun howTheRuleDecidedIsRecordedWithTheWord() {
        assertEquals(setOf("handleBoundaryCommit"), functionsWith("verdict = decision?.verdict,\n"))
        assertTrue("with what the row offered, at Enter too", "suggestions = offeredWords,\n" in ServiceSource.function("handleBoundaryCommit"))
        assertInOrder("handleBoundaryCommit", "typing.atEnd(", "recordKeyTelemetry(", "verdict = decision?.verdict,", "val candidate = ")
        assertInOrder(
            "onActiveSuggestionClicked", "val verdict = typing.shown?.verdict", "clearActiveSuggestions()\n        val beforePart",
            "kind = \"tap_suggestion_accepted\"", "verdict = verdict,",
        )
        // A field whose content is withheld has no such rows (ContentWithheldTest).
        for (record in listOf("recordKeyTelemetry", "recordCorrectionTelemetry")) {
            assertInOrder(record, "if (!shouldRecordTelemetry()) return\n", "verdict = verdict,")
        }
    }

    /** Only the tap leaves the Space or mark behind them. */
    @Test
    fun theTypedLettersAreOfferedUntilTheNextKey() {
        assertEquals(setOf("onOriginalWordClicked"), functionsWith("keepsEnd = true"))
        assertInOrder(
            "handleBoundaryCommit", "val offersOriginal = end.canBeWrittenAgain && !typing.namesKeys(currentWord, candidate.word)\n",
            "typing.typed(boundaryText, ", "offersOriginal = offersOriginal,",
        )
        assertEquals("not after a tapped word", setOf("handleBoundaryCommit"), functionsWith("offersOriginal = offersOriginal,"))
        assertTrue("originalWord = lastAutoCorrectState?.takeIf { it.offersOriginal }?.originalWord," in ServiceSource.function("renderStrip"))
        assertInOrder("onTextPutIn", "lastAutoCorrectState?.offersOriginal == true", "forgetLastWord()", "if (shown) renderStrip()")
        assertTrue("lastAutoCorrectState = null" in ServiceSource.function("forgetLastWord"))
    }

    /** A word saved from the strip: what the strip said of it before is no longer what Space goes by. */
    @Test
    fun theStripIsWorkedOutAgainAtOnceForAWordSavedFromIt() {
        assertEquals(setOf("onAddActiveWordToDict", "onLongPressSuggestionWord"), functionsWith(" refreshSuggestionsNow()\n"))
        for (function in listOf("onAddActiveWordToDict", "onLongPressSuggestionWord")) {
            assertInOrder(function, "it.addCustomWord(trimmed)", "refreshSuggestionsNow()", "showTransientNotice(")
        }
        assertInOrder("refreshSuggestionsNow", "refreshJob?.cancel()", "refreshCursorAndSuggestions(currentInputConnection)")
    }

    /** Else the line break after a refused change would follow a word the field does not show. */
    @Test
    fun whatTheKeyboardKnowsOfTheTextIsDroppedWithAChangeTheEditorRefused() {
        assertInOrder("handleBoundaryCommit", "val autoApplied = autoEdit.editorAccepted", "if (!autoApplied) {\n                invalidateLocalTypingState()")
    }
}
