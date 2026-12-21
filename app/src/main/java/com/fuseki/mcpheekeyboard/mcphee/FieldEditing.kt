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

/** Each input start (including a restart in the same browser view) owns a new session. */
internal class EditSession(private val connection: () -> InputConnection?) {
    private var identity = Any()
    private var owner: InputConnection? = null
    private var record: UndoRecord? = null
    private var id: String? = null
    val undo get() = record?.takeIf { owner === connection() }
    val operationId get() = if (undo != null) id else null

    fun remember(record: UndoRecord?, id: String?, sensitive: Boolean) {
        owner = if (sensitive || record == null) null else connection()
        this.record = if (owner != null) record else null
        this.id = if (owner != null) id else null
    }

    fun begin() {
        identity = Any()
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

    private suspend fun whole(select: Boolean = false): Field? {
        if (!current()) return null
        val initial = border.extracted()
        if (!select) border.complete(initial)?.let { return Field(it, it.start to it.end, selectedAll = false) }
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
            if (original != null && current() && !observation.conflicted) {
                ic.setSelection(original.first, original.second)
            }
            return null
        }
        return Field(live, original ?: (live.start to live.end), selectedAll = true)
    }

    /** Puts back the selection Select All replaced, only while the host still shows that field all selected. */
    private fun restoreSelection(field: Field) {
        if (!field.selectedAll || !current()) return
        val now = border.neighbors() ?: return
        if (now.allSelected && now.text == field.live.text && current()) {
            ic.setSelection(field.original.first, field.original.second)
        }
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
        // Undo restores only after reading the whole field back as blank.
        val undo = if (sensitive) null else UndoRecord(
            expectedAfterText = "", beforeSlice = w.text, afterStart = 0, afterEnd = 0,
            restoreCaretStart = field.original.first, restoreCaretEnd = field.original.second,
            isFullFieldClear = true,
        )
        // The record goes back only while this session is current, so it cannot reach another field.
        if (!border.replace(0, w.text.length, "")) return FieldEditResult(EditOutcome.REJECTED, undo?.takeIf { current() })
        val after = if (current()) border.blank() else null
        val cleared = after != null && after.text != w.text && current()
        return FieldEditResult(if (cleared) EditOutcome.APPLIED else EditOutcome.UNCONFIRMED, undo?.takeIf { current() })
    }

    fun undo(record: UndoRecord): EditOutcome {
        if (sensitive || !current()) return EditOutcome.CHANGED
        val w = if (record.isFullFieldClear) border.blank() else border.extracted()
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
