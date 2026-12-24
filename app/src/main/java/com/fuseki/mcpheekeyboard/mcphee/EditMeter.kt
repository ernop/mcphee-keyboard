package com.fuseki.mcpheekeyboard.mcphee

import android.view.KeyEvent
import com.fuseki.mcpheekeyboard.telemetry.TextChange

/** Whether the character shows: apps add and trim blanks and zero-width marks by themselves. */
internal fun Char.isVisible(): Boolean = !isWhitespace() && category != CharCategory.FORMAT

internal fun CharSequence.visibleCount(): Long = count { it.isVisible() }.toLong()

/**
 * How much the keyboard's own calls can have changed the field, so that a change of its text can be
 * told from one the app made. The amounts are upper bounds: an editor may refuse a call or apply a
 * part of it. Fed on the main thread, like the calls it counts ([MeteredInputConnection]); [mark]
 * may be read on any.
 */
internal class EditMeter {

    /**
     * Running totals: calls that can change text, the most visible characters they put in, the most
     * characters they took out. [sure] is the least they put in, provided the app took every call.
     */
    data class Mark(
        val edits: Long = 0L,
        val inserted: Long = 0L,
        val removed: Long = 0L,
        val sure: Long = inserted,
    ) {
        operator fun minus(earlier: Mark) =
            Mark(edits - earlier.edits, inserted - earlier.inserted, removed - earlier.removed, sure - earlier.sure)

        operator fun plus(other: Mark) =
            Mark(edits + other.edits, inserted + other.inserted, removed + other.removed, sure + other.sure)
    }

    @Volatile
    var mark = Mark()
        private set

    /** The word being composed: every write sends it again as a whole. */
    private var composing = ""

    /** The app's last report shows no span for [composing]: it dropped the word, or reports from before that write. */
    private var spanInDoubt = false

    /** Characters the next write replaces besides [composing]: the selection. */
    private var selected = 0L

    /** Another field, or the same one begun anew: what was composed before is not replaced in it. */
    fun onInputStart(selectionStart: Int, selectionEnd: Int) {
        onComposingFinished()
        onSelection(selectionStart, selectionEnd)
    }

    fun onReport(selectionStart: Int, selectionEnd: Int, composingStart: Int) {
        spanInDoubt = composingStart < 0
        onSelection(selectionStart, selectionEnd)
    }

    fun onSelection(start: Int, end: Int) {
        selected = Math.abs(end.toLong() - start)
    }

    fun onEverythingSelected() {
        selected = ANY_AMOUNT
    }

    fun onCompose(text: CharSequence?) = write(text, stillComposing = true)

    fun onCommit(text: CharSequence?) = write(text, stillComposing = false)

    fun onComposingFinished() {
        composing = ""
        spanInDoubt = false
    }

    /** Text already in the field is composed from now on, so the next write replaces it. */
    fun onComposingRegion(start: Int, end: Int) {
        composing = ""
        onSelection(start, end)
    }

    fun onDelete(count: Long) = add(inserted = 0L, removed = count)

    fun onReplace(start: Int, end: Int, text: CharSequence?) {
        onSelection(start, end)
        composing = ""
        onCommit(text)
    }

    /** A picture given to the app. What it puts in for it only the app knows, but it takes out no more than the selection. */
    fun onPicture() {
        add(inserted = ANY_AMOUNT, removed = selected, sure = 0L)
        composing = ""
        selected = 0L
    }

    /** A change whose size only the app knows, such as its own paste. */
    fun onUnknownEdit() {
        add(inserted = ANY_AMOUNT, removed = ANY_AMOUNT, sure = 0L)
        composing = ""
        selected = 0L
    }

    fun onKey(code: Int) = when (code) {
        // A line break, or whatever the app does with it.
        KeyEvent.KEYCODE_ENTER -> add(inserted = 0L, removed = 0L)
        in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END -> Unit
        else -> onUnknownEdit()
    }

    private fun write(text: CharSequence?, stillComposing: Boolean) {
        val next = text?.toString().orEmpty()
        val change = TextChange.between(composing, next)
        val sure = change.inserted.visibleCount()
        // Without its span the word stays, and the write adds all of its text.
        val inserted = if (spanInDoubt) next.visibleCount() else sure
        add(inserted, removed = change.removed.length + selected, sure)
        composing = if (stillComposing) next else ""
        spanInDoubt = false
        selected = 0L
    }

    private fun add(inserted: Long, removed: Long, sure: Long = inserted) {
        mark += Mark(edits = 1L, inserted, removed, sure)
    }

    companion object {
        /** More than any text; sums of it stay far from overflow. */
        const val ANY_AMOUNT = 1L shl 40
    }
}
