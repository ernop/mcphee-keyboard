package com.fuseki.mcpheekeyboard.swipe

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

/** Canonical QWERTY geometry and polyline math used by both SwipeDecoder and KeyboardView. */
object SwipeGeometry {

    const val ROW_ASPECT = 1.25f
    const val SAMPLE_COUNT = 24
    const val Q_CANONICAL_X = 0.5f
    const val Q_CANONICAL_Y = 0.0f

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

    fun keyX(index: Int): Float = KEY_X[index]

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
