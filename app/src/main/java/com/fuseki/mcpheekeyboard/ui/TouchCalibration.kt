package com.fuseki.mcpheekeyboard.ui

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
    private const val MIN_WIDTH_WEIGHT = 0.76f
    private const val MAX_WIDTH_WEIGHT = 1.30f
    private const val SITE_SHIFT_GAIN = 0.85f
    private const val POWER_WEIGHT_SCALE = 0.65f
    private const val Y_ANISOTROPY = 1.18f

    /** Spacebar-band vertical cutoff in canonical units (`ROW_ASPECT * 2.5 = 3.125`). */
    const val SPACEBAR_OUTLIER_Y = SwipeGeometry.ROW_ASPECT * 2.5f
    const val MAX_CLEAN_ABS_DX = 0.85f
    const val MAX_CLEAN_ABS_DY = 0.95f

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

    fun buildProfile(aggregates: List<RawKeyAggregate>): Profile {
        if (aggregates.isEmpty()) return EMPTY
        val finiteAggs = aggregates.filter(::isFiniteAggregate)
        if (finiteAggs.isEmpty()) return EMPTY

        var total = 0
        for (a in finiteAggs) {
            total += a.count
        }
        if (total < MIN_TOTAL_SAMPLES) return Profile(totalSamples = total)

        val validAggs = finiteAggs.filter { it.count >= MIN_KEY_SAMPLES }
        if (validAggs.isEmpty()) return Profile(totalSamples = total)

        val meanLogN = validAggs.map { ln(1.0 + it.count) }.average()
        if (!meanLogN.isFinite()) return Profile(totalSamples = total)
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
            if (!cx.isFinite() || !cy.isFinite()) continue
            val ch = rawCh.lowercaseChar()
            if (ch !in 'a'..'z') continue
            if (cy > SPACEBAR_OUTLIER_Y) continue
            val idx = ch - 'a'
            val dx = cx - SwipeGeometry.keyX(idx)
            val dy = cy - SwipeGeometry.keyY(idx)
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
        return buildProfile(aggs)
    }

    /**
     * Computes a complete 2D Power-Diagram (weighted Voronoi) tessellation over the 26 QWERTY
     * letter keys so horizontal, vertical, and diagonal borders morph smoothly to the user's
     * measured touch clusters while staying strictly convex, disjoint, and flush with anchor keys.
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

        var qRow = -1
        var aRow = -1
        var zRow = -1
        var qBox: Box? = null
        var pBox: Box? = null
        var zBox: Box? = null
        var shiftBox: Box? = null
        var bkspBox: Box? = null

        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val boxes = baseBoxes[r]
            if (row.size != boxes.size) return null
            for (c in row.indices) {
                val def = row[c]
                val box = boxes[c]
                when {
                    def.label == "q" -> {
                        qRow = r
                        qBox = box
                    }
                    def.label == "p" -> pBox = box
                    def.label == "a" -> aRow = r
                    def.label == "z" -> {
                        zRow = r
                        zBox = box
                    }
                    def.code == KeyCode.SHIFT -> shiftBox = box
                    def.code == KeyCode.DELETE -> bkspBox = box
                }
            }
        }

        val q = qBox?.takeIf(::isFiniteBox) ?: return null
        val p = pBox?.takeIf(::isFiniteBox) ?: return null
        val z = zBox?.takeIf(::isFiniteBox) ?: return null
        if (qRow < 0 || aRow < 0 || zRow < 0) return null

        val unitW = (p.centerX - q.centerX) / 9f
        val unitH = (z.centerY - q.centerY) / 2f
        if (!unitW.isFinite() || !unitH.isFinite() || unitW <= 1f || unitH <= 1f) return null

        val row0Top = q.top
        val row0Left = q.left
        val row0Right = p.right
        val zRowTop = z.top
        val zRowBottom = z.bottom
        val shiftRight = shiftBox?.right ?: (z.left - marginPx)
        val bkspLeft = bkspBox?.left ?: (row0Right - unitW * 1.5f)

        data class Site(
            val rowIndex: Int,
            val colIndex: Int,
            val ch: Char,
            val baseBox: Box,
            val siteX: Float,
            val siteY: Float,
            val powerWeight: Float,
            val isRowALeftEdge: Boolean,
            val isRowARightEdge: Boolean,
        )

        val sites = ArrayList<Site>(26)
        val letterRows = intArrayOf(qRow, aRow, zRow)
        for (r in letterRows) {
            val row = keyDefs[r]
            val boxes = baseBoxes[r]
            val letterCols = row.indices.filter { isAdaptableLetter(row[it]) }
            val firstCol = letterCols.firstOrNull() ?: -1
            val lastCol = letterCols.lastOrNull() ?: -1
            for (c in letterCols) {
                val ch = row[c].label[0].lowercaseChar()
                val base = boxes[c]
                if (!isFiniteBox(base)) return null
                val cal = profile.forChar(ch)
                val bx = cal?.biasX?.takeIf { it.isFinite() }?.coerceIn(-MAX_BIAS_X, MAX_BIAS_X) ?: 0f
                val rawBy = cal?.biasY?.takeIf { it.isFinite() }?.coerceIn(-MAX_BIAS_Y, MAX_BIAS_Y) ?: 0f
                // Prevent outer row-0 keys ('q', 'p') from drooping down and pinching 'a'/'w'/'l' shoulders.
                val by = if (r == qRow && (ch == 'q' || ch == 'p')) rawBy.coerceAtMost(0.05f) else rawBy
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
                        isRowALeftEdge = (r == aRow && c == firstCol),
                        isRowARightEdge = (r == aRow && c == lastCol),
                    ),
                )
            }
        }
        if (sites.size < 20) return null

        val ay2 = Y_ANISOTROPY * Y_ANISOTROPY
        val halfGapX = marginPx * 0.5f
        val halfGapY = verticalMarginPx * 0.5f
        val cells = ArrayList<VoronoiCell>(sites.size)
        val byGridPos = HashMap<Pair<Int, Int>, VoronoiCell>(sites.size * 2)

        for (i in sites.indices) {
            val s = sites[i]
            var poly: List<Point2D> = when (s.rowIndex) {
                qRow -> rectPolygon(row0Left, row0Top, row0Right, zRowTop - verticalMarginPx)
                aRow -> {
                    val maxY = if (s.isRowALeftEdge || s.isRowARightEdge) zRowTop - verticalMarginPx else zRowBottom
                    var p0 = rectPolygon(row0Left, row0Top, row0Right, maxY)
                    if (!s.isRowALeftEdge && !s.isRowARightEdge) {
                        // Corner guards guarantee interior row-1 cells can never intrude into Shift or Backspace.
                        val x0 = shiftRight + marginPx
                        val y0 = zRowTop - verticalMarginPx
                        p0 = clipPolyHalfPlane(p0, -3f, 1f, -3f * x0 + y0)
                        val x1 = bkspLeft - marginPx
                        p0 = clipPolyHalfPlane(p0, 3f, 1f, 3f * x1 + y0)
                    }
                    p0
                }
                else -> rectPolygon(shiftRight + marginPx, row0Top, bkspLeft - marginPx, zRowBottom)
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

            val finalPoly = if (poly.size >= 3) poly else rectPolygon(s.baseBox.left, s.baseBox.top, s.baseBox.right, s.baseBox.bottom)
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
            letterTop = row0Top,
            letterBottom = zRowBottom,
            shiftRight = shiftRight,
            bkspLeft = bkspLeft,
            zRowTop = zRowTop,
        )
    }

    /**
     * Resolves a touch `(x, y)` against a 2D [VoronoiLayout].
     *
     * When [exactPolygonFirst] is true (`VISIBLE` mode), taps inside any drawn Voronoi polygon
     * always resolve 1:1 to that exact key; taps in inter-cell gutters resolve to the winning
     * Power-Diagram site (matching the exact half-plane bisector shown on screen).
     * Returns `null` when `(x, y)` falls outside the letter region or inside `Shift`/`Backspace`.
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
        if (y >= layout.zRowTop - verticalMarginPx * 0.5f && (x <= layout.shiftRight + marginPx * 0.5f || x >= layout.bkspLeft - marginPx * 0.5f)) {
            return null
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

    private fun isAdaptableLetter(def: KeyDef): Boolean =
        !def.isSpecial && !def.isSpacer && def.label.length == 1 && def.label[0].lowercaseChar() in 'a'..'z'
}
