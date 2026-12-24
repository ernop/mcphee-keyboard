package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text a Clear took out is nowhere else, so its Undo ends only when something else fills the field or another field starts. */
class ClearUndoWiringTest {

    private fun functionsWith(call: String) = ServiceSource.functions.filterValues { call in it }.keys - "discardUndo"

    /** Each of these changes a word, so the field is not blank, puts in a private clip or saw the field in use; none waits for a time. */
    @Test
    fun whatEndsTheUndoOfAClearAtOnce() {
        assertEquals(
            setOf(
                "handleBoundaryCommit", "tryCommitPunctuationWithAutoSpaceRetract", "onActiveSuggestionClicked", "onCrossSpaceMergeClicked",
                "onCapitalizeActiveWord", "onPersonalSnippetClicked", "onPhraseShortcutClicked", "revertAutoCorrectState", "handleWordDelete",
                // A paste the app has taken.
                "onEditCommand",
                "markSensitivePasteForCurrentField",
                // A read shows the field in use again.
                "runSuggestionRefresh",
            ),
            functionsWith("discardUndo()"),
        )
    }

    /** What the app did not take has put nothing in the blank field. */
    @Test
    fun aWriteEndsTheUndoOfAClearOnceTheAppHasTakenIt() {
        val writes = mapOf(
            // Typed letters, marks, spaces and clips; the letters of a word being composed; Enter without a changed word.
            "commitTextWithUndoClear" to listOf("ic.commitText(", "also(::onTextPutIn)"),
            "onKeyPress" to listOf("composingWord.appendChar(", "onTextPutIn(accepted = true)"),
            "handleBoundaryCommit" to listOf("performEnter(ic, end)", "editSession::afterWrite"),
            "onSwipeGesture" to listOf("replaceAroundCaretVerified(", "editSession.afterWrite(edit.editorAccepted)"),
            "onNextWordClicked" to listOf("replaceAroundCaretVerified(", "editSession.afterWrite(committed)"),
            "commitVoiceDictation" to listOf("judgeVoiceInsert(", "editSession.afterWrite(outcome.editorAccepted)", "setUndoRecord("),
            "onInsertPhrase" to listOf("editSession.afterWrite(ic.commitText(phrase.body, 1))"),
            "onTextPutIn" to listOf("editSession.afterWrite(accepted)"),
        )
        for ((name, steps) in writes) {
            val places = steps.map(ServiceSource.function(name)::indexOf)
            assertFalse("$name: $places", -1 in places)
            assertEquals(name, places.sorted(), places)
        }
        val calls = functionsWith("editSession.afterWrite(") + functionsWith("editSession::afterWrite") + functionsWith("onTextPutIn")
        assertEquals(writes.keys, calls)
    }

    @Test
    fun aReturnFromWriterTakesThePlaceOfAClearsUndoOnlyWhenProven() {
        assertEquals(setOf("onApplyPendingWriterDraft", "maybeApplyPendingWriterReturn"), functionsWith("rememberWriterReturn(") - "rememberWriterReturn")
        assertTrue("proven = result.outcome == Rewrite.APPLIED" in ServiceSource.function("rememberWriterReturn"))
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
        assertEquals(listOf("endEditSession(sameField)"), ends)
        val places = listOf("val fieldChanged = ", "endEditSession(", "closeTelemetrySession(", "currentInputType = ").map(start::indexOf)
        assertFalse(places.toString(), -1 in places)
        assertEquals("ended with the old field's session, by its input type", places.sorted(), places)
        assertTrue("endEditSession(sameField = !finishingInput)" in ServiceSource.function("onFinishInputView"))
        assertTrue("endEditSession()" in ServiceSource.function("onFinishInput"))
    }
}
