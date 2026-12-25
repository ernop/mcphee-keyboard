package com.fuseki.mcpheekeyboard.ui

import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/** A letter key of a board. Its places are in any unit that is the same for the whole board. */
class LetterKey(
    /** Every letter it stands for. */
    val letters: String,
    /** The middle that its aim point is measured from ([com.fuseki.mcpheekeyboard.swipe.KeyGeometry]). */
    val x: Double,
    val y: Double,
    /** The middle of what is painted: a key at the edge of the screen has it a quarter gap further in. */
    val paintedX: Double = x,
)

/**
 * Which letter key a press belongs to: the one with the smallest squared distance from the press to its aim
 * point, counted in [ACROSS] of the board's width and [DOWN] of a letter row, less the natural log of the share
 * that its letters have in English text. So of two keys the one that is meant more often has more room between
 * them. All borders are straight lines (a power diagram): [keyAt] and the drawn keys ([KeyCells]) follow the same.
 *
 * A press in the painted middle of a key always types that key. Where a border would come nearer to a painted
 * middle than the painted gap between keys ([gapX], [gapY]), that key gets as much more weight as it takes, and
 * no more. [lifted] says how many keys needed it. Aim points so far off that no weights can do it leave
 * [middlesHold] false: that is a fault to be reported.
 */
class KeyBorders(
    private val keys: List<LetterKey>,
    /** By letter. */
    aims: List<Aim>,
    width: Double,
    rowPitch: Double,
    private val gapX: Double = 0.0,
    private val gapY: Double = 0.0,
) {
    private val across = 1 / (ACROSS * width)
    private val down = 1 / (DOWN * rowPitch)

    /** The aim points, in steps of [ACROSS] and [DOWN]. */
    private val aimX = DoubleArray(keys.size)
    private val aimY = DoubleArray(keys.size)
    private val weight = DoubleArray(keys.size) { k -> ln(keys[k].letters.sumOf { SHARES[it - 'a'] }) }

    init {
        for ((k, key) in keys.withIndex()) {
            val aim = aims[key.letters.first() - 'a']
            aimX[k] = (key.x + aim.shiftX * width) * across
            aimY[k] = (key.y + aim.shiftY * rowPitch) * down
        }
    }

    /** False when a press in the painted middle of some key would type another one. */
    val middlesHold: Boolean

    /** How many keys got more weight than their letters have, for their painted middles to stay theirs. */
    val lifted: Int

    init {
        val before = weight.copyOf()
        // One key's new weight can bring its border too near to the middle of the next: at most once along all keys.
        var rounds = 0
        while (lift() && rounds < keys.size) rounds++
        middlesHold = rounds < keys.size
        lifted = keys.indices.count { weight[it] > before[it] }
    }

    /** Gives every key the weight that its painted middle needs beside each other key. False when none needed more. */
    private fun lift(): Boolean {
        var lifted = false
        for (k in keys.indices) for (other in keys.indices) {
            if (other == k) continue
            val border = border(k, other)
            val nearest = border.a * keys[k].paintedX + border.b * keys[k].y + hypot(border.a * gapX, border.b * gapY)
            if (nearest > border.c + ROUNDING) {
                weight[k] += nearest - border.c
                lifted = true
            }
        }
        return lifted
    }

    /** The points (x, y) with [a] x + [b] y below [c] are on this side of the border. */
    class Border(val a: Double, val b: Double, val c: Double)

    /** The border between two keys, by their places in the list. The side of [key] is the one below. */
    fun border(key: Int, other: Int): Border = Border(
        a = 2 * (aimX[other] - aimX[key]) * across,
        b = 2 * (aimY[other] - aimY[key]) * down,
        c = aimX[other] * aimX[other] - aimX[key] * aimX[key] + aimY[other] * aimY[other] - aimY[key] * aimY[key] +
            weight[key] - weight[other],
    )

    /** The place in the list of the key that a press at ([x], [y]) belongs to. */
    fun keyAt(x: Double, y: Double): Int = keys.indices.minBy { k ->
        val dx = x * across - aimX[k]
        val dy = y * down - aimY[k]
        dx * dx + dy * dy - weight[k]
    }

    /** Where the user aims for a key. */
    fun aimX(key: Int): Double = aimX[key] / across

    fun aimY(key: Int): Double = aimY[key] / down

    companion object {
        const val ACROSS = Aim.SPREAD_X
        const val DOWN = 0.18

        /** Differences below this are of the numbers, not of the keys. */
        private const val ROUNDING = 1e-9

        /**
         * The share of each letter `a`..`z` in English text: all words of `en-30k.txt`, each as frequent as
         * `GeneralWords` takes it to be. `KeyBordersTest` counts them again.
         */
        internal val SHARES = doubleArrayOf(
            0.08168, 0.01693, 0.03654, 0.03503, 0.11735, 0.02201, 0.02023, 0.03866, 0.07547, 0.00224, 0.00743, 0.04248, 0.02766,
            0.06993, 0.07931, 0.02498, 0.00120, 0.06712, 0.06966, 0.08495, 0.02934, 0.01120, 0.01616, 0.00248, 0.01889, 0.00108,
        )
    }
}
