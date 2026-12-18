package com.fuseki.mcpheekeyboard.mcphee

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/**
 * Single border adapter quarantining messy Android [InputConnection] / host-app quirks
 * (such as Gmail/WebView returning placeholder hints like "Subject" as text).
 *
 * Every internal subsystem (McPhee analysis, swipe context, clipboard copy-all, telemetry
 * session closing, draft commits) reads through this border so ghost-placeholder scrubbing
 * happens in ONE place and never leaks into internal logic or SQLite queries.
 */
object InputBufferBorder {

    data class FieldSnapshot(
        val text: String,
        val selStart: Int,
        val selEnd: Int,
        val baseOffset: Int,
        val isComplete: Boolean,
        val wasGhostPlaceholder: Boolean = false,
    )

    /**
     * Reads the current field text and selection through [InputConnection], scrubbing host-app
     * ghost placeholders once at the border.
     */
    fun readSnapshot(
        ic: InputConnection?,
        packageName: String?,
        maxChars: Int = 20_000,
    ): FieldSnapshot? {
        if (ic == null) return null
        val extracted = runCatching {
            ic.getExtractedText(ExtractedTextRequest(), 0)
        }.getOrNull()
        if (extracted != null && extracted.text != null) {
            val raw = extracted.text.toString()
            val clean = TextEditPlanner.effectiveFieldText(raw, packageName)
            val wasGhost = raw.isNotEmpty() && clean.isEmpty()
            if (wasGhost) {
                return FieldSnapshot(
                    text = "",
                    selStart = 0,
                    selEnd = 0,
                    baseOffset = 0,
                    isComplete = true,
                    wasGhostPlaceholder = true,
                )
            }
            val start = extracted.selectionStart.coerceIn(0, clean.length)
            val end = extracted.selectionEnd.coerceIn(start, clean.length)
            return FieldSnapshot(
                text = clean,
                selStart = start,
                selEnd = end,
                baseOffset = extracted.startOffset.coerceAtLeast(0),
                isComplete = extracted.startOffset <= 0,
            )
        }

        val before = runCatching { ic.getTextBeforeCursor(maxChars, 0)?.toString() }.getOrNull().orEmpty()
        val selected = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull().orEmpty()
        val after = runCatching { ic.getTextAfterCursor(maxChars, 0)?.toString() }.getOrNull().orEmpty()
        val raw = before + selected + after
        val clean = TextEditPlanner.effectiveFieldText(raw, packageName)
        val wasGhost = raw.isNotEmpty() && clean.isEmpty()
        if (wasGhost) {
            return FieldSnapshot(
                text = "",
                selStart = 0,
                selEnd = 0,
                baseOffset = 0,
                isComplete = true,
                wasGhostPlaceholder = true,
            )
        }
        val selStart = before.length.coerceIn(0, clean.length)
        val selEnd = (before.length + selected.length).coerceIn(selStart, clean.length)
        return FieldSnapshot(
            text = clean,
            selStart = selStart,
            selEnd = selEnd,
            baseOffset = 0,
            isComplete = before.length < maxChars && after.length < maxChars,
        )
    }

    /** Convenience helper returning scrubbed text immediately before the cursor. */
    fun readBeforeCursor(
        ic: InputConnection?,
        packageName: String?,
        chars: Int,
    ): String {
        if (ic == null || chars <= 0) return ""
        val raw = runCatching { ic.getTextBeforeCursor(chars, 0)?.toString() }.getOrNull().orEmpty()
        return TextEditPlanner.effectiveFieldText(raw, packageName)
    }

    /** Scrubs an already-read raw buffer string at the border. */
    fun scrub(raw: String?, packageName: String?): String =
        TextEditPlanner.effectiveFieldText(raw, packageName)
}
