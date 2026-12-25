package com.fuseki.mcpheekeyboard.ui

import kotlin.math.abs

data class KeyHitBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isSpacer: Boolean,
)

/**
 * Pure-Kotlin hit testing and swipe initiation geometry shared by [KeyboardView] and JVM tests.
 */
object KeyboardHitTester {

    /**
     * Computes authoritative painted key rectangles from normalized horizontal touch intervals.
     *
     * Each key occupies touch interval `[touchLeft, touchRight]` proportional to its weight across
     * `[0, totalWidth]`. Internal painted seams sit `gapPx / 2` inside each side of the shared
     * touch seam so the visual gutter is exactly `gapPx` and [findNearestKey]'s midpoint bisector
     * equals the touch seam identically. Outer screen edges receive a full `gapPx` margin (when not
     * preceded/followed by a spacer key).
     */
    fun computeRowKeyRects(
        widths: FloatArray,
        isSpacers: BooleanArray,
        totalWidth: Float,
        rowTop: Float,
        rowHeight: Float,
        gapPx: Float,
    ): List<KeyHitBox> {
        if (widths.isEmpty() || totalWidth <= 0f) return emptyList()
        val totalWeight = widths.sumOf { it.toDouble() }.toFloat().coerceAtLeast(1f)
        val result = ArrayList<KeyHitBox>(widths.size)
        var cumWeight = 0f
        for (i in widths.indices) {
            val w = widths[i]
            val touchLeft = (cumWeight / totalWeight) * totalWidth
            val touchRight = ((cumWeight + w) / totalWeight) * totalWidth
            cumWeight += w
            if (isSpacers[i]) {
                result.add(KeyHitBox(touchLeft, rowTop, touchRight, rowTop + rowHeight, isSpacer = true))
            } else {
                val leftInset = if (i == 0) gapPx else gapPx * 0.5f
                val rightInset = if (i == widths.lastIndex) gapPx else gapPx * 0.5f
                val left = touchLeft + leftInset
                val right = (touchRight - rightInset).coerceAtLeast(left + 1f)
                result.add(KeyHitBox(left, rowTop, right, rowTop + rowHeight, isSpacer = false))
            }
        }
        return result
    }

    /** The boxes of all keys, painted row under row across [width] with [gapY] between the rows. The last row has its own [lastRowGapX]. */
    fun paintRows(
        rows: List<List<KeyDef>>,
        heights: List<Float>,
        width: Float,
        gapX: Float,
        lastRowGapX: Float,
        gapY: Float,
    ): List<List<KeyHitBox>> {
        var top = gapY * 0.72f
        return rows.mapIndexed { r, row ->
            computeRowKeyRects(
                widths = FloatArray(row.size) { row[it].width },
                isSpacers = BooleanArray(row.size) { row[it].isSpacer },
                totalWidth = width,
                rowTop = top,
                rowHeight = heights[r],
                gapPx = if (r == rows.lastIndex) lastRowGapX else gapX,
            ).also { top += heights[r] + gapY }
        }
    }

    /**
     * Physical horizontal drag threshold (in px) for Backspace swipe-left whole-word delete.
     * Tracks `1.15 * unitWidthPx` on 10-column QWERTY while capping at `62dp` (~9.8 mm) so wide
     * superkey boards (`C14`–`C21`) never require an overly long drag.
     */
    fun resolveBackspaceWordDeleteThresholdPx(unitWidthPx: Float, density: Float): Float {
        val d = density.coerceAtLeast(0.5f)
        return (unitWidthPx * 1.15f).coerceIn(44f * d, 62f * d)
    }

    fun findNearestKey(
        rows: List<List<KeyHitBox>>,
        x: Float,
        y: Float,
        viewHeight: Float,
        marginPx: Float,
    ): Pair<Int, Int> {
        if (rows.isEmpty()) return -1 to -1
        val vBound = marginPx * 4f
        if (y < -vBound || y > viewHeight + vBound) return -1 to -1

        // 1. Direct 2D box containment with Voronoi center tie-breaking (supports per-key vertical adaptation).
        var hitRow = -1
        var hitCol = -1
        var bestHitDistSq = Float.POSITIVE_INFINITY
        for (rowIdx in rows.indices) {
            val row = rows[rowIdx]
            for (colIdx in row.indices) {
                val box = row[colIdx]
                if (box.isSpacer) continue
                if (x >= box.left && x <= box.right && y >= box.top && y <= box.bottom) {
                    val dx = x - (box.left + box.right) * 0.5f
                    val dy = y - (box.top + box.bottom) * 0.5f
                    val dSq = dx * dx + dy * dy
                    if (dSq < bestHitDistSq) {
                        bestHitDistSq = dSq
                        hitRow = rowIdx
                        hitCol = colIdx
                    }
                }
            }
        }
        if (hitRow >= 0) return hitRow to hitCol

        // 2. Outside all keycaps (inter-key gap, row-edge spacer, or bottom cushion): nearest row then nearest key in row.
        var bestRow = -1
        var bestRowGapY = Float.POSITIVE_INFINITY
        var bestRowCenterDist = Float.POSITIVE_INFINITY
        for (rowIdx in rows.indices) {
            val row = rows[rowIdx]
            var rowMinGapY = Float.POSITIVE_INFINITY
            var rowMinCenterY = Float.POSITIVE_INFINITY
            for (box in row) {
                if (box.isSpacer) continue
                val gapY = when {
                    y < box.top -> box.top - y
                    y > box.bottom -> y - box.bottom
                    else -> 0f
                }
                val centerDist = abs(y - (box.top + box.bottom) * 0.5f)
                if (gapY < rowMinGapY) rowMinGapY = gapY
                if (centerDist < rowMinCenterY) rowMinCenterY = centerDist
            }
            if (rowMinGapY.isInfinite()) continue
            if (
                rowMinGapY < bestRowGapY - 1e-4f ||
                (abs(rowMinGapY - bestRowGapY) <= 1e-4f && rowMinCenterY < bestRowCenterDist)
            ) {
                bestRowGapY = rowMinGapY
                bestRowCenterDist = rowMinCenterY
                bestRow = rowIdx
            }
        }
        if (bestRow < 0) return -1 to -1

        val targetRow = rows[bestRow]
        var bestCol = -1
        var bestGap = Float.POSITIVE_INFINITY
        var bestCenterDist = Float.POSITIVE_INFINITY

        for (colIdx in targetRow.indices) {
            val box = targetRow[colIdx]
            if (box.isSpacer) continue
            if (x >= box.left && x <= box.right) {
                return bestRow to colIdx
            }
            val gap = if (x < box.left) box.left - x else x - box.right
            val centerDist = abs(x - (box.left + box.right) * 0.5f)
            if (gap < bestGap - 1e-4f || (abs(gap - bestGap) <= 1e-4f && centerDist < bestCenterDist)) {
                bestGap = gap
                bestCenterDist = centerDist
                bestCol = colIdx
            }
        }
        return if (bestCol >= 0) bestRow to bestCol else -1 to -1
    }

    enum class MoveRetargetAction {
        KEEP_CURRENT,
        SWITCH_TO_TARGET,
        CANCEL_PRESS,
    }

    /**
     * Whether a press that began on key ([pressRow], [pressCol]) still counts with the pointer now
     * over key ([pointerRow], [pointerCol]) (`-1` when over no key).
     *
     * Enter sends or submits, so its press holds only while the pointer stays on the Enter key
     * itself: moving onto any other key, a spacer, or off the keyboard cancels it at once, and a
     * release anywhere but Enter commits nothing. The letter-width movement allowance that steadies
     * retargeting between letters does not apply. Every other key keeps that allowance.
     */
    fun pressStillOnKey(
        startKeyCode: Int,
        pressRow: Int,
        pressCol: Int,
        pointerRow: Int,
        pointerCol: Int,
    ): Boolean = !holdsOnlyOnItsKey(startKeyCode) || (pointerRow == pressRow && pointerCol == pressCol)

    /**
     * True for keys whose press ends the moment any pointer sample is off the key (see
     * [pressStillOnKey]); callers check every batched sample for these, not only the latest.
     */
    fun holdsOnlyOnItsKey(startKeyCode: Int): Boolean = startKeyCode == KeyCode.ENTER

    /**
     * Index of the first of [sampleCount] pointer samples, oldest first, at which a press that
     * began on ([pressRow], [pressCol]) no longer holds (see [pressStillOnKey]), or -1 when every
     * sample holds it. [keyAt] gives the key under sample `i` (`-1 to -1` when over no key). A
     * path that leaves the key and comes back within one batch still left it at that sample.
     */
    inline fun firstSampleOffKey(
        startKeyCode: Int,
        pressRow: Int,
        pressCol: Int,
        sampleCount: Int,
        keyAt: (Int) -> Pair<Int, Int>,
    ): Int {
        for (i in 0 until sampleCount) {
            val (r, c) = keyAt(i)
            if (!pressStillOnKey(startKeyCode, pressRow, pressCol, r, c)) return i
        }
        return -1
    }

    enum class PressRelease {
        /** Type the pressed key. */
        COMMIT,

        /** The press ends here without typing anything; report it as a cancelled press. */
        CANCEL,

        /** Nothing to type or report: the press was cancelled earlier, or its repeats already typed. */
        NONE,
    }

    /**
     * What a held press does when its pointer lifts or another finger lands. [pressRow] is `-1`
     * once the press was cancelled (that cancel was reported when it happened). [pointer] is the
     * key under the held pointer (`-1 to -1` when over no key), or null when the event did not carry
     * the held pointer's position: a key that must stay on itself is then not typed.
     */
    fun resolvePressRelease(
        startKeyCode: Int,
        pressRow: Int,
        pressCol: Int,
        pointer: Pair<Int, Int>?,
        repeated: Boolean,
    ): PressRelease {
        if (pressRow < 0 || repeated) return PressRelease.NONE
        val holds = if (pointer != null) {
            pressStillOnKey(startKeyCode, pressRow, pressCol, pointer.first, pointer.second)
        } else {
            !holdsOnlyOnItsKey(startKeyCode)
        }
        return if (holds) PressRelease.COMMIT else PressRelease.CANCEL
    }

    /**
     * Why a key press ended without typing anything. [wireName] is the `key_events.cancel_reason`
     * value of its `press_cancel` row.
     */
    enum class PressCancelReason(val wireName: String) {
        /** A press that must stay on its key moved off it; the cancel point is the first sample off the key. */
        LEFT_KEY("left_key"),

        /** Slide retargeting refused the key under the finger and dropped the press. */
        RETARGET_CANCEL("retarget_cancel"),

        /** Lifted away from a key that must be released on itself. */
        RELEASED_OFF_KEY("released_off_key"),

        /** Another finger landed while the held finger was off a key that must stay on itself. */
        ROLLOVER_OFF_KEY("rollover_off_key"),

        /** Another finger landed and the event did not carry the held finger's position. */
        ROLLOVER_POINTER_MISSING("rollover_pointer_missing"),

        /** The system cancelled the touch (ACTION_CANCEL) before a key press, Space, Backspace, or arrow typed. */
        SYSTEM_CANCEL("system_cancel"),

        /** The system cancelled the touch while the long-press character popup was open. */
        SYSTEM_CANCEL_LONG_PRESS("system_cancel_long_press"),

        /** The system cancelled the touch during a slide-typing trace, before it was decoded. */
        SYSTEM_CANCEL_SWIPE("system_cancel_swipe"),
    }

    /**
     * Prevents destructive slide retargeting on bottom-row action keys:
     * - Touches starting on `FORWARD_DELETE` (`Del`) stay locked on `Del` instead of drifting into `ENTER` (`Send`).
     * - Sliding from any key onto `ENTER` never fires `Send`/`Enter`.
     * - Sliding off `ENTER` cancels the press cleanly instead of deleting text on `Del` and never re-arms.
     * - Returning onto the starting key after visiting another key (e.g. `A -> Del -> A`) switches back cleanly
     *   by comparing against [currentKeyCode] instead of [startKeyCode].
     */
    fun resolveMoveRetarget(
        startKeyCode: Int,
        currentKeyCode: Int,
        targetKeyCode: Int,
    ): MoveRetargetAction {
        if (currentKeyCode == 0) return MoveRetargetAction.CANCEL_PRESS
        if (currentKeyCode == targetKeyCode) return MoveRetargetAction.KEEP_CURRENT
        if (startKeyCode == KeyCode.FORWARD_DELETE) return MoveRetargetAction.KEEP_CURRENT
        if (startKeyCode in KeyCode.NAV_STRIP_CODES) return MoveRetargetAction.KEEP_CURRENT
        if (startKeyCode == KeyCode.ENTER) return MoveRetargetAction.CANCEL_PRESS
        if (targetKeyCode == KeyCode.ENTER) return MoveRetargetAction.KEEP_CURRENT
        if (targetKeyCode in KeyCode.NAV_STRIP_CODES) return MoveRetargetAction.KEEP_CURRENT
        return MoveRetargetAction.SWITCH_TO_TARGET
    }

    data class PopupHorizontalLayout(
        val cellWidthPx: Int,
        val totalWidthPx: Int,
        val xInViewPx: Int,
    )

    /**
     * Computes horizontal geometry for an alternate-character long-press popup within [viewWidthPx].
     * Centers [defaultIndex] directly above [anchorCenterXInView] as far as [edgeMarginPx] allows, and
     * shrinks cells on narrow/split-screen windows without inverted bounds. [LongPressSelection] starts
     * at the default character also where the edge of the screen kept its cell from standing there.
     */
    fun layoutPopupHorizontal(
        viewWidthPx: Int,
        anchorCenterXInView: Float,
        itemCount: Int,
        preferredCellWidthPx: Int,
        horizontalPaddingPx: Int,
        edgeMarginPx: Int,
        defaultIndex: Int = 0,
    ): PopupHorizontalLayout {
        if (itemCount <= 0) {
            return PopupHorizontalLayout(cellWidthPx = 0, totalWidthPx = 0, xInViewPx = 0)
        }
        val pad = horizontalPaddingPx.coerceAtLeast(0)
        val padLeft = pad / 2
        val prefCellW = preferredCellWidthPx.coerceAtLeast(1)
        if (viewWidthPx <= 0) {
            val totalW = itemCount * prefCellW + pad
            return PopupHorizontalLayout(
                cellWidthPx = prefCellW,
                totalWidthPx = totalW,
                xInViewPx = 0,
            )
        }
        val margin = edgeMarginPx.coerceAtLeast(0).coerceAtMost(viewWidthPx / 2)
        val maxPopupW = (viewWidthPx - 2 * margin).coerceAtLeast(1)
        val cellW = if (itemCount.toLong() * prefCellW + pad > maxPopupW) {
            ((maxPopupW - pad) / itemCount).coerceAtLeast(1)
        } else {
            prefCellW
        }
        val totalW = itemCount * cellW + pad
        val minX: Int
        val maxX: Int
        when {
            totalW <= viewWidthPx - 2 * margin -> {
                minX = margin
                maxX = viewWidthPx - totalW - margin
            }
            totalW <= viewWidthPx -> {
                minX = 0
                maxX = viewWidthPx - totalW
            }
            else -> {
                minX = 0
                maxX = 0
            }
        }
        val rawX = if (anchorCenterXInView.isFinite()) {
            (anchorCenterXInView - padLeft - (defaultIndex + 0.5f) * cellW).toInt()
        } else {
            minX
        }
        val xInView = rawX.coerceIn(minX, maxX)
        return PopupHorizontalLayout(cellWidthPx = cellW, totalWidthPx = totalW, xInViewPx = xInView)
    }

    /** Semantic visual role for optional pre-attentive ink differentiation on keycaps. */
    enum class LetterVisualRole {
        NORMAL,
        VOWEL,
        RARE,
    }

    /** Classifies an ASCII letter for optional vowel-accent and rare-letter dimming modes. */
    fun classifyLetterVisualRole(ch: Char): LetterVisualRole = when (ch.lowercaseChar()) {
        'a', 'e', 'i', 'o', 'u' -> LetterVisualRole.VOWEL
        'q', 'z', 'x', 'j', 'v', 'k' -> LetterVisualRole.RARE
        else -> LetterVisualRole.NORMAL
    }

    /**
     * Computes evenly spread horizontal glyph centers inside a merged key while respecting Gestalt
     * proximity grouping: letters occupy at most the inner `78%` of the tile (leaving `>= 11%`
     * outer buffer on each edge, so inter-key gaps always exceed intra-key steps) and step size
     * caps at `1.48 * textSizePx` so letters on ultra-wide paddles stay cleanly grouped.
     */
    fun resolveSpreadCharCentersX(
        keyCenterX: Float,
        keyWidthPx: Float,
        charCount: Int,
        textSizePx: Float,
    ): FloatArray {
        if (charCount <= 1) return floatArrayOf(keyCenterX)
        val innerSpan = (keyWidthPx * 0.78f).coerceAtLeast(1f)
        val rawStep = innerSpan / charCount.toFloat()
        val step = minOf(rawStep, textSizePx * 1.48f)
        val startX = keyCenterX - step * (charCount - 1) * 0.5f
        return FloatArray(charCount) { i -> startX + i * step }
    }

    /** Vertical half-distance between baselines on 2-line merged keys (compact vs spread). */
    fun resolveTwoLineHalfOffsetPx(
        keyHeightPx: Float,
        textSizePx: Float,
        spread: Boolean,
    ): Float = if (spread) {
        minOf(keyHeightPx * 0.245f, textSizePx * 0.67f)
    } else {
        textSizePx * 0.56f
    }

    /**
     * Formats a merged key's letters without middle dots:
     * - 1..3 letters render on a single crisp line (e.g., `wer`, `yuh`, `ml`).
     * - 4+ letters split evenly across two stacked lines (e.g., `qw`/`er`, `qzx`/`ac`, `ijg`/`vfb`).
     */
    fun formatMergedKeyLines(orderedChars: String, uppercase: Boolean): Pair<String, String?> {
        val text = if (uppercase) orderedChars.uppercase() else orderedChars.lowercase()
        if (text.length < 4) return text to null
        val splitAt = (text.length + 1) / 2
        return text.substring(0, splitAt) to text.substring(splitAt)
    }

    /**
     * Computes the uniform board-wide target font size (in px) shared by EVERY letter key across
     * the board (before measuring the widest key line to guarantee zero clipping).
     *
     * Boards with 2-line superkeys cap uniformly at `41%` of key height per line so both 2-line and
     * 1-line letters render at the exact same crisp size; 1-line-only boards scale up to `56%` of
     * height (capped smoothly by narrowest key width on 10-column QWERTY).
     */
    fun resolveBoardLetterCeilingPx(
        minLetterWidthPx: Float,
        minLetterHeightPx: Float,
        baseTextSizePx: Float,
        hasTwoLineKeys: Boolean,
    ): Float {
        if (minLetterWidthPx <= 0f || minLetterHeightPx <= 0f) return baseTextSizePx
        return if (hasTwoLineKeys) {
            maxOf(baseTextSizePx * 0.68f, minLetterHeightPx * 0.41f)
        } else {
            maxOf(baseTextSizePx, minOf(minLetterHeightPx * 0.56f, minLetterWidthPx * 0.66f))
        }
    }

    /** Computes target font size (in px) for non-letter special labels (`Del`, `?123`, `◀W`, `Go`). */
    fun resolveSpecialKeyTextSizePx(
        keyHeightPx: Float,
        smallTextSizePx: Float,
        labelLength: Int,
    ): Float {
        if (keyHeightPx <= 0f) return smallTextSizePx
        return when {
            labelLength > 3 -> maxOf(smallTextSizePx, keyHeightPx * 0.28f)
            labelLength > 1 -> maxOf(smallTextSizePx * 1.08f, keyHeightPx * 0.30f)
            else -> maxOf(smallTextSizePx * 1.35f, keyHeightPx * 0.42f)
        }
    }

    /**
     * Counts the distinct letter keys a pointer passes over, in order, for [shouldStartSwipe].
     * Arrows, Shift, and other controls between letters do not count: a tap that wanders across
     * `rb → ← → → → rb` has still reached only one letter key.
     */
    class LetterKeyVisits(start: KeyDef) {
        private var lastCode = if (start.isLetterKey) start.code else 0
        var count: Int = if (start.isLetterKey) 1 else 0
            private set

        fun visit(key: KeyDef) {
            if (!key.isLetterKey || key.code == lastCode) return
            lastCode = key.code
            count++
        }
    }

    /**
     * Classifies whether pointer movement from a letter key has crossed from a tap (or brief thumb
     * roll) into an intentional glide-typing gesture.
     *
     * Travel is measured in anisotropic key-grid units (`dx / unitW`, `dy / unitH`) so taller row
     * pitches never magnify vertical finger slips. When actively tap-typing inside a word
     * ([inActiveTapWord] == true), short straight thumb rolls stay taps while genuine multi-key
     * glides still escalate cleanly into swipe words.
     */
    fun shouldStartSwipe(
        leftStartKey: Boolean,
        netGridDist: Float,
        totalGridDist: Float,
        inActiveTapWord: Boolean = false,
        distinctKeysVisited: Int = if (leftStartKey) 2 else 1,
        durationMs: Long = 200L,
    ): Boolean {
        if (inActiveTapWord) {
            return totalGridDist >= 2.80f ||
                (distinctKeysVisited >= 3 && totalGridDist >= 2.20f && durationMs >= 130L)
        }
        return (leftStartKey && netGridDist >= 0.95f && totalGridDist >= 1.05f) ||
            netGridDist >= 1.25f
    }
}
