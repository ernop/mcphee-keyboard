package com.fuseki.mcpheekeyboard

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.ComposingWordState
import com.fuseki.mcpheekeyboard.mcphee.EditorWindow
import com.fuseki.mcpheekeyboard.mcphee.InputBufferBorder
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.writing.WriterDraftSession
import com.fuseki.mcpheekeyboard.writing.WriterHandoff
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposingAndWriterReturnTest {

    /**
     * Pure-JVM fake Android editor tracking committed text, selection, and composing span
     * `[compStart, compEnd)` just like `BaseInputConnection` / `EditText`.
     */
    private class FakeEditor(initialText: String = "") {
        var text: String = initialText
        var selStart: Int = initialText.length
        var selEnd: Int = initialText.length
        var compStart: Int = -1
        var compEnd: Int = -1

        var allowExtracted: Boolean = true
        var rejectSetComposing: Boolean = false
        var dropComposingSilently: Boolean = false
        var discardWritesSilently: Boolean = false

        var setComposingCalls = 0
        var commitTextCalls = 0
        var finishComposingCalls = 0
        var setSelectionCalls = 0
        var deleteSurroundingCalls = 0

        private fun activeReplaceRange(): Pair<Int, Int> {
            if (compStart >= 0 && compEnd >= compStart && compEnd <= text.length) {
                return compStart to compEnd
            }
            val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
            val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
            return lo to hi
        }

        val ic: InputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "beginBatchEdit", "endBatchEdit" -> true
                "setComposingText" -> {
                    setComposingCalls++
                    if (rejectSetComposing) return@newProxyInstance false
                    val newText = args[0].toString()
                    val (lo, hi) = activeReplaceRange()
                    if (!discardWritesSilently) {
                        text = text.replaceRange(lo, hi, newText)
                        selStart = lo + newText.length
                        selEnd = selStart
                        if (dropComposingSilently || newText.isEmpty()) {
                            compStart = -1
                            compEnd = -1
                        } else {
                            compStart = lo
                            compEnd = lo + newText.length
                        }
                    }
                    true
                }
                "commitText" -> {
                    commitTextCalls++
                    val newText = args[0].toString()
                    val (lo, hi) = activeReplaceRange()
                    if (!discardWritesSilently) {
                        text = text.replaceRange(lo, hi, newText)
                        selStart = lo + newText.length
                        selEnd = selStart
                        compStart = -1
                        compEnd = -1
                    }
                    true
                }
                "finishComposingText" -> {
                    finishComposingCalls++
                    compStart = -1
                    compEnd = -1
                    true
                }
                "setSelection" -> {
                    setSelectionCalls++
                    selStart = (args[0] as Int).coerceIn(0, text.length)
                    selEnd = (args[1] as Int).coerceIn(0, text.length)
                    true
                }
                "deleteSurroundingText" -> {
                    deleteSurroundingCalls++
                    val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
                    val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
                    val delStart = (lo - args[0] as Int).coerceAtLeast(0)
                    val delEnd = (hi + args[1] as Int).coerceAtMost(text.length)
                    if (!discardWritesSilently) {
                        // Like BaseInputConnection: the text around the selection goes, the selection stays.
                        text = text.removeRange(hi, delEnd).removeRange(delStart, lo)
                        selStart = delStart
                        selEnd = delStart + (hi - lo)
                        compStart = -1
                        compEnd = -1
                    }
                    true
                }
                "getExtractedText" -> {
                    if (!allowExtracted) null else ExtractedText().also {
                        it.text = text
                        it.startOffset = 0
                        it.selectionStart = selStart
                        it.selectionEnd = selEnd
                    }
                }
                "getTextBeforeCursor" -> {
                    val n = args[0] as Int
                    val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
                    text.substring(0, lo).takeLast(n)
                }
                "getTextAfterCursor" -> {
                    val n = args[0] as Int
                    val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
                    text.substring(hi).take(n)
                }
                "getSelectedText" -> {
                    val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
                    val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
                    if (lo == hi) null else text.substring(lo, hi)
                }
                else -> error("Unexpected InputConnection call: ${method.name}")
            }
        } as InputConnection

        fun border(sdk: Int = 33): InputBufferBorder = InputBufferBorder(ic, null, sdk) { before, after ->
            val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
            val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
            val base = (lo - before).coerceAtLeast(0)
            val end = (hi + after).coerceAtMost(text.length)
            EditorWindow(text.substring(base, end), base, lo - base, hi - base)
        }

        /** The editor's selection report once every write has been echoed. */
        fun report(state: ComposingWordState) =
            state.observeEditorCandidates(compStart, compEnd, noPendingEchoes = true)
    }

    /** One letter more, and those before it stay. */
    private fun ComposingWordState.type(ic: InputConnection, letter: Char, canStartFresh: Boolean): Boolean =
        write(ic, replaced = 0, letter.toString(), canStartFresh)

    @Test
    fun composingWordTypesReplacesAtomicallyAndBackspacesCleanly() {
        val editor = FakeEditor("say ")
        val state = ComposingWordState()

        // Type "tye" using setComposingText, each write reported back before the next key.
        assertTrue(state.type(editor.ic, 't', canStartFresh = true))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'y', canStartFresh = false))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'e', canStartFresh = false))
        editor.report(state)

        assertTrue(state.isActive)
        assertEquals("tye", state.text)
        assertTrue(state.matchesWord("tye"))
        assertEquals("say tye", editor.text)
        assertEquals(4, editor.compStart)
        assertEquals(7, editor.compEnd)
        assertEquals(0, editor.commitTextCalls)

        // Backspace shrinks composing span cleanly
        assertEquals(true, state.backspace(editor.ic))
        assertEquals("say ty", editor.text)
        assertEquals("ty", state.text)
        assertEquals(4, editor.compStart)
        assertEquals(6, editor.compEnd)
        editor.report(state)

        // Re-type 'e' and atomically replace composing span with "the " in one commitText call
        assertTrue(state.type(editor.ic, 'e', canStartFresh = false))
        editor.report(state)
        assertTrue(state.commitReplacement(editor.ic, "the "))
        assertFalse(state.isActive)
        assertEquals("say the ", editor.text)
        assertEquals(-1, editor.compStart)
        assertEquals(-1, editor.compEnd)
        assertEquals(1, editor.commitTextCalls)
        assertEquals(0, editor.deleteSurroundingCalls)
    }

    /** A letter more shows what the word is, and an earlier one changes with it, in one write. */
    @Test
    fun earlierLettersOfTheSpanChangeWithTheNewOne() {
        val editor = FakeEditor("say ")
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'p', canStartFresh = true))
        editor.report(state)
        assertTrue(state.write(editor.ic, replaced = 1, "ov", canStartFresh = false))
        assertEquals("say ov", editor.text)
        assertEquals("ov", state.text)
        assertEquals(4 to 6, editor.compStart to editor.compEnd)
        assertEquals(2, editor.setComposingCalls)
        assertEquals("nothing else is written", 0, editor.commitTextCalls + editor.deleteSurroundingCalls)
        editor.report(state)
        assertTrue("the span of the new letters is the one that is owned", state.matchesWord("ov"))
        // Before the editor has reported it, or without a span, the word is changed another way.
        assertTrue(state.type(editor.ic, 'e', canStartFresh = false))
        assertFalse(state.write(editor.ic, replaced = 1, "er", canStartFresh = false))
        assertEquals("the word stands as it did, in no span", listOf("say ove", -1, false), listOf(editor.text, editor.compStart, state.isActive))
        assertFalse(state.write(editor.ic, replaced = 1, "er", canStartFresh = true))
        assertEquals("say ove", editor.text)
    }

    /** The editor says no to the changed word, and the one before stays without a span for the next key to write over. */
    @Test
    fun aRefusedChangeLeavesTheWordAsItStood() {
        val editor = FakeEditor()
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'p', canStartFresh = true))
        editor.report(state)
        editor.rejectSetComposing = true
        assertFalse(state.write(editor.ic, replaced = 1, "ov", canStartFresh = false))
        assertEquals(listOf("p", -1, false), listOf(editor.text, editor.compStart, state.isActive))
        assertTrue(editor.ic.commitText("v", 1))
        assertEquals("pv", editor.text)
    }

    @Test
    fun aWordCorrectedAtALineBreakGivesItsLettersBack() {
        val editor = FakeEditor("well ")
        val state = ComposingWordState()
        "dont".forEachIndexed { i, ch ->
            assertTrue(state.type(editor.ic, ch, canStartFresh = i == 0))
            editor.report(state)
        }
        val typedTo = editor.selEnd
        val written = WordEnd.Enter.LINE_BREAK.written("don't")
        assertTrue(state.commitReplacement(editor.ic, written))
        assertEquals("the word stands before Enter acts", "well don't", editor.text)
        assertTrue(editor.ic.commitText("\n", 1))

        val undo = TextEditPlanner.postEditAnchor(
            preCaret = typedTo, deletedBefore = 4, insertedText = "don't\n", insertedFirst = written,
            lastReportedCaret = typedTo, inFlight = emptySet(), expectedPrecedingText = "don't\n",
            nowMs = 0L, echoGraceMs = 600L,
        )!!
        assertTrue(undo.verifyAtExecution(editor.selEnd, editor.text.take(editor.selEnd), nowMs = 10L))
        // Backspace then takes the line break back with the word, as it takes back the Space.
        assertTrue(editor.ic.deleteSurroundingText("don't\n".length, 0))
        assertTrue(editor.ic.commitText("dont", 1))
        assertEquals("well dont", editor.text)
        assertEquals(typedTo, editor.selEnd)
    }

    @Test
    fun composingBackspaceToEmptyClosesSpanAtomically() {
        val editor = FakeEditor()
        val state = ComposingWordState()

        assertTrue(state.type(editor.ic, 'a', canStartFresh = true))
        assertEquals("a", editor.text)
        assertEquals(0, editor.compStart)
        assertEquals(1, editor.compEnd)
        editor.report(state)

        assertEquals(true, state.backspace(editor.ic))
        assertFalse(state.isActive)
        assertEquals("", state.text)
        assertEquals("", editor.text)
        assertEquals(-1, editor.compStart)
        assertEquals(-1, editor.compEnd)
        // Subsequent backspace when not composing returns null so caller falls back to normal delete
        assertNull(state.backspace(editor.ic))
    }

    @Test
    fun composingFinishPreventsNonWordOrLongPressFromOverwritingWord() {
        val editor = FakeEditor()
        val state = ComposingWordState()

        assertTrue(state.type(editor.ic, 'c', canStartFresh = true))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'a', canStartFresh = false))
        assertEquals("ca", editor.text)

        // Long-pressing 'r' or tapping '-' must finish composing before committing
        assertTrue(state.finish(editor.ic))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("r", 1))
        assertEquals("car", editor.text)

        // Appending to an already-committed word must NOT start a partial composing span
        assertFalse(state.type(editor.ic, 's', canStartFresh = false))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("s", 1))
        assertEquals("cars", editor.text)
    }

    @Test
    fun quirkyEditorDroppingComposingSpanDoesNotDuplicateNextKey() {
        val editor = FakeEditor()
        editor.dropComposingSilently = true
        val state = ComposingWordState()

        assertTrue(state.type(editor.ic, 't', canStartFresh = true))
        assertEquals("t", editor.text)
        assertEquals(-1, editor.compStart)

        // Once the editor reports (-1, -1), the word is no longer sent again.
        editor.report(state)
        assertFalse(state.type(editor.ic, 'h', canStartFresh = false))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("h", 1))
        assertEquals("th", editor.text)
    }

    /** A report from before the field was emptied can come after the first new letter and show the same caret. */
    @Test
    fun aLateReportWithoutTheSpanLosesNoLetter() {
        fun oneLetter() = FakeEditor() to ComposingWordState()
        val late: (FakeEditor, ComposingWordState) -> Unit = { editor, state ->
            assertTrue(state.type(editor.ic, 'o', canStartFresh = true))
            state.observeEditorCandidates(-1, -1, noPendingEchoes = true)
            assertFalse(state.ownsSpan)
        }
        val (editor, state) = oneLetter()
        late(editor, state)
        assertFalse(state.type(editor.ic, 'n', canStartFresh = false))
        assertTrue(editor.ic.commitText("n", 1))
        assertEquals("the letter before it stays", "on", editor.text)

        val (withSpace, ended) = oneLetter()
        late(withSpace, ended)
        assertTrue("Space, a mark and Enter finish it as well", ended.isActive && ended.finish(withSpace.ic))
        assertTrue(withSpace.ic.commitText(" ", 1))
        assertEquals("o ", withSpace.text)

        // The report of the letter itself comes before the next one: the word goes on being composed.
        val (kept, owned) = oneLetter()
        late(kept, owned)
        kept.report(owned)
        assertTrue(owned.type(kept.ic, 'n', canStartFresh = false))
        assertEquals("on", kept.text)
        assertEquals(0 to 2, kept.compStart to kept.compEnd)
    }

    @Test
    fun rejectedSetComposingTextRollsBackCleanly() {
        val editor = FakeEditor()
        val state = ComposingWordState()

        assertTrue(state.type(editor.ic, 'a', canStartFresh = true))
        editor.report(state)
        editor.rejectSetComposing = true
        assertFalse(state.type(editor.ic, 'b', canStartFresh = false))
        assertFalse(state.isActive)
        assertEquals("a", editor.text)
        assertEquals(-1, editor.compStart)
    }

    @Test
    fun aDroppedSpanIsNeverResentWhileItsReportIsPending() {
        // The editor drops each span as it is written, and the next key arrives before any report.
        val editor = FakeEditor().apply { dropComposingSilently = true }
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'a', canStartFresh = true))
        assertFalse(state.ownsSpan)
        assertFalse(state.type(editor.ic, 'b', canStartFresh = false))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("b", 1))
        assertEquals("ab", editor.text)

        // Contrast: a report of the span for the latest write lets the buffer be sent again.
        val kept = FakeEditor()
        val owned = ComposingWordState()
        assertTrue(owned.type(kept.ic, 'a', canStartFresh = true))
        // A report from before the latest write proves nothing.
        owned.observeEditorCandidates(0, 1, noPendingEchoes = false)
        assertFalse(owned.ownsSpan)
        kept.report(owned)
        assertTrue(owned.ownsSpan)
        assertTrue(owned.type(kept.ic, 'b', canStartFresh = false))
        assertEquals("ab", kept.text)
        assertEquals(0 to 2, kept.compStart to kept.compEnd)
        // A span of another length is not the one this state wrote.
        owned.observeEditorCandidates(0, 1, noPendingEchoes = true)
        assertFalse(owned.ownsSpan)
        assertFalse(owned.matchesWord("ab"))
    }

    @Test
    fun anUnconfirmedSpanIsFinishedBeforeBackspaceOrReplacement() {
        val editor = FakeEditor()
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'o', canStartFresh = true))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'f', canStartFresh = false))
        // No report yet: Backspace runs as a plain deletion after the span is finished.
        assertNull(state.backspace(editor.ic))
        assertFalse(state.isActive)
        assertEquals(-1, editor.compStart)
        assertEquals("of", editor.text)
        assertFalse(state.commitReplacement(editor.ic, "off "))
        assertEquals("of", editor.text)
    }

    @Test
    fun anIgnoredReplacementLeavesNoSpanForTheNextKeyToOverwrite() {
        val editor = FakeEditor()
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'c', canStartFresh = true))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'a', canStartFresh = false))
        editor.report(state)
        // The editor accepts the commit but changes nothing.
        editor.discardWritesSilently = true
        assertTrue(state.commitReplacement(editor.ic, "car "))
        editor.discardWritesSilently = false
        assertFalse(state.isActive)
        assertEquals(-1, editor.compStart)
        assertTrue(editor.ic.commitText("t", 1))
        assertEquals("cat", editor.text)
    }

    @Test
    fun aRejectedComposingBackspaceKeepsTheWordAndFinishesTheSpan() {
        val editor = FakeEditor()
        val state = ComposingWordState()
        assertTrue(state.type(editor.ic, 'a', canStartFresh = true))
        editor.report(state)
        assertTrue(state.type(editor.ic, 'b', canStartFresh = false))
        editor.report(state)
        editor.rejectSetComposing = true
        assertEquals(false, state.backspace(editor.ic))
        assertFalse(state.isActive)
        assertEquals("ab", editor.text)
        assertEquals(-1, editor.compStart)
    }

    @Test
    fun onlyTheSameSendBackIsCleared() {
        val first = WriterHandoff.PendingReturn(
            "com.example.mail", 7, "", "first draft", WriterDraftSession.Entry(), returnedAtMs = 1000L,
        )
        val second = first.copy(editedText = "second draft", returnedAtMs = 2000L)
        WriterHandoff.setPendingReturn(second)
        assertFalse(WriterHandoff.clearPendingReturnIfMatches(first))
        assertEquals(second, WriterHandoff.peekPendingReturn())
        assertTrue(WriterHandoff.clearPendingReturnIfMatches(second))
        assertNull(WriterHandoff.peekPendingReturn())
    }
}
