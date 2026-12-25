package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LetterBoard

/** A letter layout painted as `KeyboardView` paints it on a phone 448 dp wide with 2.25 px to a dp (`dimens.xml`). */
internal class PaintedBoard(val design: PrefsStore.QwertyDesign, numberRow: Boolean = false, val width: Float = 1008f) {
    val rows: List<List<KeyDef>> = KeyboardLayout.QWERTY.getRows(numberRow, design)
    val geometry = KeyboardLayout.computeKeyGeometry(design)
    val boxes: List<List<KeyHitBox>> = KeyboardHitTester.paintRows(
        rows = rows,
        heights = rows.mapIndexed { r, row ->
            val last = r == rows.lastIndex
            53.5f * DP * KeyboardLayout.rowHeightScale(design, row, last) + if (last) 8 * DP else 0f
        },
        width = width,
        gapX = GAP_X,
        lastRowGapX = 3 * DP,
        gapY = GAP_Y,
    )
    val height: Float = boxes.last().first().bottom + GAP_Y
    val mapper: CanonicalKeyMapper = checkNotNull(CanonicalKeyMapper.build(design, rows, boxes, width, GAP_Y)) { "${design.id} has no letters" }

    fun letters(aims: List<Aim>) = LetterBoard(rows, boxes, geometry, mapper, aims, width, GAP_X, GAP_Y)

    /** The key painted nearest to a press. */
    fun painted(x: Float, y: Float): Pair<Int, Int> = KeyboardHitTester.findNearestKey(boxes, x, y, height, GAP_Y)

    fun key(place: Pair<Int, Int>): KeyDef = rows[place.first][place.second]

    companion object {
        private const val DP = 2.25f
        const val GAP_X = 5 * DP
        const val GAP_Y = 11 * DP

        fun everyOne(): List<PaintedBoard> =
            PrefsStore.QwertyDesign.entries.flatMap { listOf(PaintedBoard(it), PaintedBoard(it, numberRow = true)) }
    }
}
