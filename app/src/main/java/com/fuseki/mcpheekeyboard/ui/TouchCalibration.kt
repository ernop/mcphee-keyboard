package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pure-Kotlin per-key touch calibration and adaptive keycap geometry model derived from
 * local typing telemetry (`mcphee_telemetry.db`).
 *
 * Anti-runaway guarantee:
 * - Calibration is always computed relative to fixed canonical QWERTY centers (`SwipeGeometry`),
 *   and `KeyboardView` always logs telemetry using unadapted baseline key positions.
 * - Offsets are Bayesian-damped (`n / (n + PRIOR_N)`) and hard-clamped so keys never drift
 *   out of bounds, collapse, or overlap adjacent rows.
 */
object TouchCalibration {

    data class RawKeyAggregate(
        val ch: Char,
        val count: Int,
        val sumDx: Double,
        val sumDy: Double,
        val sumDxSq: Double,
        val sumDySq: Double,
    )

    data class KeyCalibration(
        val ch: Char,
        val sampleCount: Int,
        /** Damped horizontal offset in canonical key-width units (positive = right). */
        val biasX: Float,
        /** Damped vertical offset in canonical row-height units (positive = down). */
        val biasY: Float,
        /** Horizontal scatter std-dev in canonical units. */
        val stdX: Float,
        /** Relative width multiplier for Visible Adaptive mode (clamped [0.84, 1.22]). */
        val widthWeight: Float,
    )

    data class Profile(
        val byLetter: Map<Char, KeyCalibration> = emptyMap(),
        val totalSamples: Int = 0,
        val calibratedKeys: Int = 0,
    ) {
        val isReady: Boolean get() = totalSamples >= MIN_TOTAL_SAMPLES && calibratedKeys > 0

        fun forChar(ch: Char): KeyCalibration? = byLetter[ch.lowercaseChar()]
    }

    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    val EMPTY = Profile()

    const val MIN_TOTAL_SAMPLES = 40
    private const val MIN_KEY_SAMPLES = 8
    private const val PRIOR_N = 25.0
    private const val MAX_BIAS_X = 0.22f
    private const val MAX_BIAS_Y = 0.20f
    private const val BIAS_X_DAMPING = 0.78f
    private const val BIAS_Y_DAMPING = 0.65f
    private const val MIN_WIDTH_WEIGHT = 0.84f
    private const val MAX_WIDTH_WEIGHT = 1.22f
    private const val MIN_ADAPTED_KEY_FRACTION = 0.74f

    /** Spacebar-band vertical cutoff in canonical units (`ROW_ASPECT * 2.5 = 3.125`). */
    const val SPACEBAR_OUTLIER_Y = SwipeGeometry.ROW_ASPECT * 2.5f
    const val MAX_CLEAN_ABS_DX = 0.85f
    const val MAX_CLEAN_ABS_DY = 0.95f

    /**
     * Builds a damped, outlier-safe [Profile] from per-key aggregates collected against fixed
     * canonical [SwipeGeometry] centers.
     */
    fun buildProfile(aggregates: List<RawKeyAggregate>): Profile {
        if (aggregates.isEmpty()) return EMPTY
        var total = 0
        for (a in aggregates) {
            if (a.ch in 'a'..'z' && a.count > 0) total += a.count
        }
        if (total < MIN_TOTAL_SAMPLES) return Profile(totalSamples = total)

        val validAggs = aggregates.filter { it.ch in 'a'..'z' && it.count >= MIN_KEY_SAMPLES }
        if (validAggs.isEmpty()) return Profile(totalSamples = total)

        val meanLogN = validAggs.map { ln(1.0 + it.count) }.average()
        val out = HashMap<Char, KeyCalibration>(26)

        for (agg in validAggs) {
            val n = agg.count.toDouble()
            val shrink = n / (n + PRIOR_N)
            val meanDx = agg.sumDx / n
            val meanDy = agg.sumDy / n
            val varX = (agg.sumDxSq / n - meanDx * meanDx).coerceAtLeast(0.0)
            val stdX = sqrt(varX).toFloat()

            val biasX = (shrink * meanDx * BIAS_X_DAMPING).toFloat().coerceIn(-MAX_BIAS_X, MAX_BIAS_X)
            // Canonical Y uses ROW_ASPECT per row, so divide by ROW_ASPECT to express biasY in row-height units.
            val biasY = (shrink * (meanDy / SwipeGeometry.ROW_ASPECT) * BIAS_Y_DAMPING)
                .toFloat()
                .coerceIn(-MAX_BIAS_Y, MAX_BIAS_Y)

            // Frequency + horizontal scatter determine how much width a key earns in Visible mode.
            val freqDelta = ((ln(1.0 + n) - meanLogN) * 0.095).toFloat()
            val scatterDelta = ((stdX - 0.24f) * 0.35f).coerceIn(-0.08f, 0.12f)
            val rawWeight = 1.0f + (shrink.toFloat() * (freqDelta + scatterDelta))
            val widthWeight = rawWeight.coerceIn(MIN_WIDTH_WEIGHT, MAX_WIDTH_WEIGHT)

            out[agg.ch] = KeyCalibration(
                ch = agg.ch,
                sampleCount = agg.count,
                biasX = biasX,
                biasY = biasY,
                stdX = stdX,
                widthWeight = widthWeight,
            )
        }
        return Profile(byLetter = out, totalSamples = total, calibratedKeys = out.size)
    }

    /**
     * Convenience builder directly from raw `(ch, canonicalX, canonicalY)` samples (used in tests
     * and offline evaluation). Filters Spacebar-band drag outliers and gross wrong-key slips.
     */
    fun buildFromSamples(samples: Iterable<Triple<Char, Float, Float>>): Profile {
        val count = IntArray(26)
        val sumDx = DoubleArray(26)
        val sumDy = DoubleArray(26)
        val sumDxSq = DoubleArray(26)
        val sumDySq = DoubleArray(26)

        for ((rawCh, cx, cy) in samples) {
            val ch = rawCh.lowercaseChar()
            if (ch !in 'a'..'z') continue
            if (cy > SPACEBAR_OUTLIER_Y) continue
            val idx = ch - 'a'
            val dx = cx - SwipeGeometry.keyX(idx)
            val dy = cy - SwipeGeometry.keyY(idx)
            if (abs(dx) > MAX_CLEAN_ABS_DX || abs(dy) > MAX_CLEAN_ABS_DY) continue
            count[idx]++
            sumDx[idx] += dx.toDouble()
            sumDy[idx] += dy.toDouble()
            sumDxSq[idx] += dx.toDouble() * dx.toDouble()
            sumDySq[idx] += dy.toDouble() * dy.toDouble()
        }

        val aggs = ArrayList<RawKeyAggregate>(26)
        for (i in 0 until 26) {
            if (count[i] > 0) {
                aggs.add(
                    RawKeyAggregate(
                        ch = ('a'.code + i).toChar(),
                        count = count[i],
                        sumDx = sumDx[i],
                        sumDy = sumDy[i],
                        sumDxSq = sumDxSq[i],
                        sumDySq = sumDySq[i],
                    ),
                )
            }
        }
        return buildProfile(aggs)
    }

    /**
     * Computes adapted non-overlapping boxes for a single QWERTY row.
     *
     * Contiguous ASCII letter runs (`q..p`, `a..l`, `z..m`) resize and shift smoothly within their
     * exact `[runLeft, runRight]` span; non-letter keys (`Shift`, `⌫`, spacers) stay anchored.
     */
    fun adaptRowBoxes(
        row: List<KeyDef>,
        baseBoxes: List<Box>,
        profile: Profile,
        marginPx: Float,
        verticalShiftScale: Float = 0.35f,
        maxVerticalShiftPx: Float = (marginPx * 0.35f),
    ): List<Box> {
        if (!profile.isReady || row.size != baseBoxes.size) return baseBoxes
        val result = baseBoxes.toMutableList()

        var idx = 0
        while (idx < row.size) {
            if (!isAdaptableLetter(row[idx])) {
                idx++
                continue
            }
            val start = idx
            while (idx < row.size && isAdaptableLetter(row[idx])) idx++
            val end = idx // exclusive
            val runLen = end - start
            if (runLen < 2) continue

            val runLeft = baseBoxes[start].left
            val runRight = baseBoxes[end - 1].right
            val rowTop = baseBoxes[start].top
            val rowBottom = baseBoxes[start].bottom
            val rowH = rowBottom - rowTop
            val totalGap = marginPx * (runLen - 1)
            val usableW = (runRight - runLeft - totalGap).coerceAtLeast(1f)
            val unitW = usableW / runLen.toFloat()
            val minKeyW = unitW * MIN_ADAPTED_KEY_FRACTION

            // 1. Width-weighted interior boundaries inside [0, usableW]
            val weights = FloatArray(runLen) { k ->
                val ch = row[start + k].label[0].lowercaseChar()
                profile.forChar(ch)?.widthWeight ?: 1.0f
            }
            val weightSum = weights.sum().coerceAtLeast(0.01f)
            val bounds = FloatArray(runLen + 1)
            bounds[0] = 0f
            bounds[runLen] = usableW
            var acc = 0f
            for (k in 0 until runLen - 1) {
                acc += (weights[k] / weightSum) * usableW
                // Nudge shared boundary by average horizontal touch bias of adjacent keys.
                val leftCal = profile.forChar(row[start + k].label[0])
                val rightCal = profile.forChar(row[start + k + 1].label[0])
                val shift = 0.5f * ((leftCal?.biasX ?: 0f) + (rightCal?.biasX ?: 0f)) * unitW * 0.7f
                bounds[k + 1] = acc + shift
            }

            // 2. Enforce strictly monotonic non-overlapping widths >= minKeyW (forward + backward pass)
            for (k in 1 until runLen) {
                val lo = bounds[k - 1] + minKeyW
                if (bounds[k] < lo) bounds[k] = lo
            }
            for (k in runLen - 1 downTo 1) {
                val hi = bounds[k + 1] - minKeyW
                if (bounds[k] > hi) bounds[k] = hi
            }

            // 3. Emit adapted boxes with bounded vertical shift (caller passes <= 0.35*marginPx for visible non-overlapping keycaps)
            val maxDyPx = maxVerticalShiftPx.coerceAtLeast(0f).coerceAtMost(rowH * 0.16f)
            for (k in 0 until runLen) {
                val left = runLeft + bounds[k] + marginPx * k
                val right = runLeft + bounds[k + 1] + marginPx * k
                val cal = profile.forChar(row[start + k].label[0])
                val dyPx = ((cal?.biasY ?: 0f) * rowH * verticalShiftScale).coerceIn(-maxDyPx, maxDyPx)
                result[start + k] = Box(left, rowTop + dyPx, right, rowBottom + dyPx)
            }
        }
        return result
    }

    private fun isAdaptableLetter(def: KeyDef): Boolean =
        !def.isSpecial && !def.isSpacer && def.label.length == 1 && def.label[0].lowercaseChar() in 'a'..'z'
}
