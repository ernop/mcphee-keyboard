package com.fuseki.mcpheekeyboard.mcphee

import com.fuseki.mcpheekeyboard.PrefsStore

/**
 * Transient 1-word temporary literal QWERTY ("Spell") session and token-level literal provenance.
 *
 * Pure Kotlin so lifecycle transitions are unit-testable without Android dependencies:
 * - Entering from an empty word moves to [State.ARMED] (no second tap needed).
 * - Entering mid-word moves straight to [State.ACTIVE] while the caller freezes the visible prefix.
 * - Typing a letter while [State.ARMED] moves to [State.ACTIVE].
 * - Deleting back to an empty word while [State.ACTIVE] returns to [State.ARMED] so a mistyped
 *   first letter can be replaced without tapping Spell again.
 * - Manually toggling Spell off before typing any letter disarms completely (`cancel`).
 *   Manually toggling Spell off mid-word restores the merged board (`exit_toggle`) while keeping
 *   [literalTokenLocked] true until that word ends so the partially-spelled token is never rewritten.
 * - Space, Enter, or word-ending punctuation exits after the boundary write succeeds (`exit_boundary`)
 *   and clears all token-level literal flags.
 * - Caps Lock on a merged board records [capsLockedMergedToken] per letter so the displayed reading
 *   is locked verbatim at the word boundary without disabling merged disambiguation mid-word.
 */
internal class LiteralQwertySession {

    enum class State {
        NONE,
        ARMED,
        ACTIVE,
    }

    data class ExitRecord(
        val action: String,
        val entryOperationId: String,
        val baseDesign: PrefsStore.QwertyDesign,
        val enteredMonoMs: Long,
        val downMonoMs: Long?,
        val lettersTyped: Int,
        val startedMidWord: Boolean,
    )

    var state: State = State.NONE
        private set

    var operationId: String? = null
        private set

    var baseDesign: PrefsStore.QwertyDesign? = null
        private set

    var enteredMonoMs: Long = 0L
        private set

    var downMonoMs: Long? = null
        private set

    var lettersTyped: Int = 0
        private set

    var startedMidWord: Boolean = false
        private set

    /** True while the active word retains literal intent even after toggling back to the merged board. */
    var literalTokenLocked: Boolean = false
        private set

    /** True when at least one letter in the current merged-board word was typed under manual Caps Lock. */
    var capsLockedMergedToken: Boolean = false
        private set

    /** True while the temporary QWERTY_CLASSIC board is currently active. */
    val isBoardActive: Boolean get() = state != State.NONE

    /** True while composing/reading should treat the active token as literal (Spell active or toggled mid-word). */
    val isLiteralWhileTyping: Boolean get() = isBoardActive || literalTokenLocked

    /** True when a word-ending boundary decision must lock the token verbatim. */
    val isLiteralAtBoundary: Boolean get() = isLiteralWhileTyping || capsLockedMergedToken

    /**
     * Enters Spell mode on top of [baseDesign]. Returns the new [operationId].
     */
    fun enter(
        baseDesign: PrefsStore.QwertyDesign,
        hasActiveWord: Boolean,
        operationId: String,
        nowMonoMs: Long,
        downMonoMs: Long? = null,
    ): String {
        this.baseDesign = baseDesign
        this.operationId = operationId
        this.enteredMonoMs = nowMonoMs
        this.downMonoMs = downMonoMs
        this.lettersTyped = 0
        this.startedMidWord = hasActiveWord
        this.state = if (hasActiveWord) State.ACTIVE else State.ARMED
        this.literalTokenLocked = true
        return operationId
    }

    /** Records an accepted word-character letter typed into the field. */
    fun onLetterTyped(inCapsLockOnMergedBoard: Boolean) {
        if (state == State.ARMED) {
            state = State.ACTIVE
        }
        if (state == State.ACTIVE) {
            lettersTyped++
        }
        if (inCapsLockOnMergedBoard) {
            capsLockedMergedToken = true
        }
    }

    /**
     * Called after Backspace succeeds. If [activeWordNowEmpty] is true and Spell is active,
     * returns to [State.ARMED] so a wrong initial letter can be retyped cleanly.
     */
    fun onBackspace(activeWordNowEmpty: Boolean) {
        if (activeWordNowEmpty) {
            capsLockedMergedToken = false
            if (state == State.ACTIVE) {
                state = State.ARMED
            } else if (!isBoardActive) {
                literalTokenLocked = false
            }
        }
    }

    /**
     * User tapped Spell while already active to return to the merged board.
     * Disarms completely when no letter was typed on an empty word; otherwise keeps token literal
     * until the word ends.
     */
    fun exitByToggle(): ExitRecord? {
        if (!isBoardActive) return null
        val action = if (lettersTyped == 0 && !startedMidWord) "cancel" else "exit_toggle"
        val keepLiteral = action == "exit_toggle"
        val record = buildExit(action)
        clearBoardState(keepLiteral = keepLiteral)
        return record
    }

    /** Word ended cleanly (Space, Enter, or word-ending punctuation succeeded). */
    fun onWordBoundaryCommitted(): ExitRecord? {
        val record = if (isBoardActive) buildExit("exit_boundary") else null
        clearAll()
        return record
    }

    /** Cancels Spell and clears token literal flags (field change, caret jump, voice, paste, whole insert, layout change). */
    fun exit(action: String): ExitRecord? {
        val record = if (isBoardActive) buildExit(action) else null
        clearAll()
        return record
    }

    /** Clears non-Spell token flags when a word ends or caret moves outside the token without cancelling an armed Spell board. */
    fun clearTokenFlagsOnly() {
        if (!isBoardActive) {
            literalTokenLocked = false
        }
        capsLockedMergedToken = false
    }

    private fun buildExit(action: String): ExitRecord = ExitRecord(
        action = action,
        entryOperationId = operationId.orEmpty(),
        baseDesign = checkNotNull(baseDesign),
        enteredMonoMs = enteredMonoMs,
        downMonoMs = downMonoMs,
        lettersTyped = lettersTyped,
        startedMidWord = startedMidWord,
    )

    private fun clearBoardState(keepLiteral: Boolean) {
        state = State.NONE
        operationId = null
        baseDesign = null
        enteredMonoMs = 0L
        downMonoMs = null
        lettersTyped = 0
        startedMidWord = false
        if (!keepLiteral) {
            literalTokenLocked = false
        }
    }

    private fun clearAll() {
        clearBoardState(keepLiteral = false)
        capsLockedMergedToken = false
    }
}

/**
 * Tracks per-character explicit literal choices (`long_press`, `literal_flick`, `literal_qwerty`)
 * inside the active word so `ui_events.control_id = "literal_choice"` can attribute `removed`,
 * `replaced`, and `retained` outcomes directly to the originating key's `operation_id`.
 */
internal class LiteralChoiceTracker {

    data class ChoiceOutcome(
        val action: String,
        val keyOperationId: String,
        val sourceEventType: String,
    )

    private data class Slot(
        val ch: Char,
        val keyOperationId: String?,
        val sourceEventType: String?,
    )

    private val slots = ArrayDeque<Slot>(24)

    fun recordLetter(ch: Char, keyOperationId: String?, sourceEventType: String?) {
        slots.addLast(Slot(ch, keyOperationId, sourceEventType))
    }

    fun onSingleBackspace(applied: Boolean): ChoiceOutcome? {
        if (!applied) {
            slots.clear()
            return null
        }
        val popped = slots.removeLastOrNull() ?: return null
        val opId = popped.keyOperationId ?: return null
        return ChoiceOutcome("removed", opId, popped.sourceEventType.orEmpty())
    }

    fun onWordDeleted(applied: Boolean): List<ChoiceOutcome> {
        val drained = drain()
        if (!applied) return emptyList()
        return drained.mapNotNull { slot ->
            slot.keyOperationId?.let { ChoiceOutcome("removed", it, slot.sourceEventType.orEmpty()) }
        }
    }

    fun onWordFinalized(applied: Boolean, finalWord: String): List<ChoiceOutcome> {
        val drained = drain()
        if (!applied || drained.isEmpty()) return emptyList()
        val finalLow = finalWord.trim().lowercase()
        val out = ArrayList<ChoiceOutcome>()
        for (i in drained.indices) {
            val slot = drained[i]
            val opId = slot.keyOperationId ?: continue
            val kept = i < finalLow.length && finalLow[i] == slot.ch.lowercaseChar()
            out.add(ChoiceOutcome(if (kept) "retained" else "replaced", opId, slot.sourceEventType.orEmpty()))
        }
        return out
    }

    /** External edit or caret move makes attribution unknown: drop without fabricating outcomes. */
    fun clearUnknown() {
        slots.clear()
    }

    private fun drain(): List<Slot> {
        if (slots.isEmpty()) return emptyList()
        val out = ArrayList<Slot>(slots.size)
        while (slots.isNotEmpty()) out.add(slots.removeFirst())
        return out
    }
}
