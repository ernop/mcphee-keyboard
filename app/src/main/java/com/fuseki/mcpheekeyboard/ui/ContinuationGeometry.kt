package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.suggest.ContinuationAdvice
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin anchor-preserving continuation geometry for sparse prefixes (4+ letters, 1..5 exact
 * longer words, with all 1-edit continuations protected).
 *
 * Invariants:
 * 1. Original key anchors (label centers and pre-advice hit centers) NEVER move.
 * 2. Every exact-live key strictly contains its complete pre-advice painted & hit box.
 * 3. Every unprotected dead donor letter key retains a centered protected core of at least
 *    `min(dim, max(80% * dim, 48dp))` on both axes; zero room means zero transfer.
 * 4. Only shared straight edges between an exact-live letter key and an unprotected dead letter
 *    key qualify in `FADE_AND_EXPAND`, strictly excluding corner squares, diagonals, special keys,
 *    spacers, keyboard edges, and ties between competing live neighbors.
 * 5. Any transferred touch is flagged (`transferred = true`) so aim training and flick gestures
 *    exclude it.
 */
object ContinuationGeometry {

    enum class KeyVisualState {
        EXACT_LIVE,
        PROTECTED,
        DEAD_UNPROTECTED,
    }

    enum class Edge {
        LEFT,
        RIGHT,
        TOP,
        BOTTOM,
    }

    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f

        fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
    }

    data class TransferStrip(
        val donor: Pair<Int, Int>,
        val winner: Pair<Int, Int>,
        val box: Box,
        val edge: Edge,
    )

    data class HitResolution(
        val owner: Pair<Int, Int>,
        val transferred: Boolean,
        val originalOwner: Pair<Int, Int>,
    )

    data class Snapshot(
        val advice: ContinuationAdvice,
        val mode: PrefsStore.ContinuationCueMode,
        val keyStates: Map<Pair<Int, Int>, KeyVisualState>,
        val donorCoreBoxes: Map<Pair<Int, Int>, Box>,
        val visualBoxes: Map<Pair<Int, Int>, Box>,
        val transferStrips: List<TransferStrip>,
    ) {
        val deadCount: Int get() = keyStates.values.count { it == KeyVisualState.DEAD_UNPROTECTED }
        val exactLiveCount: Int get() = keyStates.values.count { it == KeyVisualState.EXACT_LIVE }

        /**
         * Resolves touch ownership for a point `(x, y)` whose baseline hit owner is [baseOwner].
         * Only transfers hits when [mode] is [PrefsStore.ContinuationCueMode.FADE_AND_EXPAND],
         * [baseOwner] is an unprotected dead donor, and `(x, y)` lies strictly inside a unique
         * claimed strip (outside the donor's protected core).
         */
        fun resolveHit(x: Float, y: Float, baseOwner: Pair<Int, Int>): HitResolution {
            if (mode != PrefsStore.ContinuationCueMode.FADE_AND_EXPAND || transferStrips.isEmpty()) {
                return HitResolution(baseOwner, transferred = false, originalOwner = baseOwner)
            }
            if (keyStates[baseOwner] != KeyVisualState.DEAD_UNPROTECTED) {
                return HitResolution(baseOwner, transferred = false, originalOwner = baseOwner)
            }
            val core = donorCoreBoxes[baseOwner]
            if (core != null && core.contains(x, y)) {
                return HitResolution(baseOwner, transferred = false, originalOwner = baseOwner)
            }
            var matched: TransferStrip? = null
            for (strip in transferStrips) {
                if (strip.donor != baseOwner) continue
                if (strip.box.contains(x, y)) {
                    if (matched != null && matched.winner != strip.winner) {
                        // Tie between two competing live neighbors stays with the original donor.
                        return HitResolution(baseOwner, transferred = false, originalOwner = baseOwner)
                    }
                    matched = strip
                }
            }
            return if (matched != null) {
                HitResolution(matched.winner, transferred = true, originalOwner = baseOwner)
            } else {
                HitResolution(baseOwner, transferred = false, originalOwner = baseOwner)
            }
        }
    }

    const val DEAD_FADE_BLEND: Float = 0.15f
    const val DEAD_VISUAL_INSET_FRAC: Float = 0.03f
    const val MAX_TRANSFER_FRAC: Float = 0.06f
    const val DONOR_CORE_MIN_FRAC: Float = 0.80f
    const val DONOR_CORE_MIN_DP: Float = 48f

    fun build(
        keyDefs: List<List<KeyDef>>,
        baseBoxes: List<List<KeyHitBox>>,
        geometry: KeyGeometry,
        advice: ContinuationAdvice?,
        mode: PrefsStore.ContinuationCueMode,
        density: Float,
        gapX: Float,
        gapY: Float,
        allowExpansion: Boolean,
    ): Snapshot? {
        if (mode == PrefsStore.ContinuationCueMode.OFF || advice == null || !advice.hasCue) return null
        if (keyDefs.size != baseBoxes.size) return null

        val keyStates = LinkedHashMap<Pair<Int, Int>, KeyVisualState>()
        val donorCoreBoxes = LinkedHashMap<Pair<Int, Int>, Box>()
        val minCorePx = DONOR_CORE_MIN_DP * density.coerceAtLeast(0.5f)

        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val boxRow = baseBoxes[r]
            if (row.size != boxRow.size) continue
            for (c in row.indices) {
                val kd = row[c]
                val hb = boxRow[c]
                if (!kd.isLetterKey || hb.isSpacer) continue
                val keyIdx = canonicalKeyIndexOf(kd, geometry) ?: continue
                val state = when {
                    advice.isExact(keyIdx) -> KeyVisualState.EXACT_LIVE
                    advice.isUnprotectedDead(keyIdx) -> KeyVisualState.DEAD_UNPROTECTED
                    else -> KeyVisualState.PROTECTED
                }
                val pos = r to c
                keyStates[pos] = state
                if (state == KeyVisualState.DEAD_UNPROTECTED) {
                    val w = (hb.right - hb.left).coerceAtLeast(0f)
                    val h = (hb.bottom - hb.top).coerceAtLeast(0f)
                    val coreW = min(w, max(w * DONOR_CORE_MIN_FRAC, minCorePx))
                    val coreH = min(h, max(h * DONOR_CORE_MIN_FRAC, minCorePx))
                    val cx = (hb.left + hb.right) * 0.5f
                    val cy = (hb.top + hb.bottom) * 0.5f
                    donorCoreBoxes[pos] = Box(
                        left = cx - coreW * 0.5f,
                        top = cy - coreH * 0.5f,
                        right = cx + coreW * 0.5f,
                        bottom = cy + coreH * 0.5f,
                    )
                }
            }
        }

        if (keyStates.values.none { it == KeyVisualState.EXACT_LIVE || it == KeyVisualState.DEAD_UNPROTECTED }) return null

        val transferStrips = ArrayList<TransferStrip>()
        val visualBoxes = LinkedHashMap<Pair<Int, Int>, Box>(keyStates.size)

        // Compute straight-edge transfers first (only in FADE_AND_EXPAND on rectangular fixed layouts).
        val doExpand = mode == PrefsStore.ContinuationCueMode.FADE_AND_EXPAND && allowExpansion
        val minSpanPx = 4f * density.coerceAtLeast(0.5f)
        val liveExpandLeft = HashMap<Pair<Int, Int>, Float>()
        val liveExpandRight = HashMap<Pair<Int, Int>, Float>()
        val liveExpandTop = HashMap<Pair<Int, Int>, Float>()
        val liveExpandBottom = HashMap<Pair<Int, Int>, Float>()

        // Visual-only gap fill for exact-live keys adjacent to dead neighbors (never touches donor's painted box).
        val halfGapX = (gapX * 0.45f).coerceAtLeast(0f)
        val halfGapY = (gapY * 0.45f).coerceAtLeast(0f)

        for ((pos, state) in keyStates) {
            if (state != KeyVisualState.DEAD_UNPROTECTED) continue
            val (r, c) = pos
            val hb = baseBoxes[r][c]
            val core = donorCoreBoxes.getValue(pos)
            val w = (hb.right - hb.left).coerceAtLeast(0f)
            val h = (hb.bottom - hb.top).coerceAtLeast(0f)
            val maxStripX = min(w * MAX_TRANSFER_FRAC, (w - core.width) * 0.5f).coerceAtLeast(0f)
            val maxStripY = min(h * MAX_TRANSFER_FRAC, (h - core.height) * 0.5f).coerceAtLeast(0f)

            // Same-row LEFT neighbor (donor's left edge -> winner expands right)
            val leftPos = r to (c - 1)
            if (c > 0 && keyStates[leftPos] == KeyVisualState.EXACT_LIVE) {
                val liveBox = baseBoxes[r][c - 1]
                val gap = (hb.left - liveBox.right).coerceAtLeast(0f)
                if (gap <= gapX * 2.5f + 2f) {
                    if (doExpand && maxStripX >= 0.5f && core.height >= minSpanPx) {
                        val stripRight = min(hb.left + maxStripX, core.left)
                        if (stripRight > hb.left) {
                            transferStrips.add(
                                TransferStrip(
                                    donor = pos,
                                    winner = leftPos,
                                    box = Box(hb.left, core.top, stripRight, core.bottom),
                                    edge = Edge.LEFT,
                                ),
                            )
                            val add = (stripRight - liveBox.right).coerceAtLeast(0f)
                            liveExpandRight[leftPos] = max(liveExpandRight[leftPos] ?: 0f, min(add, gap + maxStripX))
                        }
                    } else if (halfGapX > 0f) {
                        liveExpandRight[leftPos] = max(liveExpandRight[leftPos] ?: 0f, min(halfGapX, gap * 0.5f))
                    }
                }
            }

            // Same-row RIGHT neighbor (donor's right edge -> winner expands left)
            val rightPos = r to (c + 1)
            if (c + 1 < baseBoxes[r].size && keyStates[rightPos] == KeyVisualState.EXACT_LIVE) {
                val liveBox = baseBoxes[r][c + 1]
                val gap = (liveBox.left - hb.right).coerceAtLeast(0f)
                if (gap <= gapX * 2.5f + 2f) {
                    if (doExpand && maxStripX >= 0.5f && core.height >= minSpanPx) {
                        val stripLeft = max(hb.right - maxStripX, core.right)
                        if (stripLeft < hb.right) {
                            transferStrips.add(
                                TransferStrip(
                                    donor = pos,
                                    winner = rightPos,
                                    box = Box(stripLeft, core.top, hb.right, core.bottom),
                                    edge = Edge.RIGHT,
                                ),
                            )
                            val add = (liveBox.left - stripLeft).coerceAtLeast(0f)
                            liveExpandLeft[rightPos] = max(liveExpandLeft[rightPos] ?: 0f, min(add, gap + maxStripX))
                        }
                    } else if (halfGapX > 0f) {
                        liveExpandLeft[rightPos] = max(liveExpandLeft[rightPos] ?: 0f, min(halfGapX, gap * 0.5f))
                    }
                }
            }

            // Adjacent row ABOVE (donor's top edge -> winner expands bottom)
            if (r > 0) {
                collectVerticalStrips(
                    donor = pos,
                    donorBox = hb,
                    donorCore = core,
                    neighborRowIdx = r - 1,
                    baseBoxes = baseBoxes,
                    keyStates = keyStates,
                    edge = Edge.TOP,
                    maxStripY = maxStripY,
                    gapY = gapY,
                    halfGapY = halfGapY,
                    minSpanPx = minSpanPx,
                    doExpand = doExpand,
                    outStrips = transferStrips,
                    liveExpandMap = liveExpandBottom,
                )
            }

            // Adjacent row BELOW (donor's bottom edge -> winner expands top)
            if (r + 1 < baseBoxes.size) {
                collectVerticalStrips(
                    donor = pos,
                    donorBox = hb,
                    donorCore = core,
                    neighborRowIdx = r + 1,
                    baseBoxes = baseBoxes,
                    keyStates = keyStates,
                    edge = Edge.BOTTOM,
                    maxStripY = maxStripY,
                    gapY = gapY,
                    halfGapY = halfGapY,
                    minSpanPx = minSpanPx,
                    doExpand = doExpand,
                    outStrips = transferStrips,
                    liveExpandMap = liveExpandTop,
                )
            }
        }

        // Build final visual boxes (preserving every original anchor and donor protected core).
        for ((pos, state) in keyStates) {
            val hb = baseBoxes[pos.first][pos.second]
            when (state) {
                KeyVisualState.DEAD_UNPROTECTED -> {
                    val core = donorCoreBoxes.getValue(pos)
                    val inset = min(hb.right - hb.left, hb.bottom - hb.top) * DEAD_VISUAL_INSET_FRAC
                    var l = min(hb.left + inset, core.left)
                    var t = min(hb.top + inset, core.top)
                    var r = max(hb.right - inset, core.right)
                    var b = max(hb.bottom - inset, core.bottom)
                    if (doExpand) {
                        for (strip in transferStrips) {
                            if (strip.donor != pos) continue
                            when (strip.edge) {
                                Edge.LEFT -> l = max(l, min(strip.box.right, core.left))
                                Edge.RIGHT -> r = min(r, max(strip.box.left, core.right))
                                Edge.TOP -> t = max(t, min(strip.box.bottom, core.top))
                                Edge.BOTTOM -> b = min(b, max(strip.box.top, core.bottom))
                            }
                        }
                    }
                    visualBoxes[pos] = Box(l, t, r, b)
                }
                KeyVisualState.EXACT_LIVE -> {
                    val l = hb.left - (liveExpandLeft[pos] ?: 0f)
                    val t = hb.top - (liveExpandTop[pos] ?: 0f)
                    val r = hb.right + (liveExpandRight[pos] ?: 0f)
                    val b = hb.bottom + (liveExpandBottom[pos] ?: 0f)
                    visualBoxes[pos] = Box(l, t, r, b)
                }
                KeyVisualState.PROTECTED -> {
                    visualBoxes[pos] = Box(hb.left, hb.top, hb.right, hb.bottom)
                }
            }
        }

        return Snapshot(
            advice = advice,
            mode = mode,
            keyStates = keyStates,
            donorCoreBoxes = donorCoreBoxes,
            visualBoxes = visualBoxes,
            transferStrips = transferStrips,
        )
    }

    private fun collectVerticalStrips(
        donor: Pair<Int, Int>,
        donorBox: KeyHitBox,
        donorCore: Box,
        neighborRowIdx: Int,
        baseBoxes: List<List<KeyHitBox>>,
        keyStates: Map<Pair<Int, Int>, KeyVisualState>,
        edge: Edge,
        maxStripY: Float,
        gapY: Float,
        halfGapY: Float,
        minSpanPx: Float,
        doExpand: Boolean,
        outStrips: MutableList<TransferStrip>,
        liveExpandMap: MutableMap<Pair<Int, Int>, Float>,
    ) {
        val neighborRow = baseBoxes[neighborRowIdx]
        // Collect all EXACT_LIVE neighbors in neighborRow overlapping donor's interior [donorCore.left, donorCore.right].
        for (nc in neighborRow.indices) {
            val nPos = neighborRowIdx to nc
            if (keyStates[nPos] != KeyVisualState.EXACT_LIVE) continue
            val nb = neighborRow[nc]
            val gap = if (edge == Edge.TOP) donorBox.top - nb.bottom else nb.top - donorBox.bottom
            if (gap < -1f || gap > gapY * 2.5f + 2f) continue
            val spanL = max(donorCore.left, nb.left)
            val spanR = min(donorCore.right, nb.right)
            if (spanR - spanL < minSpanPx) continue
            if (doExpand && maxStripY >= 0.5f) {
                val stripBox = if (edge == Edge.TOP) {
                    val stripBot = min(donorBox.top + maxStripY, donorCore.top)
                    if (stripBot > donorBox.top) Box(spanL, donorBox.top, spanR, stripBot) else null
                } else {
                    val stripTop = max(donorBox.bottom - maxStripY, donorCore.bottom)
                    if (stripTop < donorBox.bottom) Box(spanL, stripTop, spanR, donorBox.bottom) else null
                }
                if (stripBox != null) {
                    outStrips.add(TransferStrip(donor = donor, winner = nPos, box = stripBox, edge = edge))
                    // Visual vertical expansion stays subtle (only into half gap when aligned) so neighbor caps never collide with non-donor siblings.
                    val fullyAligned = nb.left >= donorBox.left - 1f && nb.right <= donorBox.right + 1f
                    if (fullyAligned) {
                        liveExpandMap[nPos] = max(liveExpandMap[nPos] ?: 0f, min(gap * 0.5f + maxStripY * 0.6f, gap + maxStripY))
                    } else if (halfGapY > 0f) {
                        liveExpandMap[nPos] = max(liveExpandMap[nPos] ?: 0f, min(halfGapY, gap * 0.5f))
                    }
                }
            } else if (halfGapY > 0f) {
                val fullyAligned = nb.left >= donorBox.left - 1f && nb.right <= donorBox.right + 1f
                if (fullyAligned) {
                    liveExpandMap[nPos] = max(liveExpandMap[nPos] ?: 0f, min(halfGapY, gap * 0.5f))
                }
            }
        }
    }

    private fun canonicalKeyIndexOf(kd: KeyDef, geometry: KeyGeometry): Int? {
        val sample = kd.mergedChars.firstOrNull { it.lowercaseChar() in 'a'..'z' }
            ?: kd.primaryLetter?.takeIf { it.lowercaseChar() in 'a'..'z' }
            ?: kd.label.singleOrNull()?.takeIf { it.lowercaseChar() in 'a'..'z' }
            ?: return null
        return geometry.keyIndexOf(sample.lowercaseChar())
    }
}
