package com.fuseki.mcpheekeyboard

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.*
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** End-to-end tests for multi-step waypoint Undo across typing, deletes, pauses, selections, Clear, and WebViews. */
class UndoWaypointHistoryTest {

    private class FakeEditor(var text: String = "", val extract: Boolean = true, val sdk: Int = 35) {
        var start: Int = text.length
        var end: Int = text.length
        val lo get() = minOf(start, end)
        val hi get() = maxOf(start, end)

        val ic: InputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getExtractedText" -> if (!extract) null else ExtractedText().also {
                    it.text = text
                    it.selectionStart = start
                    it.selectionEnd = end
                    it.startOffset = 0
                }
                "getTextBeforeCursor" -> text.substring(0, lo).takeLast(args[0] as Int)
                "getTextAfterCursor" -> text.substring(hi).take(args[0] as Int)
                "getSelectedText" -> text.substring(lo, hi).ifEmpty { null }
                "beginBatchEdit", "endBatchEdit", "finishComposingText" -> true
                "setSelection" -> {
                    start = (args[0] as Int).coerceIn(0, text.length)
                    end = (args[1] as Int).coerceIn(0, text.length)
                    true
                }
                "replaceText" -> {
                    val a = args[0] as Int
                    val b = args[1] as Int
                    val rep = args[2].toString()
                    text = text.replaceRange(a, b, rep)
                    start = a + rep.length
                    end = start
                    true
                }
                "commitText" -> {
                    val rep = args[0].toString()
                    text = text.replaceRange(lo, hi, rep)
                    start = lo + rep.length
                    end = start
                    true
                }
                "deleteSurroundingText" -> {
                    val before = (args[0] as Int).coerceAtMost(lo)
                    val after = (args[1] as Int).coerceAtMost(text.length - hi)
                    text = text.removeRange(lo - before, lo)
                    start = lo - before
                    end = hi - before
                    if (after > 0) text = text.removeRange(end, end + after)
                    true
                }
                else -> error("Unexpected InputConnection call: ${method.name}")
            }
        } as InputConnection

        val border = InputBufferBorder(ic, null, sdk) { before, after ->
            val base = maxOf(0, lo - before)
            val tail = minOf(text.length, hi + after)
            EditorWindow(text.substring(base, tail), base, start - base, end - base)
        }

        val session = EditSession { ic }

        fun editor(): FieldEditing {
            val token = session.token()
            return FieldEditing(ic, border, null, sensitive = false, current = { session.active(token) }) {
                ic.getSelectedText(0)?.toString()
            }
        }

        fun snapshotWaypoint(activity: EditActivity, force: Boolean = false, reason: String = "", nowMs: Long = 1000L) {
            if (!force && !session.shouldSnapshotBefore(activity, start != end, nowMs)) return
            val w = border.snapshot() ?: return
            session.recordWaypoint(w.text, w.start, w.end, w.offset, sensitive = false, reason = reason, nowMs = nowMs)
        }

        fun type(str: String, nowMs: Long = 1000L) {
            snapshotWaypoint(EditActivity.TYPING, nowMs = nowMs)
            session.writesFor(ic)?.write(str, 1, false)
            text = text.replaceRange(lo, hi, str)
            start = lo + str.length
            end = start
            session.noteActivity(EditActivity.TYPING, nowMs = nowMs, mutated = true)
        }

        fun postWaypoint(reason: String, nowMs: Long = 1000L) {
            val w = border.snapshot() ?: return
            session.recordWaypoint(w.text, w.start, w.end, w.offset, sensitive = false, reason = reason, dirtyAfter = false, nowMs = nowMs)
        }

        fun backspace(count: Int = 1, nowMs: Long = 1000L) {
            repeat(count) { i ->
                val t = nowMs + i * 55L
                if (start != end) {
                    snapshotWaypoint(EditActivity.BACKSPACE, force = true, reason = "delete_selection", nowMs = t)
                    session.writesFor(ic)?.write("", 1, false)
                    text = text.removeRange(lo, hi)
                    start = lo
                    end = lo
                    session.noteActivity(EditActivity.IDLE, nowMs = t, mutated = true)
                } else if (lo > 0) {
                    snapshotWaypoint(EditActivity.BACKSPACE, reason = "backspace", nowMs = t)
                    session.writesFor(ic)?.delete(1, 0)
                    text = text.removeRange(lo - 1, lo)
                    start = lo - 1
                    end = start
                    session.noteActivity(EditActivity.BACKSPACE, nowMs = t, mutated = true)
                }
            }
        }

        fun forwardDelete(count: Int = 1, nowMs: Long = 1000L) {
            repeat(count) { i ->
                val t = nowMs + i * 55L
                if (hi < text.length) {
                    snapshotWaypoint(EditActivity.FORWARD_DELETE, reason = "forward_delete", nowMs = t)
                    session.writesFor(ic)?.delete(0, 1)
                    text = text.removeRange(hi, hi + 1)
                    session.noteActivity(EditActivity.FORWARD_DELETE, nowMs = t, mutated = true)
                }
            }
        }

        fun undo(): EditOutcome {
            val ed = editor()
            val resolved = session.resolveUndo(ed.liveSnapshot(), null) ?: return EditOutcome.UNAVAILABLE
            val outcome = ed.undo(resolved.record)
            session.afterUndo(outcome, popCount = resolved.popCount)
            return outcome
        }
    }

    @Test
    fun undoWalksBackAcrossSentencesNewlinesAndPauses() {
        for (extract in listOf(true, false)) {
            val e = FakeEditor("", extract = extract)
            assertFalse("fresh field has no undo", e.session.hasUndo)

            // Sentence 1
            e.type("First sentence. ", nowMs = 1_000L)
            e.postWaypoint("sentence", nowMs = 1_100L)
            assertTrue(e.session.hasUndo)

            // Sentence 2 + newline
            e.type("Second sentence.\n", nowMs = 1_500L)
            e.postWaypoint("newline", nowMs = 1_600L)

            // Typing, then a 4-second pause, then more typing
            e.type("Start of line three", nowMs = 2_000L)
            e.type(" after pause", nowMs = 6_000L) // >= PAUSE_WAYPOINT_MS (3000ms)

            assertEquals("First sentence. Second sentence.\nStart of line three after pause", e.text)

            // Step back across every waypoint in reverse order.
            assertEquals(EditOutcome.APPLIED, e.undo())
            assertEquals("First sentence. Second sentence.\nStart of line three", e.text)

            assertEquals(EditOutcome.APPLIED, e.undo())
            assertEquals("First sentence. Second sentence.\n", e.text)

            assertEquals(EditOutcome.APPLIED, e.undo())
            assertEquals("First sentence. ", e.text)

            assertEquals(EditOutcome.APPLIED, e.undo())
            assertEquals("", e.text)
            assertFalse("exhausted stack disables undo", e.session.hasUndo)
        }
    }

    @Test
    fun immediateUndoAfterPostWaypointSkipsIdenticalCheckpoint() {
        val e = FakeEditor("")
        e.type("Hello world. ", nowMs = 1_000L)
        e.postWaypoint("sentence", nowMs = 1_050L)

        // Live text equals the top "sentence" waypoint; Undo must skip it and restore "".
        assertTrue(e.session.hasUndo)
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("", e.text)
        assertFalse(e.session.hasUndo)
    }

    @Test
    fun heldBackspaceAndForwardDeleteCoalesceIntoSingleUndoRuns() {
        val e = FakeEditor("Meet me at the cafe")
        e.backspace(count = 9, nowMs = 1_000L)
        assertEquals("Meet me at", e.text)
        assertEquals("one pre-backspace waypoint only", 1, e.session.depth)
        assertTrue(e.session.hasUndo)

        // Move caret and forward-delete 5 chars (" me a")
        e.start = 4
        e.end = 4
        e.session.onCaretMoved()
        e.forwardDelete(count = 5, nowMs = 2_000L)
        assertEquals("Meett", e.text)
        assertEquals(2, e.session.depth)

        // Undo #1 restores the forward-delete run; Undo #2 restores the backspace run.
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("Meet me at", e.text)
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("Meet me at the cafe", e.text)
        assertFalse(e.session.hasUndo)
    }

    @Test
    fun accidentalSelectionOverwriteOrDeleteIsFullyUndoable() {
        val e = FakeEditor("Keep this important paragraph")
        e.start = 5
        e.end = 29

        // Accidentally hit one letter while text is selected.
        e.type("x", nowMs = 1_000L)
        assertEquals("Keep x", e.text)
        assertTrue(e.session.hasUndo)

        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("Keep this important paragraph", e.text)
        assertEquals(5 to 29, e.start to e.end)

        // Accidentally hit Backspace while text is selected.
        e.backspace(count = 1, nowMs = 2_000L)
        assertEquals("Keep ", e.text)
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("Keep this important paragraph", e.text)
        assertEquals(5 to 29, e.start to e.end)
    }

    @Test
    fun clearFollowedByAccidentalTypingRemainsRecoverable() = runBlocking {
        val e = FakeEditor("Draft that must not be lost")
        val cleared = e.editor().clear()
        assertEquals(EditOutcome.APPLIED, cleared.outcome)
        e.session.remember(cleared.undo, "clear_op", sensitive = false, nowMs = 1_000L)
        assertEquals("", e.text)

        // User accidentally hits a key after Clear.
        e.type("a", nowMs = 1_200L)
        assertEquals("a", e.text)

        // Undo #1 removes "a"; Undo #2 brings back the cleared draft!
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("", e.text)
        assertTrue("cleared draft is still on stack", e.session.hasUndo)

        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("Draft that must not be lost", e.text)
        assertFalse(e.session.hasUndo)
    }

    @Test
    fun sensitiveModeAndFieldSwitchClearAllUndoHistory() {
        val e = FakeEditor("Some text")
        e.backspace(count = 4, nowMs = 1_000L)
        assertTrue(e.session.hasUndo)

        // Same-field restart preserves history.
        e.session.begin(sameField = true)
        assertTrue(e.session.hasUndo)

        // Sensitive event wipes history completely.
        e.session.clearSensitive()
        assertFalse(e.session.hasUndo)
        assertEquals(0, e.session.depth)

        // New edit then switching to a different field clears history completely.
        e.type(" more", nowMs = 2_000L)
        assertTrue(e.session.hasUndo)
        e.session.begin(sameField = false)
        assertFalse(e.session.hasUndo)
        assertEquals(0, e.session.depth)
    }

    @Test
    fun externalChangesCannotBecomeTheAfterImageOfUndo() {
        val e = FakeEditor("ab")
        e.type("c")
        e.text = "xyz"
        assertEquals(EditOutcome.UNAVAILABLE, e.undo())
        assertEquals("xyz", e.text)
        assertFalse(e.session.hasUndo)
        e.type("d")
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals("xyz", e.text)
        assertFalse(e.session.hasUndo)
    }

    @Test
    fun selectionOnRepeatedCheckpointAndComposingReplacementsArePreserved() {
        val e = FakeEditor("abc")
        e.postWaypoint("sentence")
        e.start = 3
        e.end = 1
        e.type("z")
        assertEquals(EditOutcome.APPLIED, e.undo())
        assertEquals(3 to 1, e.start to e.end)
        val w = ExpectedField("abc", 2, 1, 3)
        w.write("x", 1, true)
        w.write("xy", 1, true)
        w.write("XYZ", 1, false)
        assertTrue(w.matches("aXYZ", 2))
        assertFalse(w.matches("aXYZ", 0))
        w.composingRegion(6, 3)
        w.select(2, 2)
        w.write("z", 1, false)
        assertTrue(w.matches("az", 2))
    }

    @Test
    fun olderWaypointsSurviveRepeatedMidFieldEditsAndAStaleConnectionCannotWrite() {
        val e = FakeEditor("head 🦋 tail")
        val old = FakeEditor()
        val states = mutableListOf<String>()
        repeat(50) { i ->
            states.add(e.text)
            e.start = 5
            e.end = 5
            e.type("🌿", nowMs = 1_000L + i * EditSession.PAUSE_WAYPOINT_MS)
            e.postWaypoint("pause")
        }
        assertNull(e.session.writesFor(old.ic))
        for (prior in states.asReversed()) {
            assertEquals(EditOutcome.APPLIED, e.undo())
            assertEquals(prior, e.text)
        }
    }

    @Test
    fun mismatchedPartialWindowOffsetFailsClosed() {
        val e = FakeEditor("window text")
        e.session.recordWaypoint("before text", 6, 6, baseOffset = 50, sensitive = false, dirtyAfter = true)
        assertNull(e.session.resolveUndo(EditorWindow("window text", offset = 100, start = 11, end = 11)))
    }
}
