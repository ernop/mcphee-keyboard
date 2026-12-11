package com.fuseki.mcpheekeyboard.swipe

/**
 * Primitive open-addressed hash table over McPhee's bundled vendor/wordfreq/en-bigrams.txt
 * (conditional -log2 P(w2 | w1) stored as half-bit units 1..31, keyed by base-36 en-30k ranks).
 */
class SwipeBigramTable private constructor(
    private val keys: IntArray,
    private val halfBits: ByteArray,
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

    companion object {
        private const val CAPACITY = 262_144
        private const val MASK = CAPACITY - 1
        private const val MAX_WORD_ID = 32_768

        private fun hash(key: Int): Int = ((key * 0x9E3779B9.toInt()) ushr 14) and MASK

        fun parse(text: String): SwipeBigramTable {
            val keys = IntArray(CAPACITY) { -1 }
            val halfBits = ByteArray(CAPACITY)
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
                    val spaceIdx = indexOfWhitespace(text, cur, end)
                    if (spaceIdx > cur) {
                        val id1 = parseBase36(text, cur, spaceIdx)
                        if (id1 in 0 until MAX_WORD_ID) {
                            val hi = id1 shl 15
                            var tokStart = skipWhitespace(text, spaceIdx + 1, end)
                            while (tokStart < end) {
                                val tokEnd = indexOfWhitespace(text, tokStart, end).let {
                                    if (it < 0) end else it
                                }
                                val colon = text.indexOf(':', tokStart)
                                if (colon > tokStart && colon + 1 < tokEnd) {
                                    val id2 = parseBase36(text, tokStart, colon)
                                    val q = parseBase36(text, colon + 1, tokEnd)
                                    if (id2 in 0 until MAX_WORD_ID && q in 1..31) {
                                        val key = hi or id2
                                        var slot = hash(key)
                                        while (keys[slot] >= 0 && keys[slot] != key) {
                                            slot = (slot + 1) and MASK
                                        }
                                        if (keys[slot] < 0) {
                                            count++
                                        }
                                        keys[slot] = key
                                        halfBits[slot] = q.toByte()
                                    }
                                }
                                tokStart = skipWhitespace(text, tokEnd + 1, end)
                            }
                        }
                    }
                }
                pos = lineEnd + 1
            }

            return SwipeBigramTable(keys = keys, halfBits = halfBits, size = count)
        }

        private fun indexOfWhitespace(text: String, start: Int, end: Int): Int {
            for (i in start until end) {
                if (text[i] <= ' ') return i
            }
            return -1
        }

        private fun skipWhitespace(text: String, start: Int, end: Int): Int {
            var i = start
            while (i < end && text[i] <= ' ') i++
            return i
        }

        private fun parseBase36(text: String, start: Int, end: Int): Int {
            if (start >= end) return -1
            var value = 0
            for (i in start until end) {
                val c = text[i]
                val digit = when (c) {
                    in '0'..'9' -> c.code - '0'.code
                    in 'a'..'z' -> c.code - 'a'.code + 10
                    in 'A'..'Z' -> c.code - 'A'.code + 10
                    else -> return -1
                }
                value = value * 36 + digit
            }
            return value
        }
    }
}
