package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin per-key touch calibration and 2D Power-Diagram (weighted Voronoi) keycap geometry
 * derived from local typing telemetry (`mcphee_telemetry.db`).
 *
 * Anti-runaway guarantee:
 * - Calibration is always computed relative to fixed canonical QWERTY centers (`SwipeGeometry`),
 *   and `KeyboardView` always logs telemetry using unadapted baseline key positions.
 * - Offsets are Bayesian-damped (`n / (n + PRIOR_N)`) and hard-clamped so Voronoi cells stay
 *   convex, disjoint, and flush with the keyboard's anchor keys (`Shift`, `Backspace`, bottom row).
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
        /** Damped vertical offset in row-height units (positive = down). */
        val biasY: Float,
        /** Horizontal scatter std-dev in canonical units. */
        val stdX: Float,
        /** Relative area/width weight for 2D Power-Diagram tessellation (clamped [0.76, 1.30]). */
        val widthWeight: Float,
    )

    /**
     * Where Space presses land on one layout and keyboard height, in canonical x. Measured from Space
     * presses alone, apart from letter calibration, and usable once it has as many samples as one
     * letter key needs ([MIN_KEY_SAMPLES]), whatever the letters' readiness.
     */
    data class SpaceReach(
        val count: Int,
        val meanX: Float,
        val stdX: Float,
    ) {
        val isReady: Boolean get() = count >= MIN_KEY_SAMPLES

        companion object {
            val NONE = SpaceReach(count = 0, meanX = 0f, stdX = 0f)
        }
    }

    /** Names the presses a [Profile] is built from: one layout revision ([KeyboardLayout.geometryId]) at one height. */
    fun profileKey(geometryId: String, heightPresetId: String): String = "$geometryId:$heightPresetId"

    data class Profile(
        val byLetter: Map<Char, KeyCalibration> = emptyMap(),
        val totalSamples: Int = 0,
        val calibratedKeys: Int = 0,
        val geometryKey: String = "",
        val spaceReach: SpaceReach = SpaceReach.NONE,
    ) {
        val isReady: Boolean get() = totalSamples >= MIN_TOTAL_SAMPLES && calibratedKeys > 0

        fun forChar(ch: Char): KeyCalibration? = byLetter[ch.lowercaseChar()]

        /**
         * The calibration of the key that types [keyLetters], every letter one key types (a merged
         * key's group). A key's presses are recorded under the one letter it emits, and a profile
         * holds the presses of one layout revision, so at most one of the letters has an entry.
         */
        fun forKey(keyLetters: String): KeyCalibration? {
            val found = keyLetters.mapNotNull { byLetter[it.lowercaseChar()] }
            check(found.size <= 1) { "TOUCH_PROFILE_KEY_SPLIT letters=$keyLetters entries=${found.size}" }
            return found.firstOrNull()
        }
    }

    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    data class Point2D(
        val x: Float,
        val y: Float,
    )

    data class VoronoiCell(
        val rowIndex: Int,
        val colIndex: Int,
        val ch: Char,
        /** Measured damped touch landing site in view pixels. */
        val siteX: Float,
        val siteY: Float,
        /** Power-diagram additive weight in px². */
        val powerWeight: Float,
        /** Inset convex polygon vertices in CCW/CW order (screen pixels). */
        val polygon: List<Point2D>,
        val centroidX: Float,
        val centroidY: Float,
        val bounds: Box,
    )

    data class VoronoiLayout(
        val cells: List<VoronoiCell>,
        val byGridPos: Map<Pair<Int, Int>, VoronoiCell>,
        val yAnisotropySq: Float,
        val letterTop: Float,
        val letterBottom: Float,
        val shiftRight: Float,
        val bkspLeft: Float,
        val zRowTop: Float,
        val obstacleBoxes: List<Box> = emptyList(),
    )

    val EMPTY = Profile()

    const val MIN_TOTAL_SAMPLES = 40
    private const val MIN_KEY_SAMPLES = 8
    private const val PRIOR_N = 25.0
    private const val PRIOR_Y_N = 45.0
    private const val MAX_BIAS_X = 0.26f
    private const val MAX_BIAS_Y = 0.24f
    private const val BIAS_X_DAMPING = 0.90f
    private const val BIAS_Y_DAMPING = 0.85f
    private const val MIN_WIDTH_WEIGHT = 0.84f
    private const val MAX_WIDTH_WEIGHT = 1.18f
    private const val SITE_SHIFT_GAIN = 0.85f
    private const val POWER_WEIGHT_SCALE = 0.55f
    private const val Y_ANISOTROPY = 1.18f

    /** Spacebar-band vertical cutoff in canonical units (`ROW_ASPECT * 2.5 = 3.125`). */
    const val SPACEBAR_OUTLIER_Y = SwipeGeometry.ROW_ASPECT * 2.5f
    const val MAX_CLEAN_ABS_DX = 0.85f
    const val MAX_CLEAN_ABS_DY = 0.95f

    /**
     * Whether a recorded press went down on the key it typed. Only then is its touch-down evidence of where
     * that key is pressed: a finger that slid over from a neighbour went down where the neighbour is.
     * Telemetry records it as [keyChanged] since schema v9. For an older press (null) only a touch-down
     * inside the typed key's painted box shows it.
     */
    fun wentDownOnItsKey(
        keyChanged: Boolean?,
        downX: Float?,
        downY: Float?,
        keyCenterX: Float?,
        keyCenterY: Float?,
        keyWidthPx: Float?,
        keyHeightPx: Float?,
    ): Boolean {
        if (keyChanged != null) return !keyChanged
        if (downX == null || downY == null || keyCenterX == null || keyCenterY == null) return false
        if (keyWidthPx == null || keyHeightPx == null) return false
        return abs(downX - keyCenterX) <= keyWidthPx / 2f && abs(downY - keyCenterY) <= keyHeightPx / 2f
    }

    /**
     * Mean and spread of [count] Space press positions (canonical x) from their sum and sum of
     * squares. Non-finite sums give [SpaceReach.NONE], as non-finite letter aggregates are skipped.
     */
    fun buildSpaceReach(count: Int, sumX: Double, sumXSq: Double): SpaceReach {
        if (count <= 0 || !sumX.isFinite() || !sumXSq.isFinite()) return SpaceReach.NONE
        val mean = sumX / count
        val variance = (sumXSq / count - mean * mean).coerceAtLeast(0.0)
        return SpaceReach(count = count, meanX = mean.toFloat(), stdX = sqrt(variance).toFloat())
    }

    /**
     * Builds a damped, outlier-safe [Profile] from per-key aggregates collected against fixed
     * canonical [SwipeGeometry] centers.
     */
    private fun isFiniteAggregate(a: RawKeyAggregate): Boolean =
        a.ch in 'a'..'z' &&
            a.count > 0 &&
            a.sumDx.isFinite() &&
            a.sumDy.isFinite() &&
            a.sumDxSq.isFinite() &&
            a.sumDySq.isFinite()

    private fun isFiniteBox(box: Box): Boolean =
        box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite()

    fun buildProfile(
        aggregates: List<RawKeyAggregate>,
        geometryKey: String = "",
    ): Profile {
        if (aggregates.isEmpty()) return Profile(geometryKey = geometryKey)
        val finiteAggs = aggregates.filter(::isFiniteAggregate)
        if (finiteAggs.isEmpty()) return Profile(geometryKey = geometryKey)

        var total = 0
        for (a in finiteAggs) {
            total += a.count
        }
        if (total < MIN_TOTAL_SAMPLES) return Profile(totalSamples = total, geometryKey = geometryKey)

        val validAggs = finiteAggs.filter { it.count >= MIN_KEY_SAMPLES }
        if (validAggs.isEmpty()) return Profile(totalSamples = total, geometryKey = geometryKey)

        val meanLogN = validAggs.map { ln(1.0 + it.count) }.average()
        if (!meanLogN.isFinite()) return Profile(totalSamples = total, geometryKey = geometryKey)
        val out = HashMap<Char, KeyCalibration>(26)

        for (agg in validAggs) {
            val n = agg.count.toDouble()
            val shrink = n / (n + PRIOR_N)
            val shrinkY = n / (n + PRIOR_Y_N)
            val meanDx = agg.sumDx / n
            val meanDy = agg.sumDy / n
            val varX = (agg.sumDxSq / n - meanDx * meanDx).coerceAtLeast(0.0)
            val stdX = sqrt(varX).toFloat()

            val rawBiasX = (shrink * meanDx * BIAS_X_DAMPING).toFloat()
            val rawBiasY = (shrinkY * (meanDy / SwipeGeometry.ROW_ASPECT) * BIAS_Y_DAMPING).toFloat()
            val freqDelta = ((ln(1.0 + n) - meanLogN) * 0.14).toFloat()
            val rawScatter = (stdX - 0.24f) * 0.40f
            if (!stdX.isFinite() || !rawBiasX.isFinite() || !rawBiasY.isFinite() ||
                !freqDelta.isFinite() || !rawScatter.isFinite()
            ) {
                continue
            }

            val biasX = rawBiasX.coerceIn(-MAX_BIAS_X, MAX_BIAS_X)
            // Canonical Y uses ROW_ASPECT per row, so divide by ROW_ASPECT to express biasY in row-height units.
            val biasY = rawBiasY.coerceIn(-MAX_BIAS_Y, MAX_BIAS_Y)
            val scatterDelta = rawScatter.coerceIn(-0.08f, 0.14f)
            val rawWeight = 1.0f + (shrink.toFloat() * (freqDelta + scatterDelta))
            if (!rawWeight.isFinite()) continue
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
        return Profile(byLetter = out, totalSamples = total, calibratedKeys = out.size, geometryKey = geometryKey)
    }

    /**
     * Convenience builder directly from raw `(ch, canonicalX, canonicalY)` samples (used in tests
     * and offline evaluation). Filters Spacebar-band drag outliers and gross wrong-key slips.
     */
    fun buildFromSamples(
        samples: Iterable<Triple<Char, Float, Float>>,
        geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
        geometryKey: String = "",
    ): Profile {
        val count = IntArray(26)
        val sumDx = DoubleArray(26)
        val sumDy = DoubleArray(26)
        val sumDxSq = DoubleArray(26)
        val sumDySq = DoubleArray(26)
        val outlierY = geometry.spacebarOutlierY

        for ((rawCh, cx, cy) in samples) {
            if (!cx.isFinite() || !cy.isFinite()) continue
            val ch = rawCh.lowercaseChar()
            if (ch !in 'a'..'z') continue
            if (cy > outlierY) continue
            val idx = ch - 'a'
            val dx = cx - geometry.keyX(idx)
            val dy = cy - geometry.keyY(idx)
            if (!dx.isFinite() || !dy.isFinite()) continue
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
        return buildProfile(aggs, geometryKey = geometryKey)
    }

    /**
     * Computes a complete 2D Power-Diagram (weighted Voronoi) tessellation over all adaptable letter
     * keys of any keyboard layout (classic 3-row QWERTY, 4-row 8-col Quasi-QWERTY, merged-key,
     * split-center, KALQ, or personal split) while keeping cells strictly convex, disjoint,
     * bounded cleanly inside their row envelopes (no edge-spacer ballooning on `a`/`l`), and flush
     * with every non-letter anchor key (no diagonal slice into `k` above `Backspace`).
     */
    fun buildVoronoiLayout(
        keyDefs: List<List<KeyDef>>,
        baseBoxes: List<List<Box>>,
        profile: Profile,
        marginPx: Float,
        shiftScale: Float = 1.0f,
        verticalMarginPx: Float = marginPx,
    ): VoronoiLayout? {
        if (!profile.isReady || keyDefs.size != baseBoxes.size) return null
        if (!marginPx.isFinite() || !shiftScale.isFinite() || !verticalMarginPx.isFinite()) return null
        if (marginPx < 0f || verticalMarginPx < 0f) return null
        val scale = shiftScale.coerceIn(0f, 1f)

        val letterRowIndices = ArrayList<Int>(4)
        var shiftBox: Box? = null
        var bkspBox: Box? = null
        var zBox: Box? = null
        val letterWidths = ArrayList<Float>(26)
        val letterHeights = ArrayList<Float>(26)
        val rowLetterBounds = HashMap<Int, Pair<Float, Float>>() // rowIdx -> (minLeft, maxRight) of letters in row
        val rawObstacles = ArrayList<Pair<Int, Box>>(24) // (rowIdx, box)
        val splitBarriers = ArrayList<Triple<Int, Float, Float>>() // (rowIdx, left, right) for interior split spacers

        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val boxes = baseBoxes[r]
            if (row.size != boxes.size) return null
            var rowHasLetter = false
            var rowMinL = Float.POSITIVE_INFINITY
            var rowMaxR = Float.NEGATIVE_INFINITY
            for (c in row.indices) {
                val def = row[c]
                val box = boxes[c]
                if (!isFiniteBox(box)) return null
                when {
                    def.code == KeyCode.SHIFT -> shiftBox = box
                    def.code == KeyCode.DELETE -> bkspBox = box
                    def.primaryLetter == 'z' -> zBox = box
                }
                if (isAdaptableLetter(def)) {
                    rowHasLetter = true
                    if (box.left < rowMinL) rowMinL = box.left
                    if (box.right > rowMaxR) rowMaxR = box.right
                    letterWidths.add(box.width + marginPx)
                    letterHeights.add(box.height + verticalMarginPx)
                } else if (!def.isSpacer) {
                    rawObstacles.add(r to box)
                } else if (c > 0 && c < row.lastIndex) {
                    splitBarriers.add(Triple(r, box.left, box.right))
                }
            }
            if (rowHasLetter) {
                letterRowIndices.add(r)
                rowLetterBounds[r] = rowMinL to rowMaxR
            }
        }
        if (letterRowIndices.isEmpty() || letterWidths.size < 4) return null

        letterWidths.sort()
        letterHeights.sort()
        val unitW = letterWidths[letterWidths.size / 2]
        val unitH = letterHeights[letterHeights.size / 2]
        if (!unitW.isFinite() || !unitH.isFinite() || unitW <= 1f || unitH <= 1f) return null

        val firstLetterRow = letterRowIndices.first()
        val lastLetterRow = letterRowIndices.last()
        // Only non-letter keys inside the letter-row band are Voronoi obstacles; top number rows and
        // bottom spacebar/utility rows are bounded cleanly by [letterTop, letterBottom].
        val obstacleBoxes = rawObstacles
            .filter { (r, _) -> r in firstLetterRow..lastLetterRow }
            .map { it.second }
        val letterTop = baseBoxes[firstLetterRow].filterIndexed { c, _ -> isAdaptableLetter(keyDefs[firstLetterRow][c]) }
            .minOf { it.top }
        val letterBottom = baseBoxes[lastLetterRow].filterIndexed { c, _ -> isAdaptableLetter(keyDefs[lastLetterRow][c]) }
            .maxOf { it.bottom }
        val zRowTop = zBox?.top ?: baseBoxes[lastLetterRow].minOf { it.top }
        val shiftRight = shiftBox?.right ?: Float.NEGATIVE_INFINITY
        val bkspLeft = bkspBox?.left ?: Float.POSITIVE_INFINITY

        data class Site(
            val rowIndex: Int,
            val colIndex: Int,
            val ch: Char,
            val baseBox: Box,
            val siteX: Float,
            val siteY: Float,
            val powerWeight: Float,
            val isTopOuterEdge: Boolean,
        )

        val sites = ArrayList<Site>(26)
        for (r in letterRowIndices) {
            val row = keyDefs[r]
            val boxes = baseBoxes[r]
            val letterCols = row.indices.filter { isAdaptableLetter(row[it]) }
            val firstCol = letterCols.firstOrNull() ?: -1
            val lastCol = letterCols.lastOrNull() ?: -1
            for (c in letterCols) {
                val def = row[c]
                val ch = def.primaryLetter ?: continue
                val base = boxes[c]
                val cal = profile.forChar(ch)
                val bx = cal?.biasX?.takeIf { it.isFinite() }?.coerceIn(-MAX_BIAS_X, MAX_BIAS_X) ?: 0f
                val rawBy = cal?.biasY?.takeIf { it.isFinite() }?.coerceIn(-MAX_BIAS_Y, MAX_BIAS_Y) ?: 0f
                val isTopOuter = (r == firstLetterRow && (c == firstCol || c == lastCol))
                // Prevent outer top-row corners ('q', 'p', etc.) from drooping onto row-1 shoulders.
                val by = if (isTopOuter) rawBy.coerceAtMost(0.05f) else rawBy
                val ww = cal?.widthWeight?.takeIf { it.isFinite() }?.coerceIn(MIN_WIDTH_WEIGHT, MAX_WIDTH_WEIGHT) ?: 1f
                val sx = base.centerX + bx * unitW * SITE_SHIFT_GAIN * scale
                val sy = base.centerY + by * unitH * SITE_SHIFT_GAIN * scale
                val pw = (ww - 1f) * (unitW * unitW) * POWER_WEIGHT_SCALE * scale
                if (!sx.isFinite() || !sy.isFinite() || !pw.isFinite()) return null
                sites.add(
                    Site(
                        rowIndex = r,
                        colIndex = c,
                        ch = ch,
                        baseBox = base,
                        siteX = sx,
                        siteY = sy,
                        powerWeight = pw,
                        isTopOuterEdge = isTopOuter,
                    ),
                )
            }
        }
        if (sites.size < 4) return null

        val ay2 = Y_ANISOTROPY * Y_ANISOTROPY
        val halfGapX = marginPx * 0.5f
        val halfGapY = verticalMarginPx * 0.5f
        val edgeSlackX = unitW * 0.08f
        val cells = ArrayList<VoronoiCell>(sites.size)
        val byGridPos = HashMap<Pair<Int, Int>, VoronoiCell>(sites.size * 2)

        for (i in sites.indices) {
            val s = sites[i]
            // Bound each cell cleanly to its row's letter span (+ small slack so edge letters like
            // 'a' and 'l' never balloon across 0.5u dead spacers) and ±0.55 row vertically.
            val (rowMinL, rowMaxR) = rowLetterBounds[s.rowIndex] ?: (s.baseBox.left to s.baseBox.right)
            val envLeft = (rowMinL - edgeSlackX).coerceAtLeast(
                min(s.baseBox.left, baseBoxes[s.rowIndex].first().left),
            )
            val envRight = (rowMaxR + edgeSlackX).coerceAtMost(
                max(s.baseBox.right, baseBoxes[s.rowIndex].last().right),
            )
            val envTop = max(letterTop, s.baseBox.top - unitH * 0.55f)
            val envBot = min(letterBottom, s.baseBox.bottom + unitH * 0.55f)
            var poly: List<Point2D> = rectPolygon(envLeft, envTop, envRight, envBot)

            // Respect interior split spacers (KALQ / Personal Split center gap).
            for ((sr, sl, sRight) in splitBarriers) {
                if (sr == s.rowIndex || abs(sr - s.rowIndex) <= 1) {
                    if (s.baseBox.right <= sl + marginPx) {
                        poly = clipPolyHalfPlane(poly, 1f, 0f, sl)
                    } else if (s.baseBox.left >= sRight - marginPx) {
                        poly = clipPolyHalfPlane(poly, -1f, 0f, -sRight)
                    }
                }
            }

            // Clip flush against every neighboring non-letter obstacle key (Shift, Backspace, Del,
            // Space, Enter, etc.) — clean axis-aligned walls instead of oblique slices into 'k'.
            for (obs in obstacleBoxes) {
                val sameRowY = obs.bottom > s.baseBox.top + 1f && obs.top < s.baseBox.bottom - 1f
                if (sameRowY) {
                    if (obs.right <= s.baseBox.left + marginPx + 1f) {
                        poly = clipPolyHalfPlane(poly, -1f, 0f, -(obs.right + marginPx))
                    } else if (obs.left >= s.baseBox.right - marginPx - 1f) {
                        poly = clipPolyHalfPlane(poly, 1f, 0f, obs.left - marginPx)
                    }
                } else {
                    val horizOverlap = obs.right > s.baseBox.left - unitW * 0.12f &&
                        obs.left < s.baseBox.right + unitW * 0.12f
                    if (horizOverlap) {
                        if (obs.top >= s.baseBox.bottom - 1f && obs.top <= s.baseBox.bottom + unitH * 0.75f) {
                            val gap = min(verticalMarginPx, max(0f, obs.top - s.baseBox.bottom))
                            poly = clipPolyHalfPlane(poly, 0f, 1f, obs.top - gap)
                        } else if (obs.bottom <= s.baseBox.top + 1f && obs.bottom >= s.baseBox.top - unitH * 0.75f) {
                            val gap = min(verticalMarginPx, max(0f, s.baseBox.top - obs.bottom))
                            poly = clipPolyHalfPlane(poly, 0f, -1f, -(obs.bottom + gap))
                        }
                    }
                }
                if (poly.size < 3) break
            }

            for (j in sites.indices) {
                if (i == j) continue
                val o = sites[j]
                val a = 2f * (o.siteX - s.siteX)
                val b = 2f * ay2 * (o.siteY - s.siteY)
                val c = (o.siteX * o.siteX - s.siteX * s.siteX) +
                    ay2 * (o.siteY * o.siteY - s.siteY * s.siteY) +
                    (s.powerWeight - o.powerWeight)
                val norm = hypot(a, b)
                if (norm < 1e-5f) continue
                val nx = a / norm
                val ny = b / norm
                val dirHalfGap = hypot(nx * halfGapX, ny * halfGapY)
                poly = clipPolyHalfPlane(poly, a, b, c - dirHalfGap * norm)
                if (poly.size < 3) break
            }

            // A cell clipped away means this geometry cannot be adapted; its plain rectangle could
            // overlap the neighbors that clipped it, so no adapted layout is built at all.
            if (poly.size < 3) return null
            val finalPoly = poly
            val (cx, cy) = polygonCentroid(finalPoly)
            val bounds = polygonBounds(finalPoly)
            val cell = VoronoiCell(
                rowIndex = s.rowIndex,
                colIndex = s.colIndex,
                ch = s.ch,
                siteX = s.siteX,
                siteY = s.siteY,
                powerWeight = s.powerWeight,
                polygon = finalPoly,
                centroidX = cx,
                centroidY = cy,
                bounds = bounds,
            )
            cells.add(cell)
            byGridPos[s.rowIndex to s.colIndex] = cell
        }

        return VoronoiLayout(
            cells = cells,
            byGridPos = byGridPos,
            yAnisotropySq = ay2,
            letterTop = letterTop,
            letterBottom = letterBottom,
            shiftRight = shiftRight,
            bkspLeft = bkspLeft,
            zRowTop = zRowTop,
            obstacleBoxes = obstacleBoxes,
        )
    }

    /**
     * Resolves a touch `(x, y)` against a 2D [VoronoiLayout].
     *
     * When [exactPolygonFirst] is true (`VISIBLE` mode), taps inside any drawn Voronoi polygon
     * always resolve 1:1 to that exact key; taps in inter-cell gutters resolve to the winning
     * Power-Diagram site (matching the exact half-plane bisector shown on screen).
     * Returns `null` when `(x, y)` falls outside the letter region or inside any non-letter anchor key.
     */
    fun findVoronoiKey(
        layout: VoronoiLayout,
        x: Float,
        y: Float,
        marginPx: Float,
        exactPolygonFirst: Boolean = true,
        verticalMarginPx: Float = marginPx,
    ): Pair<Int, Int>? {
        if (!x.isFinite() || !y.isFinite() || !marginPx.isFinite() || !verticalMarginPx.isFinite()) {
            return null
        }
        if (exactPolygonFirst) {
            for (cell in layout.cells) {
                if (pointInConvexPolygon(x, y, cell.polygon)) {
                    return cell.rowIndex to cell.colIndex
                }
            }
        }

        if (y < layout.letterTop - verticalMarginPx * 0.5f || y > layout.letterBottom + verticalMarginPx * 0.5f) return null
        val halfH = marginPx * 0.5f
        val halfV = verticalMarginPx * 0.5f
        for (obs in layout.obstacleBoxes) {
            if (x >= obs.left - halfH && x <= obs.right + halfH && y >= obs.top - halfV && y <= obs.bottom + halfV) {
                return null
            }
        }

        var bestCell: VoronoiCell? = null
        var bestScore = Float.POSITIVE_INFINITY
        for (cell in layout.cells) {
            val dx = x - cell.siteX
            val dy = y - cell.siteY
            val score = dx * dx + layout.yAnisotropySq * dy * dy - cell.powerWeight
            if (score < bestScore) {
                bestScore = score
                bestCell = cell
            }
        }
        return bestCell?.let { it.rowIndex to it.colIndex }
    }

    /**
     * Computes a right-aligned `(anchorRightX, baselineTopY)` inside a convex polygon for small
     * corner long-press hints (`1..0`, `@`, `ß`, `ç`, `ñ`) so they never touch slanted roof edges.
     */
    fun hintAnchorForPolygon(
        polygon: List<Point2D>,
        bounds: Box,
        centroidX: Float,
        hintHeightPx: Float,
        insetPx: Float,
    ): Pair<Float, Float> {
        if (!isFiniteBox(bounds) || !centroidX.isFinite() || !hintHeightPx.isFinite() || !insetPx.isFinite()) {
            val safeX = if (isFiniteBox(bounds)) bounds.centerX else 0f
            val safeY = if (isFiniteBox(bounds)) bounds.top else 0f
            return safeX to safeY
        }
        val safeInset = insetPx.coerceAtLeast(0f)
        val safeHintH = hintHeightPx.coerceAtLeast(0f)
        val minX = bounds.left + safeInset
        val maxX = bounds.right - safeInset
        if (minX > maxX) {
            val clampedTop = bounds.top + safeInset.coerceAtMost(bounds.height.coerceAtLeast(0f) * 0.5f)
            return bounds.centerX to clampedTop
        }
        if (polygon.isEmpty()) {
            return maxX to (bounds.top + safeInset)
        }
        var topY = bounds.top + safeInset
        var rxTop = maxXAtY(polygon, topY)
        var rxBot = maxXAtY(polygon, topY + safeHintH)
        var rightX = min(rxTop, rxBot) - safeInset
        if (!rightX.isFinite() || rightX < centroidX + safeInset * 1.5f) {
            // Pitched roof (e.g., 'a'/'s'): step slightly down so the hint sits cleanly inside the slope.
            topY = bounds.top + max(safeInset * 2f, bounds.height.coerceAtLeast(0f) * 0.16f)
            rxTop = maxXAtY(polygon, topY)
            rxBot = maxXAtY(polygon, topY + safeHintH)
            rightX = min(rxTop, rxBot) - safeInset
        }
        val clampedX = if (rightX.isFinite()) rightX.coerceIn(minX, maxX) else maxX
        return clampedX to topY
    }

    fun maxXAtY(polygon: List<Point2D>, y: Float): Float {
        var best = Float.NEGATIVE_INFINITY
        val n = polygon.size
        for (i in 0 until n) {
            val p0 = polygon[i]
            val p1 = polygon[(i + 1) % n]
            if ((p0.y <= y && y <= p1.y) || (p1.y <= y && y <= p0.y)) {
                val dy = p1.y - p0.y
                if (abs(dy) > 1e-5f) {
                    val t = (y - p0.y) / dy
                    val ix = p0.x + t * (p1.x - p0.x)
                    if (ix > best) best = ix
                } else {
                    if (p0.x > best) best = p0.x
                    if (p1.x > best) best = p1.x
                }
            }
        }
        if (best.isInfinite()) {
            for (p in polygon) if (p.x > best) best = p.x
        }
        return best
    }

    fun pointInConvexPolygon(x: Float, y: Float, polygon: List<Point2D>): Boolean {
        val n = polygon.size
        if (n < 3 || !x.isFinite() || !y.isFinite()) return false
        var pos = false
        var neg = false
        for (i in 0 until n) {
            val a = polygon[i]
            val b = polygon[(i + 1) % n]
            if (!a.x.isFinite() || !a.y.isFinite() || !b.x.isFinite() || !b.y.isFinite()) return false
            val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (!cross.isFinite()) return false
            if (cross > 1e-4f) pos = true
            else if (cross < -1e-4f) neg = true
            if (pos && neg) return false
        }
        return true
    }

    private fun rectPolygon(left: Float, top: Float, right: Float, bottom: Float): List<Point2D> = listOf(
        Point2D(left, top),
        Point2D(right, top),
        Point2D(right, bottom),
        Point2D(left, bottom),
    )

    private fun clipPolyHalfPlane(poly: List<Point2D>, a: Float, b: Float, c: Float): List<Point2D> {
        if (poly.isEmpty()) return emptyList()
        val out = ArrayList<Point2D>(poly.size + 1)
        val n = poly.size
        for (i in 0 until n) {
            val p1 = poly[i]
            val p2 = poly[(i + 1) % n]
            val v1 = a * p1.x + b * p1.y - c
            val v2 = a * p2.x + b * p2.y - c
            val in1 = v1 <= 1e-5f
            val in2 = v2 <= 1e-5f
            if (in1) out.add(p1)
            if (in1 != in2) {
                val denom = v1 - v2
                val t = if (abs(denom) > 1e-7f) v1 / denom else 0f
                out.add(Point2D(p1.x + t * (p2.x - p1.x), p1.y + t * (p2.y - p1.y)))
            }
        }
        return out
    }

    private fun polygonCentroid(poly: List<Point2D>): Pair<Float, Float> {
        var area2 = 0.0
        var cx = 0.0
        var cy = 0.0
        val n = poly.size
        for (i in 0 until n) {
            val p0 = poly[i]
            val p1 = poly[(i + 1) % n]
            val cross = p0.x.toDouble() * p1.y.toDouble() - p1.x.toDouble() * p0.y.toDouble()
            area2 += cross
            cx += (p0.x + p1.x) * cross
            cy += (p0.y + p1.y) * cross
        }
        if (abs(area2) < 1e-5) {
            val avgX = poly.sumOf { it.x.toDouble() } / n.coerceAtLeast(1)
            val avgY = poly.sumOf { it.y.toDouble() } / n.coerceAtLeast(1)
            return avgX.toFloat() to avgY.toFloat()
        }
        return (cx / (3.0 * area2)).toFloat() to (cy / (3.0 * area2)).toFloat()
    }

    private fun polygonBounds(poly: List<Point2D>): Box {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in poly) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return Box(minX, minY, maxX, maxY)
    }

    private fun isAdaptableLetter(def: KeyDef): Boolean = def.isLetterKey
}
