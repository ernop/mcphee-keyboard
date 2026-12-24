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
        val spelled = words.map { word -> word.filter { it in 'a'..'z' } }
        val byCount = spelled.indices.groupBy { spelled[it].length }
        val most = spelled.maxOfOrNull { it.length } ?: 0
        places = Array(most + 1) { n -> byCount[n].orEmpty().toIntArray() }
        letters = Array(most + 1) { n ->
            val group = places[n]
            ByteArray(group.size * n) { (spelled[group[it / n]][it % n] - 'a').toByte() }
        }
    }

    fun placesOf(count: Int): IntArray = if (count in 1 until places.size) places[count] else NONE

    fun lettersOf(count: Int): ByteArray = letters[count]

    private companion object {
        val NONE = IntArray(0)
    }
}
