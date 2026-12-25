package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.BorderKey
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlin.math.ln

/**
 * The keys of a [FreeBoard] laid out [width] wide and [keyHeight] for each key height, in px or in any other unit: which key a
 * press belongs to, and the shape of each key. Both come from the same borders ([KeyBorders]). Every key is part of them, Space
 * and Shift as well as the letters, so the keys fill the whole board, without rows and without gaps.
 *
 * Places count from the upper left corner of all that is laid out. The digits, where they are switched on, are a strip above the
 * board, one key height high and divided by the same borders.
 *
 * A press on the point of a key always types that key, also where the keys round it have far more room: no border comes nearer
 * to a point than [POINT_MARGIN]. The points of a file are farther apart than two of these margins ([BoardFile.NEAREST]), so
 * there are always borders that keep it.
 */
class BoardCells(
    board: FreeBoard,
    /** What [KeyboardLayout.getRows] gives for the board: its keys, and before them the digits where they are switched on. */
    rows: List<List<KeyDef>>,
    /** By letter, where the user aims ([Aim]): the points of the letter keys move by it, those of all other keys stay. */
    aims: List<Aim>,
    val width: Double,
    val keyHeight: Double,
) {
    private val digits: List<KeyDef> = if (rows.size > 1) rows.first() else emptyList()

    /** How far down the upper edge of the board is: below the strip of digits, if there is one. */
    val boardTop: Double = if (digits.isEmpty()) 0.0 else keyHeight

    val height: Double = boardTop + board.height * keyHeight

    private class Placed(val row: Int, val column: Int, val def: KeyDef, val x: Double, val y: Double, val room: Double)

    private val placed: List<Placed> =
        digits.mapIndexed { c, digit -> Placed(0, c, digit, (c + 0.5) / digits.size * width, keyHeight / 2, room = 0.0) } +
            rows.last().mapIndexed { c, def -> board.keys[c].run { Placed(rows.lastIndex, c, def, x * width, boardTop + y * keyHeight, room) } }

    val borders = KeyBorders(
        keys = placed.map { BorderKey(it.def.representedLetters(), it.x, it.y, weight = ln(KeyBorders.shareOf(it.def)) + it.room) },
        aims = aims,
        width = width,
        rowPitch = keyHeight,
        gapX = POINT_MARGIN * KeyBorders.ACROSS * width,
        gapY = POINT_MARGIN * KeyBorders.DOWN * keyHeight,
    )

    /** The key that a press at ([x], [y]) belongs to, by row and column in [KeyboardLayout.getRows]. */
    fun keyAt(x: Double, y: Double): Pair<Int, Int> = placed[borders.keyAt(x, y)].run { row to column }

    /**
     * The shape of every key, by row and column in [KeyboardLayout.getRows], with a gap between neighbours: [gapAcross] between
     * two that stand beside each other, [gapDown] between two above each other. At the edges of the board there is half a gap.
     * Round a key so small that this would take half of it or more, the gaps are narrower. All keys have a shape when
     * [KeyBorders.middlesHold]; without learned aim points it always does.
     */
    fun cells(gapAcross: Float, gapDown: Float): Map<Pair<Int, Int>, KeyCell> = buildMap {
        for ((key, at) in placed.withIndex()) {
            fun shape(part: Float) = shapeOf(key, part * gapAcross, part * gapDown)
            fun isThere(part: Float) = KeyCell.areaOf(shape(part)) > 0f
            if (!isThere(0f)) continue
            var part = 1f
            while (!isThere(2 * part)) part /= 2
            put(at.row to at.column, KeyCell(shape(part), aim = KeyCell.Point(borders.aimX(key).toFloat(), borders.aimY(key).toFloat())))
        }
    }

    private fun shapeOf(key: Int, gapAcross: Float, gapDown: Float): List<KeyCell.Point> {
        val board = KeyCell.rectangle(gapAcross / 2, gapDown / 2, width.toFloat() - gapAcross / 2, height.toFloat() - gapDown / 2)
        return borders.within(board, key, gapAcross, gapDown)
    }

    companion object {
        /** In steps of [KeyBorders.ACROSS] and [KeyBorders.DOWN]; about half a millimetre on a phone. */
        const val POINT_MARGIN = 0.25
    }
}
