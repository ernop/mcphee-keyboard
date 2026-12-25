package com.fuseki.mcpheekeyboard.suggest

import kotlin.math.max
import kotlin.math.round

/**
 * Finds the words nearest to the presses of one word: those with as many letters, those with two neighbouring
 * letters pressed in the wrong order, and those with one press too many or one letter missed.
 */
internal class NearestWords(reading: PressReading) {
    /** The words that fit best, best first, as places in the caller's list; of words that fit alike those that stand first in it. */
    class Best(private val most: Int) {
        val places = IntArray(most)
        private val fits = FloatArray(most)
        var size = 0
            private set

        /** What a word must reach to be among them. */
        var bar = Float.NEGATIVE_INFINITY
            private set

        fun fitAt(i: Int): Float = fits[i]

        fun offer(place: Int, fit: Float) {
            if (fit < bar || (fit == bar && (size < most || place > places[most - 1]))) return
            var i = if (size < most) size++ else most - 1
            while (i > 0 && (fits[i - 1] < fit || (fits[i - 1] == fit && places[i - 1] > place))) {
                fits[i] = fits[i - 1]
                places[i] = places[i - 1]
                i--
            }
            fits[i] = fit
            places[i] = place
            if (size == most) bar = fits[most - 1]
        }
    }

    /** The nearest words of one or more lists, at most so many of each kind. */
    class Found(sameNumber: Int, swapped: Int, onePressTooMany: Int, oneLetterMissed: Int) {
        val sameNumber = Best(sameNumber)
        val swapped = Best(swapped)
        val onePressTooMany = Best(onePressTooMany)
        val oneLetterMissed = Best(oneLetterMissed)

        inline fun forEach(action: (place: Int) -> Unit) {
            for (best in arrayOf(sameNumber, swapped, onePressTooMany, oneLetterMissed)) for (i in 0 until best.size) action(best.places[i])
        }
    }

    private val n = reading.size

    /** [PressReading.fit], rounded to steps that add up without error: words that fit alike come out alike, in whatever order their letters are added. */
    private val fit = FloatArray(n * 26) { round(reading.fit[it] * STEPS) / STEPS }

    /** The most that each press can add, and all presses from each on. */
    private val best = FloatArray(n) { press -> (0 until 26).fold(0f) { most, letter -> max(most, fit[press * 26 + letter]) } }
    private val after = FloatArray(n + 1)

    /** For each number of letters from the start of the word in hand, how well they fit the presses in order, and with the slip among them. */
    private val inOrder = FloatArray(n + 2)
    private val slipped = FloatArray(n + 2)

    init {
        for (i in n - 1 downTo 0) after[i] = after[i + 1] + best[i]
    }

    /** Looks through [words]; the place of the first one is [offset] in the lists of [found]. */
    fun search(words: WordsByLetters, found: Found, offset: Int = 0) {
        inOrder(words.of(n), from = 0, found.sameNumber, most = 0f) { place, fit -> found.sameNumber.offer(offset + place, fit) }
        if (n >= 2) oneSlip(words.of(n), pressesTaken = 2, lettersTaken = 2, found.swapped, offset)
        // A press too many in a word of two letters would leave one, and any key is near an `a` or an `i`.
        if (n >= 3) oneSlip(words.of(n - 1), pressesTaken = 1, lettersTaken = 0, found.onePressTooMany, offset)
        if (n >= 2) oneSlip(words.of(n + 1), pressesTaken = 0, lettersTaken = 1, found.oneLetterMissed, offset)
    }

    /**
     * Looks for the words that have a letter for each of [count] presses from [from] on, by how well they fit together with their
     * [frequency]. The words are listed by that, the most frequent first.
     */
    fun searchPart(words: WordsByLetters, from: Int, count: Int, found: Best, frequency: (place: Int) -> Float) {
        val group = words.of(count)
        val first = group.first ?: return
        inOrder(group, from, found, most = frequency(first)) { place, fit -> found.offer(place, fit + frequency(place)) }
    }

    /** Words with a letter for each press from [from] on. [offer] adds [most] at the most to how well one fits. */
    private inline fun inOrder(group: WordsByLetters.Group, from: Int, found: Best, most: Float, offer: (place: Int, fit: Float) -> Unit) {
        val rest = after[from + group.count]
        inOrder[0] = 0f
        eachWord(
            group,
            found,
            step = { j, letter, _ ->
                inOrder[j + 1] = inOrder[j] + fit[(from + j) * 26 + letter]
                inOrder[j + 1] + (after[from + j + 1] - rest) + most
            },
            end = { place -> offer(place, inOrder[group.count]) },
        )
    }

    /**
     * Words with one slip somewhere: it takes [pressesTaken] presses and [lettersTaken] letters, and the others stand in
     * order before and after it. Two of each are swapped.
     */
    private fun oneSlip(group: WordsByLetters.Group, pressesTaken: Int, lettersTaken: Int, found: Best, offset: Int) {
        val ahead = pressesTaken - lettersTaken
        val swap = lettersTaken == 2
        inOrder[0] = 0f
        // The press too many can be the first one.
        slipped[0] = if (lettersTaken == 0) 0f else Float.NEGATIVE_INFINITY
        eachWord(
            group,
            found,
            step = { j, letter, last ->
                val here = if (j < n) inOrder[j] + fit[j * 26 + letter] else Float.NEGATIVE_INFINITY
                val slip = when {
                    !swap -> if (lettersTaken == 0) here else inOrder[j]
                    // The same letter twice is no swap.
                    j == 0 || letter == last -> Float.NEGATIVE_INFINITY
                    else -> inOrder[j - 1] + fit[(j - 1) * 26 + letter] + fit[j * 26 + last]
                }
                inOrder[j + 1] = here
                slipped[j + 1] = if (j + ahead < 0) slip else max(slip, slipped[j] + fit[(j + ahead) * 26 + letter])
                var most = max(if (j < n) here + after[j + 1] else here, slipped[j + 1] + after[j + 1 + ahead])
                // This letter may have been typed after the next one.
                if (swap && j + 1 < n) most = max(most, inOrder[j] + best[j] + fit[(j + 1) * 26 + letter] + after[j + 2])
                most
            },
            end = { place -> found.offer(offset + place, slipped[group.count]) },
        )
    }

    /**
     * Goes through the words of [group] letter by letter. [step] gets the number of a letter in its word, the letter and the one
     * before it, and tells the most that a word with this beginning can reach. Where that is below the bar of [found], all words with
     * this beginning are left out. [end] gets the others.
     */
    private inline fun eachWord(group: WordsByLetters.Group, found: Best, step: (j: Int, letter: Int, last: Int) -> Float, end: (place: Int) -> Unit) {
        val count = group.count
        val letters = group.letters
        // The number of letters in the beginning that was given up last, or more than a word has.
        val none = count + 1
        var givenUp = none
        for (w in group.places.indices) {
            var j = group.shared[w].toInt()
            if (j >= givenUp) continue
            givenUp = none
            val word = w * count
            while (j < count) {
                val most = step(j, letters[word + j].toInt(), if (j > 0) letters[word + j - 1].toInt() else -1)
                j++
                if (most < found.bar) {
                    givenUp = j
                    break
                }
            }
            if (givenUp == none) end(group.places[w])
        }
    }

    private companion object {
        const val STEPS = 1024f
    }
}
