package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the recording keeps of a press, of text put in as a whole, and of text that may not be stored. */
class RecordedRowsWiringTest {

    private fun assertInOrder(function: String, vararg parts: String) {
        val body = ServiceSource.function(function)
        val places = parts.map { part -> body.indexOf(part).also { assertTrue("$function has no $part", it >= 0) } }
        assertEquals(parts.zip(places).joinToString("\n"), places.sorted(), places)
    }

    /** Readers replay the rows in order: the press comes before what it did, also when that failed. */
    @Test
    fun aBackspaceThatTakesACorrectionBackIsRecordedBeforeTheChange() {
        assertInOrder(
            "revertAutoCorrectState", "return RevertResult.STALE", "beforeEdit()", "replaceAroundCaretVerified(", "recordCorrectionTelemetry(",
            "return RevertResult.PARTIAL", "return RevertResult.NOT_APPLIED",
        )
        assertInOrder(
            "handleDelete", "revertAutoCorrectState(ic, autoState, extracted) {", "recordKeyTelemetry(", "eventType = \"backspace\"",
            "if (reverted != RevertResult.STALE) return",
        )
    }

    /** Else the letters before and after it would be read as one word. */
    @Test
    fun textPutInAsAWholeInterruptsThePresses() {
        for (name in listOf("pasteClipContent", "onInsertPhrase", "onPhraseShortcutClicked", "onPersonalSnippetClicked")) {
            assertInOrder(name, "tapStream.putWhole(", "recordInsertedText()")
        }
    }

    /** A private clip, a private snippet, and words dictated in a field whose content is not stored. */
    @Test
    fun textThatMayNotBeStoredTakesThatAlongIntoTheFieldItIsPutIn() {
        assertInOrder("onPersonalSnippetClicked", "markSensitivePasteForCurrentField(", "replaceAroundCaretVerified(")
        assertInOrder(
            "commitVoiceDictation", "finished.segments.any { it.withheld }", "markSensitivePasteForCurrentField(", "ic.commitText(formatted, 1)",
            "recordCorrectionTelemetry(",
        )
        assertTrue("markSensitivePasteForCurrentField()" in ServiceSource.function("pasteCurrent"))
    }

    /** The Undo of a Clear can outlast the session that saw the text taken out. */
    @Test
    fun theRecordingIsToldWhatTheUndoOfAClearGivesBack() {
        assertInOrder("undoCurrent", "enteredText.onUndo(record.beforeSlice)", "editor.undo(record)")
    }
}
