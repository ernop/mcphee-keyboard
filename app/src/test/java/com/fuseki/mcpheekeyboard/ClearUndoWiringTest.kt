package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-field multi-step Undo wiring: every normal edit captures waypoints instead of erasing
 * history, sensitive fields wipe all history at once, and field switches isolate Undo cleanly.
 */
class ClearUndoWiringTest {

    private fun functionsWith(call: String) = ServiceSource.functions.filterValues { call in it }.keys

    @Test
    fun onlySensitivePasteWipesHistoryAndOutlivedClearExpiresOnlyTopClear() {
        assertEquals(setOf("markSensitivePasteForCurrentField"), functionsWith("editSession.clearSensitive()"))
        assertEquals(setOf("runSuggestionRefresh"), functionsWith("editSession.expireTopClear()"))
    }

    @Test
    fun everyWriteUpdatesTheUndoSessionOnceTheAppHasTakenIt() {
        val writes = mapOf(
            // Typed marks, spaces and clips; the letters of a word; Enter without a changed word.
            "commitTextWithUndoClear" to listOf("ic.commitText(", "also(::onTextPutIn)"),
            "putInWord" to listOf("composingWord.write(", "onTextPutIn(accepted = true)", "commitTextWithUndoClear("),
            "handleBoundaryCommit" to listOf("performEnter(ic, end)", "editSession::afterWrite"),
            "onSwipeGesture" to listOf("replaceAroundCaretVerified(", "onWritten(edit.editorAccepted)"),
            "onNextWordClicked" to listOf("replaceAroundCaretVerified(", "onWritten(committed)"),
            "commitVoiceDictation" to listOf("judgeVoiceInsert(", "onWritten(outcome.editorAccepted)", "setUndoRecord("),
            "onTextPutIn" to listOf("onWritten(accepted)"),
            "onWritten" to listOf("editSession.afterWrite(accepted"),
        )
        for ((name, steps) in writes) {
            val places = steps.map(ServiceSource.function(name)::indexOf)
            assertFalse("$name: $places", -1 in places)
            assertEquals(name, places.sorted(), places)
        }
        val calls = functionsWith("editSession.afterWrite(") + functionsWith("editSession::afterWrite") + functionsWith("onWritten(") + functionsWith("onTextPutIn")
        assertEquals(writes.keys, calls)
    }

    @Test
    fun aReturnFromWriterTakesThePlaceOfAClearsUndoOnlyWhenProven() {
        assertEquals(setOf("onApplyPendingWriterDraft", "maybeApplyPendingWriterReturn"), functionsWith("rememberWriterReturn(") - "rememberWriterReturn")
        assertTrue("proven = result.outcome == Rewrite.APPLIED" in ServiceSource.function("rememberWriterReturn"))
    }

    @Test
    fun editingPathsCaptureWaypointsAndCaretMovesBreakCoalescingWithoutWipingHistory() {
        for (name in listOf("typeText", "handleBoundaryCommit", "handleDelete", "handleForwardDelete", "onSwipeGesture", "onActiveSuggestionClicked", "onCapitalizeActiveWord", "onNextWordClicked", "onPersonalSnippetClicked", "onPhraseShortcutClicked", "onCrossSpaceMergeClicked", "onInsertPhrase", "pasteClipContent", "tryCommitPunctuationWithAutoSpaceRetract", "handleWordDelete")) {
            val body = ServiceSource.function(name)
            assertTrue("$name captures undo waypoint", "captureWaypointIfNeeded(" in body || "captureDeleteWaypointIfNeeded(" in body)
        }
        val boundary = ServiceSource.function("handleBoundaryCommit")
        assertTrue("sentence waypoint", "capturePostEditWaypoint(ic, reason = \"sentence\")" in boundary)
        assertTrue("newline waypoint", "capturePostEditWaypoint(ic, reason = \"newline\")" in boundary)
        for (name in listOf("prepareForCaretMove", "onJumpWordEnd", "onUpdateSelection")) {
            assertTrue("$name calls onCaretMoved", "editSession.onCaretMoved()" in ServiceSource.function(name))
        }
        assertTrue("undoCurrent calls afterUndo", "editSession.afterUndo(outcome" in ServiceSource.function("undoCurrent"))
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
