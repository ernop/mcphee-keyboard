package com.fuseki.mcpheekeyboard.mcphee

import android.text.InputType
import com.fuseki.mcpheekeyboard.ui.KeyCode

/**
 * Pure-Kotlin text edit verification, undo, occurrence cycling, and shift state machine.
 *
 * An app may turn the letters it gets into capitals. So whether the field holds what the keyboard typed, put in
 * or read there is judged by the letters. Their case decides only where it tells the text before an edit from
 * the text after it.
 */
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
    ) {
        /** The text before the edit. */
        val textBefore: String get() = expectedAfterText.replaceRange(afterStart, afterEnd, beforeSlice)

        /** What the edit took out, with the rest of the words it begins and ends in. */
        val wordsTakenOut: String get() = wordsAround(textBefore, afterStart, afterStart + beforeSlice.length)

        /** What the edit put in, with the rest of the words it begins and ends in. */
        val wordsPutIn: String get() = wordsAround(expectedAfterText, afterStart, afterEnd)

        private fun wordsAround(text: String, start: Int, end: Int): String =
            text.substring(0, start).takeLastWhile { !it.isWhitespace() } +
                text.substring(start, end) +
                text.substring(end).takeWhile { !it.isWhitespace() }
    }

    data class PlannedReplacement(
        val selectStart: Int,
        val selectEnd: Int,
        val replacement: String,
        val newText: String,
        val newCaretStart: Int,
        val newCaretEnd: Int,
        val undoRecord: UndoRecord,
    ) {
        /** Where the edit was planned from, in the whole field. */
        val selectionBefore: Pair<Int, Int>
            get() = undoRecord.baseOffset + undoRecord.restoreCaretStart to undoRecord.baseOffset + undoRecord.restoreCaretEnd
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
        val left = wordStart(beforeCursor, beforeCursor.length)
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

    internal fun wordStart(text: String, end: Int): Int {
        var start = end
        while (start > 0 && (isWordCoreChar(text[start - 1]) || isWordConnectorChar(text[start - 1]))) start--
        while (start < end && isWordConnectorChar(text[start])) start++
        return start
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

        /** The text up to the cursor, a selection included, as far as the editor gave it and without a word cut off at its start. */
        val textToCursor: String
            get() {
                val text = fullText?.substring(0, localSelEnd) ?: beforeSnippet
                val cut = if (fullText != null) baseOffset > 0 else !beforeComplete
                return if (cut) text.dropWhile { !it.isWhitespace() } else text
            }

        /** The text from the cursor on, without a word that may be cut off at its end. */
        val textFromCursor: String
            get() = fullText?.substring(localSelEnd) ?: afterSnippet.dropLastWhile { !it.isWhitespace() }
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
    ): VoiceTargetSnapshot? {
        if (text == null || startOffset < 0 || selectionStart < 0 || selectionEnd < 0) return null
        if (selectionStart > text.length || selectionEnd > text.length) return null
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        if (!isValidUtf16Boundary(text, lo) || !isValidUtf16Boundary(text, hi)) return null
        val beforeStart = (lo - VOICE_BEFORE_CAPTURE_CHARS).coerceAtLeast(0)
        val afterEnd = (hi + VOICE_AFTER_CAPTURE_CHARS).coerceAtMost(text.length)
        return VoiceTargetSnapshot(
            source = VoiceTargetSource.EXTRACTED,
            selStart = startOffset + lo,
            selEnd = startOffset + hi,
            beforeSnippet = text.substring(beforeStart, lo),
            beforeComplete = !isPartialWindow && startOffset == 0 && lo <= VOICE_BEFORE_CAPTURE_CHARS,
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
    ): VoiceTargetSnapshot? {
        if (text == null || offset < 0 || selectionStart < 0 || selectionEnd < 0) return null
        if (selectionStart > text.length || selectionEnd > text.length) return null
        val lo = minOf(selectionStart, selectionEnd)
        val hi = maxOf(selectionStart, selectionEnd)
        if (!isValidUtf16Boundary(text, lo) || !isValidUtf16Boundary(text, hi)) return null
        val beforeStart = (lo - VOICE_BEFORE_CAPTURE_CHARS).coerceAtLeast(0)
        val afterEnd = (hi + VOICE_AFTER_CAPTURE_CHARS).coerceAtMost(text.length)
        return VoiceTargetSnapshot(
            source = VoiceTargetSource.SURROUNDING,
            selStart = offset + lo,
            selEnd = offset + hi,
            beforeSnippet = text.substring(beforeStart, lo),
            beforeComplete = offset == 0 && lo <= VOICE_BEFORE_CAPTURE_CHARS,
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
                userMessage = "Selected text not readable in this field",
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
                userMessage = "Voice not inserted: selection not readable",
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
     * What one read of the field after a voice insert shows. The draft stays on the deck only for
     * [ReplacementOutcome.NO_OP], where text and selection read exactly as before. Editors differ in
     * what else they change around new words (a browser's empty box can gain or lose the line break
     * it reports after the cursor), so [ReplacementOutcome.APPLIED] asks only that the text changed
     * and shows the words before the cursor, as far as [post] reaches back and without the spaces
     * around them, which editors drop or replace.
     */
    fun judgeVoiceInsert(pre: VoiceTargetSnapshot, inserted: String, post: VoiceTargetSnapshot?): ReplacementOutcome {
        if (post == null || post.source != pre.source) return ReplacementOutcome.UNREADABLE
        if (post == pre) return ReplacementOutcome.NO_OP
        val onlyCursorMoved = post.fullText != null && post.fullText == pre.fullText
        val words = inserted.trim()
        val shown = (post.fullText?.substring(0, post.localSelStart) ?: post.beforeSnippet).trimEnd()
        val reachesBack = if (post.fullText != null) post.baseOffset <= pre.selStart else post.beforeComplete
        val covered = if (reachesBack) words.length else minOf(shown.length, words.length)
        val wordsShown = covered > 0 &&
            shown.regionMatches(shown.length - covered, words, words.length - covered, covered, ignoreCase = true)
        return if (wordsShown && !onlyCursorMoved) ReplacementOutcome.APPLIED else ReplacementOutcome.MISMATCH
    }

    /**
     * Undo for a voice insert, taken from what [post] shows between the old cursor and the new one,
     * so that whatever else the editor changed around the words stays its own. Null unless both
     * reads show the whole edit.
     */
    fun voiceInsertUndo(pre: VoiceTargetSnapshot, inserted: String, post: VoiceTargetSnapshot?): UndoRecord? {
        val before = pre.fullText ?: return null
        val after = post?.fullText ?: return null
        val start = pre.localSelStart
        val end = post.localSelStart
        if (post.baseOffset != pre.baseOffset || end < start || !after.startsWith(before.substring(0, start))) return null
        if (!after.substring(start, end).trim().equals(inserted.trim(), ignoreCase = true)) return null
        return UndoRecord(
            expectedAfterText = after,
            beforeSlice = pre.selectedText,
            afterStart = start,
            afterEnd = end,
            restoreCaretStart = start,
            restoreCaretEnd = pre.localSelEnd,
            baseOffset = pre.baseOffset,
        )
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
     * The follow-up itself runs only at [expectedCaret] ([verifyAtExecution]); an edit whose caret is
     * unknown gets no anchor, so it has no follow-up.
     */
    data class PendingCaretAnchor(
        val expectedCaret: Int,
        /** Carets a callback may report before [expectedCaret] settles without dropping the anchor. */
        val allowedTransientCarets: Set<Int> = emptySet(),
        /** So may it report each caret between the last one reported and the one the edit started from: those of the keys pressed in between. */
        val typedCarets: IntRange = IntRange.EMPTY,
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
            if (newSelStart == expectedCaret) {
                return if (settled) this else copy(settled = true)
            }
            val age = nowMs - createdAtMs
            if (!settled && age in 0L..echoGraceMs && (newSelStart in allowedTransientCarets || newSelStart in typedCarets)) {
                return this
            }
            return null
        }

        /**
         * Whether the follow-up may run at [liveCaret], read from the editor or the last one it reported.
         * Only [expectedCaret] will do: a transient caret is also where someone else's move may have
         * put it, and text that repeats can match [expectedPrecedingText] there too.
         */
        fun verifyAtExecution(
            liveCaret: Int?,
            textBeforeCursor: String?,
            nowMs: Long,
        ): Boolean {
            if (isExpired(nowMs)) return false
            if (textBeforeCursor == null || !textBeforeCursor.endsWith(expectedPrecedingText, ignoreCase = true)) return false
            return liveCaret == expectedCaret
        }
    }

    /**
     * The caret an edit starts from, for its anchor: the one read from the editor, else the one the
     * keyboard tracks through its own keystrokes while it knows the field. The last reported caret is
     * not used, since the keyboard may have edited the field since that report.
     */
    fun anchorStartCaret(readCaret: Int?, typingSynced: Boolean, trackedCaret: Int): Int? =
        readCaret ?: trackedCaret.takeIf { typingSynced && it >= 0 }

    /**
     * The caret a field read syncs typing to: the one read with the text, else the one the keyboard
     * tracks ([trackedCaret], -1 when it lost it). The keyboard tracks a caret only from a read or the
     * editor's initial caret, moved by its own keystrokes; never from a selection report, which may
     * be the late echo of an edit made before one of the keyboard's own that it did not track. With
     * neither, typing stays unsynced until a read gives the caret.
     */
    fun syncCaret(readCaret: Int?, trackedCaret: Int): Int? = readCaret ?: trackedCaret.takeIf { it >= 0 }

    /**
     * The anchor for an edit of [deletedBefore] characters before [preCaret] replaced by [insertedText],
     * or null when [preCaret] is unknown. [preCaret] must be read from the editor or tracked through
     * the keyboard's own keystrokes ([anchorStartCaret]): the last reported caret alone may predate an
     * edit of the keyboard's own. Before its caret settles, a callback may report the edit's own
     * carets (where it started, after its deletion, after [insertedFirst] with and without the space at
     * its end ([ReplacementExpectation.pieces])), those of the keys pressed since the last report, or any
     * keystroke caret in flight without dropping it.
     *
     * @param insertedFirst what went in with the deletion, when the rest of [insertedText] followed in
     *   an edit of its own
     */
    internal fun postEditAnchor(
        preCaret: Int?,
        deletedBefore: Int,
        insertedText: String,
        lastReportedCaret: Int?,
        inFlight: Set<Int>,
        expectedPrecedingText: String,
        nowMs: Long,
        echoGraceMs: Long,
        maxLifetimeMs: Long? = null,
        insertedFirst: String = insertedText,
    ): PendingCaretAnchor? {
        if (preCaret == null || preCaret < 0) return null
        val afterDelete = (preCaret - deletedBefore).coerceAtLeast(0)
        val expected = afterDelete + insertedText.length
        val afterWord = afterDelete + insertedFirst.trimEnd(' ').length
        val own = setOf(preCaret, afterDelete, afterWord, afterDelete + insertedFirst.length)
        val reported = lastReportedCaret ?: preCaret
        return PendingCaretAnchor(
            expectedCaret = expected,
            allowedTransientCarets = own + inFlight - expected,
            typedCarets = minOf(reported, preCaret)..maxOf(reported, preCaret),
            expectedPrecedingText = expectedPrecedingText,
            createdAtMs = nowMs,
            echoGraceMs = echoGraceMs,
            maxLifetimeMs = maxLifetimeMs,
        )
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
            if (!liveWord.equals(sourceWord, ignoreCase = true)) return false
            if (liveCharsBeforeCursor != charsBeforeCursor || liveCharsAfterCursor != charsAfterCursor) return false
            if (caret != null && liveCaret != null && liveCaret != caret) return false
            val prefixVerified = if (expectedBeforeSuffix != null) {
                if (expectedBeforeSuffix.isEmpty()) {
                    if (liveBeforePrefix.isNotEmpty()) return false
                } else if (!liveBeforePrefix.endsWith(expectedBeforeSuffix, ignoreCase = true)) {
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
            if (charsAfterCursor != 0 || !liveWord.equals(word, ignoreCase = true)) return false
            if (expectedCaret != null && liveCaret != null && liveCaret != expectedCaret) return false
            return true
        }
    }

    /** Where [word], just put in, stands before the caret in [text]; null with a selection or where the field shows something else. */
    fun spanBeforeCaret(text: String, selectionStart: Int, selectionEnd: Int, word: String): IntRange? {
        val start = selectionEnd - word.length
        if (selectionStart != selectionEnd || start < 0 || selectionEnd > text.length) return null
        return (start until selectionEnd).takeIf { text.regionMatches(start, word, 0, word.length, ignoreCase = true) }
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
     * Text known to precede a correction being reverted, for its [ReplacementExpectation]: what
     * [textBefore] (a read before the caret) shows in front of [deleted], cut from the front so the
     * read-back window (this text plus the longer of [deleted] and [restored]) asks for no more
     * than the editor returned. Null when nothing is left or the read does not end with [deleted].
     */
    fun revertPrecedingText(textBefore: String?, deleted: String, restored: String): String? {
        if (textBefore == null || !textBefore.endsWith(deleted, ignoreCase = true)) return null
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
        if (!slice.equals(expectedOriginal, ignoreCase = true)) return null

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

    /** Characters that stand in a field's text for no text: those without a width, and the one that holds a picture. */
    val PLACEHOLDER_CHARS = charArrayOf('\u200B', '\u200C', '\u200D', '\uFEFF', '\uFFFC')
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

        /** Nothing was changed, by what the field shows or, where it shows nothing, by what the app answered. */
        val leftTheText: Boolean get() = this == NO_OP || this == EDITOR_REJECTED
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

        val deletes: Boolean get() = deletedBefore.isNotEmpty() || deletedAfter.isNotEmpty()

        /**
         * [inserted] as it is sent, call by call. After a deletion a space at its end goes in by itself, as a
         * typed one does: Chrome's address bar trims what comes in one piece into the bar that the deletion
         * emptied. Without a deletion it is one call, since an app that begins its input anew at every change
         * takes no second one.
         */
        val pieces: List<String> get() {
            val word = if (deletes) inserted.trimEnd(' ') else inserted
            return listOf(word, inserted.drop(word.length)).filter { it.isNotEmpty() }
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

    /** By the text as it is, and by its letters alone where the field shows neither side as it is. */
    private inline fun sideReadback(fits: (replaced: Boolean, ignoreCase: Boolean) -> Boolean): SideReadback {
        val exact = sideReadback(replaced = fits(true, false), unchanged = fits(false, false))
        if (exact != SideReadback.NEITHER) return exact
        return sideReadback(replaced = fits(true, true), unchanged = fits(false, true))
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
            sideReadback { replaced, ignoreCase ->
                spanEndsReadback(it, expect, if (replaced) expect.inserted else expect.deletedBefore, packageName, ignoreCase)
            }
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
        val exact = classifyPlannedReadback(committedOk, plan, readText, readOffset, ignoreCase = false)
        if (exact != ReplacementOutcome.MISMATCH) return exact
        return classifyPlannedReadback(committedOk, plan, readText, readOffset, ignoreCase = true)
    }

    private fun classifyPlannedReadback(
        committedOk: Boolean,
        plan: PlannedReplacement,
        readText: String?,
        readOffset: Int,
        ignoreCase: Boolean,
    ): ReplacementOutcome {
        val untouched = if (committedOk) ReplacementOutcome.NO_OP else ReplacementOutcome.EDITOR_REJECTED
        val unreadable = if (committedOk) ReplacementOutcome.UNREADABLE else ReplacementOutcome.EDITOR_REJECTED
        if (readText == null) return unreadable
        val edit = plan.undoRecord
        val oldText = plan.undoRecord.textBefore
        if (readOffset == edit.baseOffset) {
            val isNew = isNewText(readText, plan.newText, oldText, ignoreCase)
                ?: isNewText(fromFirstWord(readText), fromFirstWord(plan.newText), fromFirstWord(oldText), ignoreCase)
            if (isNew != null) return if (isNew) ReplacementOutcome.APPLIED else untouched
            if (edit.beforeSlice.isNotEmpty() && onlyPutIn(readText.trimEnd('\n'), oldText.trimEnd('\n'), plan.replacement)) {
                return ReplacementOutcome.MISMATCH
            }
        }
        val skipped = readOffset - edit.baseOffset
        val replaced = showsPlace(readText, skipped, plan.newText, edit.afterStart, edit.afterEnd, ignoreCase)
        val unchanged = showsPlace(readText, skipped, oldText, edit.afterStart, edit.afterStart + edit.beforeSlice.length, ignoreCase)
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
    private fun isNewText(readText: String, new: String, old: String, ignoreCase: Boolean): Boolean? = when {
        new.equals(old, ignoreCase) -> null
        readText.equals(new, ignoreCase) -> true
        readText.equals(old, ignoreCase) -> false
        else -> null
    }

    /** Whether [readText] is all of [old] with [replacement] beside it: the editor ignored the selection. */
    private fun onlyPutIn(readText: String, old: String, replacement: String): Boolean {
        if (readText.length != old.length + replacement.length) return false
        val first = old.length - old.commonSuffixWith(readText, ignoreCase = true).length
        return (first..old.commonPrefixWith(readText, ignoreCase = true).length)
            .any { readText.startsWith(replacement, it, ignoreCase = true) }
    }

    /**
     * Whether [readText], which starts [skipped] characters into [expected], agrees with it wherever
     * both show text; null when it does not reach [from]..[to] and the character on each side.
     */
    private fun showsPlace(readText: String, skipped: Int, expected: String, from: Int, to: Int, ignoreCase: Boolean): Boolean? {
        val low = maxOf(0, skipped)
        val high = minOf(expected.length, skipped + readText.length)
        if (low > maxOf(0, from - 1) || high < minOf(expected.length, to + 1)) return null
        return expected.regionMatches(low, readText, low - skipped, high - low, ignoreCase)
    }

    private fun followingMatches(readAfter: String, expected: String, isFieldEnd: Boolean): Boolean =
        if (isFieldEnd) readAfter == expected else readAfter.startsWith(expected)

    private fun spanEndsReadback(
        readBack: String,
        expect: ReplacementExpectation,
        span: String,
        packageName: String?,
        ignoreCase: Boolean,
    ): Boolean {
        if (expect.precedingText != null) {
            val expected = expect.precedingText + span
            if (!expect.precedingIsFieldStart) return readBack.endsWith(expected, ignoreCase)
            // The read-back came through the border scrub, so the expected text goes through it too.
            return fromFirstWord(readBack).equals(fromFirstWord(effectiveFieldText(expected, packageName)), ignoreCase)
        }
        if (!readBack.endsWith(span, ignoreCase)) return false
        val beforeIdx = readBack.length - span.length - 1
        if (beforeIdx < 0) return true
        val c = readBack[beforeIdx]
        return !(c.isLetterOrDigit() || c == '\'' || c == '\u2019')
    }

    fun isHostGhostPlaceholder(text: String, packageName: String? = null): Boolean {
        if (text.isEmpty()) return false
        val stripped = buildString(text.length) {
            for (ch in text) {
                if (ch !in PLACEHOLDER_CHARS) append(ch)
            }
        }.trim()
        if (stripped.isEmpty()) {
            // Only invisible markers (ZWSP/BOM/ImageSpan replacement) with zero visible text.
            return text.any { it in PLACEHOLDER_CHARS }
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
     * Plans a revert of [undoRecord] only if [currentText] holds the letters of the snapshot produced by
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
        if (currentText.equals(undoRecord.expectedAfterText, ignoreCase = true)) {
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
    ;

    companion object {
        /** What the capitals an editor asks for at the caret ([android.text.TextUtils.getCapsMode]) mean: none, the next letter or all. */
        fun ofCapsMode(capsMode: Int): ShiftMode = when {
            capsMode and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> CAPS_LOCK
            capsMode != 0 -> SHIFTED
            else -> OFF
        }
    }
}

/** Shift as the user sets it by taps and by holding it, and as the text calls for it. */
class ShiftStateMachine(
    private val doubleTapWindowMs: Long = 350L,
) {
    var mode: ShiftMode = ShiftMode.OFF
        private set

    /** The last Shift tap, while a second one can still make it a double tap. */
    private var lastShiftTapMs: Long? = null

    /** True from a Shift tap until a character is typed or the caret is elsewhere: automatic capitals leave [mode] alone. */
    var isSetByHand: Boolean = false
        private set

    /** A double tap locked the capitals: they stay until the next tap, whatever the text calls for. */
    private var isLockedByHand: Boolean = false

    /** Where the caret was at that tap; null while that is not known. */
    private var tapCaret: Int? = null

    /** What the tap had set, while the finger stays on Shift and others type; null otherwise. */
    private var modeUnderHold: ShiftMode? = null
    private var typedDuringHold: Boolean = false

    val isUpperCase: Boolean
        get() = mode != ShiftMode.OFF

    /**
     * True only when Shift is currently active because the user engaged it by hand (tap, hold, or
     * double-tap Caps Lock) — never when automatic sentence/field capitalization turned Shift on.
     */
    val isManuallyShifted: Boolean
        get() = mode != ShiftMode.OFF && (isSetByHand || isLockedByHand || modeUnderHold != null)

    /**
     * Records that a Shift-modified editing/navigation action fired while [isManuallyShifted] was
     * true. Holding Shift keeps it active until release (and ends Shift upon release); Caps Lock
     * stays active until tapped off; a one-shot manual Shift tap clears when [consumeOneShot] is true.
     */
    fun onShiftUpLevelAction(consumeOneShot: Boolean = true): ShiftMode {
        lastShiftTapMs = null
        if (modeUnderHold != null) {
            typedDuringHold = true
            return mode
        }
        if (consumeOneShot && mode == ShiftMode.SHIFTED) {
            isSetByHand = false
            mode = ShiftMode.OFF
        }
        return mode
    }

    /**
     * Tapping Shift cycles through all three states regardless of tap speed:
     * OFF -> SHIFTED (one letter or one Shift-modified action) -> CAPS_LOCK (always on) -> OFF.
     * When automatic sentence/field capitalization engaged SHIFTED (`!isSetByHand`), the first tap
     * cancels it to OFF (and a quick second tap within [doubleTapWindowMs] still locks CAPS_LOCK).
     */
    fun onShiftTap(nowMs: Long): ShiftMode {
        val isDoubleTap = lastShiftTapMs?.let { nowMs - it in 0..doubleTapWindowMs } == true
        val wasCapsLock = mode == ShiftMode.CAPS_LOCK
        val nextMode = when {
            wasCapsLock -> ShiftMode.OFF
            mode == ShiftMode.SHIFTED && isSetByHand -> ShiftMode.CAPS_LOCK
            isDoubleTap -> ShiftMode.CAPS_LOCK
            mode == ShiftMode.OFF -> ShiftMode.SHIFTED
            else -> ShiftMode.OFF
        }
        lastShiftTapMs = nowMs.takeUnless { nextMode == ShiftMode.CAPS_LOCK || wasCapsLock }
        mode = nextMode
        isSetByHand = true
        isLockedByHand = nextMode == ShiftMode.CAPS_LOCK
        tapCaret = null
        return mode
    }

    /** The caret at the last Shift tap, which the editor reports later than the tap. */
    fun onTapCaretRead(caret: Int?) {
        tapCaret = caret
    }

    /** After a tap the finger stays on Shift while others type: every letter until [onShiftReleased] is a capital. */
    fun onShiftHeld(): ShiftMode {
        modeUnderHold = mode
        typedDuringHold = false
        if (mode == ShiftMode.OFF) mode = ShiftMode.SHIFTED
        return mode
    }

    /** The finger leaves Shift: the capitals end with it if any were typed, else the tap counts as any other. */
    fun onShiftReleased(): ShiftMode {
        val tapped = modeUnderHold ?: return mode
        modeUnderHold = null
        if (mode == ShiftMode.SHIFTED) mode = tapped
        if (typedDuringHold) onCharacterCommitted()
        return mode
    }

    fun onCharacterCommitted(): ShiftMode {
        lastShiftTapMs = null
        if (modeUnderHold != null) {
            typedDuringHold = true
            return mode
        }
        isSetByHand = false
        if (mode == ShiftMode.SHIFTED) {
            mode = ShiftMode.OFF
        }
        return mode
    }

    /** Applies the capitals the text before [caret] (null when not known) calls for: none, one or all ([ShiftMode.CAPS_LOCK]). */
    fun applyAutoShift(wanted: ShiftMode, caret: Int? = null): ShiftMode {
        if (isLockedByHand || modeUnderHold != null) return mode
        val tappedAt = tapCaret
        if (isSetByHand && (caret == null || tappedAt == null || caret == tappedAt)) return mode
        isSetByHand = false
        mode = wanted
        return mode
    }

    /**
     * Input starts. An app that changed its text restarts it in the [sameField]: whether a Shift
     * tap still counts is then for the caret to tell, in [applyAutoShift].
     */
    fun onStartInput(sameField: Boolean) {
        if (sameField) return
        mode = ShiftMode.OFF
        lastShiftTapMs = null
        isSetByHand = false
        isLockedByHand = false
    }
}

/**
 * Optional Shift up-leveling for arrow navigation and delete keys.
 *
 * Only activates when [isManuallyShifted] is true (manual tap, hold, or Caps Lock — never auto-cap),
 * returning the upgraded [KeyCode] (`WORD_LEFT`, `WORD_RIGHT`, `HOME`, `END`, `DEL_WORD_BEFORE`,
 * `DEL_WORD_AFTER`) or null if the key should keep its normal single-step action.
 */
fun resolveShiftUpLevel(
    keyCode: Int,
    isManuallyShifted: Boolean,
    shiftUpLevelsArrows: Boolean,
    shiftUpLevelsDelete: Boolean,
): Int? {
    if (!isManuallyShifted) return null
    if (shiftUpLevelsArrows) {
        when (keyCode) {
            KeyCode.LEFT -> return KeyCode.WORD_LEFT
            KeyCode.RIGHT -> return KeyCode.WORD_RIGHT
            KeyCode.UP -> return KeyCode.HOME
            KeyCode.DOWN -> return KeyCode.END
        }
    }
    if (shiftUpLevelsDelete) {
        when (keyCode) {
            KeyCode.DELETE -> return KeyCode.DEL_WORD_BEFORE
            KeyCode.FORWARD_DELETE -> return KeyCode.DEL_WORD_AFTER
        }
    }
    return null
}
