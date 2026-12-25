package com.fuseki.mcpheekeyboard.ui

import kotlin.math.hypot
import kotlin.math.max

/** Where the middle of a label is, and its size in parts of its full one. [way] says how its letters are written, where there is more than one way. */
class LabelPlace(val middle: KeyCell.Point, val scale: Float, val way: Int = 0)

/**
 * Where the letters stand on keys that are drawn within their learned borders, and how large they are.
 *
 * They stay near their painted places, where the eye looks for them: a quarter of the way from the painted middle of the key to
 * the middle of the drawn one. If a border is in the way there, they stand beside that place, as near to it as they have room.
 * They are as large as on the painted keys. Only if a key has no room for its letters near that place are the letters of the
 * whole board smaller, all alike.
 */
class KeyLabels(
    /** The keys as they are drawn, by row and column. */
    cells: Map<Pair<Int, Int>, KeyCell>,
    /** The letters of each of these keys, as large as on the painted keys. */
    labels: Map<Pair<Int, Int>, Label>,
    /** The size of these letters, and one dp, in px. */
    paintedSize: Float,
    private val density: Float,
) {
    /** The letters of one key, and how far they reach from their middle. On the painted key they stand in its middle, [painted]. */
    class Label(val painted: KeyCell.Point, val ink: KeyCell.Ink)

    private val smallest = SMALLEST_DP * density / paintedSize

    /** The size of the letters, in parts of their size on the painted keys. */
    val scale: Float = generateSequence(1f) { it - STEP }.takeWhile { it > smallest }
        .firstOrNull { scale -> cells.all { (key, cell) -> placeOf(labels.getValue(key), cell, scale) != null } } ?: smallest

    /** Where the middle of the letters is, by row and column. In a key too small even for the smallest letters that is its own middle. */
    val places: Map<Pair<Int, Int>, KeyCell.Point> =
        cells.mapValues { (key, cell) -> placeOf(labels.getValue(key), cell, scale) ?: cell.middle }

    private fun placeOf(label: Label, cell: KeyCell, scale: Float): KeyCell.Point? {
        val (painted, ink) = label.painted to label.ink
        val wanted = KeyCell.Point(painted.x + (cell.middle.x - painted.x) * FOLLOWS, painted.y + (cell.middle.y - painted.y) * FOLLOWS)
        val scaled = KeyCell.Ink(ink.left * scale, ink.top * scale, ink.right * scale, ink.bottom * scale)
        val farthest = max(FARTHEST_DP * density, hypot(cell.middle.x - wanted.x, cell.middle.y - wanted.y))
        return cell.placeFor(scaled, margin = MARGIN_DP * density, wanted = wanted)
            ?.takeIf { hypot(it.x - wanted.x, it.y - wanted.y) <= farthest }
    }

    private companion object {
        /** How far the letters go along with the middle of the key. */
        const val FOLLOWS = 0.25f

        /** Between the letters and a border. */
        const val MARGIN_DP = 2f

        /**
         * From the place where the letters would stand if no border were in the way; or as far as the middle of the key is from
         * there, if that is farther. Beyond that they would stand in a corner of the key.
         */
        const val FARTHEST_DP = 8f
        const val SMALLEST_DP = 10f
        const val STEP = 0.02f
    }
}
