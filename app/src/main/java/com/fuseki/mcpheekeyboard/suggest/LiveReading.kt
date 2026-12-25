package com.fuseki.mcpheekeyboard.suggest

import kotlin.math.ln

/**
 * Which letters stand on the screen for the presses of a word that is not finished. After every press the strings of as
 * many letters are weighed: how well the presses fit them ([TouchChances]), and how likely a word is to begin with them or
 * to be them after the word before ([BeginningOdds]). The best one is shown, but letters that stand there already change
 * only when it leads the best one that keeps them by more than the rule's lead, and never while it is not known what stands there.
 *
 * What was found for the presses so far is kept, so that one more takes little time.
 */
internal class LiveReading(
    after: BeginningOdds.After,
    private val touches: TouchChances,
    private val rule: MeantWordRule.WhileTyping,
) {
    private inner class Candidate(
        val beginning: BeginningOdds.After.Beginning,
        /** The log of the chance of the presses when these letters are meant. */
        val touch: Float,
    ) {
        val letters: String get() = beginning.letters
        val number: Float = touch + ln(beginning.begins + rule.whole * beginning.whole + LEAST).toFloat()
    }

    private val presses = ArrayList<TapStreamBuffer.Entry>()

    /** By press and letter ([letterIndex]), the log of the chance of the press when the letter is meant. */
    private val fits = ArrayList<FloatArray>()

    /** By number of presses, the best candidates. */
    private val kept = arrayListOf(listOf(Candidate(after.start, 0f)))

    /** One more letter makes letters less likely, or likelier by this at the most, when it completes a word. */
    private val mostGained = ln(1 + rule.whole)

    /**
     * The letters to show for [typed], one press for each letter or apostrophe, in lowercase. [onScreen] stands there now for
     * all of them but the last, and stays as it is unless it [mayChange].
     */
    fun read(typed: List<TapStreamBuffer.Entry>, onScreen: String, mayChange: Boolean): String {
        require(typed.isNotEmpty() && onScreen.length == typed.size - 1) { "${typed.size} presses behind ${onScreen.length} letters" }
        // The last press is always read again: what stands on the screen before it may be new.
        var same = 0
        while (same < minOf(presses.size, typed.size - 1) && presses[same] == typed[same]) same++
        while (presses.size > same) {
            presses.removeAt(presses.size - 1)
            fits.removeAt(fits.size - 1)
            kept.removeAt(kept.size - 1)
        }
        var weighed = emptyList<Candidate>()
        for (k in same until typed.size) weighed = add(typed[k], onScreen.take(k))
        val best = weighed.first()
        val stays = weighed.first { it.letters.startsWith(onScreen) }
        return (if (mayChange && best.number - stays.number > rule.lead) best else stays).letters
    }

    /** What was weighed for the presses up to this one, best first. */
    private fun add(press: TapStreamBuffer.Entry, onScreen: String): List<Candidate> {
        val key = press.ch.lowercaseChar()
        val fit = FloatArray(APOSTROPHE + 1)
        // An apostrophe is typed on purpose.
        val isCertain = key == '\'' || press.isCertain
        if (isCertain) {
            for (letter in fit.indices) if (letter != letterIndex(key)) fit[letter] = PressReading.IMPOSSIBLE
        } else {
            touches.ofPoint(checkNotNull(press.point) { "PLACE_OF_PRESS_NOT_KNOWN" }, fit, 0)
        }
        val letters = if (isCertain) listOf(letterIndex(key)) else ALL
        // What stands on the screen is weighed even when it is none of the best.
        val before = kept.last().let { best -> if (best.any { it.letters == onScreen }) best else best + candidate(onScreen) }
        val next = ArrayList<Candidate>()
        val best = NearestWords.Best(KEPT)
        for (candidate in before) for (added in letters) {
            // Most letters are too far from the finger to look up the words with them.
            if (candidate.number + mostGained + fit[added] < best.bar && candidate.letters != onScreen) continue
            next += Candidate(candidate.beginning.with(added), candidate.touch + fit[added]).also { best.offer(next.size, it.number) }
        }
        next.sortByDescending { it.number }
        presses += press
        fits += fit
        kept += next.take(KEPT)
        return next
    }

    private fun candidate(letters: String): Candidate = letters.foldIndexed(kept.first().single()) { k, candidate, letter ->
        Candidate(candidate.beginning.with(letterIndex(letter)), candidate.touch + fits[k][letterIndex(letter)])
    }

    private companion object {
        /** So many are kept after each press; twice as many change nothing. */
        const val KEPT = 30
        const val LEAST = 1e-30
        val ALL = (0 until 26).toList()
    }
}
