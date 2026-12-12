package com.fuseki.mcpheekeyboard.swipe

import java.util.Arrays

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

    companion object {
        private const val CAPACITY = 262_144
        private const val MASK = CAPACITY - 1
        private const val MAX_WORD_ID = 32_768
        private const val TOP_NEXT_K = 4
        private const val HASH_MULT = -1640531527 // 0x9E3779B9

        private fun hash(key: Int): Int = ((key * HASH_MULT) ushr 14) and MASK

        fun parse(text: String): SwipeBigramTable {
            val keys = IntArray(CAPACITY)
            Arrays.fill(keys, -1)
            val halfBits = ByteArray(CAPACITY)
            val topNextIds = IntArray(MAX_WORD_ID * TOP_NEXT_K)
            Arrays.fill(topNextIds, -1)
            val topBestQ = IntArray(TOP_NEXT_K)
            val topBestId = IntArray(TOP_NEXT_K)
            var count = 0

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
                        val hi = id1 shl 15
                        Arrays.fill(topBestQ, Int.MAX_VALUE)
                        Arrays.fill(topBestId, -1)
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
                                    val key = hi or id2
                                    var slot = ((key * HASH_MULT) ushr 14) and MASK
                                    while (keys[slot] >= 0 && keys[slot] != key) {
                                        slot = (slot + 1) and MASK
                                    }
                                    if (keys[slot] < 0) {
                                        count++
                                    }
                                    keys[slot] = key
                                    halfBits[slot] = q.toByte()
                                    // Maintain top-K lowest-cost next words (insertion sort, K=4).
                                    if (q < topBestQ[TOP_NEXT_K - 1]) {
                                        var ins = TOP_NEXT_K - 1
                                        while (ins > 0 && q < topBestQ[ins - 1]) {
                                            topBestQ[ins] = topBestQ[ins - 1]
                                            topBestId[ins] = topBestId[ins - 1]
                                            ins--
                                        }
                                        topBestQ[ins] = q
                                        topBestId[ins] = id2
                                    }
                                }
                            } else {
                                while (cur < end && text[cur] > ' ') cur++
                            }
                        }
                        val outBase = id1 * TOP_NEXT_K
                        for (k in 0 until TOP_NEXT_K) {
                            topNextIds[outBase + k] = topBestId[k]
                        }
                    }
                }
                pos = lineEnd + 1
            }

            return SwipeBigramTable(keys = keys, halfBits = halfBits, topNextIds = topNextIds, size = count)
        }

        private fun base36Digit(c: Char): Int = when (c) {
            in '0'..'9' -> c.code - '0'.code
            in 'a'..'z' -> c.code - 'a'.code + 10
            in 'A'..'Z' -> c.code - 'A'.code + 10
            else -> -1
        }
    }
}
