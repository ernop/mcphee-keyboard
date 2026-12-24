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
            "needsBoundaryAutoCorrectCheck(", "suggestForBoundary(", "matchesLiveText(currentWord",
            "kind = \"auto_correct\"", "kind = \"suggestion_ignored\"",
        )
        for (step in steps) {
            assertEquals(step, setOf("handleBoundaryCommit"), ServiceSource.functions.filterValues { step in it }.keys)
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
            assertEquals(mark, setOf("commitMark"), ServiceSource.functions.filterValues { mark in it }.keys)
        }
        assertInOrder("commitMark", "tryCommitPunctuationWithAutoSpaceRetract(ic", "handleBoundaryCommit(ic, WordEnd.Typed(text), canonicalTap, tapMetrics, eventType)")
        // Before anything else is done with the text as a letter or a sign of its own.
        assertInOrder("onKeyPress", "if (commitMark(ic, text, keyCode, \"boundary\", canonicalTap, tapMetrics)) return", "commitTextWithUndoClear(ic, text)")
        assertInOrder("onKeyLongPressCommit", "if (commitMark(ic, charText, ", "commitTextWithUndoClear(ic, charText)")
    }

    /** Whether the text is known from the typing or read from the field. */
    @Test
    fun aWordIsChangedOnlyWhereItsEndMayChangeIt() {
        val body = ServiceSource.function("handleBoundaryCommit")
        val check = "needsBoundaryAutoCorrectCheck("
        val asked = Regex("""mayChange = .*\bend\.mayChangeWord\(currentFieldPolicy, presses, .*\n\s*if \(mayChange && .*""" + Regex.escape(check))
        assertEquals(2, asked.findAll(body).count())
        assertEquals("no other check", 2, body.split(check).size - 1)
        assertTrue("nor do the suggestions shown while typing", "val candidate = if (mayChange && currentWord != null) {" in body)
    }

    @Test
    fun theWordReadFromTheFieldIsTheOneTheKeyEnds() {
        assertInOrder(
            "handleBoundaryCommit", "TapWordSuggester.extractActiveWord(snap.before, snap.after, boundaryFormIndex)",
            "tapStream.pressesOf(it.word, it.charsBeforeCursor).take(it.charsBeforeCursor)", "end.wordBefore(found, presses)",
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
        assertEquals(setOf("handleBoundaryCommit"), ServiceSource.functions.filterValues { "performEnter(ic, end)" in it }.keys)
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
            "handleBoundaryCommit", "!end.actsAfter(autoEdit, ", "sessionRevertedWords.add(", "Enter skipped", "return",
            "performEnterAfterChange(ic, end, candidate.word)",
        )
    }

    /** Else the line break after a refused change would follow a word the field does not show. */
    @Test
    fun whatTheKeyboardKnowsOfTheTextIsDroppedWithAChangeTheEditorRefused() {
        assertInOrder("handleBoundaryCommit", "val autoApplied = autoEdit.editorAccepted", "if (!autoApplied) {\n                invalidateLocalTypingState()")
    }
}
