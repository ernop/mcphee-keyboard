package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One place works out the word before the caret, and the service runs its steps in this order. */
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
            "= decisionFor(", "matchesLiveText(",
            "kind = \"auto_correct\"", "kind = \"suggestion_ignored\"",
        )
        for (step in steps) {
            assertEquals(step, setOf("handleBoundaryCommit"), functionsWith(step))
        }
        val press = ServiceSource.function("onKeyPress")
        for (key in listOf("WordEnd.Enter.of(", "WordEnd.Typed(\" \")", "WordEnd.Typed(text)")) {
            assertTrue(key, "handleBoundaryCommit(ic, $key" in press)
        }
    }

    /** Whether the text is known from the typing or read from the field. */
    @Test
    fun aWordIsChangedOnlyWhereItsEndMayChangeIt() {
        val body = ServiceSource.function("handleBoundaryCommit")
        val asked = Regex("""val mayChange = .*\bend\.mayChangeWord\(presses, .*\n\s*if \(mayChange && suggester != null\) \{\n\s*decision = decisionFor\(""")
        assertEquals(2, asked.findAll(body).count())
        assertEquals("asked nowhere else", 2, body.split("= decisionFor(").size - 1)
        assertTrue("nor do the suggestions shown while typing", "val candidate = decision?.change\n" in body)
    }

    /** What the row marks is what is written: both ask the one question, and an equal one is not worked out twice. */
    @Test
    fun theRowAndTheEndOfAWordAskTheSameQuestion() {
        assertEquals(setOf("questionAbout"), functionsWith("WordQuestion("))
        val rows = setOf("updateActiveSuggestionsFromText", "scheduleLocalSuggestionRefresh", "runSuggestionRefresh")
        assertEquals(rows + "handleBoundaryCommit" + "isUndecidedWord", functionsWith(".decide("))
        assertEquals(rows + "handleBoundaryCommit" + "isUndecidedWord", functionsWith("questionAbout(") - "questionAbout")
        assertEquals("shown until the word changes or ends", rows + "clearActiveSuggestions", functionsWith("shownDecision = "))
        assertInOrder("handleBoundaryCommit", "val shown = shownDecision", "shown?.takeIf { it.question == question } ?: engine.decide(question, ", "clearActiveSuggestions()")
    }

    @Test
    fun enterActsOnceTheWordStandsInTheField() {
        assertInOrder(
            "handleBoundaryCommit", "recordKeyTelemetry(", "publishTrainerWord(", "replaceAroundCaretVerified(",
            "onWordFinalizedIfApplied(", "kind = \"auto_correct\"", "end.actsAfter(autoEdit)", "performEnter(ic, end)",
            "lastAutoCorrectState = if (",
        )
        assertEquals(setOf("handleBoundaryCommit"), functionsWith("performEnter(ic, end)"))
    }

    /** An editor that garbles every change must not hold Enter back a second time. */
    @Test
    fun theNextEnterActsOnTheTextAsItIs() {
        assertInOrder(
            "handleBoundaryCommit", "!end.actsAfter(autoEdit)", "?.let(keptWords::add)", "Enter skipped",
            "scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)\n                return\n",
            "performEnter(ic, end)",
        )
    }

    /** Backspace, Undo and a tap on the typed letters: each gives them back in one step, and none asks what kind of word they are. */
    @Test
    fun typedLettersThatWereGivenBackOrTappedStayInTheField() {
        assertEquals(setOf("handleDelete", "undoCurrent", "onOriginalWordClicked"), functionsWith("revertAutoCorrectState(ic, "))
        assertInOrder("revertAutoCorrectState", "if (!revertEdit.editorAccepted) {", "keptWords.add(state.originalWord)\n")
        assertInOrder("onActiveSuggestionClicked", "if (suggestion.word == slice.word && ", "keptWords.add(slice.word)\n")
        assertEquals(setOf("revertAutoCorrectState", "onActiveSuggestionClicked"), functionsWith("keptWords.add("))
        assertEquals("until another field starts", setOf("onStartInput"), functionsWith("keptWords.clear()"))
        assertInOrder("onStartInput", "if (fieldChanged) {", "keptWords.clear()")
    }

    /** On the one row of the key or tap that ended the word, also where the rule left the letters. */
    @Test
    fun howTheRuleDecidedIsRecordedWithTheWord() {
        assertEquals(setOf("handleBoundaryCommit"), functionsWith("verdict = decision?.verdict,\n"))
        assertInOrder("handleBoundaryCommit", "decision = decisionFor(", "recordKeyTelemetry(", "verdict = decision?.verdict,", "val candidate = ")
        assertInOrder(
            "onActiveSuggestionClicked", "val verdict = shownDecision?.verdict", "clearActiveSuggestions()\n        val beforePart",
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
        assertInOrder("handleBoundaryCommit", "val offersOriginal = end.canBeWrittenAgain && ", "tapStream.recordSpace()", "offersOriginal = offersOriginal,")
        assertEquals("not after a tapped word", setOf("handleBoundaryCommit"), functionsWith("offersOriginal = offersOriginal,"))
        assertTrue("originalWord = lastAutoCorrectState?.takeIf { it.offersOriginal }?.originalWord," in ServiceSource.function("renderStrip"))
        assertInOrder("onKeyPress", "KeyCode.SHIFT ->", "lastAutoCorrectState = null", "tapStream.recordChar(")
    }

    /** A word saved from the strip: what the strip said of it before is no longer what Space goes by. */
    @Test
    fun theStripIsWorkedOutAgainAtOnceForAWordSavedFromIt() {
        assertEquals(setOf("onAddActiveWordToDict", "onLongPressSuggestionWord"), functionsWith(" refreshSuggestionsNow()\n"))
        for (function in listOf("onAddActiveWordToDict", "onLongPressSuggestionWord")) {
            assertInOrder(function, "pk.addCustomWord(trimmed)", "refreshSuggestionsNow()", "showTransientNotice(")
        }
        assertInOrder("refreshSuggestionsNow", "refreshJob?.cancel()", "refreshCursorAndSuggestions(currentInputConnection)")
    }

    /** Else the line break after a refused change would follow a word the field does not show. */
    @Test
    fun whatTheKeyboardKnowsOfTheTextIsDroppedWithAChangeTheEditorRefused() {
        assertInOrder("handleBoundaryCommit", "val autoApplied = autoEdit.editorAccepted", "if (!autoApplied) invalidateLocalTypingState()")
    }
}
