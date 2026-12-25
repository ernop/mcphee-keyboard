package com.fuseki.mcpheekeyboard.suggest

import kotlin.math.ln
import kotlin.math.max

/**
 * The words of general English, most frequent first ([ranked]: each with its place in frequency, 0 first), what share of
 * all words each has, and how word-like a spelling is by the letters that follow each other in them. The dictionary has
 * [rareCount] more words, of which no list says how frequent they are.
 */
internal class GeneralWords(ranked: List<Word>, rareCount: Int) {
    /**
     * [listId] is its place in `en-30k.txt`, or that of the word whose pairs stand for it (`dont` for `don't`), or -1.
     * A word that is only recognized when typed ([mayBeWritten] is false) is never offered for other letters.
     */
    class Word(val text: String, val rank: Int, val listId: Int, val mayBeWritten: Boolean)

    private val words = ranked.sortedBy { it.rank }
    private val places = HashMap<String, Int>(words.size * 2).apply { words.forEachIndexed { place, word -> put(word.text, place) } }
    private val listIds = IntArray(words.size) { words[it].listId }
    private val shares: FloatArray
    private val spellings: FloatArray

    /** By two letters, how much was seen of them, and by three, of the third after them; then the log of its share. */
    private val nextLetter = FloatArray(LETTERS * LETTERS * LETTERS)

    init {
        // A word's share falls with its rank (Zipf's law).
        val total = words.sumOf { 1.0 / (it.rank + RANK_OFFSET) }
        shares = FloatArray(words.size) { (1.0 / (words[it].rank + RANK_OFFSET) / total).toFloat() }
        val pairs = FloatArray(LETTERS * LETTERS)
        for (word in words) {
            val weight = if (word.rank < COMMON) COMMON_WEIGHT else 1f
            forEachLetter(word.text) { two, next ->
                pairs[two] += weight
                nextLetter[two * LETTERS + next] += weight
            }
        }
        for (i in nextLetter.indices) nextLetter[i] = ln((nextLetter[i] + 0.1f) / (pairs[i / LETTERS] + 3f))
        spellings = FloatArray(words.size) { spelled(words[it].text) }
    }

    /** The words that may be written for other letters, most frequent first, and the place of each among all. */
    val offered: IntArray = words.indices.filter { words[it].mayBeWritten }.toIntArray()

    val size: Int get() = words.size

    fun textAt(place: Int): String = words[place].text

    fun rankAt(place: Int): Int = words[place].rank

    /** True when it may be written for other letters. */
    fun offers(word: String): Boolean = placeOf(word).let { it >= 0 && words[it].mayBeWritten }

    /** Its place here, or -1. */
    fun placeOf(word: String): Int = places[word] ?: -1

    fun share(place: Int): Float = if (place < 0) 0f else shares[place]

    /** The share of a word without a place among all of these. */
    val rareShare: Float = 1f / (rareCount + 1)

    fun pairId(place: Int): Int = listIds[place]

    fun pairId(word: String): Int = places[word]?.let { listIds[it] } ?: -1

    /** The log of the odds of this spelling, letter by letter, each after the two before it. */
    fun spelling(word: String, place: Int = placeOf(word)): Float = if (place >= 0) spellings[place] else spelled(word)

    /** The part of [spelling] that is about the letters of [word] from [from] on and its end. */
    fun spellingFrom(word: String, from: Int): Float {
        var sum = 0f
        var place = 0
        forEachLetter(word) { two, next -> if (place++ >= from) sum += nextLetter[two * LETTERS + next] }
        return sum
    }

    private fun spelled(word: String): Float {
        var sum = 0f
        forEachLetter(word) { two, next -> sum += nextLetter[two * LETTERS + next] }
        return max(LEAST_SPELLING, sum)
    }

    private inline fun forEachLetter(word: String, each: (two: Int, next: Int) -> Unit) {
        var a = EDGE
        var b = EDGE
        for (i in 0..word.length) {
            val c = if (i == word.length) EDGE else letter(word[i])
            each(a * LETTERS + b, c)
            a = b
            b = c
        }
    }

    private fun letter(ch: Char): Int = when (ch) {
        in 'a'..'z' -> ch - 'a'
        '\'' -> 26
        else -> 27
    }

    private companion object {
        const val RANK_OFFSET = 2.7
        const val COMMON = 5_000
        const val COMMON_WEIGHT = 4f

        /** The start or end of a word. */
        const val EDGE = 28
        const val LETTERS = 29

        /** Enough to be sure that a string is no usual word, however long it is. */
        const val LEAST_SPELLING = -60f
    }
}
