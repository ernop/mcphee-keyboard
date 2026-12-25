package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LetterBoard
import kotlin.math.abs

/** A letter layout painted as `KeyboardView` paints it on a phone 448 dp wide with 2.25 px to a dp (`dimens.xml`). */
internal class PaintedBoard(
    val name: String,
    val rows: List<List<KeyDef>>,
    val boxes: List<List<KeyHitBox>>,
    val geometry: KeyGeometry,
    /** One unit of [geometry] across, and one letter row down, in px. */
    val unitW: Float,
    val unitH: Float,
) {
    private val height: Float = boxes.last().maxOf { it.bottom } + GAP_Y
    private val firstLetters = boxes[rows.indexOfFirst { row -> row.any { it.isLetterKey } }].first().run { (top + bottom) / 2 }

    /** The px of a place in the coordinates of [geometry]. */
    fun px(x: Double, y: Double): Pair<Float, Float> =
        (x * unitW).toFloat() to (firstLetters + y / SwipeGeometry.ROW_ASPECT * unitH).toFloat()

    fun letters(aims: List<Aim>) = LetterBoard(rows, boxes, geometry, unitW, unitH, aims, WIDTH, GAP_X, GAP_Y)

    /** The key painted nearest to a press. */
    fun painted(x: Float, y: Float): Pair<Int, Int> = KeyboardHitTester.findNearestKey(boxes, x, y, height, GAP_Y)

    fun key(place: Pair<Int, Int>): KeyDef = rows[place.first][place.second]

    /** The painted middle of every key, by row and column. */
    val middles: Map<Pair<Int, Int>, Pair<Float, Float>> = buildMap {
        for ((r, row) in rows.withIndex()) for ((c, key) in row.withIndex()) {
            if (!key.isSpacer) put(r to c, boxes[r][c].run { (left + right) / 2 to (top + bottom) / 2 })
        }
    }

    companion object {
        private const val DP = 2.25f
        const val WIDTH = 448 * DP
        const val GAP_X = 5 * DP
        const val GAP_Y = 11 * DP

        private fun rowHeight(height: PrefsStore.HeightPreset): Float = 53.5f * DP * height.scale

        fun of(
            design: PrefsStore.QwertyDesign,
            numberRow: Boolean = false,
            height: PrefsStore.HeightPreset = PrefsStore.HeightPreset.NORMAL,
        ): PaintedBoard {
            val rows = KeyboardLayout.QWERTY.getRows(numberRow, design)
            val boxes = KeyboardHitTester.paintRows(
                rows = rows,
                heights = rows.mapIndexed { r, row ->
                    val last = r == rows.lastIndex
                    rowHeight(height) * KeyboardLayout.rowHeightScale(design, row, last) + if (last) 8 * DP else 0f
                },
                width = WIDTH,
                gapX = GAP_X,
                lastRowGapX = 3 * DP,
                gapY = GAP_Y,
            )
            val mapper = checkNotNull(CanonicalKeyMapper.build(design, rows, boxes, WIDTH, GAP_Y)) { "${design.id} has no letters" }
            val name = "${design.id} of ${rows.size} rows"
            return PaintedBoard(name, rows, boxes, KeyboardLayout.computeKeyGeometry(design), mapper.unitW, mapper.unitH)
        }

        /**
         * The letters of a layout that the app has no more, of which only the middles of the keys are known: each key reaches as
         * far to both sides as half the way to the nearest one beside it.
         */
        fun ofLetters(geometry: KeyGeometry, height: PrefsStore.HeightPreset): PaintedBoard {
            val unitW = WIDTH / geometry.rowWidth
            val unitH = rowHeight(height) + GAP_Y
            val keys = ('a'..'z').filter { geometry.keyIndexOf(it) == it - 'a' }.groupBy { geometry.keyY(it - 'a') }.toSortedMap()
                .values.map { row -> row.sortedBy { geometry.keyX(it - 'a') } }
            val boxes = keys.mapIndexed { r, row ->
                val middles = row.map { geometry.keyX(it - 'a') * unitW }
                val top = GAP_Y * 0.72f + r * unitH
                middles.mapIndexed { c, x ->
                    val toTheNearest = middles.filterIndexed { other, _ -> other != c }.minOfOrNull { abs(it - x) } ?: unitW
                    val half = (toTheNearest - GAP_X) / 2
                    KeyHitBox(x - half, top, x + half, top + rowHeight(height), isSpacer = false)
                }
            }
            val rows = keys.map { row -> row.map { KeyDef("$it", mergedChars = geometry.mergedGroups[it - 'a']) } }
            return PaintedBoard("letters", rows, boxes, geometry, unitW, unitH)
        }

        fun everyOne(): List<PaintedBoard> = PrefsStore.QwertyDesign.entries.flatMap { listOf(of(it), of(it, numberRow = true)) }
    }
}
