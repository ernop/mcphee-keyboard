package com.fuseki.mcpheekeyboard.mcphee

import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.UndoRecord

internal enum class EditOutcome(val code: String, val error: String? = null, val notice: String? = null) {
    APPLIED("applied"),
    DISPATCHED("dispatched"),
    UNAVAILABLE("aborted_unavailable", "UNAVAILABLE", "Editing unavailable in this field"),
    CHANGED("aborted_stale", "EDITOR_CHANGED", "Field or selection changed"),
    EMPTY("no_op", "EMPTY", "Field is empty"),
    NO_SELECTION("no_op", "NO_SELECTION", "No confirmed selection"),
    INCOMPLETE("aborted_incomplete", "INCOMPLETE_FIELD", "Whole field unavailable"),
    CLIP_FAILED("unconfirmed", "CLIP_UNCONFIRMED", "Clipboard copy unconfirmed"),
    REJECTED("editor_rejected", "EDIT_REJECTED", "Editor rejected the command"),
    UNCONFIRMED("unconfirmed", "RESULT_UNCONFIRMED", "Edit result unconfirmed"),
    FAILED("error", "HOST_ERROR", "Editor or clipboard unavailable"),
}

internal data class FieldEditResult(val outcome: EditOutcome, val undo: UndoRecord? = null)

/** A field's entire text, proven complete, with its selection before any proof. */
internal data class WholeField(val text: String, val selStart: Int, val selEnd: Int)

/** What a whole-field rewrite found or did. Only [APPLIED] read the whole field back as the target. */
internal enum class Rewrite { MATCHES, DECLINED, APPLIED, INCOMPLETE, CHANGED, REJECTED, MISMATCH, UNCONFIRMED }

internal data class RewriteResult(val outcome: Rewrite, val undo: UndoRecord? = null)

/** Current continuous editing mode used to coalesce typing and delete runs into clean undo waypoints. */
internal enum class EditActivity {
    IDLE,
    TYPING,
    BACKSPACE,
    FORWARD_DELETE,
}

/**
 * One checkpoint in a field's multi-step undo history.
 *
 * - An [exact] entry comes from a planned replacement or Clear ([UndoRecord]) whose expected
 *   post-edit text is known (and for Clear, restores only into a blank field).
 * - A waypoint entry ([exact] == null) holds a snapshot captured at an editing boundary
 *   (initial text, sentence end, newline, pause, cursor jump, delete run, selection edit, Cut/Paste).
 */
internal class UndoEntry(
    text: String,
    val caretStart: Int,
    val caretEnd: Int,
    val baseOffset: Int = 0,
    val operationId: String? = null,
    val exact: UndoRecord? = null,
    val reason: String = "",
) {
    val isFullFieldClear: Boolean get() = exact?.isFullFieldClear == true

    // Store a reverse edit against the next checkpoint instead of a copy of every growing draft.
    private sealed interface Stored {
        class Snapshot(val text: String) : Stored
        class Delta(val start: Int, val end: Int, val slice: String) : Stored
    }
    private var stored: Stored = Stored.Snapshot(text)

    fun text(newer: String): String = when (val value = stored) {
        is Stored.Snapshot -> value.text
        is Stored.Delta -> newer.replaceRange(value.start, value.end, value.slice)
    }

    fun compact(newer: String) {
        val older = (stored as Stored.Snapshot).text
        val change = TextEditPlanner.undoRecordRestoring(older, newer, caretStart, caretEnd, baseOffset)
        stored = if (change == null) Stored.Delta(0, 0, "")
            else Stored.Delta(change.afterStart, change.afterEnd, change.beforeSlice)
    }

    fun promote(newer: String) {
        stored = Stored.Snapshot(text(newer))
    }

    val text: String get() = (stored as Stored.Snapshot).text
}

/** Resolved undo target ready for [FieldEditing.undo], together with how many stack entries it consumes. */
internal data class ResolvedUndo(
    val record: UndoRecord,
    val popCount: Int,
    val operationId: String?,
)

/**
 * Per-field undo history and edit-session token. Each input start on a different field clears the
 * stack so Undo can never cross fields; same-field restarts (such as Gmail after Clear or hiding
 * and reopening the keyboard) preserve the stack. Sensitive or password fields never store history.
 */
internal class EditSession(private val connection: () -> InputConnection?) {
    // The expected field comes only from our own accepted writes. A later live read is
    // evidence to compare it with, never a replacement for that evidence.
    private var expected: ExpectedField? = null
    fun writesFor(source: InputConnection) = expected.takeIf { source === owner && isOwned }

    private var identity = Any()
    private var owner: InputConnection? = null
    private val history = ArrayDeque<UndoEntry>()
    private fun push(entry: UndoEntry) {
        history.lastOrNull()?.compact(entry.text)
        history.addLast(entry)
    }

    private fun pop(): UndoEntry {
        val entry = history.removeLast()
        history.lastOrNull()?.promote(entry.text)
        return entry
    }

    private var dirtySinceTop: Boolean = false
    private var activity: EditActivity = EditActivity.IDLE
    private var lastEditMs: Long = 0L

    private val isOwned: Boolean get() = owner != null && owner === connection()

    val hasUndo: Boolean
        get() = isOwned && (history.size >= 2 || (history.size == 1 && (dirtySinceTop || history.last().exact != null)))

    val topEntry: UndoEntry? get() = if (hasUndo) history.lastOrNull() else null

    val undo: UndoRecord? get() = topEntry?.exact

    val operationId: String? get() = topEntry?.operationId

    val depth: Int get() = if (isOwned) history.size else 0

    /**
     * Records an exact planned edit or Clear. [proven]: the field was read as the edit left it;
     * an unconfirmed write never replaces a Clear's Undo on top. Sensitive fields wipe all history.
     */
    fun remember(
        record: UndoRecord?,
        id: String?,
        sensitive: Boolean,
        proven: Boolean = true,
        nowMs: Long = 0L,
    ) {
        if (sensitive) {
            clearSensitive()
            return
        }
        if (record == null) return
        if (!proven && history.lastOrNull()?.isFullFieldClear == true) return
        val conn = connection() ?: return
        if (owner !== conn) {
            history.clear()
            owner = conn
        }
        val before = record.textBefore
        if (expected?.let { !it.matches(before, record.baseOffset) &&
                !it.matches(record.expectedAfterText, record.baseOffset) } == true) history.clear()
        expected = ExpectedField(record.expectedAfterText, record.baseOffset, record.afterEnd, record.afterEnd)
        val entry = UndoEntry(
            text = before,
            caretStart = record.restoreCaretStart,
            caretEnd = record.restoreCaretEnd,
            baseOffset = record.baseOffset,
            operationId = id,
            exact = record,
            reason = if (record.isFullFieldClear) "clear" else "edit",
        )
        val prev = history.lastOrNull()
        if (prev != null && !entry.isFullFieldClear && !prev.isFullFieldClear &&
            prev.text == entry.text && prev.baseOffset == entry.baseOffset
        ) {
            pop()
        }
        push(entry)
        dirtySinceTop = true
        activity = EditActivity.IDLE
        if (nowMs > 0L) lastEditMs = nowMs
    }

    /**
     * Records a field snapshot waypoint. Consecutive identical snapshots (same text and base offset)
     * are deduplicated so the stack stays clean while preserving earlier checkpoints underneath.
     */
    fun recordWaypoint(
        text: String,
        caretStart: Int,
        caretEnd: Int,
        baseOffset: Int = 0,
        sensitive: Boolean,
        reason: String = "",
        operationId: String? = null,
        dirtyAfter: Boolean = false,
        nowMs: Long = 0L,
    ) {
        if (sensitive) {
            clearSensitive()
            return
        }
        val conn = connection() ?: return
        if (owner !== conn) {
            history.clear()
            owner = conn
            dirtySinceTop = false
        }
        val prior = expected
        if (prior != null && !prior.matches(text, baseOffset)) {
            if (history.lastOrNull()?.isFullFieldClear != true || text.isNotBlank()) history.clear()
        }
        expected = ExpectedField(text, baseOffset, caretStart, caretEnd).also {
            if (prior != null && prior.matches(text, baseOffset) && prior.caretAt(caretStart, caretEnd)) {
                it.inheritComposition(prior)
            }
        }
        val prev = history.lastOrNull()
        if (prev != null && prev.exact == null && prev.text == text && prev.baseOffset == baseOffset) {
            pop()
        }
        push(UndoEntry(text, caretStart, caretEnd, baseOffset, operationId, reason = reason))
        dirtySinceTop = dirtyAfter
        if (nowMs > 0L) lastEditMs = nowMs
    }

    /**
     * Whether a pre-edit field snapshot should be captured before [nextActivity].
     * Returns false during continuous typing or continuous Backspace/Del runs to avoid per-key IPC.
     */
    fun shouldSnapshotBefore(nextActivity: EditActivity, hasSelection: Boolean, nowMs: Long): Boolean {
        if (!isOwned || history.isEmpty()) return true
        if (hasSelection) return true
        if (activity != nextActivity) return true
        if (lastEditMs > 0L && nowMs - lastEditMs >= PAUSE_WAYPOINT_MS) return true
        return false
    }

    /** Records an applied edit under [nextActivity] so continuous runs coalesce and Undo stays active. */
    fun noteActivity(nextActivity: EditActivity, nowMs: Long = 0L, mutated: Boolean = true) {
        if (mutated && isOwned && history.isNotEmpty()) {
            dirtySinceTop = true
        }
        activity = nextActivity
        if (nowMs > 0L) lastEditMs = nowMs
    }

    /** Breaks the current continuous typing/delete run without discarding prior undo history. */
    fun onCaretMoved() {
        activity = EditActivity.IDLE
    }

    /**
     * [sameField]: the app restarted input in this field (as Gmail does right after Clear)
     * or the keyboard was hidden. The connection may be new, while the same field's undo history stays.
     */
    fun begin(sameField: Boolean = false) {
        identity = Any()
        activity = EditActivity.IDLE
        if (!sameField) {
            forgetAll()
            return
        }
        if (history.isNotEmpty()) {
            owner = connection() ?: owner
        }
    }

    /** After text was sent to the field. Accepted writes mark the top waypoint dirty for Undo. */
    fun afterWrite(accepted: Boolean, nowMs: Long = 0L) {
        if (accepted && isOwned && history.isNotEmpty()) {
            dirtySinceTop = true
        }
        if (accepted && nowMs > 0L) {
            lastEditMs = nowMs
        }
    }

    /** Expires only an outlived Clear on top when external text appeared without going through this keyboard. */
    fun expireTopClear() {
        if (isOwned && history.lastOrNull()?.isFullFieldClear == true) {
            forgetAll()
        }
    }

    /** Immediately wipes all undo history when the field becomes sensitive or receives a private clip/snippet. */
    fun clearSensitive() = forgetAll()

    /**
     * Resolves the next undoable checkpoint against the [live] field snapshot.
     *
     * Top waypoints that already equal [live] (for example, tapping Undo immediately after a
     * sentence-end or newline waypoint was recorded) are skipped to reach the previous distinct state.
     */
    fun resolveUndo(live: EditorWindow?, packageName: String? = null): ResolvedUndo? {
        if (!isOwned || history.isEmpty()) return null
        val top = history.last()
        if (top.isFullFieldClear) {
            return ResolvedUndo(top.exact!!, popCount = 1, operationId = top.operationId)
        }
        if (live == null) return null
        if (!live.valid || expected?.matches(live.text, live.offset) != true) {
            forgetAll()
            return null
        }
        var text = live.text
        for (idx in history.lastIndex downTo 0) {
            val entry = history[idx]
            text = entry.text(text)
            val popCount = history.size - idx
            if (entry.isFullFieldClear) {
                val isBlank = InputBufferBorder.scrub(live.text, packageName).isBlank()
                if (isBlank) {
                    return ResolvedUndo(entry.exact!!, popCount = popCount, operationId = entry.operationId)
                }
                return null
            }
            if (entry.baseOffset != live.offset) return null
            val exact = entry.exact
            if (exact != null) {
                if (live.text != exact.expectedAfterText) return null
                return ResolvedUndo(exact, popCount = popCount, operationId = entry.operationId)
            }
            if (text == live.text) {
                continue
            }
            val diff = TextEditPlanner.undoRecordRestoring(
                beforeText = text,
                afterText = live.text,
                restoreCaretStart = entry.caretStart,
                restoreCaretEnd = entry.caretEnd,
                baseOffset = live.offset,
            ) ?: continue
            return ResolvedUndo(diff, popCount = popCount, operationId = entry.operationId)
        }
        // Every remaining checkpoint already matches the live field; nothing left to undo.
        forgetAll()
        return null
    }

    /** Updates the stack after an Undo attempt ended in [outcome]. */
    fun afterUndo(outcome: EditOutcome, popCount: Int = 1) {
        activity = EditActivity.IDLE
        when (outcome) {
            EditOutcome.APPLIED -> {
                if (popCount !in 1..history.size) return
                repeat(popCount - 1) { pop() }
                val restored = pop()
                expected = if (history.isEmpty()) null else ExpectedField(
                    restored.text, restored.baseOffset, restored.caretStart, restored.caretEnd,
                )
                // Because consecutive checkpoints are distinct, the restored text differs from the next older entry.
                dirtySinceTop = history.isNotEmpty()
            }
            EditOutcome.INCOMPLETE -> Unit
            else -> {
                if (history.lastOrNull()?.isFullFieldClear != true && history.isNotEmpty()) {
                    forgetAll()
                }
            }
        }
    }

    private fun forgetAll() {
        owner = null
        expected = null
        history.clear()
        dirtySinceTop = false
        activity = EditActivity.IDLE
        lastEditMs = 0L
    }

    fun token(): Any = identity
    fun active(token: Any): Boolean = token === identity

    companion object {
        /** Idle pause duration (ms) after which resuming typing or deleting saves a new undo waypoint. */
        const val PAUSE_WAYPOINT_MS = 3_000L

        /**
         * Whether a live read after Clear shows the field in use again, which ends that Clear's Undo.
         * A failed read proves nothing, and whitespace alone is what Clear can leave behind.
         */
        fun clearOutlived(available: Boolean, hasSelection: Boolean, before: String, after: String): Boolean =
            available && (hasSelection || before.isNotBlank() || after.isNotBlank())
    }
}

/** A single tap on the current connection. Only copy/cut receive a clipboard capability. */
internal class FieldEditing(
    private val ic: InputConnection,
    private val border: InputBufferBorder,
    private val packageName: String?,
    private val sensitive: Boolean,
    private val current: () -> Boolean,
    private val readSelection: suspend (SelectAllObservation) -> String?,
) {
    private data class Field(val live: EditorWindow, val original: Pair<Int, Int>, val selectedAll: Boolean)

    /** [passive] proves the field only by reading, never by selecting it. */
    private suspend fun whole(select: Boolean = false, passive: Boolean = false): Field? {
        if (!current()) return null
        val initial = border.extracted()
        if (!select) (border.complete(initial) ?: border.blank())?.let { return Field(it, it.start to it.end, selectedAll = false) }
        if (passive) return null
        val prior = initial ?: border.neighbors()
        val original = prior?.let { it.offset + it.start to it.offset + it.end }
        if (!current() || !ic.finishComposingText() || !ic.performContextMenuAction(android.R.id.selectAll)) {
            return null
        }
        val observation = SelectAllObservation()
        val selected = readSelection(observation)
        if (!current()) return null
        val live = border.selectedField(observation, selected)
        // A partial extraction is still evidence. It must agree with the host's whole selection.
        if (live == null || (prior != null && !live.text.startsWith(prior.text, prior.offset))) {
            // A late report of the key typed just before conflicts too. A field left all selected would lose
            // its text to the next key; any other selection is the user's.
            val ours = !observation.conflicted || border.neighbors()?.allSelected == true
            if (original != null && ours && current()) ic.setSelection(original.first, original.second)
            return null
        }
        return Field(live, original ?: (live.start to live.end), selectedAll = true)
    }

    /** Puts back the selection that Select All replaced. */
    private fun restoreSelection(field: Field) {
        if (field.selectedAll) unmark(field)
    }

    /** Puts back the selection from before, only while the host still shows that field all selected. */
    private fun unmark(field: Field) {
        if (!current()) return
        val now = border.neighbors() ?: return
        if (now.allSelected && now.text == field.live.text && current()) {
            ic.setSelection(field.original.first, field.original.second)
        }
    }

    /** The whole field. A Select All made for the proof is put back. */
    suspend fun readWhole(passive: Boolean = false): WholeField? {
        val field = whole(passive = passive) ?: return null
        if (!current()) return null
        restoreSelection(field)
        return WholeField(field.live.text, field.original.first, field.original.second)
    }

    /**
     * Replaces the whole field with [target] when [accept] approves its current text (scrubbed).
     * Only the changed middle is replaced. The caret ends after [target], where the read-back
     * proof needs it, and only reading the whole field back as [target] is [Rewrite.APPLIED].
     */
    suspend fun rewriteWhole(target: String, passive: Boolean = false, accept: (String) -> Boolean): RewriteResult {
        val field = whole(passive = passive) ?: return RewriteResult(if (current()) Rewrite.INCOMPLETE else Rewrite.CHANGED)
        if (!current()) return RewriteResult(Rewrite.CHANGED)
        val raw = field.live.text
        val shown = InputBufferBorder.scrub(raw, packageName)
        if (shown == target || !accept(shown)) {
            restoreSelection(field)
            return RewriteResult(if (shown == target) Rewrite.MATCHES else Rewrite.DECLINED)
        }
        val start = raw.commonPrefixWith(target).length
        val suffix = raw.substring(start).commonSuffixWith(target.substring(start)).length
        val end = raw.length - suffix
        val replacement = target.substring(start, target.length - suffix)
        // Built before writing, so a write the reads cannot confirm can still be undone.
        val undo = if (sensitive) null else UndoRecord(
            expectedAfterText = target, beforeSlice = raw.substring(start, end),
            afterStart = start, afterEnd = start + replacement.length,
            restoreCaretStart = field.original.first, restoreCaretEnd = field.original.second,
        )
        val written = if (raw.isEmpty()) {
            // Some editors refuse setSelection(0, 0) while their activity resumes.
            ic.finishComposingText() && ic.commitText(target, 1)
        } else {
            border.replace(start, end, replacement) && ic.setSelection(target.length, target.length)
        }
        if (!current()) return RewriteResult(Rewrite.CHANGED)
        if (!written) return RewriteResult(Rewrite.REJECTED, undo)
        val back = border.complete(border.extracted() ?: EditorWindow(target, 0, target.length, target.length))
        val outcome = when {
            back == null -> Rewrite.UNCONFIRMED
            InputBufferBorder.scrub(back.text, packageName) == target -> Rewrite.APPLIED
            else -> Rewrite.MISMATCH
        }
        return RewriteResult(outcome, undo?.takeIf { current() })
    }

    suspend fun selectAll(): EditOutcome =
        if (whole(select = true) != null && current()) EditOutcome.APPLIED else unavailable()

    private fun unavailable() = if (current()) EditOutcome.INCOMPLETE else EditOutcome.CHANGED

    suspend fun copyAll(write: (String, Boolean) -> Boolean): EditOutcome {
        val field = whole() ?: return unavailable()
        if (!current()) return EditOutcome.CHANGED
        val text = InputBufferBorder.scrub(field.live.text, packageName)
        val outcome = when {
            text.isEmpty() -> EditOutcome.EMPTY
            write(text, sensitive) -> EditOutcome.APPLIED
            else -> EditOutcome.CLIP_FAILED
        }
        restoreSelection(field)
        return outcome
    }

    fun copySelection(cut: Boolean, write: (String, Boolean) -> Boolean): EditOutcome {
        if (!current()) return EditOutcome.CHANGED
        if (!cut) {
            val selected = ic.getSelectedText(0)?.toString()
            if (selected.isNullOrEmpty()) return EditOutcome.NO_SELECTION
            if (!current()) return EditOutcome.CHANGED
            return if (write(selected, sensitive)) EditOutcome.APPLIED else EditOutcome.CLIP_FAILED
        }
        val w = border.selection() ?: return EditOutcome.NO_SELECTION
        if (!current()) return EditOutcome.CHANGED
        if (!write(w.selected, sensitive)) return EditOutcome.CLIP_FAILED

        // Never send native Cut. Gecko can cut the whole document if the selection collapsed.
        if (!current() || border.selection() != w || !current()) return EditOutcome.CHANGED
        val start = w.offset + w.low
        if (!border.replace(start, w.offset + w.high, "")) return EditOutcome.REJECTED
        val after = border.neighbors()
        return if (after != null && after.matchesRange(start, start) && after.offset == w.offset &&
            after.text == w.text.removeRange(w.low, w.high) && current()
        ) {
            EditOutcome.APPLIED
        } else EditOutcome.UNCONFIRMED
    }

    suspend fun clear(): FieldEditResult {
        val field = whole() ?: return FieldEditResult(unavailable())
        val w = field.live
        if (InputBufferBorder.scrub(w.text, packageName).isEmpty()) return FieldEditResult(EditOutcome.EMPTY)
        if (!current() || border.complete(w) == null || !current()) return FieldEditResult(unavailable())
        // Built before deleting, so a deletion the reads cannot confirm can still be undone.
        // Undo restores only after reading the whole field back as blank. Blanks alone, as an earlier Clear
        // can leave them, get no record that would replace its.
        val undo = if (sensitive || w.text.isBlank()) null else UndoRecord(
            expectedAfterText = "", beforeSlice = w.text, afterStart = 0, afterEnd = 0,
            restoreCaretStart = field.original.first, restoreCaretEnd = field.original.second,
            isFullFieldClear = true,
        )
        val taken = border.replace(0, w.text.length, "")
        val after = if (taken && current()) border.cleared() else null
        val cleared = after != null && after.text != w.text && current()
        // The app may have taken the selection only, and the next key would replace the whole text.
        if (!cleared) unmark(field)
        val outcome = if (cleared) EditOutcome.APPLIED else if (taken) EditOutcome.UNCONFIRMED else EditOutcome.REJECTED
        // The record goes back only while this session is current, so it cannot reach another field.
        return FieldEditResult(outcome, undo?.takeIf { current() })
    }

    /** Non-intrusive field snapshot for waypoint capture and Undo resolution. */
    fun liveSnapshot(): EditorWindow? = border.snapshot()

    fun undo(record: UndoRecord): EditOutcome {
        if (sensitive || !current()) return EditOutcome.CHANGED
        val w = if (record.isFullFieldClear) border.cleared() else border.snapshot()
        if (w == null) {
            val shown = if (record.isFullFieldClear) border.snapshot() else null
            val refilled = shown != null && InputBufferBorder.scrub(shown.text, packageName).isNotBlank()
            return if (refilled) EditOutcome.CHANGED else EditOutcome.INCOMPLETE
        }
        val plan = TextEditPlanner.planUndo(w.text, record, packageName, w.offset) ?: return EditOutcome.CHANGED
        if (!current()) return EditOutcome.CHANGED
        if (!border.replace(w.offset + plan.selectStart, w.offset + plan.selectEnd, plan.replacement)) {
            return EditOutcome.REJECTED
        }
        if (!current()) return EditOutcome.CHANGED
        val matches = if (record.isFullFieldClear) {
            border.complete(EditorWindow(plan.newText, 0, plan.newText.length, plan.newText.length)) != null
        } else {
            val after = border.snapshot()
            after != null && after.offset == w.offset && after.text == plan.newText
        }
        if (!matches || !current()) return EditOutcome.UNCONFIRMED
        val start = w.offset + plan.newCaretStart
        val end = w.offset + plan.newCaretEnd
        if (!ic.setSelection(start, end)) return EditOutcome.UNCONFIRMED
        val restored = border.neighbors() ?: return EditOutcome.UNCONFIRMED
        return if (current() && restored.offset + restored.start == start && restored.offset + restored.end == end
        ) EditOutcome.APPLIED else EditOutcome.UNCONFIRMED
    }
}
