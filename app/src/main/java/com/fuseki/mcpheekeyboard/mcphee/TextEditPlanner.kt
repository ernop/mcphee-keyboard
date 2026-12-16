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
        val isFullFieldClear: Boolean = false,
        val baseOffset: Int = 0,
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

    data class VerifiedClearSnapshot(
        val fullText: String,
        val restoreCaretStart: Int,
        val restoreCaretEnd: Int,
    )

    /**
     * Location-bound anchor for post-edit state (1-tap auto-correct revert, auto-inserted space)
     * so cursor jumps to another occurrence or unrelated separator invalidate immediately while
     * tolerating known async batch-edit echoes from WebView/Compose editors until [expectedCaret] settles.
     */
    data class PendingCaretAnchor(
        val expectedCaret: Int?,
        val allowedTransientCarets: Set<Int> = emptySet(),
        val expectedPrecedingText: String,
        val createdAtMs: Long,
        val echoGraceMs: Long,
        val maxLifetimeMs: Long? = null,
        val settled: Boolean = false,
    ) {
        fun isExpired(nowMs: Long): Boolean {
            val limit = maxLifetimeMs ?: return false
            val age = nowMs - createdAtMs
            return age < 0L || age > limit
        }

        fun onSelectionUpdate(newSelStart: Int, newSelEnd: Int, nowMs: Long): PendingCaretAnchor? {
            if (newSelStart != newSelEnd) return null
            if (isExpired(nowMs)) return null
            val expected = expectedCaret
            if (expected != null) {
                if (newSelStart == expected) {
                    return if (settled) this else copy(settled = true)
                }
                val age = nowMs - createdAtMs
                if (!settled && age in 0L..echoGraceMs && newSelStart in allowedTransientCarets) {
                    return this
                }
                return null
            }
            val age = nowMs - createdAtMs
            return if (age in 0L..echoGraceMs) this else null
        }

        fun verifyAtExecution(
            liveCaret: Int?,
            caretIsLiveFromEditor: Boolean,
            textBeforeCursor: String?,
            nowMs: Long,
        ): Boolean {
            if (isExpired(nowMs)) return false
            if (textBeforeCursor == null || !textBeforeCursor.endsWith(expectedPrecedingText)) return false
            val expected = expectedCaret ?: return true
            if (liveCaret == null) return false
            if (liveCaret == expected) return true
            if (!caretIsLiveFromEditor && !settled) {
                val age = nowMs - createdAtMs
                if (age in 0L..echoGraceMs && liveCaret in allowedTransientCarets) {
                    return true
                }
            }
            return false
        }
    }

    /**
     * Source-word, caret, prefix, and generation binding for currently displayed active-word
     * suggestions so tapping a stale chip after a host cursor move or text mutation fails closed
     * instead of overwriting an unrelated word.
     */
    data class ActiveSuggestionBinding(
        val sourceWord: String,
        val charsBeforeCursor: Int,
        val charsAfterCursor: Int,
        val caret: Int?,
        val expectedBeforeSuffix: String?,
        val generation: Long,
        val offeredWords: List<String>,
    ) {
        fun verifyForAcceptance(
            clickedGeneration: Long,
            currentGeneration: Long,
            liveWord: String,
            liveCharsBeforeCursor: Int,
            liveCharsAfterCursor: Int,
            liveBeforePrefix: String,
            liveCaret: Int?,
            liveHasSelection: Boolean,
            candidateWord: String? = null,
        ): Boolean {
            if (liveHasSelection) return false
            if (clickedGeneration != generation || currentGeneration != generation) return false
            if (liveWord != sourceWord) return false
            if (liveCharsBeforeCursor != charsBeforeCursor || liveCharsAfterCursor != charsAfterCursor) return false
            if (caret != null && liveCaret != null && liveCaret != caret) return false
            val prefixVerified = if (expectedBeforeSuffix != null) {
                if (expectedBeforeSuffix.isEmpty()) {
                    if (liveBeforePrefix.isNotEmpty()) return false
                } else if (!liveBeforePrefix.endsWith(expectedBeforeSuffix)) {
                    return false
                }
                true
            } else {
                false
            }
            val caretVerified = caret != null && liveCaret == caret
            if (!caretVerified && !prefixVerified) return false
            if (candidateWord != null && candidateWord !in offeredWords) return false
            return true
        }

        companion object {
            const val BEFORE_SUFFIX_MAX_CHARS = 16

            fun captureBeforeSuffix(beforeText: String, charsBeforeCursor: Int): String {
                val wordStart = (beforeText.length - charsBeforeCursor).coerceIn(0, beforeText.length)
                val suffixStart = (wordStart - BEFORE_SUFFIX_MAX_CHARS).coerceAtLeast(0)
                return beforeText.substring(suffixStart, wordStart)
            }
        }
    }

    /**
     * Suppresses immediate re-suggestion of a just-accepted word (e.g. before punctuation where
     * no trailing space is added) across both synchronous and asynchronous refresh paths, while
     * releasing automatically once the caret leaves that word or moves to another occurrence.
     */
    data class SuppressedReSuggest(
        val word: String,
        val expectedCaret: Int? = null,
    ) {
        fun shouldSuppress(liveWord: String, charsAfterCursor: Int, liveCaret: Int?): Boolean {
            if (charsAfterCursor != 0 || liveWord != word) return false
            if (expectedCaret != null && liveCaret != null && liveCaret != expectedCaret) return false
            return true
        }
    }

    /** Returns the substring at [start]..[end] only when in-bounds and aligned on UTF-16 boundaries. */
    fun sliceOrNull(text: String?, start: Int, end: Int): String? {
        if (text == null || start < 0 || end < start || end > text.length) return null
        if (!isValidUtf16Boundary(text, start) || !isValidUtf16Boundary(text, end)) return null
        return text.substring(start, end)
    }

    /**
     * Verifies an Android 12+ `SurroundingText` snapshot for full-field Clear so selected text is
     * preserved in Undo and truncated/offset snapshots fail closed instead of deleting unrecoverable text.
     */
    fun verifySurroundingClearSnapshot(
        text: String?,
        offset: Int,
        selectionStart: Int,
        selectionEnd: Int,
        maxSideChars: Int,
    ): VerifiedClearSnapshot? {
        if (text == null || offset != 0) return null
        if (selectionStart < 0 || selectionEnd < 0 || selectionStart > text.length || selectionEnd > text.length) {
            return null
        }
        val low = minOf(selectionStart, selectionEnd)
        val high = maxOf(selectionStart, selectionEnd)
        if (low > maxSideChars || (text.length - high) > maxSideChars) return null
        if (text.length > maxSideChars * 2) return null
        return VerifiedClearSnapshot(
            fullText = text,
            restoreCaretStart = selectionStart,
            restoreCaretEnd = selectionEnd,
        )
    }

    /**
     * Verifies a pre-API-31 `before`/`selected`/`after` snapshot for full-field Clear, preserving
     * selected text and failing closed when any piece is missing or exceeds [maxSideChars].
     */
    fun verifyLegacyClearSnapshot(
        before: String?,
        selected: String?,
        after: String?,
        hasSelection: Boolean,
        maxSideChars: Int,
    ): VerifiedClearSnapshot? {
        if (before == null || after == null) return null
        if (hasSelection && selected == null) return null
        if (before.length > maxSideChars || after.length > maxSideChars) return null
        val mid = selected.orEmpty()
        val full = before + mid + after
        if (full.length > maxSideChars * 2) return null
        return VerifiedClearSnapshot(
            fullText = full,
            restoreCaretStart = before.length,
            restoreCaretEnd = before.length + mid.length,
        )
    }

    /**
     * Returns false when [index] lands between a UTF-16 high/low surrogate pair so edits never split emoji.
     */
    fun isValidUtf16Boundary(text: String, index: Int): Boolean {
        if (index < 0 || index > text.length) return false
        if (index == 0 || index == text.length) return true
        return !(text[index - 1].isHighSurrogate() && text[index].isLowSurrogate())
    }

    /**
     * Verifies that [currentText] still holds [expectedOriginal] at [start]..[end] (on valid UTF-16
     * boundaries) before any edit. Returns null (fail-closed) when text has drifted since the snapshot.
     */
    fun planReplacement(
        currentText: String,
        caretStart: Int,
        caretEnd: Int,
        start: Int,
        end: Int,
        expectedOriginal: String,
        replacement: String,
        baseOffset: Int = 0,
    ): PlannedReplacement? {
        if (start < 0 || end < start || end > currentText.length) return null
        if (!isValidUtf16Boundary(currentText, start) || !isValidUtf16Boundary(currentText, end)) return null
        val slice = currentText.substring(start, end)
        if (slice != expectedOriginal) return null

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
                baseOffset = baseOffset,
            ),
        )
    }

    /**
     * Fail-closed planner for AI "Insert below": verifies the extracted window origin and original
     * captured source span still match [currentText] on valid UTF-16 boundaries before inserting.
     */
    fun planInsertBelow(
        currentText: String,
        currentBaseOffset: Int,
        caretStart: Int,
        caretEnd: Int,
        expectedBaseOffset: Int,
        expectedSourceStart: Int,
        expectedSourceEnd: Int,
        expectedSourceText: String,
        output: String,
    ): PlannedReplacement? {
        if (currentBaseOffset != expectedBaseOffset) return null
        if (expectedSourceStart < 0 || expectedSourceEnd < expectedSourceStart || expectedSourceEnd > currentText.length) {
            return null
        }
        if (!isValidUtf16Boundary(currentText, expectedSourceStart) || !isValidUtf16Boundary(currentText, expectedSourceEnd)) {
            return null
        }
        if (currentText.substring(expectedSourceStart, expectedSourceEnd) != expectedSourceText) {
            return null
        }
        val insertPos = expectedSourceEnd
        val prefix = when {
            insertPos == 0 -> ""
            currentText.substring(0, insertPos).endsWith("\n\n") -> ""
            currentText.substring(0, insertPos).endsWith("\n") -> "\n"
            else -> "\n\n"
        }
        return planReplacement(
            currentText = currentText,
            caretStart = caretStart,
            caretEnd = caretEnd,
            start = insertPos,
            end = insertPos,
            expectedOriginal = "",
            replacement = prefix + output,
            baseOffset = currentBaseOffset,
        )
    }

    private val INVISIBLE_PLACEHOLDER_CHARS = charArrayOf('\u200B', '\u200C', '\u200D', '\uFEFF', '\uFFFC')
    private val GMAIL_HELP_ME_WRITE_RE =
        Regex("^Help\\s+me\\s+write\\s*(?:Swipe\\s*[\\u2192\\u279e\\u2794>]?)?$", RegexOption.IGNORE_CASE)
    private val NO_AUTO_SPACE_AFTER =
        hashSetOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '\'', '"', '\u201d', '\u2019')
    private val AUTO_SPACE_RETRACT_PUNCT =
        hashSetOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '\'', '\u201d', '\u2019')
    private val IMMEDIATE_SYMBOL_RETURN_CHARS =
        hashSetOf('\'', '"', '(', '/', '@')

    /**
     * Detects host-injected ghost placeholder text inside editable buffers when the field is actually
     * empty — e.g. Gmail's Gemini Compose prompt `"\u200bHelp me writeSwipe ➞"` or WebView ZWSP nodes.
     */
    fun isHostGhostPlaceholder(text: String, packageName: String? = null): Boolean {
        if (text.isEmpty()) return false
        val stripped = buildString(text.length) {
            for (ch in text) {
                if (ch !in INVISIBLE_PLACEHOLDER_CHARS) append(ch)
            }
        }.trim()
        if (stripped.isEmpty()) {
            // Only invisible markers (ZWSP/BOM/ImageSpan replacement) with zero visible text.
            return text.any { it in INVISIBLE_PLACEHOLDER_CHARS }
        }
        val isGmail = packageName != null && packageName.startsWith("com.google.android.gm")
        val hasZeroWidthPrefix = text[0] == '\u200B' || text[0] == '\uFEFF'
        if ((isGmail || hasZeroWidthPrefix) && GMAIL_HELP_ME_WRITE_RE.matches(stripped)) {
            return true
        }
        return false
    }

    /** Returns `""` when [rawText] is null, empty, or a known host ghost placeholder. */
    fun effectiveFieldText(rawText: String?, packageName: String? = null): String {
        if (rawText.isNullOrEmpty()) return ""
        return if (isHostGhostPlaceholder(rawText, packageName)) "" else rawText
    }

    /**
     * Returns true when accepting an autocomplete/next-word/merge chip should append a trailing space
     * based on [afterRemainder] immediately following the replaced span.
     */
    fun shouldAppendTrailingSpace(afterRemainder: String): Boolean =
        afterRemainder.isEmpty() ||
            (!afterRemainder[0].isWhitespace() && afterRemainder[0] !in NO_AUTO_SPACE_AFTER)

    /**
     * Punctuation characters that should retract a trailing space auto-inserted by suggestion accept.
     * Double quote `"` retracts only when closing an unbalanced quote in [textBeforeSpace] so opening
     * quotes (e.g. `he said "`) preserve their leading space.
     */
    fun shouldRetractAutoSpaceBefore(ch: Char, textBeforeSpace: String = ""): Boolean {
        if (ch in AUTO_SPACE_RETRACT_PUNCT) return true
        if (ch == '"') {
            var quoteCount = 0
            for (c in textBeforeSpace) {
                if (c == '"') quoteCount++
            }
            return quoteCount % 2 == 1
        }
        return false
    }

    /**
     * Returns true when committing [committedText] on `SYMBOLS_1` or `SYMBOLS_2` should return
     * automatically to `QWERTY`.
     * - Always returns on Space or Enter (captures `? + Space`, `2026 + Space`, `!! + Space`).
     * - Immediately returns on single-shot openers/in-word chars (`'`, `"`, `(`, `/`, `@`).
     * - Immediately returns on `-` only when not preceded by a digit (keeps ranges like `0-10` in symbols).
     */
    fun shouldAutoReturnFromSymbols(committedText: String, charBeforeCommit: Char?): Boolean {
        if (committedText == " " || committedText == "\n") return true
        if (committedText.length != 1) return false
        val ch = committedText[0]
        if (ch in IMMEDIATE_SYMBOL_RETURN_CHARS) return true
        if (ch == '-') return charBeforeCommit == null || !charBeforeCommit.isDigit()
        return false
    }

    /**
     * Compact 2-char capitalize chip label (`↑B` for `bartleby`) for unrecognized lowercase words,
     * avoiding repeating the entire word on the suggestion strip.
     */
    fun capitalizeChipLabel(word: String): String? {
        if (word.length < 2) return null
        val first = word[0]
        if (!first.isLowerCase() || !first.isLetter()) return null
        if (!word.all { it.isLetter() || it == '\'' || it == '\u2019' }) return null
        return "\u2191${first.uppercaseChar()}"
    }

    /**
     * Plans a revert of [undoRecord] only if [currentText] matches the exact snapshot produced by
     * the edit (fail-closed so concurrent user edits are never overwritten).
     *
     * For full-field clears (`Clear` / `Cut`), tolerates host-injected empty placeholders such as
     * Gmail's `"\u200bHelp me writeSwipe ➞"` or a WebView's lone `"\n"`.
     */
    fun planUndo(
        currentText: String,
        undoRecord: UndoRecord,
        packageName: String? = null,
        currentBaseOffset: Int = 0,
    ): PlannedReplacement? {
        if (currentBaseOffset != undoRecord.baseOffset) return null
        if (currentText == undoRecord.expectedAfterText) {
            if (undoRecord.afterStart < 0 || undoRecord.afterEnd > currentText.length) return null
            if (
                !isValidUtf16Boundary(currentText, undoRecord.afterStart) ||
                !isValidUtf16Boundary(currentText, undoRecord.afterEnd)
            ) {
                return null
            }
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
        if (undoRecord.isFullFieldClear && effectiveFieldText(currentText, packageName).isBlank()) {
            val reverted = undoRecord.beforeSlice
            return PlannedReplacement(
                selectStart = 0,
                selectEnd = currentText.length,
                replacement = reverted,
                newText = reverted,
                newCaretStart = undoRecord.restoreCaretStart.coerceIn(0, reverted.length),
                newCaretEnd = undoRecord.restoreCaretEnd.coerceIn(0, reverted.length),
                undoRecord = undoRecord,
            )
        }
        return null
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
