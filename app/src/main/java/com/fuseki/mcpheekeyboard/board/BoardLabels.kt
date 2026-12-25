package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyCell.Ink
import com.fuseki.mcpheekeyboard.ui.LabelPlace

/**
 * Where the labels stand on the keys of a board without rows, and how large they are. Each is in the middle of all places at
 * which its key has room for it, so in a key with a point or a slanted side it stands where the key is wide.
 */
object BoardLabels {
    private const val STEP = 0.02f

    private fun Ink.times(scale: Float) = Ink(left * scale, top * scale, right * scale, bottom * scale)

    /**
     * The letters of all keys, in one size: their largest, or if one of the keys has no room for that, the size that this key has
     * room for. No smaller than [smallest], in parts of the largest size.
     */
    fun ofLetters(
        cells: Map<Pair<Int, Int>, KeyCell>,
        /** By key, how far its letters reach at their largest, for each way to write them. The first one that has room is taken. */
        inks: Map<Pair<Int, Int>, List<Ink>>,
        /** The free space that the largest letters need on every side. */
        air: Float,
        smallest: Float,
    ): Map<Pair<Int, Int>, LabelPlace> {
        fun placeOf(key: Pair<Int, Int>, scale: Float): LabelPlace? = inks.getValue(key).withIndex().firstNotNullOfOrNull { (way, ink) ->
            cells.getValue(key).middlePlaceFor(ink.times(scale), air * scale)?.let { LabelPlace(it, scale, way) }
        }
        val scale = generateSequence(1f) { it - STEP }.takeWhile { it > smallest }.firstOrNull { scale -> inks.keys.all { placeOf(it, scale) != null } } ?: smallest
        return inks.mapValues { (key, _) -> placeOf(key, scale) ?: LabelPlace(cells.getValue(key).middle, scale) }
    }

    /** A label that has its own size: the full one, unless the key has no room for that. */
    fun ofOne(cell: KeyCell, ink: Ink, air: Float, smallest: Float): LabelPlace {
        for (scale in generateSequence(1f) { it - STEP }.takeWhile { it > smallest }) {
            cell.middlePlaceFor(ink.times(scale), air * scale)?.let { return LabelPlace(it, scale) }
        }
        return LabelPlace(cell.middle, smallest)
    }
}
