package com.fuseki.mcpheekeyboard.writing

import android.os.Build
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.InputBufferBorder

/**
 * Process-local handoff between [com.fuseki.mcpheekeyboard.KeyboardService] and
 * [WritingComposerActivity] so opening Full-Screen Writer pulls the active host field cleanly
 * and tapping `Send Back` returns the edited text fail-closed with post-write readback verification
 * (never silently dropping a draft during a transient Activity-resume InputConnection).
 */
object WriterHandoff {

    data class LaunchContext(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val caretStart: Int,
        val caretEnd: Int,
        val profile: String,
        val launchedAtMs: Long = System.currentTimeMillis(),
    )

    data class PendingReturn(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val editedText: String,
        val returnedAtMs: Long = System.currentTimeMillis(),
        val appliedAttemptAtMs: Long? = null,
    )

    enum class SnapshotSource {
        EXTRACTED,
        SURROUNDING,
    }

    data class FieldSnapshot(
        val rawText: String,
        val scrubbedText: String,
        val selStart: Int,
        val selEnd: Int,
        val baseOffset: Int,
        val source: SnapshotSource,
    )

    enum class ApplyOutcome {
        ALREADY_MATCHES,
        VERIFIED_APPLIED,
        UNREADABLE_BEFORE,
        WRITE_REJECTED,
        READBACK_MISMATCH,
        READBACK_UNAVAILABLE,
    }

    private const val MAX_SURROUNDING_READ_CHARS = 8192

    @Volatile
    private var launchContext: LaunchContext? = null

    @Volatile
    private var pendingReturn: PendingReturn? = null

    fun setLaunchContext(ctx: LaunchContext) {
        launchContext = ctx
    }

    fun consumeLaunchContext(): LaunchContext? {
        val current = launchContext
        launchContext = null
        return current
    }

    fun setPendingReturn(ret: PendingReturn) {
        pendingReturn = ret
    }

    fun peekPendingReturn(): PendingReturn? = pendingReturn

    fun markAppliedAttempt(expected: PendingReturn, nowMs: Long = System.currentTimeMillis()): PendingReturn? {
        val current = pendingReturn
        if (current !== expected && current != expected) return current
        val updated = current.copy(appliedAttemptAtMs = nowMs)
        pendingReturn = updated
        return updated
    }

    fun clearPendingReturn() {
        pendingReturn = null
    }

    fun clearPendingReturnIfMatches(expected: PendingReturn): Boolean {
        val current = pendingReturn ?: return false
        val sameDraft = current.hostPackage == expected.hostPackage &&
            current.hostFieldId == expected.hostFieldId &&
            current.originalText == expected.originalText &&
            current.editedText == expected.editedText &&
            current.returnedAtMs == expected.returnedAtMs
        if (!sameDraft) return false
        pendingReturn = null
        return true
    }

    /**
     * Reads the active host field via `getExtractedText`, falling back to `getSurroundingText`
     * (API 31+) or `getTextBeforeCursor`/`getTextAfterCursor` when `getExtractedText` returns null
     * (common in WebViews, Compose fields, and during Activity resume).
     */
    internal fun readFieldSnapshot(
        ic: InputConnection,
        packageName: String?,
        sdk: Int = Build.VERSION.SDK_INT,
        border: InputBufferBorder = InputBufferBorder(ic, packageName, sdk),
        surroundingReader: ((Int, Int) -> Triple<String, Int, Pair<Int, Int>>?)? = null,
    ): FieldSnapshot? {
        val extracted = runCatching { border.extracted() }.getOrNull()
        if (extracted != null) {
            return FieldSnapshot(
                rawText = extracted.text,
                scrubbedText = InputBufferBorder.scrub(extracted.text, packageName),
                selStart = extracted.low,
                selEnd = extracted.high,
                baseOffset = extracted.offset,
                source = SnapshotSource.EXTRACTED,
            )
        }
        if (surroundingReader != null) {
            val res = surroundingReader(MAX_SURROUNDING_READ_CHARS, MAX_SURROUNDING_READ_CHARS)
            if (res != null && res.second == 0) {
                val raw = res.first
                val lo = minOf(res.third.first, res.third.second).coerceIn(0, raw.length)
                val hi = maxOf(res.third.first, res.third.second).coerceIn(0, raw.length)
                return FieldSnapshot(
                    rawText = raw,
                    scrubbedText = InputBufferBorder.scrub(raw, packageName),
                    selStart = lo,
                    selEnd = hi,
                    baseOffset = 0,
                    source = SnapshotSource.SURROUNDING,
                )
            }
            return null
        }
        if (sdk >= Build.VERSION_CODES.S) {
            val st = runCatching {
                ic.getSurroundingText(MAX_SURROUNDING_READ_CHARS, MAX_SURROUNDING_READ_CHARS, 0)
            }.getOrNull() ?: return null
            if (st.offset != 0) return null
            val raw = st.text.toString()
            val lo = minOf(st.selectionStart, st.selectionEnd).coerceIn(0, raw.length)
            val hi = maxOf(st.selectionStart, st.selectionEnd).coerceIn(0, raw.length)
            return FieldSnapshot(
                rawText = raw,
                scrubbedText = InputBufferBorder.scrub(raw, packageName),
                selStart = lo,
                selEnd = hi,
                baseOffset = 0,
                source = SnapshotSource.SURROUNDING,
            )
        }
        val before = runCatching { ic.getTextBeforeCursor(MAX_SURROUNDING_READ_CHARS, 0)?.toString() }.getOrNull()
        val after = runCatching { ic.getTextAfterCursor(MAX_SURROUNDING_READ_CHARS, 0)?.toString() }.getOrNull()
        val selected = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull().orEmpty()
        if (before == null && after == null) return null
        val b = before.orEmpty()
        val a = after.orEmpty()
        val raw = b + selected + a
        return FieldSnapshot(
            rawText = raw,
            scrubbedText = InputBufferBorder.scrub(raw, packageName),
            selStart = b.length,
            selEnd = b.length + selected.length,
            baseOffset = 0,
            source = SnapshotSource.SURROUNDING,
        )
    }

    /**
     * Writes [targetText] into [ic] based on [snapshot] and verifies via immediate readback that
     * the host editor actually holds [targetText].
     *
     * - Empty host fields use direct `commitText` (avoiding `setSelection(0, 0)` rejections during
     *   Activity resume in custom/Compose editors).
     * - Non-empty extracted fields delegate to [extractedRewriter] (preserving diff-based undo).
     * - Non-empty surrounding-only fields delete surrounding code points and commit atomically.
     */
    internal fun applyVerified(
        ic: InputConnection,
        packageName: String?,
        snapshot: FieldSnapshot,
        targetText: String,
        sdk: Int = Build.VERSION.SDK_INT,
        border: InputBufferBorder = InputBufferBorder(ic, packageName, sdk),
        surroundingReader: ((Int, Int) -> Triple<String, Int, Pair<Int, Int>>?)? = null,
        extractedRewriter: (beforeText: String, selStart: Int, selEnd: Int, afterText: String) -> Boolean,
    ): ApplyOutcome {
        if (snapshot.scrubbedText == targetText) return ApplyOutcome.ALREADY_MATCHES

        val writeOk = when {
            snapshot.rawText.isEmpty() -> {
                var ok = false
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    ok = ic.commitText(targetText, 1)
                } finally {
                    ic.endBatchEdit()
                }
                ok
            }
            snapshot.source == SnapshotSource.EXTRACTED -> {
                extractedRewriter(snapshot.rawText, snapshot.selStart, snapshot.selEnd, targetText)
            }
            else -> {
                var ok = false
                ic.beginBatchEdit()
                try {
                    ic.finishComposingText()
                    val beforeCp = snapshot.rawText.codePointCount(0, snapshot.selStart)
                    val afterCp = snapshot.rawText.codePointCount(snapshot.selEnd, snapshot.rawText.length)
                    val selCleared = if (snapshot.selStart != snapshot.selEnd) ic.commitText("", 1) else true
                    val delOk = selCleared && (
                        (beforeCp == 0 && afterCp == 0) ||
                            ic.deleteSurroundingTextInCodePoints(beforeCp, afterCp)
                        )
                    ok = delOk && ic.commitText(targetText, 1)
                } finally {
                    ic.endBatchEdit()
                }
                ok
            }
        }

        if (!writeOk) return ApplyOutcome.WRITE_REJECTED

        val readBack = readFieldSnapshot(ic, packageName, sdk, border, surroundingReader)
            ?: return ApplyOutcome.READBACK_UNAVAILABLE
        return if (readBack.scrubbedText == targetText) {
            ApplyOutcome.VERIFIED_APPLIED
        } else {
            ApplyOutcome.READBACK_MISMATCH
        }
    }
}
