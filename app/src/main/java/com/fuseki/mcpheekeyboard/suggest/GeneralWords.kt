package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.shareAt
import kotlin.math.ln
import kotlin.math.max

/**
 * The words of general English, most frequent first ([ranked]: each with its place in frequency, 0 first), what share of
 * all words each has, and how word-like a spelling is by the letters that follow each other in them.
 */
internal class GeneralWords(
    ranked: List<Word>,
    /** The other words of the dictionary that may be written for other letters, names too. */
    knownOffered: List<String>,
    /** Those that are only recognized when typed. */
    knownTyped: List<String>,
    /** Strings that only the web list has ([LexiconConstants.WEB_LIST]), all equally likely too. None is ever written for other letters. */
    private val web: Set<String>,
) {
    /**
     * [listId] is its number in the pairs ([com.fuseki.mcpheekeyboard.swipe.ListedWords]), or -1.
     * A word that is only recognized when typed ([mayBeWritten] is false) is never offered for other letters.
     */
    class Word(val text: String, val rank: Int, val listId: Int, val mayBeWritten: Boolean)

    private val words = ranked.sortedBy { it.rank }

    /** The words, most frequent first; the place of a word is its place here. */
    val texts: List<String> = words.map { it.text }

    /** Their places by their letters ([letterOrderOf]). */
    val order: IntArray = letterOrderOf(texts)

    /** The words without a place in frequency. No list says how frequent they are, so all are equally likely. */
    val known: List<String> = knownOffered + knownTyped
    val knownOrder: IntArray = letterOrderOf(known)
    private val offeredOfKnown = knownOffered.size

    private val places = HashMap<String, Int>(words.size * 2).apply { words.forEachIndexed { place, word -> put(word.text, place) } }
    private val listIds = IntArray(words.size) { words[it].listId }
    private val shares: FloatArray
    private val spellings: FloatArray

    /** By two letters, how much was seen of them, and by three, of the third after them; then the log of its share. */
    private val nextLetter = FloatArray(LETTERS * LETTERS * LETTERS)

    init {
        // A word's share falls with its rank (Zipf's law).
        val total = words.sumOf { shareAt(it.rank) }
        shares = FloatArray(words.size) { (shareAt(words[it].rank) / total).toFloat() }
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

    /** By their letters, the places of the words that may be written for other letters, here and among the [known] ones. */
    fun offeredOrder(): IntArray = order.filter { words[it].mayBeWritten }.toIntArray()

    fun knownOfferedOrder(): IntArray = knownOrder.filter { it < offeredOfKnown }.toIntArray()

    fun rankAt(place: Int): Int = words[place].rank

    /** True when it may be written for other letters. */
    fun offers(word: String): Boolean = placeOf(word).let { it >= 0 && words[it].mayBeWritten }

    /** Its place here, or -1. */
    fun placeOf(word: String): Int = places[word] ?: -1

    /** The listed words with an apostrophe by their letters, and these letters by the words. */
    private val sameLetters: Map<String, String> = buildMap {
        for (word in texts) if ('\'' in word) lettersOnly(word).let { put(it, word); put(word, it) }
    }

    /** What has the letters of [word] and an apostrophe besides, or the letters alone of one with an apostrophe; null when no such word is listed. */
    fun withSameLetters(word: String): String? = sameLetters[word]

    /** The words that begin a clause: a subject that shows it by its form, alone or in a contraction, and the other contractions with a verb. */
    private val clauseBeginnings: Set<String> = (LexiconConstants.SUBJECTS + LexiconConstants.CONTRACTIONS.filter { it.beginsClause }.map { it.lower }).toSet()

    private val subjectOf: Map<String, Int> = clauseBeginnings.associateWith { word ->
        LexiconConstants.SUBJECTS.indexOf(word.substringBefore('\'')).let { if (it < 0) LexiconConstants.SUBJECTS.size else it }
    }

    /** Which of [LexiconConstants.SUBJECTS] a word that begins a clause has, their number for any other, and -1 for a word that begins none. */
    fun subjectOf(word: String): Int = subjectOf[word] ?: -1

    /** Those of them with such a subject. */
    val subjects: List<String> = clauseBeginnings.filter { it.substringBefore('\'') in LexiconConstants.SUBJECTS }

    /** The words whose odds are not those of their own counts alone, by their letters ([WordOdds.After.aboveCounts]). */
    val unlikeTheirCounts: List<String> = (clauseBeginnings + sameLetters.keys).toList().let { words -> letterOrderOf(words).map(words::get) }

    fun share(place: Int): Float = if (place < 0) 0f else shares[place]

    /** The share of a word that is known without a place here. */
    val knownShare: Float = 1f / (known.size + 1)

    /** The share of a string of the web list; 0 for every other one. */
    fun webShare(word: String): Float = if (word in web) 1f / web.size else 0f

    fun pairId(place: Int): Int = listIds[place]

    fun pairId(word: String): Int = places[word]?.let { listIds[it] } ?: -1

    /** The log of the odds of this spelling, letter by letter, each after the two before it. */
    fun spelling(word: String, place: Int = placeOf(word)): Float = if (place >= 0) spellings[place] else spelled(word)

    /** The log of the odds that [next] ([letterIndex]) comes behind [letters]: a step of [spelling]. */
    fun nextLetter(letters: String, next: Int): Float {
        val a = if (letters.length > 1) letter(letters[letters.length - 2]) else EDGE
        val b = if (letters.isNotEmpty()) letter(letters.last()) else EDGE
        return nextLetter[(a * LETTERS + b) * LETTERS + next]
    }

    /** The part of [spelling] that is about the letters of [word] from [from] on and its end. */
    fun spellingFrom(word: String, from: Int): Float =
        (from..word.length).sumOf { nextLetter(word.substring(0, it), if (it == word.length) EDGE else letter(word[it])).toDouble() }.toFloat()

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

    private fun letter(ch: Char): Int = if (ch in 'a'..'z' || ch == '\'') letterIndex(ch) else OTHER

    private companion object {
        const val COMMON = 5_000
        const val COMMON_WEIGHT = 4f

        /** Any other character. */
        const val OTHER = APOSTROPHE + 1

        /** The start or end of a word. */
        const val EDGE = 28
        const val LETTERS = 29

        /** Enough to be sure that a string is no usual word, however long it is. */
        const val LEAST_SPELLING = -60f
    }
}
