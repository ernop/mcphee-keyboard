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
        /**
         * The new caret is where `commitText(replacement, 1)` over the selected range leaves it, so
         * no separate cursor move follows; a voice insert's cursor then shows whether the words arrived.
         */
        val caretFromCommit: Boolean,
    ) {
        /** The text the edit was planned on. */
        val oldText: String
            get() = newText.replaceRange(undoRecord.afterStart, undoRecord.afterEnd, undoRecord.beforeSlice)
    }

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

    const val VOICE_BEFORE_CAPTURE_CHARS = 64
    const val VOICE_AFTER_CAPTURE_CHARS = 16

    enum class VoiceTargetSource {
        EXTRACTED,
        SURROUNDING,
    }

    /**
     * Complete, atomic editor snapshot for fail-closed voice dictation anchoring and commit
     * verification. Requires valid in-bounds selection coordinates and non-null surrounding text
     * so voice insertion never proceeds on partial evidence or ambiguous null selection reads.
     */
    data class VoiceTargetSnapshot(
        val source: VoiceTargetSource,
        val selStart: Int,
        val selEnd: Int,
        val beforeSnippet: String,
        val beforeComplete: Boolean,
        val afterSnippet: String,
        val afterComplete: Boolean,
        val selectedText: String,
        val fullText: String? = null,
        val baseOffset: Int = 0,
        val localSelStart: Int = 0,
        val localSelEnd: Int = 0,
    ) {
        val hasSelection: Boolean get() = selStart != selEnd
    }

    sealed class VoiceTargetVerification {
        data object Verified : VoiceTargetVerification()
        data class Rejected(val reason: String, val userMessage: String) : VoiceTargetVerification()
    }

    fun buildVoiceTargetFromExtracted(
        text: String?,
        startOffset: Int,
        selectionStart: Int,
        selectionEnd: Int,
        isPartialWindow: Boolean = false,
        beforeChars: Int = VOICE_BEFORE_CAPTURE_CHARS,
    ): VoiceTargetSnapshot? {
        if (text == null || startOffset < 0 || selectionStart < 0 || selectionEnd < 0) return null
        if (selectionStart > text.length || selectionEnd > text.length) return null
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        if (!isValidUtf16Boundary(text, lo) || !isValidUtf16Boundary(text, hi)) return null
        val beforeStart = (lo - beforeChars).coerceAtLeast(0)
        val afterEnd = (hi + VOICE_AFTER_CAPTURE_CHARS).coerceAtMost(text.length)
        return VoiceTargetSnapshot(
            source = VoiceTargetSource.EXTRACTED,
            selStart = startOffset + lo,
            selEnd = startOffset + hi,
            beforeSnippet = text.substring(beforeStart, lo),
            beforeComplete = !isPartialWindow && startOffset == 0 && lo <= beforeChars,
            afterSnippet = text.substring(hi, afterEnd),
            afterComplete = !isPartialWindow && (text.length - hi) < VOICE_AFTER_CAPTURE_CHARS,
            selectedText = text.substring(lo, hi),
            fullText = text,
            baseOffset = startOffset,
            localSelStart = lo,
            localSelEnd = hi,
        )
    }

    fun buildVoiceTargetFromSurrounding(
        text: String?,
        offset: Int,
        selectionStart: Int,
        selectionEnd: Int,
        beforeChars: Int = VOICE_BEFORE_CAPTURE_CHARS,
    ): VoiceTargetSnapshot? {
        if (text == null || offset < 0 || selectionStart < 0 || selectionEnd < 0) return null
        if (selectionStart > text.length || selectionEnd > text.length) return null
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        if (!isValidUtf16Boundary(text, lo) || !isValidUtf16Boundary(text, hi)) return null
        val beforeStart = (lo - beforeChars).coerceAtLeast(0)
        val afterEnd = (hi + VOICE_AFTER_CAPTURE_CHARS).coerceAtMost(text.length)
        return VoiceTargetSnapshot(
            source = VoiceTargetSource.SURROUNDING,
            selStart = offset + lo,
            selEnd = offset + hi,
            beforeSnippet = text.substring(beforeStart, lo),
            beforeComplete = offset == 0 && lo <= beforeChars,
            afterSnippet = text.substring(hi, afterEnd),
            // A short SurroundingText window can still be host-truncated; treat only an empty tail
            // (after cursor == EOF for a full capture) or full ExtractedText as strictly complete.
            afterComplete = false,
            selectedText = text.substring(lo, hi),
        )
    }

    fun verifyVoiceStartTarget(start: VoiceTargetSnapshot?): VoiceTargetVerification {
        if (start == null) {
            return VoiceTargetVerification.Rejected(
                reason = "unverified_target",
                userMessage = "Voice edit unavailable in this field",
            )
        }
        if (start.selStart > 0 && start.beforeSnippet.isEmpty()) {
            return VoiceTargetVerification.Rejected(
                reason = "missing_before_context",
                userMessage = "Voice edit unavailable in this field",
            )
        }
        if (start.hasSelection && start.source != VoiceTargetSource.EXTRACTED) {
            return VoiceTargetVerification.Rejected(
                reason = "selection_without_extracted",
                userMessage = "Clear selection before voice input",
            )
        }
        return VoiceTargetVerification.Verified
    }

    fun verifyVoiceCommitTarget(
        anchor: VoiceTargetSnapshot?,
        live: VoiceTargetSnapshot?,
    ): VoiceTargetVerification {
        if (anchor == null) {
            return VoiceTargetVerification.Rejected(
                reason = "missing_anchor",
                userMessage = "Voice not inserted: target unverified",
            )
        }
        if (live == null) {
            return VoiceTargetVerification.Rejected(
                reason = "unverified_target",
                userMessage = "Voice not inserted: target unverified",
            )
        }
        if (live.selStart != anchor.selStart || live.selEnd != anchor.selEnd) {
            return VoiceTargetVerification.Rejected(
                reason = "cursor_moved",
                userMessage = "Voice not inserted: cursor moved",
            )
        }
        if (live.hasSelection != anchor.hasSelection || live.selectedText != anchor.selectedText) {
            return VoiceTargetVerification.Rejected(
                reason = "selection_changed",
                userMessage = "Voice not inserted: selection changed",
            )
        }
        if (live.hasSelection && live.source != VoiceTargetSource.EXTRACTED) {
            return VoiceTargetVerification.Rejected(
                reason = "selection_without_extracted",
                userMessage = "Voice edit failed; try again",
            )
        }
        if (!voiceBeforeMatches(anchor, live)) {
            return VoiceTargetVerification.Rejected(
                reason = "unverified_live_before",
                userMessage = "Voice not inserted: target changed",
            )
        }
        if (!voiceAfterMatches(anchor, live)) {
            return VoiceTargetVerification.Rejected(
                reason = "unverified_live_after",
                userMessage = "Voice not inserted: target changed",
            )
        }
        return VoiceTargetVerification.Verified
    }

    /**
     * What a field read after a voice insert shows. Only [INSERTED] is proof; the others keep the
     * draft marked as possibly inserted, since no read of a window can show the whole field.
     */
    enum class VoiceInsertReadback {
        /** The words are in the field where they were sent, as sent. */
        INSERTED,

        /** The extracted window and selection read exactly as before (most likely ignored). */
        WINDOW_UNCHANGED,

        /** Anything else: the words may be in the field, whole, partly or rewritten. */
        UNCONFIRMED,
    }

    /** Whether [read] shows the field from [insertionPoint] up to its cursor, as a read judging an insert there must. */
    fun voiceReadReachesBack(read: VoiceTargetSnapshot, insertionPoint: Int): Boolean {
        val shownBefore = read.fullText?.substring(0, read.localSelStart) ?: read.beforeSnippet
        return read.selStart - shownBefore.length <= insertionPoint
    }

    /**
     * Judges an insert of [inserted] at [pre] from one read of the field afterwards, [post], which
     * must reach back over the words ([voiceReadReachesBack]). One
     * read leaves no gap in which the field could change between what is checked before the cursor
     * and what is checked after it.
     *
     * Both paths leave the cursor where `commitText` put it: the extracted-text path selects [pre]'s
     * selection first and sets no cursor afterwards ([PlannedReplacement.caretFromCommit]), and the
     * other path calls `commitText` alone. `commitText` moves the cursor only by inserting, so a
     * collapsed cursor moved over exactly the words, with the text before and after them as [pre]
     * read it, shows the insert. An editor may still move the cursor and keep the text, so where [pre]
     * saw text at the insertion point, the field must also read differently from an unchanged one
     * there: over repeated words (`hello hello hello`) a moved cursor and new words read the same,
     * and the draft is kept. A field read showing an extracted window and selection exactly as
     * before is WINDOW_UNCHANGED.
     */
    fun classifyVoiceInsert(
        pre: VoiceTargetSnapshot,
        inserted: String,
        post: VoiceTargetSnapshot?,
    ): VoiceInsertReadback {
        require(inserted.isNotEmpty()) { "empty voice insert" }
        if (post == null) return VoiceInsertReadback.UNCONFIRMED
        val expectedCaret = pre.selStart + inserted.length
        if (post.selStart != expectedCaret || post.selEnd != expectedCaret) {
            val untouched = pre.fullText != null && post.fullText == pre.fullText && post.baseOffset == pre.baseOffset &&
                post.selStart == pre.selStart && post.selEnd == pre.selEnd
            return if (untouched) VoiceInsertReadback.WINDOW_UNCHANGED else VoiceInsertReadback.UNCONFIRMED
        }
        // Each read as far as it reaches: an extracted window past its snippets, else the snippets.
        val heldBefore = pre.fullText?.substring(0, pre.localSelStart) ?: pre.beforeSnippet
        val heldAfter = pre.fullText?.substring(pre.localSelEnd) ?: pre.afterSnippet
        val shownBefore = post.fullText?.substring(0, post.localSelStart) ?: post.beforeSnippet
        val shownAfter = post.fullText?.substring(post.localSelEnd) ?: post.afterSnippet
        if (!shownBefore.endsWith(inserted)) return VoiceInsertReadback.UNCONFIRMED
        val prefix = shownBefore.substring(0, shownBefore.length - inserted.length)
        val shared = minOf(prefix.length, heldBefore.length)
        val beforeIntact = prefix.length <= pre.selStart &&
            prefix.regionMatches(prefix.length - shared, heldBefore, heldBefore.length - shared, shared)
        // From the insertion point on, over what both reads cover: the field must read as the insert
        // makes it, and an unchanged field must read differently within that same stretch, so text
        // only one read reaches neither confirms nor contradicts. A read that ends sooner proves
        // nothing, since an editor may return less. When [pre] saw nothing there, the cursor alone
        // decides: an editor whose read stopped at the cursor although text followed, and that then
        // moved the cursor by exactly the words' length without inserting them, would pass.
        val shownFrom = inserted + shownAfter
        val expectedFrom = inserted + heldAfter
        val unchangedFrom = pre.selectedText + heldAfter
        val checked = minOf(shownFrom.length, expectedFrom.length)
        val readsExpected = shownFrom.regionMatches(0, expectedFrom, 0, checked)
        val distinguishable = minOf(checked, unchangedFrom.length)
        val readsUnchanged = distinguishable > 0 && shownFrom.regionMatches(0, unchangedFrom, 0, distinguishable)
        return if (beforeIntact && readsExpected && voiceAfterMatches(pre, post) && !readsUnchanged) {
            VoiceInsertReadback.INSERTED
        } else {
            VoiceInsertReadback.UNCONFIRMED
        }
    }

    private fun voiceBeforeMatches(anchor: VoiceTargetSnapshot, live: VoiceTargetSnapshot): Boolean {
        if (anchor.selStart == 0) {
            return anchor.beforeSnippet.isEmpty() && live.beforeSnippet.isEmpty()
        }
        if (anchor.beforeSnippet.isEmpty() || live.beforeSnippet.isEmpty()) return false
        // Require the live snapshot to provide at least as much preceding context as the anchor
        // so a truncated live window (e.g. "o world" at offset 4) can never mask edits earlier in
        // the anchored prefix (e.g. "hello world" -> "xello world").
        if (live.beforeSnippet.length < anchor.beforeSnippet.length) return false
        if (anchor.beforeComplete && live.beforeComplete) {
            return anchor.beforeSnippet == live.beforeSnippet
        }
        return live.beforeSnippet.endsWith(anchor.beforeSnippet)
    }

    private fun voiceAfterMatches(anchor: VoiceTargetSnapshot, live: VoiceTargetSnapshot): Boolean {
        if (anchor.afterSnippet.isEmpty() || live.afterSnippet.isEmpty()) {
            return anchor.afterSnippet.isEmpty() && live.afterSnippet.isEmpty()
        }
        if (anchor.afterComplete && live.afterComplete) {
            return anchor.afterSnippet == live.afterSnippet
        }
        if (anchor.afterComplete) {
            // Anchor captured the full trailing text through EOF; any extra live trailing text means
            // the document grew after the cursor.
            return live.afterSnippet == anchor.afterSnippet
        }
        if (live.afterComplete) {
            // Live captured the full trailing text through EOF; anchor must not exceed it and must
            // match from the cursor forward.
            return anchor.afterSnippet.length <= live.afterSnippet.length &&
                live.afterSnippet.startsWith(anchor.afterSnippet)
        }
        val overlap = minOf(anchor.afterSnippet.length, live.afterSnippet.length)
        return overlap > 0 && anchor.afterSnippet.regionMatches(0, live.afterSnippet, 0, overlap)
    }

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
     * An undo record that puts back [beforeText] after an edit left [afterText] instead: the part
     * between the two reads' common prefix and suffix is swapped back, cut only at UTF-16
     * boundaries. Both texts must come from full reads with the same window base ([baseOffset]);
     * [planUndo] later applies it only while the field still reads exactly [afterText].
     *
     * @return null when the reads are identical (nothing to restore)
     */
    fun undoRecordRestoring(
        beforeText: String,
        afterText: String,
        restoreCaretStart: Int,
        restoreCaretEnd: Int,
        baseOffset: Int,
    ): UndoRecord? {
        if (beforeText == afterText) return null
        val shorter = minOf(beforeText.length, afterText.length)
        var prefix = 0
        while (prefix < shorter && beforeText[prefix] == afterText[prefix]) prefix++
        while (prefix > 0 && !(isValidUtf16Boundary(beforeText, prefix) && isValidUtf16Boundary(afterText, prefix))) prefix--
        var suffix = 0
        while (
            suffix < shorter - prefix &&
            beforeText[beforeText.length - 1 - suffix] == afterText[afterText.length - 1 - suffix]
        ) {
            suffix++
        }
        while (
            suffix > 0 &&
            !(isValidUtf16Boundary(beforeText, beforeText.length - suffix) &&
                isValidUtf16Boundary(afterText, afterText.length - suffix))
        ) {
            suffix--
        }
        return UndoRecord(
            expectedAfterText = afterText,
            beforeSlice = beforeText.substring(prefix, beforeText.length - suffix),
            afterStart = prefix,
            afterEnd = afterText.length - suffix,
            restoreCaretStart = restoreCaretStart.coerceIn(0, beforeText.length),
            restoreCaretEnd = restoreCaretEnd.coerceIn(0, beforeText.length),
            baseOffset = baseOffset,
        )
    }

    /**
     * UTF-16 length of the code point that ends [textBefore], for one `deleteSurroundingText` call
     * that removes exactly one code point without splitting a surrogate pair. Editors implement
     * `deleteSurroundingText` (UTF-16 units) more widely than its code-point form: Google Docs
     * reports success from the code-point form and keeps its text, and `BaseInputConnection`
     * answers that form from its own buffer, an empty stand-in for an editor that keeps its text
     * elsewhere.
     *
     * [textBefore] is a read of up to 2 units before the caret. Null when the read failed, or when
     * it ends with a low surrogate whose partner it does not show: one unit could split a pair, so
     * nothing may be deleted. An empty read (nothing before the caret) is one unit.
     */
    fun utf16LengthOfLastCodePoint(textBefore: CharSequence?): Int? {
        val n = textBefore?.length ?: return null
        if (n == 0 || !textBefore[n - 1].isLowSurrogate()) return 1
        if (n == 1) return null
        return if (textBefore[n - 2].isHighSurrogate()) 2 else 1
    }

    /** UTF-16 length of the code point that starts [textAfter]; see [utf16LengthOfLastCodePoint]. */
    fun utf16LengthOfFirstCodePoint(textAfter: CharSequence?): Int? {
        val n = textAfter?.length ?: return null
        if (n == 0 || !textAfter[0].isHighSurrogate()) return 1
        if (n == 1) return null
        return if (textAfter[1].isLowSurrogate()) 2 else 1
    }

    /**
     * Text known to precede a correction being reverted, for its [ReplacementExpectation]: what
     * [textBefore] (a read before the caret) shows in front of [deleted], cut from the front so the
     * read-back window (this text plus the longer of [deleted] and [restored]) asks for no more
     * than the editor returned. Null when nothing is left or the read does not end with [deleted].
     */
    fun revertPrecedingText(textBefore: String?, deleted: String, restored: String): String? {
        if (textBefore == null || !textBefore.endsWith(deleted)) return null
        val shown = textBefore.length - deleted.length
        val keep = textBefore.length - maxOf(deleted.length, restored.length)
        if (keep <= 0) return null
        return textBefore.substring(shown - keep, shown)
    }

    fun isValidUtf16Boundary(text: String, index: Int): Boolean {
        if (index < 0 || index > text.length) return false
        if (index == 0 || index == text.length) return true
        return !(text[index - 1].isHighSurrogate() && text[index].isLowSurrogate())
    }

    enum class SelectionPolicy {
        /** Adjust existing caret/selection relative to the edited range (background fixes, insert-below). */
        PRESERVE_ADJUSTED,
        /** A collapsed caret immediately after the inserted text, where `commitText` leaves it (voice). */
        AFTER_INSERTED,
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
        selectionPolicy: SelectionPolicy = SelectionPolicy.PRESERVE_ADJUSTED,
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
        val (newStart, newEnd) = adjustSelection(caretStart, caretEnd, start, end, delta, afterEnd, selectionPolicy)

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
            caretFromCommit = selectionPolicy == SelectionPolicy.AFTER_INSERTED,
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
    /**
     * What a delete-then-insert replacement observably did, from the editor's return values and a
     * read-back of the text before the caret. `true` from an InputConnection only means the
     * connection was alive, so [APPLIED] requires the read-back to show the inserted text.
     */
    enum class ReplacementOutcome(val code: String, val errorCode: String?) {
        APPLIED("applied", null),
        NO_OP("no_op", "READBACK_UNCHANGED"),
        /** A call of the edit returned false, and the field does not show the replacement. */
        EDITOR_REJECTED("editor_rejected", "IC_EDIT_FALSE"),
        UNREADABLE("unverified", "READBACK_UNAVAILABLE"),
        /** The read-back fits both the replaced and the unchanged text, so it proves neither. */
        AMBIGUOUS("unverified", "READBACK_AMBIGUOUS"),
        /** The read-back shows neither the replacement nor the original (a partial or foreign edit). */
        MISMATCH("unverified", "READBACK_MISMATCH"),
        ;

        /**
         * Applied, or accepted without proof either way. Never a proven no-op, a refusal, or a
         * visibly wrong result ([MISMATCH]): no acceptance effect may follow those.
         */
        val editorAccepted: Boolean get() = this == APPLIED || this == UNREADABLE || this == AMBIGUOUS
    }

    /**
     * What an edit around the caret is expected to leave behind. Text only inserted deletes
     * nothing, and text only deleted inserts nothing.
     *
     * @param precedingText text known to sit immediately before [deletedBefore], or null when
     *   unknown; then only a word boundary before the span is required
     * @param deletedAfter text deleted after the caret (the rest of a word the caret sat inside)
     * @param followingText text expected immediately after the caret once the edit lands; required
     *   when [deletedAfter] is non-empty, because that half of the edit must be checked too
     * @param followingIsFieldEnd true when [followingText] is everything after the caret in the field
     * @param caretBefore the editor's collapsed caret (absolute offset) before the edit, or null when
     *   unknown. With the caret read after the edit it shows whether the deletion landed where the
     *   text alone cannot, such as a span at the start of the field.
     * @param precedingIsFieldStart true when [precedingText] is everything before the span in the
     *   field. An insertion or deletion there can only be told by nothing else standing before it.
     */
    data class ReplacementExpectation(
        val precedingText: String?,
        val deletedBefore: String,
        val deletedAfter: String,
        val inserted: String,
        val followingText: String?,
        val followingIsFieldEnd: Boolean,
        val caretBefore: Int?,
        val precedingIsFieldStart: Boolean = false,
    ) {
        init {
            require(deletedAfter.isEmpty() || followingText != null) {
                "A replacement that deletes after the caret needs the expected following text"
            }
        }

        /** Characters before the caret the read-back needs. */
        val beforeWindow: Int get() = (precedingText?.length ?: 1) + maxOf(deletedBefore.length, inserted.length)

        /** Characters after the caret the read-back needs (0 when nothing after the caret was deleted). */
        val afterWindow: Int get() = if (deletedAfter.isEmpty()) 0 else followingText.orEmpty().length + deletedAfter.length

        companion object {
            /**
             * [inserted] in place of [deleted], which ends [textBefore], the text read before the
             * caret. A read that did not reach the field's start ([isFieldStart]) is cut from the
             * front so the read-back asks for no more than the editor returned.
             */
            fun atCaret(textBefore: String, isFieldStart: Boolean, deleted: String, inserted: String): ReplacementExpectation {
                require(textBefore.endsWith(deleted)) { "The text before the caret does not end with the deleted span" }
                val preceding = textBefore.dropLast(deleted.length)
                val room = (textBefore.length - maxOf(deleted.length, inserted.length)).coerceAtLeast(0)
                return ReplacementExpectation(
                    // Some editors return no half of a two-unit character, so the cut leaves none.
                    precedingText = if (isFieldStart) preceding else preceding.takeLast(room).trimStart { it.isLowSurrogate() },
                    deletedBefore = deleted,
                    deletedAfter = "",
                    inserted = inserted,
                    followingText = null,
                    followingIsFieldEnd = false,
                    caretBefore = null,
                    precedingIsFieldStart = isFieldStart,
                )
            }
        }
    }

    /** What one side of the caret shows after a replacement. */
    private enum class SideReadback { REPLACED, UNCHANGED, EITHER, NEITHER }

    private fun sideReadback(replaced: Boolean, unchanged: Boolean): SideReadback = when {
        replaced && unchanged -> SideReadback.EITHER
        replaced -> SideReadback.REPLACED
        unchanged -> SideReadback.UNCHANGED
        else -> SideReadback.NEITHER
    }

    /**
     * Classifies a delete-then-insert replacement from the editor's return values and the text
     * read back on both sides of the caret afterwards.
     *
     * The read-back decides; the editor's return values only settle what an unreadable or
     * unchanged field means ([ReplacementOutcome.EDITOR_REJECTED] when a call was refused). A
     * refused call after a partial change, such as a deletion that landed before the insertion was
     * refused, is therefore a [ReplacementOutcome.MISMATCH], not a rejection.
     *
     * Each side is judged on its own: [ReplacementOutcome.APPLIED] needs both sides to show the
     * replacement and neither to also fit the unchanged text (an empty expected remainder in a
     * truncated window fits anything, so it proves nothing). One side replaced and the other
     * unchanged is a partial edit ([ReplacementOutcome.MISMATCH]). A known caret before and after
     * the edit is judged the same way: the caret must have moved by the replacement's length change.
     *
     * @param readBefore text before the caret after the edit (null when unreadable)
     * @param readAfter text after the caret after the edit; only consulted when the edit deleted
     *   after the caret (null when unreadable)
     * @param caretAfter the editor's collapsed caret after the edit; only consulted with
     *   [ReplacementExpectation.caretBefore] (null when unreadable)
     */
    fun classifyReplacementReadback(
        deletedOk: Boolean,
        committedOk: Boolean,
        readBefore: String?,
        readAfter: String?,
        caretAfter: Int?,
        expect: ReplacementExpectation,
        packageName: String? = null,
    ): ReplacementOutcome {
        val callsOk = deletedOk && committedOk
        val before = readBefore?.let {
            sideReadback(
                replaced = spanEndsReadback(it, expect, expect.inserted, packageName),
                unchanged = spanEndsReadback(it, expect, expect.deletedBefore, packageName),
            )
        }
        // An edit after the caret only: the text before it is the same either way, no evidence.
        val onlyAfter = expect.deletedAfter.isNotEmpty() && expect.inserted == expect.deletedBefore
        val beforeSays = before?.takeUnless { it == SideReadback.EITHER && onlyAfter }
        // No text before the insertion and none after it: an editor that never shows its text (a
        // terminal) reads the same as one that ignored the edit.
        val neverShown = readBefore.isNullOrEmpty() && expect.precedingText.isNullOrEmpty() &&
            expect.deletedBefore.isEmpty() && expect.deletedAfter.isEmpty()
        val after = if (expect.deletedAfter.isEmpty()) {
            null
        } else {
            readAfter?.let {
                val following = expect.followingText.orEmpty()
                // No known following text in a cut-off window: the read can rule out neither the
                // old remainder nor an over-deletion, so it proves nothing either way.
                val knowsFollowing = expect.followingIsFieldEnd || following.isNotEmpty()
                sideReadback(
                    replaced = followingMatches(it, following, expect.followingIsFieldEnd),
                    unchanged = !knowsFollowing ||
                        followingMatches(it, expect.deletedAfter + following, expect.followingIsFieldEnd),
                )
            }
        }
        val caretBefore = expect.caretBefore
        val position = if (caretBefore != null && caretAfter != null) {
            val replacedCaret = caretBefore - expect.deletedBefore.length + expect.inserted.length
            // Equal lengths put the caret in the same place either way: a caret there is no
            // evidence, but a caret anywhere else still contradicts both outcomes.
            sideReadback(caretAfter == replacedCaret, caretAfter == caretBefore).takeUnless { it == SideReadback.EITHER }
        } else {
            null
        }
        val afterUnread = expect.deletedAfter.isNotEmpty() && readAfter == null
        val sides = listOfNotNull(beforeSays, after, position)
        return when {
            SideReadback.NEITHER in sides -> ReplacementOutcome.MISMATCH
            SideReadback.REPLACED in sides && SideReadback.UNCHANGED in sides -> ReplacementOutcome.MISMATCH
            before == null || afterUnread || neverShown ->
                if (callsOk) ReplacementOutcome.UNREADABLE else ReplacementOutcome.EDITOR_REJECTED
            SideReadback.EITHER in sides -> ReplacementOutcome.AMBIGUOUS
            SideReadback.REPLACED in sides -> ReplacementOutcome.APPLIED
            else -> if (callsOk) ReplacementOutcome.NO_OP else ReplacementOutcome.EDITOR_REJECTED
        }
    }

    /**
     * Some editors show a line break of their own before the first word, and none in an empty field.
     * Left out only to compare: offsets into the text need it.
     */
    private fun fromFirstWord(fieldText: String): String = fieldText.trimStart('\n')

    /**
     * Classifies a planned replacement from the editor's return value and the window read afterwards.
     * As in [classifyReplacementReadback] the read decides. The window may end elsewhere than the
     * planned one: an editor can add a line break at the field's end, or show another part of a long
     * text. So the two are compared where both show text, and that must include the edited place.
     */
    fun classifyPlannedReadback(
        committedOk: Boolean,
        plan: PlannedReplacement,
        readText: String?,
        readOffset: Int,
    ): ReplacementOutcome {
        val untouched = if (committedOk) ReplacementOutcome.NO_OP else ReplacementOutcome.EDITOR_REJECTED
        val unreadable = if (committedOk) ReplacementOutcome.UNREADABLE else ReplacementOutcome.EDITOR_REJECTED
        if (readText == null) return unreadable
        val edit = plan.undoRecord
        val oldText = plan.oldText
        if (readOffset == edit.baseOffset) {
            val isNew = isNewText(readText, plan.newText, oldText)
                ?: isNewText(fromFirstWord(readText), fromFirstWord(plan.newText), fromFirstWord(oldText))
            if (isNew != null) return if (isNew) ReplacementOutcome.APPLIED else untouched
            if (edit.beforeSlice.isNotEmpty() && onlyPutIn(readText.trimEnd('\n'), oldText.trimEnd('\n'), plan.replacement)) {
                return ReplacementOutcome.MISMATCH
            }
        }
        val skipped = readOffset - edit.baseOffset
        val replaced = showsPlace(readText, skipped, plan.newText, edit.afterStart, edit.afterEnd)
        val unchanged = showsPlace(readText, skipped, oldText, edit.afterStart, edit.afterStart + edit.beforeSlice.length)
        return when {
            replaced == null && unchanged == null -> unreadable
            replaced == true && unchanged == true -> ReplacementOutcome.AMBIGUOUS
            // A window from the same start that ends before the old text did shows that text gone;
            // from another start it only does not reach that far.
            replaced == true -> if (unchanged == false || skipped == 0) ReplacementOutcome.APPLIED else unreadable
            unchanged == true -> untouched
            else -> ReplacementOutcome.MISMATCH
        }
    }

    /** Whether [readText] is [new] (true) or [old] (false); null when it is neither or they are the same. */
    private fun isNewText(readText: String, new: String, old: String): Boolean? = when {
        new == old -> null
        readText == new -> true
        readText == old -> false
        else -> null
    }

    /** Whether [readText] is all of [old] with [replacement] beside it: the editor ignored the selection. */
    private fun onlyPutIn(readText: String, old: String, replacement: String): Boolean {
        if (readText.length != old.length + replacement.length) return false
        val first = old.length - old.commonSuffixWith(readText).length
        return (first..old.commonPrefixWith(readText).length).any { readText.startsWith(replacement, it) }
    }

    /**
     * Whether [readText], which starts [skipped] characters into [expected], agrees with it wherever
     * both show text; null when it does not reach [from]..[to] and the character on each side.
     */
    private fun showsPlace(readText: String, skipped: Int, expected: String, from: Int, to: Int): Boolean? {
        val low = maxOf(0, skipped)
        val high = minOf(expected.length, skipped + readText.length)
        if (low > maxOf(0, from - 1) || high < minOf(expected.length, to + 1)) return null
        return expected.regionMatches(low, readText, low - skipped, high - low)
    }

    private fun followingMatches(readAfter: String, expected: String, isFieldEnd: Boolean): Boolean =
        if (isFieldEnd) readAfter == expected else readAfter.startsWith(expected)

    private fun spanEndsReadback(
        readBack: String,
        expect: ReplacementExpectation,
        span: String,
        packageName: String?,
    ): Boolean {
        if (expect.precedingText != null) {
            val expected = expect.precedingText + span
            if (!expect.precedingIsFieldStart) return readBack.endsWith(expected)
            // The read-back came through the border scrub, so the expected text goes through it too.
            return fromFirstWord(readBack) == fromFirstWord(effectiveFieldText(expected, packageName))
        }
        if (!readBack.endsWith(span)) return false
        val beforeIdx = readBack.length - span.length - 1
        if (beforeIdx < 0) return true
        val c = readBack[beforeIdx]
        return !(c.isLetterOrDigit() || c == '\'' || c == '\u2019')
    }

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
     * For full-field clears, tolerates host-injected empty placeholders such as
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
                caretFromCommit = false,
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
                caretFromCommit = false,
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
        policy: SelectionPolicy = SelectionPolicy.PRESERVE_ADJUSTED,
    ): Pair<Int, Int> {
        if (policy == SelectionPolicy.AFTER_INSERTED) {
            return afterEnd to afterEnd
        }
        val lo = minOf(caretStart, caretEnd)
        val hi = maxOf(caretStart, caretEnd)
        return when {
            editStart == editEnd && lo == editStart && lo < hi -> (lo + delta) to (hi + delta)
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
