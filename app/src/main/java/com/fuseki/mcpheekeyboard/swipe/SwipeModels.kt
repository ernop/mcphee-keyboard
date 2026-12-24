package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlin.math.hypot
import kotlin.math.max

data class SwipePoint(
    val x: Float,
    val y: Float,
)

data class SwipeCandidate(
    val word: String,
    val score: Float,
)

/**
 * Layout-specific canonical 2D letter geometry and optional k-way merged/superkey mapping
 * (supports 2-letter pairs like `q·w`, `a·q`, `w·e`, 3-letter `y·u·h`, and 4-letter `j·q·x·z`).
 * Coordinates are expressed in average single-letter horizontal pitch units (`1.0` = one key width)
 * and `SwipeGeometry.ROW_ASPECT` vertical row units so spatial thresholds transfer uniformly across
 * QWERTY, 8-column, 7-column, split, and KALQ layouts.
 */
class KeyGeometry(
    keyX: FloatArray,
    keyY: FloatArray,
    mergedGroups: Array<String> = Array(26) { "" },
    val maxLetterRowY: Float = SwipeGeometry.ROW_ASPECT * 2f,
    /** The width of the board: a finger lands as far from where it aims on wide keys as on narrow ones. */
    val rowWidth: Float,
    /**
     * For each letter on a key directly above a Space key, that Space key's span in canonical x:
     * `[2i]` left and `[2i + 1]` right, NaN when letter `i`'s key is not above a Space key. Every
     * letter a merged key represents gets its key's Space.
     */
    val spaceBelowX: FloatArray,
    /** For each letter, the letter a tap on its key types. */
    tapLetters: CharArray = CharArray(26) { 'a' + it },
) {
    // Own copies: the key lookup and distance tables below are built from these once.
    private val keyX: FloatArray = keyX.copyOf()
    private val keyY: FloatArray = keyY.copyOf()

    /** For each letter, the letters on its key (empty when the key has one letter). */
    val mergedGroups: List<String> = mergedGroups.toList()

    private val tapLetters: CharArray = tapLetters.copyOf()

    init {
        for (i in 0 until 26) {
            for (ch in mergedGroups[i]) {
                require(tapLetters[ch - 'a'] == tapLetters[i]) { "MERGED_KEY_WITHOUT_ONE_TAP_LETTER key=${mergedGroups[i]}" }
            }
        }
    }

    /** Letters on keys directly above a Space key, sorted: the presses that may be a missed Space. */
    val spaceNeighbors: String = buildString {
        for (i in 0 until 26) if (!spaceBelowX[2 * i].isNaN()) append('a' + i)
    }

    val hasMergedKeys: Boolean = mergedGroups.any { it.length >= 2 }

    /** For each letter, the first letter of its key: two letters are on one key when their entries match. */
    private val keyOf: IntArray = IntArray(26) { i ->
        val grp = mergedGroups[i]
        if (grp.length >= 2) grp.minOf { it } - 'a' else i
    }

    /** The key letter [ch] (`a`..`z`) is typed on, as the index of the key's first letter. */
    fun keyIndexOf(ch: Char): Int = keyOf[ch - 'a']

    /** True when [a] and [b] are one press: the same character, or two letters on one merged key. */
    fun sameKey(a: Char, b: Char): Boolean =
        a == b || (a in 'a'..'z' && b in 'a'..'z' && keyOf[a - 'a'] == keyOf[b - 'a'])

    /** The keys a set of letters ([letterMask], bit `i` for letter `i`) is typed on, as the bit of each key's first letter. */
    fun keyMask(letterMask: Int): Int {
        if (!hasMergedKeys) return letterMask
        var rest = letterMask
        var out = 0
        while (rest != 0) {
            out = out or (1 shl keyOf[Integer.numberOfTrailingZeros(rest)])
            rest = rest and (rest - 1)
        }
        return out
    }

    /** Spacebar-band cutoff halfway below the lowest letter row. */
    val spacebarOutlierY: Float = maxLetterRowY + SwipeGeometry.ROW_ASPECT * 0.5f

    fun keyX(index: Int): Float = keyX[index]

    fun keyY(index: Int): Float = keyY[index]

    /** Returns all letters sharing the physical key with [ch] (length >= 2 when merged, else single char). */
    fun mergedGroupOf(ch: Char): String {
        val low = ch.lowercaseChar()
        if (low !in 'a'..'z') return low.toString()
        val grp = mergedGroups[low - 'a']
        return if (grp.length >= 2) grp else low.toString()
    }

    fun isMergedChar(ch: Char): Boolean {
        val low = ch.lowercaseChar()
        return low in 'a'..'z' && mergedGroups[low - 'a'].length >= 2
    }

    /** The letter a tap on the key of [ch] (`a`..`z`) types; the key's other letters are never typed by a tap. */
    fun tapLetterOf(ch: Char): Char = tapLetters[ch - 'a']

    /** True when a tap types [ch] and so only names a key that carries other letters too. */
    fun isTapOnMergedKey(ch: Char): Boolean = isMergedChar(ch) && tapLetterOf(ch.lowercaseChar()) == ch.lowercaseChar()

    /** Convenience partner lookup for 2-letter merged keys (returns first alternate char on a superkey). */
    fun partnerOf(ch: Char): Char? {
        val low = ch.lowercaseChar()
        if (low !in 'a'..'z') return null
        val grp = mergedGroups[low - 'a']
        if (grp.length < 2) return null
        for (c in grp) {
            if (c != low) return c
        }
        return null
    }

    fun areMerged(a: Char, b: Char): Boolean {
        val la = a.lowercaseChar()
        val lb = b.lowercaseChar()
        if (la == lb) return true
        if (la !in 'a'..'z' || lb !in 'a'..'z') return false
        val grp = mergedGroups[la - 'a']
        return grp.length >= 2 && lb in grp
    }

    /** [distance] between letters `a + i / 26` and `a + i % 26`, computed once: the edit searches ask for it per word. */
    private val letterDistance = FloatArray(26 * 26) { i ->
        val ia = i / 26
        val ib = i % 26
        if (ia == ib || areMerged('a' + ia, 'a' + ib)) 0f else hypot(keyX[ia] - keyX[ib], keyY[ia] - keyY[ib])
    }

    fun distance(a: Char, b: Char): Float {
        if (a in 'a'..'z' && b in 'a'..'z') return letterDistance[(a - 'a') * 26 + (b - 'a')]
        val la = a.lowercaseChar()
        val lb = b.lowercaseChar()
        if (la == lb) return 0f
        if (la !in 'a'..'z' || lb !in 'a'..'z') return 4.0f
        return letterDistance[(la - 'a') * 26 + (lb - 'a')]
    }

    /**
     * Returns indices of all letters belonging to up to [maxCount] nearest distinct physical keys
     * within [maxRadius] (always returning at least the closest physical key). Counting physical
     * keys instead of individual letters prevents 2-way/3-way/4-way superkeys (e.g. `y·u·h`,
     * `i·j`, `o·k` on C8/C9) from crowding out nearby keys during swipe endpoint lookup.
     */
    fun nearestKeyIndices(
        x: Float,
        y: Float,
        maxRadius: Float,
        maxCount: Int,
    ): IntArray {
        val dists = FloatArray(26)
        val order = IntArray(26) { it }
        for (i in 0 until 26) {
            dists[i] = hypot(keyX[i] - x, keyY[i] - y)
        }
        // Full ascending insertion sort over 26 letters (O(26^2) trivial, zero allocations).
        for (i in 1 until 26) {
            val idx = order[i]
            val d = dists[idx]
            var j = i - 1
            while (j >= 0 && dists[order[j]] > d) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = idx
        }
        val limit = maxCount.coerceIn(1, 26)
        val result = IntArray(26)
        var outCount = 0
        var distinctKeys = 0
        for (i in 0 until 26) {
            val idx = order[i]
            val d = dists[idx]
            if (outCount > 0 && d > maxRadius) break
            val gx = keyX[idx]
            val gy = keyY[idx]
            var samePhysical = false
            for (p in 0 until outCount) {
                val prev = result[p]
                if (keyX[prev] == gx && keyY[prev] == gy) {
                    samePhysical = true
                    break
                }
            }
            if (!samePhysical) {
                if (distinctKeys >= limit) break
                distinctKeys++
            }
            result[outCount++] = idx
        }
        return result.copyOf(outCount)
    }

    /** Same letter coordinates and merges, whatever the layout metadata; swipe templates depend only on these. */
    fun samePositions(other: KeyGeometry): Boolean =
        this === other || (
            maxLetterRowY == other.maxLetterRowY &&
                keyX.contentEquals(other.keyX) &&
                keyY.contentEquals(other.keyY) &&
                mergedGroups == other.mergedGroups
            )

    fun positionsHashCode(): Int {
        var result = keyX.contentHashCode()
        result = 31 * result + keyY.contentHashCode()
        result = 31 * result + mergedGroups.hashCode()
        result = 31 * result + maxLetterRowY.hashCode()
        return result
    }

    /** Whether a press at [y] on [letter]'s key lands in its lower, Space-facing part (2.75 on classic `v`). */
    fun isLowOnKey(letter: Char, y: Float): Boolean = y >= keyY[letter - 'a'] + SwipeGeometry.ROW_ASPECT / 5f

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KeyGeometry) return false
        return samePositions(other) && rowWidth == other.rowWidth && spaceBelowX.contentEquals(other.spaceBelowX) &&
            tapLetters.contentEquals(other.tapLetters)
    }

    override fun hashCode(): Int =
        31 * (31 * (31 * positionsHashCode() + rowWidth.hashCode()) + spaceBelowX.contentHashCode()) + tapLetters.contentHashCode()
}

/** Canonical QWERTY geometry and polyline math used by both SwipeDecoder and KeyboardView. */
object SwipeGeometry {

    const val ROW_ASPECT = 1.25f
    const val SAMPLE_COUNT = 24
    const val Q_CANONICAL_X = 0.5f
    const val Q_CANONICAL_Y = 0.0f

    // An even QWERTY grid (rows offset by half a key), for letter-to-letter distances that hold on any
    // QWERTY board. No layout is painted on it: a layout's key positions come from
    // `KeyboardLayout.computeKeyGeometry`.
    private val KEY_X = FloatArray(26)
    private val KEY_Y = FloatArray(26)

    init {
        val rows = arrayOf(
            Triple("qwertyuiop", 0.5f, 0.0f),
            Triple("asdfghjkl", 1.0f, ROW_ASPECT),
            Triple("zxcvbnm", 2.0f, ROW_ASPECT * 2f),
        )
        for ((letters, startX, y) in rows) {
            for (i in letters.indices) {
                val idx = letters[i] - 'a'
                KEY_X[idx] = startX + i.toFloat()
                KEY_Y[idx] = y
            }
        }
    }

    /** The classic layout's geometry, the same instance `computeKeyGeometry(CLASSIC)` returns; engines start on it. */
    val DEFAULT_GEOMETRY: KeyGeometry by lazy { KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC) }

    /** The even grid's x for letter [index]; not where any layout paints that key. */
    fun keyX(index: Int): Float = KEY_X[index]

    /** The even grid's y for letter [index]. */
    fun keyY(index: Int): Float = KEY_Y[index]

    fun collapseLetters(raw: String): String {
        val sb = StringBuilder(raw.length)
        var prev = '\u0000'
        for (ch in raw) {
            val lower = when (ch) {
                in 'a'..'z' -> ch
                in 'A'..'Z' -> (ch.code + 32).toChar()
                else -> continue
            }
            if (lower != prev) {
                sb.append(lower)
                prev = lower
            }
        }
        return sb.toString()
    }

    fun pathLength(xs: FloatArray, ys: FloatArray, count: Int): Float {
        var total = 0f
        for (i in 0 until count - 1) {
            total += hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i])
        }
        return total
    }

    fun resamplePolyline(
        xs: FloatArray,
        ys: FloatArray,
        count: Int,
        outXY: FloatArray,
        outOffset: Int = 0,
        sampleCount: Int = SAMPLE_COUNT,
    ) {
        if (count <= 0 || sampleCount <= 0) return
        val total = pathLength(xs, ys, count)
        if (total < 1e-6f || count == 1 || sampleCount == 1) {
            val x = xs[0]
            val y = ys[0]
            for (s in 0 until sampleCount) {
                outXY[outOffset + s * 2] = x
                outXY[outOffset + s * 2 + 1] = y
            }
            return
        }

        val step = total / (sampleCount - 1).toFloat()
        outXY[outOffset] = xs[0]
        outXY[outOffset + 1] = ys[0]
        var written = 1
        var acc = 0f
        var i = 0
        var x0 = xs[0]
        var y0 = ys[0]

        while (written < sampleCount && i < count - 1) {
            val x1 = xs[i + 1]
            val y1 = ys[i + 1]
            val seg = hypot(x1 - x0, y1 - y0)
            if (acc + seg >= step) {
                val t = if (seg > 1e-9f) (step - acc) / seg else 0f
                val nx = x0 + t * (x1 - x0)
                val ny = y0 + t * (y1 - y0)
                outXY[outOffset + written * 2] = nx
                outXY[outOffset + written * 2 + 1] = ny
                written++
                x0 = nx
                y0 = ny
                acc = 0f
            } else {
                acc += seg
                i++
                x0 = x1
                y0 = y1
            }
        }

        val lastX = xs[count - 1]
        val lastY = ys[count - 1]
        while (written < sampleCount) {
            outXY[outOffset + written * 2] = lastX
            outXY[outOffset + written * 2 + 1] = lastY
            written++
        }
    }

    fun normalizeShape(
        xy: FloatArray,
        offset: Int,
        outXY: FloatArray,
        sampleCount: Int = SAMPLE_COUNT,
    ) {
        var sumX = 0f
        var sumY = 0f
        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY

        for (i in 0 until sampleCount) {
            val x = xy[offset + i * 2]
            val y = xy[offset + i * 2 + 1]
            sumX += x
            sumY += y
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }

        val meanX = sumX / sampleCount.toFloat()
        val meanY = sumY / sampleCount.toFloat()
        val scale = max(max(maxX - minX, maxY - minY), 1.0f)
        val invScale = 1.0f / scale

        for (i in 0 until sampleCount) {
            outXY[i * 2] = (xy[offset + i * 2] - meanX) * invScale
            outXY[i * 2 + 1] = (xy[offset + i * 2 + 1] - meanY) * invScale
        }
    }

    fun nearestKeyIndices(
        x: Float,
        y: Float,
        maxRadius: Float,
        maxCount: Int,
    ): IntArray {
        val dists = FloatArray(26)
        val order = IntArray(26) { it }
        for (i in 0 until 26) {
            dists[i] = hypot(KEY_X[i] - x, KEY_Y[i] - y)
        }
        // Simple partial selection sort for the top maxCount closest keys out of 26.
        val limit = maxCount.coerceIn(1, 26)
        for (i in 0 until limit) {
            var bestPos = i
            var bestDist = dists[order[i]]
            for (j in i + 1 until 26) {
                val candDist = dists[order[j]]
                if (candDist < bestDist) {
                    bestDist = candDist
                    bestPos = j
                }
            }
            if (bestPos != i) {
                val tmp = order[i]
                order[i] = order[bestPos]
                order[bestPos] = tmp
            }
        }
        var count = 0
        for (i in 0 until limit) {
            if (i == 0 || dists[order[i]] <= maxRadius) {
                count++
            } else {
                break
            }
        }
        return order.copyOf(count)
    }
}
