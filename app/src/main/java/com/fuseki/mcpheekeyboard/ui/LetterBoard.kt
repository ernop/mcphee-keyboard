package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The letter keys of a painted keyboard and their borders ([KeyBorders]) in px: which key a press belongs to, and
 * the shape in which each key is drawn for the user to see its borders.
 *
 * The borders divide what is painted as letters. Every other key (Shift, Backspace, Space, arrows) keeps its place,
 * up to the middle of the gap round it.
 */
class LetterBoard(
    private val rows: List<List<KeyDef>>,
    private val boxes: List<List<KeyHitBox>>,
    geometry: KeyGeometry,
    /** One unit of [geometry] across, and one letter row down, in px ([CanonicalKeyMapper]). */
    unitW: Float,
    unitH: Float,
    aims: List<Aim>,
    width: Float,
    private val gapX: Float,
    private val gapY: Float,
) {
    /** The row and column of each letter key, in the order of [borders]. */
    private val places: List<Pair<Int, Int>> =
        rows.indices.flatMap { r -> rows[r].indices.filter { rows[r][it].isLetterKey }.map { r to it } }

    val borders = KeyBorders(
        keys = places.map { (r, c) ->
            val letters = rows[r][c].representedLetters()
            val box = boxes[r][c]
            LetterKey(
                letters = letters,
                x = (geometry.keyX(letters.first() - 'a') * unitW).toDouble(),
                y = (box.top + box.bottom) / 2.0,
                paintedX = (box.left + box.right) / 2.0,
            )
        },
        aims = aims,
        width = width.toDouble(),
        rowPitch = unitH.toDouble(),
        gapX = gapX.toDouble(),
        gapY = gapY.toDouble(),
    )

    private val edgeSlack = unitW * EDGE_SLACK
    private val lettersTop = places.minOf { (r, c) -> boxes[r][c].top }
    private val lettersBottom = places.maxOf { (r, c) -> boxes[r][c].bottom }

    /** The room of every key that is no letter, in the rows from the first letters down to the last. */
    private val otherKeys: List<Room> = (places.first().first..places.last().first).flatMap { r ->
        val inRow = rows[r].indices.filter { !rows[r][it].isSpacer }
        inRow.withIndex().filter { (_, c) -> !rows[r][c].isLetterKey }.map { (i, c) ->
            val box = boxes[r][c]
            Room(
                left = if (i == 0) Float.NEGATIVE_INFINITY else (boxes[r][inRow[i - 1]].right + box.left - gapX) / 2,
                top = box.top - gapY,
                right = if (i == inRow.lastIndex) Float.POSITIVE_INFINITY else (box.right + boxes[r][inRow[i + 1]].left + gapX) / 2,
                bottom = box.bottom + gapY,
            )
        }
    }

    /**
     * Where no letter key is drawn beside another key: presses belong to that one up to the middle between it and what is
     * painted round it, and the letter keys are drawn half a gap further away.
     */
    private class Room(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun partOf(shape: List<KeyCell.Point>): List<KeyCell.Point> =
            KeyCell.cut(KeyCell.cut(KeyCell.cut(KeyCell.cut(shape, -1f, 0f, -left), 0f, -1f, -top), 1f, 0f, right), 0f, 1f, bottom)
    }

    /** Which key a press at ([x], [y]) belongs to, by row and column, where [painted] is the key painted nearest to it. */
    fun keyAt(painted: Pair<Int, Int>, x: Float, y: Float): Pair<Int, Int> {
        val (r, c) = painted
        if (rows.getOrNull(r)?.getOrNull(c)?.isLetterKey != true) return painted
        return places[borders.keyAt(x.toDouble(), y.toDouble())]
    }

    /** The shape of every letter key with its borders, by row and column. All have one when [KeyBorders.middlesHold]. */
    fun cells(): Map<Pair<Int, Int>, KeyCell> = buildMap {
        for ((key, place) in places.withIndex()) {
            val shape = shapeOf(key)
            if (KeyCell.areaOf(shape) < 1f) continue
            put(place, KeyCell(shape, aim = KeyCell.Point(borders.aimX(key).toFloat(), borders.aimY(key).toFloat())))
        }
    }

    /** Half a gap within the borders of the key, and outside the rooms of the keys that are no letters. */
    private fun shapeOf(key: Int): List<KeyCell.Point> {
        val (r, c) = places[key]
        val own = boxes[r][c]
        // The first and last letters of a row do not spread over the free space beside them.
        val letters = rows[r].indices.filter { rows[r][it].isLetterKey }.map { boxes[r][it] }
        var shape = KeyCell.rectangle(
            left = max(letters.first().left - edgeSlack, boxes[r].first().left),
            top = lettersTop,
            right = min(letters.last().right + edgeSlack, boxes[r].last().right),
            bottom = lettersBottom,
        )
        // Nor does any key over the free space in the middle of a split keyboard.
        for (row in max(0, r - 1)..min(rows.lastIndex, r + 1)) for (i in 1 until rows[row].lastIndex) {
            if (!rows[row][i].isSpacer) continue
            val free = boxes[row][i]
            if (own.right <= free.left + gapX) {
                shape = KeyCell.cut(shape, 1f, 0f, free.left)
            } else if (own.left >= free.right - gapX) {
                shape = KeyCell.cut(shape, -1f, 0f, -free.right)
            }
        }
        for (other in places.indices) {
            if (other == key) continue
            val border = borders.border(key, other)
            val length = hypot(border.a, border.b)
            val a = border.a / length
            val b = border.b / length
            shape = KeyCell.cut(shape, a.toFloat(), b.toFloat(), (border.c / length - hypot(a * gapX, b * gapY) / 2).toFloat())
        }
        return besidesOtherKeys(shape, own)
    }

    /**
     * [shape] without the room of the keys that are no letters. A straight cut keeps it off each of them, on a side where the
     * key as painted ([own]) stays whole. Of all such cuts together those are taken that leave the most: one can be enough for
     * a whole row of keys.
     */
    private fun besidesOtherKeys(shape: List<KeyCell.Point>, own: KeyHitBox): List<KeyCell.Point> {
        val other = otherKeys.firstOrNull { KeyCell.areaOf(it.partOf(shape)) >= 1f } ?: return shape
        return listOfNotNull(
            if (own.right < other.left + 1f) KeyCell.cut(shape, 1f, 0f, other.left) else null,
            if (own.left > other.right - 1f) KeyCell.cut(shape, -1f, 0f, -other.right) else null,
            if (own.bottom < other.top + 1f) KeyCell.cut(shape, 0f, 1f, other.top) else null,
            if (own.top > other.bottom - 1f) KeyCell.cut(shape, 0f, -1f, -other.bottom) else null,
        ).map { besidesOtherKeys(it, own) }.maxBy(KeyCell::areaOf)
    }

    private companion object {
        /** In widths of a letter key. */
        const val EDGE_SLACK = 0.08f
    }
}
