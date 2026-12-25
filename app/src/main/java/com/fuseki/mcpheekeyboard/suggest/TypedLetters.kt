package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import kotlin.math.abs

/**
 * What each letter of a typed word says on a board. Where a key carries several letters, a tap types
 * the key's one tap letter whichever was meant, so that letter only names the key: it is *open*. A
 * letter picked from the key's popup is *chosen*. Every other letter is the letter typed, or the
 * letter of a word put in whole.
 */
class TypedLetters private constructor(
    private val open: BooleanArray,
    private val chosen: BooleanArray,
    /** True when letters were picked on the keys that carry several until none of the word's letters was open. */
    val isSpelledOut: Boolean,
    private val geometry: KeyGeometry,
) {
    /** True when some letter only names its key, so the string typed is not evidence of a word. */
    val hasOpen: Boolean = open.any { it }

    /** True when some letter was picked from a popup: the user is spelling the word out. */
    val hasChosen: Boolean = chosen.any { it }

    /** True when [word] (lowercase) has the same letters here, an open letter standing for any letter of its key. */
    fun reads(word: String, typed: String, from: Int = 0): Boolean {
        for (i in from until typed.length) {
            if (word[i] != typed[i] && !(open[i] && geometry.sameKey(word[i], typed[i]))) return false
        }
        return true
    }

    /** True when the same keys type [word] and it keeps every chosen letter of [typed] in its place. */
    fun sameKeys(word: String, typed: String): Boolean =
        typed.indices.all { word[it] == typed[it] || (!chosen[it] && geometry.sameKey(word[it], typed[it])) }

    /**
     * True when [word] keeps every chosen letter of [typed]. A [completion] or a word with as many
     * letters keeps them in their places; a word with letters more or fewer keeps them in order,
     * moved no further than that difference. Apostrophes and spaces are not letters here.
     */
    fun keepsChosen(word: String, typed: String, completion: Boolean): Boolean {
        if (chosen.none { it }) return true
        val letters = word.filter { it.isLetter() }
        val places = typed.indices.filter { typed[it].isLetter() }
        val shift = if (completion) 0 else abs(letters.length - places.size)
        var next = 0
        for (n in places.indices) {
            if (!chosen[places[n]]) continue
            val at = (maxOf(next, n - shift)..minOf(letters.lastIndex, n + shift)).firstOrNull { letters[it] == typed[places[n]] } ?: return false
            next = at + 1
        }
        return true
    }

    companion object {
        /**
         * The letters of [word], typed by [presses], one per letter ([TapStreamBuffer.pressesOf]), or none.
         *
         * Letters whose press is not known are decided where the letters on the screen follow the word ([lettersFollow]):
         * no key letters are left standing there. As touched they count as tapped, unless one of them is a letter no tap
         * types: then they were put there as a word (a correction, a paste).
         */
        fun of(word: String, presses: List<TapStreamBuffer.Entry>, geometry: KeyGeometry, lettersFollow: Boolean): TypedLetters {
            check(presses.isEmpty() || presses.size == word.length) { "PRESSES_DO_NOT_MATCH_WORD" }
            val known = BooleanArray(word.length) { presses.isNotEmpty() && presses[it].isKnown }
            val chosen = BooleanArray(word.length) { presses.isNotEmpty() && presses[it].chosen }
            val whole = BooleanArray(word.length) { presses.isNotEmpty() && presses[it].whole }
            val othersDecided = lettersFollow ||
                word.indices.any { !known[it] && geometry.isMergedChar(word[it]) && !geometry.isTapOnMergedKey(word[it]) }
            val open = BooleanArray(word.length) {
                geometry.isTapOnMergedKey(word[it]) && !chosen[it] && !whole[it] && (known[it] || !othersDecided)
            }
            val spelledOut = open.none { it } && word.indices.any { chosen[it] && geometry.isMergedChar(word[it]) }
            return TypedLetters(open, chosen, spelledOut, geometry)
        }
    }
}
