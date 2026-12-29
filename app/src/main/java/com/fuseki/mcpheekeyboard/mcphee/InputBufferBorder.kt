package com.fuseki.mcpheekeyboard.mcphee

import android.os.Build
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** A window is never presumed to be the entire field, even when it starts at zero. */
internal data class EditorWindow(val text: String, val offset: Int, val start: Int, val end: Int) {
    val low get() = minOf(start, end)
    val high get() = maxOf(start, end)
    val valid get() = offset >= 0 && offset <= Int.MAX_VALUE - text.length &&
        TextEditPlanner.isValidUtf16Boundary(text, low) && TextEditPlanner.isValidUtf16Boundary(text, high)
    val selected get() = text.substring(low, high)
    val allSelected get() = offset == 0 && low == 0 && high == text.length && high > 0

    fun matchesRange(a: Int, b: Int) =
        offset + low == minOf(a, b) && offset + high == maxOf(a, b)
}

/** One request, scoped to a single editor. A conflicting selection event invalidates it. */
internal class SelectAllObservation {
    private var end: Int? = null
    var conflicted = false
        private set

    fun observe(start: Int, finish: Int) {
        val high = maxOf(start, finish)
        if (minOf(start, finish) != 0 || high <= 0 || (end != null && high != end)) conflicted = true
        end = high
    }

    fun confirms(window: EditorWindow, selected: String?): Boolean =
        !conflicted && window.valid && window.allSelected && selected == window.text && (end == null || end == window.text.length)
}

/**
 * The selections moves and replacements of the keyboard's own will report, oldest first, each added
 * once its call succeeded, so their echoes are known as its own. Where an echo could belong to more
 * than one move, none of those moves is left to claim a later selection.
 */
internal class OwnSelections {
    private val pending = ArrayDeque<Pair<Int, Int>>()

    /** A move of the keyboard's own left the selection at [start]..[end]; [current] is the editor's last report. */
    fun expect(start: Int, end: Int, current: Pair<Int, Int>) {
        val selection = start to end
        when (selection) {
            // Back where the editor last reported: it may report none of the moves, so none stays pending.
            current -> pending.clear()
            // Already there after the moves before it: the editor reports nothing for it.
            pending.lastOrNull() -> Unit
            else -> pending.addLast(selection)
        }
    }

    /**
     * Whether a selection change is the echo of a pending move: the editor may report several moves at
     * once, so those before it go too, up to the last move to that selection. Any other change leaves
     * none pending, since the field is no longer where those moves put it.
     */
    fun consume(start: Int, end: Int): Boolean {
        val i = pending.lastIndexOf(start to end)
        if (i < 0) {
            pending.clear()
            return false
        }
        repeat(i + 1) { pending.removeFirst() }
        return true
    }

    fun clear() = pending.clear()
}

/**
 * The carets the keyboard's own keystrokes will report, oldest first, while it knows the field. As
 * with [OwnSelections], an echo that could belong to more than one keystroke proves none of them its
 * own, so a later move of someone else's to that place is not taken for an echo; those carets may
 * still be reported, though, so they stay among the carets in flight.
 */
internal class KeystrokeEchoes {
    /** Carets whose report would prove a keystroke's echo. */
    private val proving = ArrayDeque<Int>()

    /** Every caret a keystroke set that the editor has not reported yet. */
    private val inFlight = ArrayDeque<Int>()

    /** So many of [inFlight], from the oldest on, are of keystrokes that a read has shown in the field. */
    private var seen = 0

    /** No keystroke's caret is still to be reported. */
    val isEmpty get() = inFlight.isEmpty()

    /** Every keystroke is known to stand in the field: the editor reported it, or a read showed it. */
    val areDone get() = seen == inFlight.size

    /** The field was read and shows what the keystrokes so far did. Their carets may still be reported. */
    fun onSeen() {
        seen = inFlight.size
    }

    /** The carets still to be reported, which a callback may show before or after an edit. */
    fun carets(): Set<Int> = inFlight.toSet()

    /** A keystroke put the caret at [caret]; [reported] is the editor's last collapsed caret, if any. */
    fun expect(caret: Int, reported: Int?) {
        inFlight.addLast(caret)
        // Back where the editor last reported: it may report none of these keystrokes, so none proves an echo.
        if (caret == reported) proving.clear() else proving.addLast(caret)
    }

    /**
     * Whether [caret] is the echo of a pending keystroke: the editor may report several at once, so
     * those before it go too, up to the last keystroke that put the caret there.
     */
    fun consume(caret: Int): Boolean {
        val i = proving.lastIndexOf(caret)
        if (i < 0) return false
        repeat(i + 1) { proving.removeFirst() }
        val j = inFlight.lastIndexOf(caret)
        repeat(j + 1) { inFlight.removeFirst() }
        seen = maxOf(0, seen - (j + 1))
        return true
    }

    fun clear() {
        proving.clear()
        inFlight.clear()
        seen = 0
    }
}

/** Android host reads, including the distinction between an unavailable read and an empty field. */
internal class InputBufferBorder(
    private val ic: InputConnection,
    private val packageName: String?,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val surrounding: (Int, Int) -> EditorWindow? = { before, after ->
        if (Build.VERSION.SDK_INT >= 31) {
            ic.getSurroundingText(before, after, 0)?.let {
                EditorWindow(it.text.toString(), it.offset, it.selectionStart, it.selectionEnd)
            }
        } else null
    },
) {
    companion object {
        // Android Binder-safe surrounding-text read bound for hosts that omit getExtractedText (e.g. WebViews).
        const val SNAPSHOT_SURROUNDING_CHARS = 65_536

        fun scrub(raw: String?, packageName: String?): String =
            TextEditPlanner.effectiveFieldText(raw, packageName)
    }

    fun extracted(): EditorWindow? {
        val e = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = e.text?.toString() ?: return null
        return EditorWindow(text, e.startOffset, e.selectionStart, e.selectionEnd).takeIf { it.valid }
    }

    /**
     * Reads the current field text for an undo waypoint without altering selection. Uses
     * `getExtractedText` where available, and on API 31+ reads a single untruncated
     * `getSurroundingText` window when the host omits `getExtractedText` (e.g. Gecko/Chromium).
     */
    fun snapshot(surroundingMaxChars: Int = SNAPSHOT_SURROUNDING_CHARS): EditorWindow? {
        extracted()?.let { return it }
        if (sdk >= 31) {
            val w = surrounding(surroundingMaxChars, surroundingMaxChars)?.takeIf { it.valid } ?: return null
            val beforeTruncated = w.low >= surroundingMaxChars
            val afterTruncated = (w.text.length - w.high) >= surroundingMaxChars
            if (w.offset == 0 && !beforeTruncated && !afterTruncated) return w
        }
        return null
    }

    // The selection must end at the text's end, so the probe past the end asks for exactly one
    // character: a host that caps long reads can return the same prefix to every long request.
    fun complete(candidate: EditorWindow? = extracted()): EditorWindow? =
        candidate?.takeIf { it.high == it.text.length && nothingBeyond(it) }

    // Request one character beyond BOTH candidate edges. A prefix with startOffset=0 fails here.
    private fun nothingBeyond(w: EditorWindow): Boolean {
        if (w.offset != 0 || !w.valid || w.text.length == Int.MAX_VALUE) return false
        val before = w.low + 1
        val after = w.text.length - w.high + 1
        if (sdk >= 31) {
            val live = surrounding(before, after) ?: return false
            return live.offset == 0 && live.text == w.text && live.matchesRange(w.start, w.end)
        }
        return ic.getTextBeforeCursor(before, 0)?.toString() == w.text.substring(0, w.low) &&
            ic.getTextAfterCursor(after, 0)?.toString() == w.text.substring(w.high) &&
            ic.getSelectedText(0)?.toString().orEmpty() == w.selected
    }

    fun neighbors(): EditorWindow? =
        if (sdk >= 31) surrounding(1, 1)?.takeIf { it.valid } else extracted()

    fun selection(): EditorWindow? {
        val w = neighbors() ?: return null
        if (w.low == w.high) return null
        if (ic.getSelectedText(0)?.toString() != w.selected) return null
        return w
    }

    /**
     * A blank field as Clear can leave it. After the caret only what the host keeps there itself may
     * follow, a last newline or its placeholder ([scrub]); both are too short for a capped read.
     */
    fun cleared(): EditorWindow? {
        val w = extracted() ?: (if (sdk >= 31) surrounding(1, 1) else null) ?: return null
        val left = scrub(w.text, packageName)
        return w.takeIf { left.isBlank() && it.high >= left.removeSuffix("\n").length && nothingBeyond(it) }
    }

    /** A [complete] field holding nothing but whitespace. */
    fun blank(): EditorWindow? = cleared()?.takeIf { it.high == it.text.length }

    /** The ordered read following Select All is also a completion signal for already selected text. */
    fun selectedField(observed: SelectAllObservation, selected: String?): EditorWindow? {
        val w = if (sdk >= 31) surrounding(1, 1) else complete()
        if (w == null || !observed.confirms(w, selected)) return null
        return w
    }

    fun replace(start: Int, end: Int, text: String): Boolean {
        if (sdk >= 34) return ic.replaceText(start, end, text, 1, null)
        ic.beginBatchEdit()
        try {
            return ic.finishComposingText() && ic.setSelection(start, end) && ic.commitText(text, 1)
        } finally {
            ic.endBatchEdit()
        }
    }
}
