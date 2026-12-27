package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.BorderKey
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlin.math.exp
import kotlin.math.ln

/**
 * The keys of a [FreeBoard] laid out [width] wide and [keyHeight] for each key height, in px or in any other unit: which key a
 * press belongs to, and the shape of each key.
 *
 * In `voronoi` mode (default), every key is partitioned by weighted Voronoi [KeyBorders]. In `rectilinear` (stepped bands) and
 * `rect` (uniform rows) modes, keys are clustered into horizontal rows and partitioned into axis-aligned rectangles matching the
 * Layout Studio JS geometry 1:1.
 */
class BoardCells(
    private val board: FreeBoard,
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

    private class BandCell(val placedIdx: Int, val left: Double, val right: Double, val top: Double, val bottom: Double)
    private class BandRow(val top: Double, val bottom: Double, val cells: List<BandCell>)

    private val rectRows: List<BandRow>? =
        if (board.shape == FreeBoard.SHAPE_RECTILINEAR || board.shape == FreeBoard.SHAPE_RECT) buildRectRows(aims) else null

    private val rectByPlaced: Map<Int, BandCell> =
        rectRows?.flatMap { it.cells }?.associateBy { it.placedIdx }.orEmpty()

    private fun buildRectRows(aims: List<Aim>): List<BandRow> {
        val out = ArrayList<BandRow>()
        if (digits.isNotEmpty()) {
            val digitCells = digits.indices.map { c ->
                BandCell(
                    placedIdx = c,
                    left = c.toDouble() / digits.size * width,
                    right = (c + 1).toDouble() / digits.size * width,
                    top = 0.0,
                    bottom = boardTop,
                )
            }
            out += BandRow(0.0, boardTop, digitCells)
        }
        val offset = digits.size
        val keys = board.keys
        val order = keys.indices.sortedWith(compareBy({ keys[it].y }, { keys[it].x }, { it }))
        var groups = ArrayList<MutableList<Int>>()
        var explicitBounds: List<Pair<Double, Double>>? = null

        val rh = board.rowHeights
        if (rh.isNotEmpty() && rh.all { it > 0.0 }) {
            val sumH = rh.sum()
            val scale = board.height / sumH
            val rawTops = DoubleArray(rh.size)
            val rawBots = DoubleArray(rh.size)
            val rawGroups = List(rh.size) { ArrayList<Int>() }
            var acc = 0.0
            for (r in rh.indices) {
                rawTops[r] = acc
                rawBots[r] = if (r == rh.lastIndex) board.height else acc + rh[r] * scale
                acc = rawBots[r]
            }
            for (k in order) {
                val y = keys[k].y
                val idx = rawBots.indexOfFirst { y <= it }.let { if (it < 0) rh.lastIndex else it }
                rawGroups[idx] += k
            }
            if (rawGroups.all { it.isNotEmpty() }) {
                groups = ArrayList(rawGroups)
                explicitBounds = rh.indices.map { r -> rawTops[r] to rawBots[r] }
            }
        }

        if (groups.isEmpty()) {
            val groupSums = ArrayList<Double>()
            for (k in order) {
                if (groups.isEmpty() || keys[k].y - groupSums.last() / groups.last().size > 0.45) {
                    groups += mutableListOf(k)
                    groupSums += keys[k].y
                } else {
                    groups.last() += k
                    groupSums[groupSums.lastIndex] = groupSums.last() + keys[k].y
                }
            }
        }

        val rowCount = groups.size
        val means = groups.indices.map { r -> groups[r].sumOf { keys[it].y } / groups[r].size }
        val isRect = board.shape == FreeBoard.SHAPE_RECT
        fun defaultWidth(key: FreeBoard.Key): Double = when {
            key.does == "space" -> 2.6
            key.letters.isNotEmpty() -> 1.0 + 0.08 * minOf(3, key.letters.length - 1)
            else -> 0.92
        }

        for (r in 0 until rowCount) {
            val topFrac = explicitBounds?.get(r)?.first ?: if (r == 0) 0.0 else if (isRect) r * board.height / rowCount else (means[r - 1] + means[r]) / 2.0
            val botFrac = explicitBounds?.get(r)?.second ?: if (r == rowCount - 1) board.height else if (isRect) (r + 1) * board.height / rowCount else (means[r] + means[r + 1]) / 2.0
            val topPx = boardTop + topFrac * keyHeight
            val botPx = boardTop + botFrac * keyHeight
            val ids = groups[r].sortedWith(compareBy({ keys[it].x }, { keys[it].y }, { it }))
            val cuts = ArrayList<Double>(ids.size + 1).apply { add(0.0) }
            val hasExplicitW = ids.any { keys[it].w > 0.0 }
            if (!isRect && !hasExplicitW) {
                // Rectilinear: 1D weighted Voronoi bisectors along X matching board.js
                val xs = ids.map { k ->
                    val letters = keys[k].letters
                    val aimShiftX = if (letters.isNotEmpty()) {
                        letters.map { ch -> aims.getOrNull(ch - 'a')?.shiftX ?: 0.0 }.average() / KeyBorders.ACROSS
                    } else {
                        0.0
                    }
                    keys[k].x / KeyBorders.ACROSS + aimShiftX
                }
                val ws = ids.map { k -> ln(KeyBorders.shareOf(placed[offset + k].def)) + keys[k].room }
                for (i in 0 until ids.size - 1) {
                    val xa = xs[i]
                    val xb = xs[i + 1]
                    val dx = xb - xa
                    val raw = if (dx > 1e-6) 0.5 * (xa + xb + (ws[i] - ws[i + 1]) / dx) else 0.5 * (xa + xb)
                    val clamped = if (dx > 1e-6) raw.coerceIn(xa + 0.18 * dx, xb - 0.18 * dx) else raw
                    val frac = (clamped * KeyBorders.ACROSS).coerceIn(0.0, 1.0)
                    cuts += maxOf(cuts.last() + 1e-5, frac)
                }
            } else {
                // Explicit per-key `w` widths (rectilinear or rect) or proportional `rect` blocks.
                val units = ids.map { k ->
                    val key = keys[k]
                    if (hasExplicitW) {
                        if (key.w > 0.0) key.w else defaultWidth(key)
                    } else {
                        defaultWidth(key) * exp(key.room.coerceIn(-24.0, 48.0) / 36.0)
                    }
                }
                val total = units.sum()
                var acc = 0.0
                for (i in 0 until ids.size - 1) {
                    acc += units[i] / total
                    cuts += acc
                }
            }
            cuts += 1.0
            val cells = ids.mapIndexed { i, k ->
                BandCell(
                    placedIdx = offset + k,
                    left = cuts[i] * width,
                    right = cuts[i + 1] * width,
                    top = topPx,
                    bottom = botPx,
                )
            }
            out += BandRow(topPx, botPx, cells)
        }
        return out
    }

    /** The key that a press at ([x], [y]) belongs to, by row and column in [KeyboardLayout.getRows]. */
    fun keyAt(x: Double, y: Double): Pair<Int, Int> {
        val bands = rectRows
        if (bands != null) {
            val bandRow = bands.firstOrNull { y <= it.bottom } ?: bands.last()
            val cell = bandRow.cells.firstOrNull { x <= it.right } ?: bandRow.cells.last()
            return placed[cell.placedIdx].run { row to column }
        }
        return placed[borders.keyAt(x, y)].run { row to column }
    }

    /**
     * The shape of every key, by row and column in [KeyboardLayout.getRows], with a gap between neighbours: [gapAcross] between
     * two that stand beside each other, [gapDown] between two above each other. At the edges of the board there is half a gap.
     */
    fun cells(gapAcross: Float, gapDown: Float): Map<Pair<Int, Int>, KeyCell> = buildMap {
        if (rectRows != null) {
            for ((key, at) in placed.withIndex()) {
                val cell = rectByPlaced[key] ?: continue
                val rawW = (cell.right - cell.left).toFloat()
                val rawH = (cell.bottom - cell.top).toFloat()
                if (rawW <= 0f || rawH <= 0f) continue
                var part = 1f
                while (part > 1f / 64f && (part * gapAcross * 2f >= rawW || part * gapDown * 2f >= rawH)) part /= 2f
                val gx = part * gapAcross / 2f
                val gy = part * gapDown / 2f
                val poly = KeyCell.rectangle(
                    (cell.left + gx).toFloat(),
                    (cell.top + gy).toFloat(),
                    (cell.right - gx).toFloat(),
                    (cell.bottom - gy).toFloat(),
                )
                put(at.row to at.column, KeyCell(poly, aim = KeyCell.Point(((cell.left + cell.right) / 2).toFloat(), ((cell.top + cell.bottom) / 2).toFloat())))
            }
            return@buildMap
        }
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
        val boardRect = KeyCell.rectangle(gapAcross / 2, gapDown / 2, width.toFloat() - gapAcross / 2, height.toFloat() - gapDown / 2)
        return borders.within(boardRect, key, gapAcross, gapDown)
    }

    companion object {
        /** In steps of [KeyBorders.ACROSS] and [KeyBorders.DOWN]; about half a millimetre on a phone. */
        const val POINT_MARGIN = 0.25
    }
}
