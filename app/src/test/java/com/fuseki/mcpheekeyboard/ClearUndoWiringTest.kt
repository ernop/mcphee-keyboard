package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text a Clear took out is nowhere else, so its Undo ends only when something else fills the field or another field starts. */
class ClearUndoWiringTest {

    private fun functionsWith(call: String) = ServiceSource.functions.filterValues { call in it }.keys - "discardUndo"

    /** Each of these puts text in, ends a message or saw text or a selection; none waits for a time. */
    @Test
    fun whatEndsTheUndoOfAClear() {
        assertEquals(
            setOf(
                // Typed, swiped, dictated, chosen or pasted.
                "clearUndoAndSwipeForTyping", "handleBoundaryCommit", "tryCommitPunctuationWithAutoSpaceRetract", "onSwipeGesture",
                "commitVoiceDictation", "onActiveSuggestionClicked", "onNextWordClicked", "onCrossSpaceMergeClicked",
                "onCapitalizeActiveWord", "onPersonalSnippetClicked", "onPhraseShortcutClicked", "onInsertPhrase", "onEditCommand",
                "markSensitivePasteForCurrentField",
                // There was a word to change, so the field is not blank.
                "revertAutoCorrectState", "handleWordDelete",
                // A read shows the field in use again.
                "runSuggestionRefresh",
            ),
            functionsWith("discardUndo()"),
        )
    }

    /** In a blank field these change nothing: they end the Undo of an edit, not that of a Clear. */
    @Test
    fun backspaceAndCaretMovesLeaveTheUndoOfAClear() {
        val editOnly = functionsWith("editSession.forgetEdit()")
        for (name in listOf("handleDelete", "handleForwardDelete", "prepareForCaretMove")) assertTrue(name, name in editOnly)
        val edit = ServiceSource.function("onEditCommand")
        assertTrue("a paste the app refused", "if (command == EditCommand.PASTE && outcome == EditOutcome.DISPATCHED) discardUndo()" in edit)
        assertTrue("an Undo that failed", "editSession.afterUndo(outcome)" in ServiceSource.function("undoCurrent"))
    }

    /** An app can restart input right after a Clear, and a hidden keyboard comes back to the same field. */
    @Test
    fun theUndoOfAClearOutlivesARestartInItsFieldAndAHiddenKeyboard() {
        val start = ServiceSource.function("onStartInput")
        val ends = Regex("""endEditSession\([^\n]*""").findAll(start).map { it.value }.toList()
        assertEquals(listOf("endEditSession(sameField = !fieldChanged && attribute?.inputType == currentInputType)"), ends)
        val places = listOf("val fieldChanged = ", "endEditSession(", "closeTelemetrySession(", "currentInputType = ").map(start::indexOf)
        assertFalse(places.toString(), -1 in places)
        assertEquals("ended with the old field's session, by its input type", places.sorted(), places)
        assertTrue("endEditSession(sameField = !finishingInput)" in ServiceSource.function("onFinishInputView"))
        assertTrue("endEditSession()" in ServiceSource.function("onFinishInput"))
    }
}
