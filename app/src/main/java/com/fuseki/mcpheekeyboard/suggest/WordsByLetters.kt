package com.fuseki.mcpheekeyboard.suggest

/**
 * Words sorted by their number of letters, each group's letters in one array, so that all of them can be compared
 * with the presses at every key press. Apostrophes are left out: they are typed by no press.
 */
internal class WordsByLetters(words: List<String>) {
    /** For each number of letters, the places in the list of the words with so many, in its order. */
    private val places: Array<IntArray>

    /** ... and their letters one after another, 0 for `a`. */
    private val letters: Array<ByteArray>

    init {
        val counts = IntArray(words.size) { words[it].count { ch -> ch in 'a'..'z' } }
        val sizes = IntArray((counts.maxOrNull() ?: 0) + 1)
        for (count in counts) sizes[count]++
        places = Array(sizes.size) { IntArray(sizes[it]) }
        letters = Array(sizes.size) { ByteArray(sizes[it] * it) }
        val filled = IntArray(sizes.size)
        words.forEachIndexed { place, word ->
            val count = counts[place]
            var next = filled[count] * count
            places[count][filled[count]++] = place
            for (ch in word) if (ch in 'a'..'z') letters[count][next++] = (ch - 'a').toByte()
        }
    }

    fun placesOf(count: Int): IntArray = if (count in 1 until places.size) places[count] else NONE

    fun lettersOf(count: Int): ByteArray = letters[count]

    private companion object {
        val NONE = IntArray(0)
    }
}
