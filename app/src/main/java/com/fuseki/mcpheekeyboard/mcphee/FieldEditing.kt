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

/**
 * Each input start (including a restart in the same browser view) owns a new session, so no edit under
 * way reaches past it. The Undo of a Clear lasts longer than that of an edit: its text is nowhere else,
 * and it goes back only into a blank field.
 */
internal class EditSession(private val connection: () -> InputConnection?) {
    private var identity = Any()
    private var owner: InputConnection? = null
    private var record: UndoRecord? = null
    private var id: String? = null
    val undo get() = record?.takeIf { owner === connection() }
    val operationId get() = if (undo != null) id else null

    /** [proven]: the field was read as the edit left it. No other edit's record takes the place of a Clear's. */
    fun remember(record: UndoRecord?, id: String?, sensitive: Boolean, proven: Boolean = true) {
        if (!proven && undo?.isFullFieldClear == true) return
        owner = if (sensitive || record == null) null else connection()
        this.record = if (owner != null) record else null
        this.id = if (owner != null) id else null
    }

    /**
     * [sameField]: the app restarted input in this field, as Gmail is noted to do right after a Clear,
     * or the keyboard was hidden. The connection to the field can be a new one then.
     */
    fun begin(sameField: Boolean = false) {
        identity = Any()
        if (sameField) forgetEdit() else forget()
        if (record != null) owner = connection() ?: owner
    }

    /** After a key that puts nothing in, such as Backspace or a caret move: ends the Undo of an edit. */
    fun forgetEdit() {
        if (record?.isFullFieldClear != true) forget()
    }

    /** After text was sent to the field. What the app did not take has put nothing where a Clear's text would go back. */
    fun afterWrite(accepted: Boolean) = if (accepted) forget() else forgetEdit()

    /** What an Undo that ended in [outcome] leaves to undo: all where nothing could be read, else only a Clear not yet back. */
    fun afterUndo(outcome: EditOutcome) = when (outcome) {
        EditOutcome.APPLIED -> forget()
        EditOutcome.INCOMPLETE -> Unit
        else -> forgetEdit()
    }

    private fun forget() {
        owner = null
        record = null
        id = null
    }

    fun token(): Any = identity
    fun active(token: Any): Boolean = token === identity

    companion object {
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

    fun undo(record: UndoRecord): EditOutcome {
        if (sensitive || !current()) return EditOutcome.CHANGED
        val w = if (record.isFullFieldClear) border.cleared() else border.extracted()
        if (w == null) {
            val shown = if (record.isFullFieldClear) border.extracted() else null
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
            val after = border.extracted()
            after != null && after.offset == w.offset && after.text == plan.newText
        }
        if (!matches || !current()) return EditOutcome.UNCONFIRMED
        ic.setSelection(w.offset + plan.newCaretStart, w.offset + plan.newCaretEnd)
        return EditOutcome.APPLIED
    }
}
