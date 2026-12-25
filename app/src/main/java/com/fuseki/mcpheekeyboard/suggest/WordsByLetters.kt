package com.fuseki.mcpheekeyboard.suggest

/**
 * The [words] at the places that [order] has, in the order of their letters ([letterOrderOf]) and grouped by how many these are.
 * So a search for the words nearest to some presses goes through a beginning that many words share only once, and leaves all of
 * them together where it does not fit.
 */
internal class WordsByLetters(words: List<String>, order: IntArray = letterOrderOf(words)) {
    /** Words of [count] letters, sorted by them. */
    class Group(
        val count: Int,
        /** The place of each in the list the words came in. */
        val places: IntArray,
        /** Their letters one after another, 0 for `a`. */
        val letters: ByteArray,
    ) {
        /** The first of these places; null when there are no words. */
        val first: Int? = places.minOrNull()

        /** How many letters each has in common with the word before it, up to the first that differs. */
        val shared = ShortArray(places.size) { w ->
            var same = 0
            if (w > 0) while (same < count && letters[w * count + same] == letters[(w - 1) * count + same]) same++
            same.toShort()
        }
    }

    private val groups: Array<Group>

    init {
        val counts = IntArray(order.size) { words[order[it]].count { ch -> ch != '\'' } }
        val sizes = IntArray((counts.maxOrNull() ?: 0) + 1)
        for (count in counts) sizes[count]++
        val places = Array(sizes.size) { IntArray(sizes[it]) }
        val letters = Array(sizes.size) { ByteArray(sizes[it] * it) }
        val filled = IntArray(sizes.size)
        order.forEachIndexed { i, place ->
            val count = counts[i]
            var next = filled[count] * count
            places[count][filled[count]++] = place
            for (ch in words[place]) if (ch != '\'') letters[count][next++] = (ch - 'a').toByte()
        }
        groups = Array(sizes.size) { count -> if (sizes[count] == 0) NONE else Group(count, places[count], letters[count]) }
    }

    /** The words of [count] letters. */
    fun of(count: Int): Group = if (count in 1 until groups.size) groups[count] else NONE

    private companion object {
        val NONE = Group(0, IntArray(0), ByteArray(0))
    }
}
