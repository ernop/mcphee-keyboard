package com.fuseki.mcpheekeyboard.suggest

/**
 * Words in the order of their letters ([letterOrderOf]), with what each counts for: all that begin alike stand together, so
 * what they count for together is the difference of two sums.
 */
internal class WordsByBeginning private constructor(
    private val letters: Array<String>,
    /** By place, and for the end, what the words before it count for. */
    private val sums: DoubleArray,
    /** What each of the words counts for that is written with an apostrophe, which is none of its [letters]. */
    val withApostrophe: Map<String, Double>,
) {
    val size: Int get() = letters.size

    /** What the words from the place [from] on count for, up to the one before [until]. */
    fun share(from: Int, until: Int): Double = sums[until] - sums[from]

    /**
     * Among the words from [from] until [until], which share their first [depth] letters, the place of the first that goes on
     * with [letter] or a later one. The word of no more letters stands before all of these.
     */
    fun first(from: Int, until: Int, depth: Int, letter: Char): Int {
        var low = from
        var high = until
        while (low < high) {
            val middle = (low + high) ushr 1
            val word = letters[middle]
            if (word.length <= depth || word[depth] < letter) low = middle + 1 else high = middle
        }
        return low
    }

    companion object {
        /** The [words] at the places that [order] has, each counted by its place there. */
        inline fun of(words: List<String>, order: IntArray, share: (word: Int) -> Double): WordsByBeginning {
            val sums = DoubleArray(order.size + 1)
            val withApostrophe = HashMap<String, Double>()
            val letters = Array(order.size) { i ->
                val word = words[order[i]]
                val counts = share(order[i])
                sums[i + 1] = sums[i] + counts
                lettersOnly(word).also { if (it.length < word.length) withApostrophe[word] = counts }
            }
            return WordsByBeginning(letters, sums, withApostrophe)
        }

        /** [words] that are in this order already. */
        inline fun of(words: List<String>, share: (word: Int) -> Double): WordsByBeginning = of(words, IntArray(words.size) { it }, share)
    }
}
