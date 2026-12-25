package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.board.BoardCells
import com.fuseki.mcpheekeyboard.board.BoardGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint

/**
 * Maps a press on the painted QWERTY keys to the canonical coordinates of
 * [KeyboardLayout.computeKeyGeometry] for the same design, so a press on the middle of a painted
 * letter key lands on that key's canonical center. Taps, swipes, telemetry and touch calibration all
 * read presses through it.
 *
 * x is the press's fraction of the keyboard width over the design's median letter-key width
 * fraction, as the canonical centers are. y passes through the painted center of each letter row,
 * letter row `i` at `i * ROW_ASPECT`, linear between rows and continued past the first and last
 * rows at their neighbouring pitch, so rows of unequal height (a taller bottom row, a nav strip
 * between letter rows) still put each row's middle on its canonical row.
 *
 * A canonical center is the center of the key's touch interval, where hit testing counts a press as
 * that key. A key at the screen edge is painted with a full gap outside it and half a gap inside, so
 * its visible middle sits a quarter gap inward of that center: with the 5dp gap on a phone, about 3px,
 * 0.03 key widths. The gap is in dp and the canonical geometry is the same on every device, so no
 * linear mapping removes it; per-key touch calibration measures it with the rest of each key's offset.
 */
class CanonicalKeyMapper private constructor(
    /** One canonical x unit in px. */
    val unitW: Float,
    /** Mean painted pitch between letter rows in px (one canonical row). */
    val unitH: Float,
    private val rowCentersY: FloatArray,
    val letterBandTop: Float,
    val letterBandBottom: Float,
) {
    fun toCanonical(px: Float, py: Float): SwipePoint = SwipePoint(x = px / unitW, y = canonicalRow(py) * SwipeGeometry.ROW_ASPECT)

    private fun canonicalRow(py: Float): Float {
        val last = rowCentersY.lastIndex
        val seg = when {
            py <= rowCentersY[0] -> 0
            py >= rowCentersY[last] -> last - 1
            else -> (0 until last).first { py < rowCentersY[it + 1] }
        }
        val top = rowCentersY[seg]
        return seg + (py - top) / (rowCentersY[seg + 1] - top)
    }

    companion object {
        /** The mapper for a board without rows, painted as [cells]: y is 0 at its upper edge, and each key height is one canonical row. */
        fun of(cells: BoardCells): CanonicalKeyMapper = CanonicalKeyMapper(
            unitW = (cells.width / BoardGeometry.WIDTH).toFloat(),
            unitH = cells.keyHeight.toFloat(),
            rowCentersY = floatArrayOf(cells.boardTop.toFloat(), (cells.boardTop + cells.keyHeight).toFloat()),
            letterBandTop = cells.boardTop.toFloat(),
            letterBandBottom = cells.height.toFloat(),
        )

        /**
         * The mapper for the QWERTY [rows] of [qwertyDesign] painted as [boxes] across [width]. Null
         * when fewer than two letter rows are painted or a letter row is not below the one before.
         */
        fun build(
            qwertyDesign: PrefsStore.QwertyDesign,
            rows: List<List<KeyDef>>,
            boxes: List<List<KeyHitBox>>,
            width: Float,
            keyMarginV: Float,
        ): CanonicalKeyMapper? {
            val letterRowIndices = rows.indices.filter { r -> rows[r].any { it.isLetterKey } }
            if (letterRowIndices.size < 2 || width <= 0f) return null
            val letterRowBoxes = letterRowIndices.map { boxes.getOrNull(it)?.firstOrNull() ?: return null }
            val centers = FloatArray(letterRowBoxes.size) { (letterRowBoxes[it].top + letterRowBoxes[it].bottom) / 2f }
            for (i in 1 until centers.size) if (centers[i] - centers[i - 1] <= 1f) return null
            val refFrac = KeyboardLayout.medianLetterWidthFraction(
                KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign),
            )
            val unitW = width * refFrac
            if (unitW <= 1f) return null
            return CanonicalKeyMapper(
                unitW = unitW,
                unitH = (centers.last() - centers.first()) / (centers.size - 1).toFloat(),
                rowCentersY = centers,
                letterBandTop = letterRowBoxes.first().top - keyMarginV,
                letterBandBottom = letterRowBoxes.last().bottom + keyMarginV * 1.2f,
            )
        }
    }
}
