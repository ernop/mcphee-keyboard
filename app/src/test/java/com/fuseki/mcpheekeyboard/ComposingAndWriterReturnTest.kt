package com.fuseki.mcpheekeyboard

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.ComposingWordState
import com.fuseki.mcpheekeyboard.mcphee.EditorWindow
import com.fuseki.mcpheekeyboard.mcphee.InputBufferBorder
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
        var deleteCodePointsCalls = 0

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
                "deleteSurroundingTextInCodePoints" -> {
                    deleteCodePointsCalls++
                    val beforeCp = args[0] as Int
                    val afterCp = args[1] as Int
                    val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
                    val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
                    val delStart = text.offsetByCodePoints(lo, -minOf(beforeCp, text.codePointCount(0, lo)))
                    val delEnd = text.offsetByCodePoints(hi, minOf(afterCp, text.codePointCount(hi, text.length)))
                    if (!discardWritesSilently) {
                        text = text.removeRange(lo, delEnd).removeRange(delStart, lo)
                        selStart = delStart
                        selEnd = delStart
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

        fun surroundingTriple(before: Int, after: Int): Triple<String, Int, Pair<Int, Int>> {
            val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
            val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
            val base = (lo - before).coerceAtLeast(0)
            val end = (hi + after).coerceAtMost(text.length)
            return Triple(text.substring(base, end), base, (lo - base) to (hi - base))
        }
    }

    @Test
    fun composingWordTypesReplacesAtomicallyAndBackspacesCleanly() {
        val editor = FakeEditor("say ")
        val state = ComposingWordState()

        // Type "tye" using setComposingText
        assertTrue(state.appendChar(editor.ic, 't', canStartFresh = true))
        assertTrue(state.appendChar(editor.ic, 'y', canStartFresh = false))
        assertTrue(state.appendChar(editor.ic, 'e', canStartFresh = false))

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

        // Re-type 'e' and atomically replace composing span with "the " in one commitText call
        assertTrue(state.appendChar(editor.ic, 'e', canStartFresh = false))
        assertTrue(state.commitReplacement(editor.ic, "the "))
        assertFalse(state.isActive)
        assertEquals("say the ", editor.text)
        assertEquals(-1, editor.compStart)
        assertEquals(-1, editor.compEnd)
        assertEquals(1, editor.commitTextCalls)
        assertEquals(0, editor.deleteCodePointsCalls)
    }

    @Test
    fun composingBackspaceToEmptyClosesSpanAtomically() {
        val editor = FakeEditor()
        val state = ComposingWordState()

        assertTrue(state.appendChar(editor.ic, 'a', canStartFresh = true))
        assertEquals("a", editor.text)
        assertEquals(0, editor.compStart)
        assertEquals(1, editor.compEnd)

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

        assertTrue(state.appendChar(editor.ic, 'c', canStartFresh = true))
        assertTrue(state.appendChar(editor.ic, 'a', canStartFresh = false))
        assertEquals("ca", editor.text)

        // Long-pressing 'r' or tapping '-' must finish composing before committing
        assertTrue(state.finish(editor.ic))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("r", 1))
        assertEquals("car", editor.text)

        // Appending to an already-committed word must NOT start a partial composing span
        assertFalse(state.appendChar(editor.ic, 's', canStartFresh = false))
        assertFalse(state.isActive)
        assertTrue(editor.ic.commitText("s", 1))
        assertEquals("cars", editor.text)
    }

    @Test
    fun quirkyEditorDroppingComposingSpanDoesNotDuplicateNextKey() {
        val editor = FakeEditor()
        editor.dropComposingSilently = true
        val state = ComposingWordState()

        assertTrue(state.appendChar(editor.ic, 't', canStartFresh = true))
        assertEquals("t", editor.text)
        assertEquals(-1, editor.compStart)

        // Pipelined echo still in flight must not prematurely clear state
        assertFalse(state.observeEditorCandidates(-1, -1, noPendingEchoes = false))
        assertTrue(state.isActive)

        // Once echoes settle and editor reports (-1, -1), composing resets without duplicating
        assertTrue(state.observeEditorCandidates(-1, -1, noPendingEchoes = true))
        assertFalse(state.isActive)
        assertFalse(state.appendChar(editor.ic, 'h', canStartFresh = false))
        assertTrue(editor.ic.commitText("h", 1))
        assertEquals("th", editor.text)
    }

    @Test
    fun rejectedSetComposingTextRollsBackCleanly() {
        val editor = FakeEditor()
        val state = ComposingWordState()

        assertTrue(state.appendChar(editor.ic, 'a', canStartFresh = true))
        editor.rejectSetComposing = true
        assertFalse(state.appendChar(editor.ic, 'b', canStartFresh = false))
        assertFalse(state.isActive)
        assertEquals("a", editor.text)
        assertEquals(-1, editor.compStart)
    }

    @Test
    fun writerHandoffAppliesDirectlyToEmptyHostWithoutSetSelectionAndVerifiesReadback() {
        val editor = FakeEditor("")
        val snap = WriterHandoff.readFieldSnapshot(editor.ic, "com.google.android.googlequicksearchbox", sdk = 33, border = editor.border())
        assertNotNull(snap)
        assertEquals("", snap!!.scrubbedText)

        var rewriteCalled = false
        val outcome = WriterHandoff.applyVerified(
            ic = editor.ic,
            packageName = "com.google.android.googlequicksearchbox",
            snapshot = snap,
            targetText = "hello from full screen writer.",
            sdk = 33,
            border = editor.border(),
        ) { _, _, _, _ ->
            rewriteCalled = true
            true
        }
        assertEquals(WriterHandoff.ApplyOutcome.VERIFIED_APPLIED, outcome)
        assertFalse("Empty host field should commit directly without full rewrite/setSelection", rewriteCalled)
        assertEquals(0, editor.setSelectionCalls)
        assertEquals("hello from full screen writer.", editor.text)

        // Re-applying when text already matches is a clean no-op
        val snap2 = WriterHandoff.readFieldSnapshot(editor.ic, "com.google.android.googlequicksearchbox", sdk = 33, border = editor.border())!!
        val outcome2 = WriterHandoff.applyVerified(
            ic = editor.ic,
            packageName = "com.google.android.googlequicksearchbox",
            snapshot = snap2,
            targetText = "hello from full screen writer.",
            sdk = 33,
            border = editor.border(),
        ) { _, _, _, _ -> error("Should not rewrite already matching text") }
        assertEquals(WriterHandoff.ApplyOutcome.ALREADY_MATCHES, outcome2)
    }

    @Test
    fun writerHandoffDetectsSilentHostDropAndKeepsPendingReturnAlive() {
        WriterHandoff.clearPendingReturn()
        val pending = WriterHandoff.PendingReturn(
            hostPackage = "com.google.android.googlequicksearchbox",
            hostFieldId = 2131429578,
            originalText = "",
            editedText = "hello from full screen writer.",
            returnedAtMs = 1000L,
        )
        WriterHandoff.setPendingReturn(pending)

        // Simulate transient Gemini resume InputConnection that returns true on commitText but drops text
        val transientEditor = FakeEditor("").apply { discardWritesSilently = true }
        val snap = WriterHandoff.readFieldSnapshot(
            transientEditor.ic,
            pending.hostPackage,
            sdk = 33,
            border = transientEditor.border(),
        )!!
        val outcome = WriterHandoff.applyVerified(
            ic = transientEditor.ic,
            packageName = pending.hostPackage,
            snapshot = snap,
            targetText = pending.editedText,
            sdk = 33,
            border = transientEditor.border(),
        ) { _, _, _, _ -> true }
        assertEquals(WriterHandoff.ApplyOutcome.READBACK_MISMATCH, outcome)
        // PendingReturn remains available for settled InputConnection / manual Apply Writer
        assertEquals(pending, WriterHandoff.peekPendingReturn())

        // Settled InputConnection applies cleanly; markAppliedAttempt + clearPendingReturnIfMatches works
        val settledEditor = FakeEditor("")
        val snap2 = WriterHandoff.readFieldSnapshot(settledEditor.ic, pending.hostPackage, sdk = 33, border = settledEditor.border())!!
        val outcome2 = WriterHandoff.applyVerified(
            ic = settledEditor.ic,
            packageName = pending.hostPackage,
            snapshot = snap2,
            targetText = pending.editedText,
            sdk = 33,
            border = settledEditor.border(),
        ) { _, _, _, _ -> true }
        assertEquals(WriterHandoff.ApplyOutcome.VERIFIED_APPLIED, outcome2)
        val tracked = WriterHandoff.markAppliedAttempt(pending, nowMs = 1100L)!!
        assertEquals(1100L, tracked.appliedAttemptAtMs)
        assertTrue(WriterHandoff.clearPendingReturnIfMatches(tracked))
        assertNull(WriterHandoff.peekPendingReturn())
    }

    @Test
    fun writerHandoffFallsBackToSurroundingTextWhenGetExtractedTextReturnsNull() {
        val editor = FakeEditor("old draft").apply {
            allowExtracted = false
            selStart = 3
            selEnd = 3
        }
        val snap = WriterHandoff.readFieldSnapshot(
            ic = editor.ic,
            packageName = "org.mozilla.firefox",
            sdk = 33,
            border = editor.border(),
            surroundingReader = editor::surroundingTriple,
        )
        assertNotNull(snap)
        assertEquals(WriterHandoff.SnapshotSource.SURROUNDING, snap!!.source)
        assertEquals("old draft", snap.scrubbedText)

        val outcome = WriterHandoff.applyVerified(
            ic = editor.ic,
            packageName = "org.mozilla.firefox",
            snapshot = snap,
            targetText = "revised draft from writer",
            sdk = 33,
            border = editor.border(),
            surroundingReader = editor::surroundingTriple,
        ) { _, _, _, _ -> error("Surrounding-only path should not call extractedRewriter") }
        assertEquals(WriterHandoff.ApplyOutcome.VERIFIED_APPLIED, outcome)
        assertEquals("revised draft from writer", editor.text)
    }
}
