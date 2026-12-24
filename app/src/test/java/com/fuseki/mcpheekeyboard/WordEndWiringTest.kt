package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One place works out the word before the caret, and the service runs its steps in this order. */
class WordEndWiringTest {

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
            assertEquals(step, setOf("handleBoundaryCommit"), ServiceSource.functions.filterValues { step in it }.keys)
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
        fun functionsWith(part: String) = ServiceSource.functions.filterValues { part in it }.keys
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
        assertEquals(setOf("handleBoundaryCommit"), ServiceSource.functions.filterValues { "performEnter(ic, end)" in it }.keys)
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

    /** Else the line break after a refused change would follow a word the field does not show. */
    @Test
    fun whatTheKeyboardKnowsOfTheTextIsDroppedWithAChangeTheEditorRefused() {
        assertInOrder("handleBoundaryCommit", "val autoApplied = autoEdit.editorAccepted", "if (!autoApplied) invalidateLocalTypingState()")
    }
}
