package com.fuseki.mcpheekeyboard.mcphee

/** Pure-Kotlin text edit verification, undo, occurrence cycling, and shift state machine. */
object TextEditPlanner {

    data class UndoRecord(
        val expectedAfterText: String,
        val beforeSlice: String,
        val afterStart: Int,
        val afterEnd: Int,
        val restoreCaretStart: Int,
        val restoreCaretEnd: Int,
    )

    data class PlannedReplacement(
        val selectStart: Int,
        val selectEnd: Int,
        val replacement: String,
        val newText: String,
        val newCaretStart: Int,
        val newCaretEnd: Int,
        val undoRecord: UndoRecord,
    )

    data class CursorWordContext(
        val word: String,
        val charsBefore: Int,
        val charsAfter: Int,
    ) {
        val isInsideWord: Boolean get() = charsBefore > 0 && charsAfter > 0
        val isAtWordStart: Boolean get() = charsBefore == 0 && charsAfter > 0
        val isAtWordEnd: Boolean get() = charsBefore > 0 && charsAfter == 0
    }

    /**
     * Identifies the word under or immediately adjacent to the cursor and returns the exact
     * UTF-16 code-unit counts [charsBefore] and [charsAfter] relative to the caret.
     */
    fun findCursorWord(beforeCursor: String, afterCursor: String): CursorWordContext? {
        var left = beforeCursor.length
        while (left > 0) {
            val c = beforeCursor[left - 1]
            if (isWordCoreChar(c) || isWordConnectorChar(c)) {
                left--
            } else {
                break
            }
        }
        var right = 0
        while (right < afterCursor.length) {
            val c = afterCursor[right]
            if (isWordCoreChar(c) || isWordConnectorChar(c)) {
                right++
            } else {
                break
            }
        }
        val beforePart = beforeCursor.substring(left)
        val afterPart = afterCursor.substring(0, right)
        val combined = beforePart + afterPart
        val caret = beforePart.length

        var trimStart = 0
        while (trimStart < combined.length && isWordConnectorChar(combined[trimStart])) {
            trimStart++
        }
        var trimEnd = combined.length
        while (trimEnd > trimStart && isWordConnectorChar(combined[trimEnd - 1])) {
            trimEnd--
        }
        if (trimStart >= trimEnd) return null
        if (caret !in trimStart..trimEnd) return null

        val word = combined.substring(trimStart, trimEnd)
        if (word.none { isWordCoreChar(it) }) return null
        return CursorWordContext(
            word = word,
            charsBefore = caret - trimStart,
            charsAfter = trimEnd - caret,
        )
    }

    private fun isWordCoreChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

    private fun isWordConnectorChar(ch: Char): Boolean = ch == '\'' || ch == '\u2019' || ch == '-'

    /**
     * Verifies that [currentText] still holds [expectedOriginal] at [start]..[end] before any edit.
     * Returns null (fail-closed) when text has drifted since the async McPhee snapshot.
     */
    fun planReplacement(
        currentText: String,
        caretStart: Int,
        caretEnd: Int,
        start: Int,
        end: Int,
        expectedOriginal: String?,
        replacement: String,
    ): PlannedReplacement? {
        if (start < 0 || end < start || end > currentText.length) return null
        val slice = currentText.substring(start, end)
        if (expectedOriginal != null && slice != expectedOriginal) return null

        val newText = buildString(currentText.length - (end - start) + replacement.length) {
            append(currentText, 0, start)
            append(replacement)
            append(currentText, end, currentText.length)
        }
        val delta = replacement.length - (end - start)
        val afterEnd = start + replacement.length
        val (newStart, newEnd) = adjustSelection(caretStart, caretEnd, start, end, delta, afterEnd)

        return PlannedReplacement(
            selectStart = start,
            selectEnd = end,
            replacement = replacement,
            newText = newText,
            newCaretStart = newStart.coerceIn(0, newText.length),
            newCaretEnd = newEnd.coerceIn(0, newText.length),
            undoRecord = UndoRecord(
                expectedAfterText = newText,
                beforeSlice = slice,
                afterStart = start,
                afterEnd = afterEnd,
                restoreCaretStart = caretStart.coerceIn(0, currentText.length),
                restoreCaretEnd = caretEnd.coerceIn(0, currentText.length),
            ),
        )
    }

    /**
     * Plans a revert of [undoRecord] only if [currentText] matches the exact snapshot produced by
     * the edit (fail-closed so concurrent user edits are never overwritten).
     */
    fun planUndo(currentText: String, undoRecord: UndoRecord): PlannedReplacement? {
        if (currentText != undoRecord.expectedAfterText) return null
        if (undoRecord.afterStart < 0 || undoRecord.afterEnd > currentText.length) return null
        val revertedText = buildString {
            append(currentText, 0, undoRecord.afterStart)
            append(undoRecord.beforeSlice)
            append(currentText, undoRecord.afterEnd, currentText.length)
        }
        return PlannedReplacement(
            selectStart = undoRecord.afterStart,
            selectEnd = undoRecord.afterEnd,
            replacement = undoRecord.beforeSlice,
            newText = revertedText,
            newCaretStart = undoRecord.restoreCaretStart.coerceIn(0, revertedText.length),
            newCaretEnd = undoRecord.restoreCaretEnd.coerceIn(0, revertedText.length),
            undoRecord = undoRecord,
        )
    }

    /** Cycles through [occurrences] based on which occurrence is currently selected, if any. */
    fun nextOccurrenceIndex(
        occurrences: List<McPheeSpan>,
        currentSelStart: Int,
        currentSelEnd: Int,
    ): Int {
        if (occurrences.isEmpty()) return -1
        val selMin = minOf(currentSelStart, currentSelEnd)
        val selMax = maxOf(currentSelStart, currentSelEnd)
        val activeIndex = occurrences.indexOfFirst { span ->
            selMin == span.start && selMax == span.end
        }
        if (activeIndex >= 0) {
            return (activeIndex + 1) % occurrences.size
        }
        return 0
    }

    private fun adjustSelection(
        caretStart: Int,
        caretEnd: Int,
        editStart: Int,
        editEnd: Int,
        delta: Int,
        afterEnd: Int,
    ): Pair<Int, Int> {
        val lo = minOf(caretStart, caretEnd)
        val hi = maxOf(caretStart, caretEnd)
        return when {
            hi <= editStart -> lo to hi
            lo >= editEnd -> (lo + delta) to (hi + delta)
            else -> afterEnd to afterEnd
        }
    }
}

enum class ShiftMode {
    OFF,
    SHIFTED,
    CAPS_LOCK,
}

/** Explicit shift / caps-lock state machine with double-tap window and deterministic unshift. */
class ShiftStateMachine(
    private val doubleTapWindowMs: Long = 350L,
) {
    var mode: ShiftMode = ShiftMode.OFF
        private set

    private var lastShiftTapMs: Long = Long.MIN_VALUE

    val isUpperCase: Boolean
        get() = mode != ShiftMode.OFF

    fun onShiftTap(nowMs: Long): ShiftMode {
        val withinDoubleTap = lastShiftTapMs != Long.MIN_VALUE && (nowMs - lastShiftTapMs) in 0..doubleTapWindowMs
        mode = when (mode) {
            ShiftMode.OFF -> {
                lastShiftTapMs = nowMs
                ShiftMode.SHIFTED
            }
            ShiftMode.SHIFTED -> {
                if (withinDoubleTap) {
                    lastShiftTapMs = Long.MIN_VALUE
                    ShiftMode.CAPS_LOCK
                } else {
                    lastShiftTapMs = nowMs
                    ShiftMode.OFF
                }
            }
            ShiftMode.CAPS_LOCK -> {
                lastShiftTapMs = Long.MIN_VALUE
                ShiftMode.OFF
            }
        }
        return mode
    }

    fun onCharacterCommitted(): ShiftMode {
        if (mode == ShiftMode.SHIFTED) {
            mode = ShiftMode.OFF
        }
        return mode
    }

    fun applyAutoShift(shouldShift: Boolean): ShiftMode {
        if (mode == ShiftMode.CAPS_LOCK) return mode
        mode = if (shouldShift) ShiftMode.SHIFTED else ShiftMode.OFF
        return mode
    }

    fun reset() {
        mode = ShiftMode.OFF
        lastShiftTapMs = Long.MIN_VALUE
    }
}
