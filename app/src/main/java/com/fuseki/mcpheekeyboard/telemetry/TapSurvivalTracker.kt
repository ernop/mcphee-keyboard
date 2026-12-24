package com.fuseki.mcpheekeyboard.telemetry

import java.util.Locale

/**
 * Pure-Kotlin per-press tap survival tracker.
 *
 * Assigns each physical character tap a monotonic per-session [tapToken] so that:
 * - Single-character Backspace marks ONLY the deleted tap `survived = 0`, never earlier kept taps
 *   and never letting a later Space resurrect the deleted tap as `survived = 1`.
 * - Pure prefix completions (e.g. `th` -> `thought`) mark the accurate prefix taps `survived = 1`.
 * - Typo replacements and auto-corrections conservatively mark replaced taps `survived = 0`.
 * - A tap on a key that types several letters (a merged key such as `q·w·e·r`) hits its key when the
 *   final word has any of that key's letters in its place, so `ee` -> `we` keeps both taps.
 */
class TapSurvivalTracker {

    data class SurvivalUpdate(
        val keptTokens: List<Int> = emptyList(),
        val failedTokens: List<Int> = emptyList(),
    ) {
        val isEmpty: Boolean get() = keptTokens.isEmpty() && failedTokens.isEmpty()
    }

    /**
     * One tracked tap: the character it typed and every letter its key types, lowercase. A letter
     * picked from a popup has no [token], because no tap of it can hit or miss.
     */
    private class TrackedTap(val ch: Char, val keyLetters: String, val token: Int?)

    private var nextToken: Int = 1
    private val activeTokens = ArrayDeque<TrackedTap>(24)

    fun resetSession() {
        nextToken = 1
        activeTokens.clear()
    }

    fun clearActiveWord() {
        activeTokens.clear()
    }

    fun activeTokenCount(): Int = activeTokens.size

    /**
     * Tracks a tap that typed [ch] on a key that types [keyLetters]: the key's merged letters, or
     * just [ch] for a key with one letter.
     */
    fun recordCharTap(ch: Char, keyLetters: String): Int {
        val token = nextToken++
        activeTokens.addLast(TrackedTap(ch, keyLetters.lowercase(Locale.US), token))
        return token
    }

    /** Tracks a letter picked from a popup, so that the taps around it keep their places in the word. */
    fun recordPickedChar(ch: Char) {
        activeTokens.addLast(TrackedTap(ch, ch.lowercase(), token = null))
    }

    /** Pops and returns the single tap token deleted by Backspace, or null if it deleted no tracked tap. */
    fun onSingleBackspace(): Int? = activeTokens.removeLastOrNull()?.token

    /**
     * Resolves a single-character Backspace ONLY when the editor applied the deletion; otherwise
     * clears active tracking without emitting kept/failed outcomes so uncertainty (`survived=NULL`)
     * is preserved.
     */
    fun onSingleBackspaceIfApplied(applied: Boolean): SurvivalUpdate {
        if (!applied) {
            clearActiveWord()
            return SurvivalUpdate()
        }
        val deleted = onSingleBackspace() ?: return SurvivalUpdate()
        return SurvivalUpdate(failedTokens = listOf(deleted))
    }

    /** Drains all active-word tap tokens as failed (e.g. whole-word delete or erase). */
    fun onWordDeleted(): List<Int> = drainTokens()

    /** Outcome-gated whole-word deletion; preserves uncertainty when the editor rejects the edit. */
    fun onWordDeletedIfApplied(applied: Boolean): SurvivalUpdate {
        if (!applied) {
            clearActiveWord()
            return SurvivalUpdate()
        }
        return SurvivalUpdate(failedTokens = onWordDeleted())
    }

    /** Drains all active-word tap tokens as surviving on an unchanged word boundary commit. */
    fun onWordCommittedUnchanged(): List<Int> = drainTokens()

    /** Outcome-gated unchanged-word commit; preserves uncertainty when the editor rejects the edit. */
    fun onWordCommittedUnchangedIfApplied(applied: Boolean): SurvivalUpdate {
        if (!applied) {
            clearActiveWord()
            return SurvivalUpdate()
        }
        return SurvivalUpdate(keptTokens = onWordCommittedUnchanged())
    }

    /**
     * Resolves survival for all currently tracked active-word taps when a word is finalized via
     * suggestion acceptance or auto-correction.
     */
    fun onWordFinalized(
        typedWord: String,
        finalWord: String,
        isAutoCorrect: Boolean,
    ): SurvivalUpdate {
        val taps = drainTaps()
        if (taps.isEmpty()) return SurvivalUpdate()
        val tokens = taps.mapNotNull { it.token }
        val typedLow = typedWord.trim().lowercase(Locale.US)
        val finalLow = finalWord.trim().lowercase(Locale.US)
        val kept = typedLow.isNotEmpty() && keysTypedFinalWord(taps, typedLow, finalLow, allowCompletion = !isAutoCorrect)
        return if (kept) {
            SurvivalUpdate(keptTokens = tokens)
        } else {
            SurvivalUpdate(failedTokens = tokens)
        }
    }

    /**
     * Outcome-gated word finalization: resolves survival ONLY after the editor accepted the
     * suggestion or auto-correction. When [applied] is false, clears active tracking and returns
     * an empty update so tap rows remain `survived = NULL`.
     */
    fun onWordFinalizedIfApplied(
        applied: Boolean,
        typedWord: String,
        finalWord: String,
        isAutoCorrect: Boolean,
    ): SurvivalUpdate {
        if (!applied) {
            clearActiveWord()
            return SurvivalUpdate()
        }
        return onWordFinalized(typedWord = typedWord, finalWord = finalWord, isAutoCorrect = isAutoCorrect)
    }

    /**
     * True when every typed position got its final letter: the letter typed there or, when the
     * tracked [taps] typed the whole word, any other letter of the key pressed for it. The final
     * word may run on past the typed word only when [allowCompletion].
     */
    private fun keysTypedFinalWord(
        taps: List<TrackedTap>,
        typedLow: String,
        finalLow: String,
        allowCompletion: Boolean,
    ): Boolean {
        if (finalLow.length < typedLow.length) return false
        if (!allowCompletion && finalLow.length != typedLow.length) return false
        val tapsTypedWord = taps.size == typedLow.length &&
            taps.indices.all { taps[it].ch.lowercaseChar() == typedLow[it] }
        for (i in typedLow.indices) {
            val want = finalLow[i]
            if (want == typedLow[i]) continue
            if (!tapsTypedWord || want !in taps[i].keyLetters) return false
        }
        return true
    }

    private fun drainTokens(): List<Int> = drainTaps().mapNotNull { it.token }

    private fun drainTaps(): List<TrackedTap> {
        if (activeTokens.isEmpty()) return emptyList()
        val out = ArrayList<TrackedTap>(activeTokens.size)
        while (activeTokens.isNotEmpty()) {
            out.add(activeTokens.removeFirst())
        }
        return out
    }
}
