package com.fuseki.mcpheekeyboard.suggest

/**
 * Finds the words nearest to the presses of one word: those with as many letters, those with two neighbouring
 * letters pressed in the wrong order, and those with one press too many or one letter missed.
 */
internal class NearestWords(private val reading: PressReading) {
    /** The best words found in one way, best first, as places in the caller's lists. */
    class Best(private val most: Int) {
        val places = IntArray(most)
        private val fits = FloatArray(most)
        var size = 0
            private set

        /** What a word must exceed to be among them. */
        var bar = Float.NEGATIVE_INFINITY
            private set

        fun fitAt(i: Int): Float = fits[i]

        fun offer(place: Int, fit: Float) {
            if (fit <= bar) return
            var i = if (size < most) size++ else most - 1
            while (i > 0 && fits[i - 1] < fit) {
                fits[i] = fits[i - 1]
                places[i] = places[i - 1]
                i--
            }
            fits[i] = fit
            places[i] = place
            if (size == most) bar = fits[most - 1]
        }
    }

    private val n = reading.size
    private val fit = reading.fit

    /** The most that the presses from each on can add, and the ones before each. */
    private val after = FloatArray(n + 1)
    private val before = FloatArray(n + 1)

    init {
        for (i in n - 1 downTo 0) after[i] = after[i + 1] + reading.best[i]
        for (i in 0 until n) before[i + 1] = before[i] + reading.best[i]
    }

    // In the recorded words the one that was meant never stood further down than about the middle of these.
    val sameNumber = Best(30)
    val swapped = Best(8)
    val onePressTooMany = Best(15)
    val oneLetterMissed = Best(15)

    /** Looks through [words]; the place of the first one is [offset] in the lists. */
    fun search(words: WordsByLetters, offset: Int) {
        sameNumber(words, offset)
        if (n >= 2) oneSlip(words, offset, n, swapped, pressesTaken = 2, lettersTaken = 2)
        // A press too many in a word of two letters would leave one, and any key is near an `a` or an `i`.
        if (n >= 3) oneSlip(words, offset, n - 1, onePressTooMany, pressesTaken = 1, lettersTaken = 0)
        if (n >= 2) oneSlip(words, offset, n + 1, oneLetterMissed, pressesTaken = 0, lettersTaken = 1)
    }

    private fun sameNumber(words: WordsByLetters, offset: Int) {
        val places = words.placesOf(n)
        if (places.isEmpty()) return
        val letters = words.lettersOf(n)
        for (w in places.indices) {
            val bar = sameNumber.bar
            var sum = 0f
            var i = 0
            while (i < n) {
                sum += fit[i * 26 + letters[w * n + i]]
                i++
                if (sum + after[i] <= bar) break
            }
            if (i == n) sameNumber.offer(offset + places[w], sum)
        }
    }

    private val rest = FloatArray(n + 2)

    /**
     * Words of [m] letters with one slip somewhere: it takes [pressesTaken] presses and [lettersTaken] letters, and
     * the others stand in order before and after it. Two of each are swapped.
     */
    private fun oneSlip(words: WordsByLetters, offset: Int, m: Int, found: Best, pressesTaken: Int, lettersTaken: Int) {
        val places = words.placesOf(m)
        if (places.isEmpty()) return
        val letters = words.lettersOf(m)
        val last = m - lettersTaken
        for (w in places.indices) {
            val word = w * m
            val bar = found.bar
            // From the end: the first place where the slip can be with all that is after it still good enough.
            var first = last
            rest[last] = 0f
            while (first > 0) {
                val sum = rest[first] + fit[(first - 1 + pressesTaken) * 26 + letters[word + first - 1 + lettersTaken]]
                if (sum + before[first - 1 + pressesTaken] <= bar) break
                first--
                rest[first] = sum
            }
            // From the start: on until what is before it is no longer good enough.
            var sum = 0f
            var top = Float.NEGATIVE_INFINITY
            for (at in 0..last) {
                if (sum + after[at] <= bar) break
                if (at >= first) {
                    val slip = when {
                        lettersTaken + pressesTaken < 4 -> 0f
                        // The same letter twice is no swap.
                        letters[word + at] == letters[word + at + 1] -> Float.NEGATIVE_INFINITY
                        else -> fit[at * 26 + letters[word + at + 1]] + fit[at * 26 + 26 + letters[word + at]]
                    }
                    if (sum + slip + rest[at] > top) top = sum + slip + rest[at]
                }
                if (at < last) sum += fit[at * 26 + letters[word + at]]
            }
            found.offer(offset + places[w], top)
        }
    }
}
