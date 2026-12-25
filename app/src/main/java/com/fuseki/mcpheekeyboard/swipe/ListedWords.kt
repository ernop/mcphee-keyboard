package com.fuseki.mcpheekeyboard.swipe

import kotlin.math.max
import kotlin.math.min

/** A word's part in general English falls with its rank in frequency (Zipf's law). This is in proportion to it for [place], 0 the first. */
internal fun shareAt(place: Int): Double = 1.0 / (place + 2.7)

/**
 * The words of `en-30k.txt` and the contractions, each by a number, and how often one follows another ([pairs]).
 *
 * The web texts that both lists were counted in were taken apart at the apostrophe, so most contractions are missing there and have next to no
 * pairs. But a contraction is two words, and those are there: `we're` comes after what `we` comes after, as often as its part in all uses of `we`
 * says, and what follows it is what follows `are`. The few pairs that were counted of a contraction itself count where they say more.
 *
 * But "are we" says nothing of `we're`: behind a helping verb a subject is that verb's own ([clauseGoesOnAfter]).
 */
class ListedWords(
    /** The list as it is, most frequent first. The place of a word in it is its number. */
    val list: List<String>,
    private val counted: SwipeBigramTable,
) {
    private val contractions = LexiconConstants.CONTRACTIONS
    private val added = ArrayList<String>()
    private val ids = HashMap<String, Int>((list.size + contractions.size) * 3 / 2)

    /** By the number of a contraction, those of its second word and the part that each has where it can be either of two: by how often they follow the first. */
    private val seconds = HashMap<Int, Map<Int, Double>>()

    /** The numbers of the words behind which the clause goes on, and of the contractions that begin one. */
    private val clauseGoesOn: Set<Int>
    private val clauseBeginnings: Set<Int>

    /** By the number of a word, the half-bits of the rarest pair counted that begins with it; 0 without one. */
    private val rarest: IntArray

    val pairs: SwipeBigramTable

    init {
        for (i in list.indices) ids[list[i]] = i
        for (contraction in contractions) {
            if (ids.putIfAbsent(contraction.lower, list.size + added.size) == null) added += contraction.lower
        }
        clauseGoesOn = (LexiconConstants.SUBJECTS + contractions.filter { it.longForm != null }.flatMap { it.helpingVerbs + it.lower }).map(::idOf).toSet() - -1
        clauseBeginnings = contractions.filter { it.beginsClause }.map { idOf(it.lower) }.toSet()
        for (contraction in contractions) {
            val form = contraction.longForm ?: continue
            val shares = form.second.map(::idOf).filter { it >= 0 }.associateWith { SwipeBigramTable.shareOf(counted.lookupHalfBits(idOf(form.first), it)).toDouble() }
            val all = shares.values.sum()
            seconds[idOf(contraction.lower)] = shares.filterValues { it > 0 }.mapValues { it.value / all }
        }
        rarest = IntArray(list.size + added.size)
        counted.forEachPair { word, _, halfBits -> rarest[word] = max(rarest[word], halfBits) }
        pairs = withThoseBehind(withThoseInFront())
    }

    /**
     * Whether the clause goes on behind the word with the number [id]: a subject waits for its verb, and a helping verb has its subject or gets
     * it next. `she lets`, `does its`, `are we`: a contraction that would begin another clause is hardly ever meant there.
     */
    fun clauseGoesOnAfter(id: Int): Boolean = id in clauseGoesOn

    /** The number of [word] in the [pairs], or -1. */
    fun idOf(word: String): Int = ids[word] ?: -1

    fun wordOf(id: Int): String = if (id < list.size) list[id] else added[id - list.size]

    /** The place in frequency of a word of the [list], 0 for the first. */
    private fun placeOf(id: Int): Int = (LexiconConstants.LETTER_WORD_RANKS[list[id]] ?: (id + 1)) - 1

    private val all = list.indices.sumOf(::shareAt)

    /** How often a word is each of [LexiconConstants.SUBJECTS]; 0 for one that is not listed. */
    val subjects: DoubleArray = DoubleArray(LexiconConstants.SUBJECTS.size) { i ->
        idOf(LexiconConstants.SUBJECTS[i]).let { if (it < 0) 0.0 else shareAt(placeOf(it)) / all }
    }

    /**
     * How often each of [LexiconConstants.SUBJECTS] is the word after the one with the number [id], and in how many words that shows: as
     * often as anywhere, and in none, where nothing is known of it.
     */
    fun subjectsAfter(id: Int): Subjects {
        seconds[id]?.let { parts ->
            val each = parts.map { (second, part) -> part to subjectsAfter(second) }
            if (each.isNotEmpty()) return Subjects(DoubleArray(subjects.size) { i -> each.sumOf { (part, after) -> part * after.shares[i] } }, each.sumOf { (part, after) -> part * after.words })
        }
        if (id < 0 || rarest[id] == 0) return Subjects(subjects, words = 0.0)
        val least = SwipeBigramTable.shareOf(rarest[id]).toDouble()
        val listed = DoubleArray(subjects.size) { i -> SwipeBigramTable.shareOf(counted.lookupHalfBits(id, idOf(LexiconConstants.SUBJECTS[i]))).toDouble() }
        // A pair that the table lacks is no more frequent than the rarest that it has. What keeps the most frequent of them away keeps them all.
        val part = subjects.indices.filter { listed[it] == 0.0 }.maxOfOrNull { subjects[it] }?.let { min(1.0, least / it) } ?: 1.0
        return Subjects(DoubleArray(subjects.size) { i -> if (listed[i] > 0) listed[i] else part * subjects[i] }, words = 1 / least)
    }

    class Subjects(val shares: DoubleArray, val words: Double)

    /** With the pairs that end with a contraction, by those that end with its first word. */
    private fun withThoseInFront(): SwipeBigramTable {
        class Part(val contraction: Int, val halfBits: Int)
        val parts = HashMap<Int, ArrayList<Part>>()
        for (contraction in contractions) {
            val first = contraction.longForm?.let { idOf(it.first) } ?: continue
            if (first < 0) continue
            val part = shareAt(contraction.rank - 1) / shareAt(placeOf(first))
            parts.getOrPut(first) { ArrayList() } += Part(idOf(contraction.lower), SwipeBigramTable.halfBitsOf(part))
        }
        return counted.with { add ->
            counted.forEachPair { before, word, halfBits ->
                val goesOn = before in clauseGoesOn
                parts[word]?.forEach { if (!goesOn || it.contraction !in clauseBeginnings) add(before, it.contraction, halfBits + it.halfBits) }
            }
        }
    }

    /** With those that begin with one, by those that begin with its second word. None of them begins another clause. */
    private fun withThoseBehind(pairs: SwipeBigramTable): SwipeBigramTable {
        class Part(val contraction: Int, val share: Double)
        val parts = HashMap<Int, ArrayList<Part>>()
        for ((contraction, words) in seconds) for ((second, part) in words) parts.getOrPut(second) { ArrayList() } += Part(contraction, part)
        val following = HashMap<Int, HashMap<Int, Double>>()
        pairs.forEachPair { first, word, halfBits ->
            if (word !in clauseBeginnings) parts[first]?.forEach { following.getOrPut(it.contraction) { HashMap() }.merge(word, it.share * SwipeBigramTable.shareOf(halfBits), Double::plus) }
        }
        return pairs.with { add ->
            for ((contraction, words) in following) for ((word, share) in words) add(contraction, word, SwipeBigramTable.halfBitsOf(share))
        }
    }
}
