package com.fuseki.mcpheekeyboard.swipe

import java.util.Arrays
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Primitive open-addressed hash table over McPhee's bundled vendor/wordfreq/en-bigrams.txt
 * (conditional -log2 P(w2 | w1) stored as half-bit units 1..31, keyed by base-36 en-30k ranks).
 */
class SwipeBigramTable private constructor(
    private val keys: IntArray,
    private val halfBits: ByteArray,
    private val topNextIds: IntArray,
    val size: Int,
) {

    fun lookupHalfBits(prevId: Int, nextId: Int): Int {
        if (prevId !in 0 until MAX_WORD_ID || nextId !in 0 until MAX_WORD_ID) return -1
        val target = (prevId shl 15) or nextId
        var idx = hash(target)
        while (true) {
            val k = keys[idx]
            if (k == target) return halfBits[idx].toInt() and 0xFF
            if (k < 0) return -1
            idx = (idx + 1) and MASK
        }
    }

    /** Goes through all pairs, in no order. */
    internal inline fun forEachPair(action: (prevId: Int, nextId: Int, halfBits: Int) -> Unit) {
        for (i in keys.indices) if (keys[i] >= 0) action(keys[i] ushr 15, keys[i] and (MAX_WORD_ID - 1), halfBits[i].toInt() and 0xFF)
    }

    /** This table and the pairs that [addAll] adds. Where it has one already, the lower of the two costs counts. */
    internal fun with(addAll: (add: (prevId: Int, nextId: Int, halfBits: Int) -> Unit) -> Unit): SwipeBigramTable {
        val more = Builder(this)
        addAll(more::add)
        return more.build()
    }

    /** Returns up to [maxCount] lowest-cost (highest probability) next word IDs following [prevId]. */
    fun topNextWordIds(prevId: Int, maxCount: Int = TOP_NEXT_K): IntArray {
        if (prevId !in 0 until MAX_WORD_ID || maxCount <= 0) return IntArray(0)
        val base = prevId * TOP_NEXT_K
        val limit = minOf(maxCount, TOP_NEXT_K)
        var count = 0
        for (i in 0 until limit) {
            if (topNextIds[base + i] >= 0) count++ else break
        }
        if (count == 0) return IntArray(0)
        val out = IntArray(count)
        for (i in 0 until count) {
            out[i] = topNextIds[base + i]
        }
        return out
    }

    private class Builder() {
        private val keys = IntArray(CAPACITY).also { Arrays.fill(it, -1) }
        private val costs = ByteArray(CAPACITY)
        private val topNextIds = IntArray(MAX_WORD_ID * TOP_NEXT_K).also { Arrays.fill(it, -1) }
        private val topNextCosts = IntArray(MAX_WORD_ID * TOP_NEXT_K).also { Arrays.fill(it, Int.MAX_VALUE) }
        private var size = 0

        constructor(table: SwipeBigramTable) : this() {
            table.keys.copyInto(keys)
            table.halfBits.copyInto(costs)
            table.topNextIds.copyInto(topNextIds)
            for (i in topNextIds.indices) if (topNextIds[i] >= 0) topNextCosts[i] = table.lookupHalfBits(i / TOP_NEXT_K, topNextIds[i])
            size = table.size
        }

        /** Where a pair is there already, the lower of the two costs counts; none is below 1. */
        fun add(prevId: Int, nextId: Int, halfBits: Int) {
            val cost = max(1, halfBits)
            check(prevId in 0 until MAX_WORD_ID && nextId in 0 until MAX_WORD_ID && cost <= 0xFF) { "PAIR_OUT_OF_RANGE" }
            val key = (prevId shl 15) or nextId
            var slot = hash(key)
            while (keys[slot] >= 0 && keys[slot] != key) slot = (slot + 1) and MASK
            if (keys[slot] < 0) {
                // A search in a full table would never end.
                check(++size < CAPACITY) { "TOO_MANY_PAIRS" }
            } else if (costs[slot].toInt() and 0xFF <= cost) {
                return
            }
            keys[slot] = key
            costs[slot] = cost.toByte()
            putAmongTop(prevId * TOP_NEXT_K, nextId, cost)
        }

        /** Keeps the likeliest next words in order. */
        private fun putAmongTop(first: Int, nextId: Int, cost: Int) {
            val last = first + TOP_NEXT_K - 1
            var at = first
            while (at < last && topNextIds[at] != nextId) at++
            if (topNextIds[at] != nextId && topNextCosts[at] <= cost) return
            while (at > first && topNextCosts[at - 1] > cost) {
                topNextIds[at] = topNextIds[at - 1]
                topNextCosts[at] = topNextCosts[at - 1]
                at--
            }
            topNextIds[at] = nextId
            topNextCosts[at] = cost
        }

        fun build() = SwipeBigramTable(keys, costs, topNextIds, size)
    }

    companion object {
        /** The table has 2^18 places. The fuller it gets, the longer each search takes. */
        private const val PLACE_BITS = 18
        private const val CAPACITY = 1 shl PLACE_BITS
        private const val MASK = CAPACITY - 1
        private const val MAX_WORD_ID = 32_768
        private const val TOP_NEXT_K = 4
        private const val HASH_MULT = -1640531527 // 0x9E3779B9

        private fun hash(key: Int): Int = (key * HASH_MULT) ushr (32 - PLACE_BITS)

        /** `en-bigrams.txt` gives -2 log2 of the odds of the second word after the first. */
        private val SHARES = FloatArray(256) { 2f.pow(-0.5f * it) }

        /** The odds of a word after another, by [lookupHalfBits] of the two. */
        fun shareOf(halfBits: Int): Float = if (halfBits > 0) SHARES[halfBits] else 0f

        fun halfBitsOf(share: Double): Int = (-2 * log2(share)).roundToInt()

        fun parse(text: String): SwipeBigramTable {
            val pairs = Builder()

            val len = text.length
            var pos = 0
            while (pos < len) {
                var lineEnd = text.indexOf('\n', pos)
                if (lineEnd < 0) lineEnd = len
                var end = lineEnd
                if (end > pos && text[end - 1] == '\r') end--

                var cur = pos
                while (cur < end && text[cur] <= ' ') cur++
                if (cur < end && text[cur] != '#') {
                    var id1 = 0
                    var valid1 = false
                    while (cur < end) {
                        val c = text[cur]
                        if (c <= ' ') break
                        val d = base36Digit(c)
                        if (d < 0) {
                            id1 = -1
                            break
                        }
                        id1 = id1 * 36 + d
                        valid1 = true
                        cur++
                    }
                    if (valid1 && id1 in 0 until MAX_WORD_ID && cur < end && text[cur] <= ' ') {
                        while (cur < end) {
                            while (cur < end && text[cur] <= ' ') cur++
                            if (cur >= end) break

                            var id2 = 0
                            var hasId2 = false
                            var bad = false
                            while (cur < end) {
                                val c = text[cur]
                                if (c == ':' || c <= ' ') break
                                val d = base36Digit(c)
                                if (d < 0) {
                                    bad = true
                                } else {
                                    id2 = id2 * 36 + d
                                    hasId2 = true
                                }
                                cur++
                            }

                            if (!bad && hasId2 && cur < end && text[cur] == ':') {
                                cur++
                                var q = 0
                                var hasQ = false
                                while (cur < end) {
                                    val c = text[cur]
                                    if (c <= ' ') break
                                    val d = base36Digit(c)
                                    if (d < 0) {
                                        bad = true
                                    } else {
                                        q = q * 36 + d
                                        hasQ = true
                                    }
                                    cur++
                                }
                                if (!bad && hasQ && id2 in 0 until MAX_WORD_ID && q in 1..31) {
                                    pairs.add(id1, id2, q)
                                }
                            } else {
                                while (cur < end && text[cur] > ' ') cur++
                            }
                        }
                    }
                }
                pos = lineEnd + 1
            }

            return pairs.build()
        }

        private fun base36Digit(c: Char): Int = when (c) {
            in '0'..'9' -> c.code - '0'.code
            in 'a'..'z' -> c.code - 'a'.code + 10
            in 'A'..'Z' -> c.code - 'A'.code + 10
            else -> -1
        }
    }
}
