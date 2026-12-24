package com.fuseki.mcpheekeyboard.mcphee

import android.view.inputmethod.InputConnection

/**
 * Tracks an active Android IME composing span written via [InputConnection.setComposingText]
 * for continuous forward typing of a single word.
 *
 * Invariant: whenever [isActive] is true, [text] equals the entire active word held inside the
 * host editor's composing span (starting at a word boundary, with no trailing word characters
 * after the caret), unless the editor has dropped that span. Any non-word mutation or selection
 * jump finishes the span so a subsequent `setComposingText` or `commitText` cannot duplicate or
 * overwrite unrelated characters.
 *
 * The whole buffer is sent again only while the span is owned: the editor's report for the latest
 * write showed a span of the buffer's length. A host that drops the span inserts a resent buffer
 * as new text (`a` then `ab` gives `aab`), so an unconfirmed span is finished, never reused. It is
 * also never just forgotten: an editor that still has it would replace it with the next text.
 */
class ComposingWordState {
    private val buf = StringBuilder(32)

    var isActive: Boolean = false
        private set

    /** The editor reported a span matching the latest write, with no later write awaiting its report. */
    var ownsSpan: Boolean = false
        private set

    val text: String
        get() = if (isActive) buf.toString() else ""

    val length: Int
        get() = if (isActive) buf.length else 0

    fun matchesWord(word: String?): Boolean =
        isActive && ownsSpan && word != null && buf.length == word.length && buf.toString() == word

    /**
     * Appends [ch] to the active composing span, or starts a new composing span when [canStartFresh]
     * is true (caller has verified the caret sits at a clean word boundary with no word chars
     * immediately before or after the caret).
     *
     * Returns true if the character was written via `setComposingText`, or false if composing was
     * inactive and [canStartFresh] was false, if the span is not confirmed as owned (the span is
     * then finished), or if the editor rejected `setComposingText`. On false the caller commits the
     * character normally via `commitText`.
     */
    fun appendChar(ic: InputConnection, ch: Char, canStartFresh: Boolean): Boolean {
        if (!isActive) {
            if (!canStartFresh) return false
            buf.setLength(0)
            buf.append(ch)
            val ok = ic.setComposingText(buf.toString(), 1)
            if (ok) {
                isActive = true
                ownsSpan = false
            } else {
                buf.setLength(0)
            }
            return ok
        }
        if (!ownsSpan) {
            finish(ic)
            return false
        }
        buf.append(ch)
        val ok = ic.setComposingText(buf.toString(), 1)
        if (ok) {
            ownsSpan = false
        } else {
            buf.setLength(buf.length - 1)
            finish(ic)
        }
        return ok
    }

    /**
     * Deletes the last character from the active composing span. Shrinking from length 1 to 0
     * calls `commitText("", 1)` to remove the last character and close the composing span in one
     * atomic step.
     *
     * Returns null when composing is not active or the span is not confirmed as owned (the span
     * is then finished; caller should run normal Backspace deletion); otherwise returns the
     * editor's boolean acceptance result. A rejected write finishes the span.
     */
    fun backspace(ic: InputConnection): Boolean? {
        if (!isActive || buf.isEmpty()) return null
        if (!ownsSpan) {
            finish(ic)
            return null
        }
        val ok = if (buf.length == 1) {
            ic.commitText("", 1)
        } else {
            ic.setComposingText(buf.substring(0, buf.length - 1), 1)
        }
        when {
            !ok -> finish(ic)
            buf.length == 1 -> resetLocalOnly()
            else -> {
                buf.setLength(buf.length - 1)
                ownsSpan = false
            }
        }
        return ok
    }

    /**
     * Atomically replaces the owned composing span with [replacement] via a single
     * `ic.commitText(replacement, 1)` call and clears local composing state. The span is finished
     * afterwards too, so an editor that refused or ignored the commit keeps no span for later
     * typing to overwrite.
     */
    fun commitReplacement(ic: InputConnection, replacement: String): Boolean {
        if (!isActive || !ownsSpan) return false
        val ok = ic.commitText(replacement, 1)
        resetLocalOnly()
        ic.finishComposingText()
        return ok
    }

    /**
     * Finalizes the active composing span in the editor (`finishComposingText`) and clears local
     * composing state. No-op when not composing.
     */
    fun finish(ic: InputConnection?): Boolean {
        if (!isActive) {
            buf.setLength(0)
            return false
        }
        resetLocalOnly()
        return ic?.finishComposingText() ?: false
    }

    /**
     * Clears local composing state without issuing an editor IPC (use when the editor has already
     * ended the session or closed the span with the last write).
     */
    fun resetLocalOnly() {
        isActive = false
        ownsSpan = false
        buf.setLength(0)
    }

    /**
     * Observes `onUpdateSelection` candidate bounds from the host editor. Once all expected
     * selection echoes have settled (`noPendingEchoes == true`) the report describes the latest
     * write, as far as its caret tells: a span of the buffer's length confirms ownership, another
     * one or none takes it away. That does not prove the span dropped, because a report from before
     * the write can show the same caret. So the word stays active, and the next key finishes the
     * span or, once a later report confirms it, composes on.
     */
    fun observeEditorCandidates(candidatesStart: Int, candidatesEnd: Int, noPendingEchoes: Boolean) {
        if (!isActive || !noPendingEchoes) return
        ownsSpan = candidatesStart >= 0 && candidatesEnd - candidatesStart == buf.length
    }
}
