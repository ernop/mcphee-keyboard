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
 */
class TapSurvivalTracker {

    data class SurvivalUpdate(
        val keptTokens: List<Int> = emptyList(),
        val failedTokens: List<Int> = emptyList(),
    ) {
        val isEmpty: Boolean get() = keptTokens.isEmpty() && failedTokens.isEmpty()
    }

    private var nextToken: Int = 1
    private val activeTokens = ArrayDeque<Pair<Char, Int>>(24)

    fun resetSession() {
        nextToken = 1
        activeTokens.clear()
    }

    fun clearActiveWord() {
        activeTokens.clear()
    }

    fun activeTokenCount(): Int = activeTokens.size

    fun recordCharTap(ch: Char): Int {
        val token = nextToken++
        activeTokens.addLast(ch to token)
        return token
    }

    /** Pops and returns the single tap token deleted by Backspace, or null if none is tracked. */
    fun onSingleBackspace(): Int? {
        if (activeTokens.isEmpty()) return null
        return activeTokens.removeLast().second
    }

    /** Drains all active-word tap tokens as failed (e.g. whole-word delete or erase). */
    fun onWordDeleted(): List<Int> = drainTokens()

    /** Drains all active-word tap tokens as surviving on an unchanged word boundary commit. */
    fun onWordCommittedUnchanged(): List<Int> = drainTokens()

    /**
     * Resolves survival for all currently tracked active-word taps when a word is finalized via
     * suggestion acceptance or auto-correction.
     */
    fun onWordFinalized(
        typedWord: String,
        finalWord: String,
        isAutoCorrect: Boolean,
    ): SurvivalUpdate {
        val tokens = drainTokens()
        if (tokens.isEmpty()) return SurvivalUpdate()
        val typedLow = typedWord.trim().lowercase(Locale.US)
        val finalLow = finalWord.trim().lowercase(Locale.US)
        val kept = typedLow.isNotEmpty() && (
            typedLow == finalLow ||
                (!isAutoCorrect && finalLow.startsWith(typedLow))
            )
        return if (kept) {
            SurvivalUpdate(keptTokens = tokens)
        } else {
            SurvivalUpdate(failedTokens = tokens)
        }
    }

    private fun drainTokens(): List<Int> {
        if (activeTokens.isEmpty()) return emptyList()
        val out = ArrayList<Int>(activeTokens.size)
        while (activeTokens.isNotEmpty()) {
            out.add(activeTokens.removeFirst().second)
        }
        return out
    }
}
