package com.fuseki.mcpheekeyboard.mcphee

import android.view.inputmethod.InputConnection

/**
 * Tracks an active Android IME composing span written via [InputConnection.setComposingText]
 * for continuous forward typing of a single word.
 *
 * Invariant: whenever [isActive] is true, [text] equals the entire active word held inside the
 * host editor's composing span (starting at a word boundary, with no trailing word characters
 * after the caret). Any non-word mutation, selection jump, or editor composing-span drop clears
 * or finishes the span so a subsequent `setComposingText` or `commitText` cannot duplicate or
 * overwrite unrelated characters.
 */
class ComposingWordState {
    private val buf = StringBuilder(32)

    var isActive: Boolean = false
        private set

    val text: String
        get() = if (isActive) buf.toString() else ""

    val length: Int
        get() = if (isActive) buf.length else 0

    fun matchesWord(word: String?): Boolean =
        isActive && word != null && buf.length == word.length && buf.toString() == word

    /**
     * Appends [ch] to the active composing span, or starts a new composing span when [canStartFresh]
     * is true (caller has verified the caret sits at a clean word boundary with no word chars
     * immediately before or after the caret).
     *
     * Returns true if the character was written via `setComposingText`, or false if composing was
     * inactive and [canStartFresh] was false (caller should commit normally via `commitText`) or
     * if the editor rejected `setComposingText`.
     */
    fun appendChar(ic: InputConnection, ch: Char, canStartFresh: Boolean): Boolean {
        if (!isActive) {
            if (!canStartFresh) return false
            buf.setLength(0)
            buf.append(ch)
            val ok = ic.setComposingText(buf.toString(), 1)
            if (ok) {
                isActive = true
            } else {
                buf.setLength(0)
            }
            return ok
        }
        buf.append(ch)
        val ok = ic.setComposingText(buf.toString(), 1)
        if (!ok) {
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
     * Returns null when composing is not active (caller should run normal Backspace deletion);
     * otherwise returns the editor's boolean acceptance result.
     */
    fun backspace(ic: InputConnection): Boolean? {
        if (!isActive || buf.isEmpty()) return null
        return if (buf.length == 1) {
            val ok = ic.commitText("", 1)
            if (ok) {
                buf.setLength(0)
                isActive = false
            }
            ok
        } else {
            val removed = buf[buf.length - 1]
            buf.setLength(buf.length - 1)
            val ok = ic.setComposingText(buf.toString(), 1)
            if (!ok) {
                buf.append(removed)
            }
            ok
        }
    }

    /**
     * Atomically replaces the active composing span with [replacement] via a single
     * `ic.commitText(replacement, 1)` call and clears local composing state.
     */
    fun commitReplacement(ic: InputConnection, replacement: String): Boolean {
        if (!isActive) return false
        val ok = ic.commitText(replacement, 1)
        isActive = false
        buf.setLength(0)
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
        isActive = false
        buf.setLength(0)
        return ic?.finishComposingText() ?: false
    }

    /**
     * Clears local composing state without issuing an editor IPC (use when the editor has already
     * ended the session or dropped its composing region).
     */
    fun resetLocalOnly() {
        isActive = false
        buf.setLength(0)
    }

    /**
     * Observes `onUpdateSelection` candidate bounds from the host editor.
     * Once all expected selection echoes have settled (`noPendingEchoes == true`), a reported
     * composing range of `(-1, -1)` proves the editor cleared/dropped the composing span; clears
     * local composing state so subsequent keystrokes never duplicate text.
     */
    fun observeEditorCandidates(
        candidatesStart: Int,
        candidatesEnd: Int,
        noPendingEchoes: Boolean,
    ): Boolean {
        if (!isActive) return false
        if (noPendingEchoes && candidatesStart < 0 && candidatesEnd < 0) {
            resetLocalOnly()
            return true
        }
        return false
    }
}
