package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Where the user presses a key: how far its aim point is from its painted middle, and how far the presses land
 * from the aim point (one standard deviation). Across as a share of the board's width, down in letter rows.
 */
data class Aim(val shiftX: Double, val shiftY: Double, val spreadX: Double, val spreadY: Double) {
    companion object {
        /** The spread of the presses on any key: the numbers of `meant-word-rule.json`. */
        const val SPREAD_X = 0.0265
        const val SPREAD_Y = 0.1533

        /** The aim point of a key of which no press is known. */
        val PAINTED = Aim(0.0, 0.0, SPREAD_X, SPREAD_Y)
    }
}

/**
 * Learns the aim points of one painted board from the presses on it whose meant letter is known, in the order
 * of typing.
 *
 * A key's own shift is the mean of the presses meant for it. Newer presses count more: with every press the
 * earlier ones keep 99 of 100 parts of their weight, so about the last hundred decide. The mean of all keys
 * counts as twenty presses more, so a key that is seldom pressed stays close to the others.
 *
 * How the phone is held changes faster than that, and for one hand at a time. So what the keys' own shifts
 * leave over is learned for each quarter of the board (the left and the right half, the lowest letter row apart
 * from those above) from about the last twenty presses there, and moves all aim points of that quarter. On a board
 * without rows the lowest row is every key less than one key height above the lowest letter key.
 *
 * The aim points stay as they are while the user types in a field. A press far from its key's aim point as it
 * was when the field opened counts less, and one very far away not at all: it was hardly meant for that key.
 */
class AimLearning(private val geometry: KeyGeometry) {

    /** For each of [size] keys or quarters of the board how much weight its presses have, and their sums. */
    private class Sums(size: Int) {
        val weight = DoubleArray(size)
        val x = DoubleArray(size)
        val y = DoubleArray(size)
        val xx = DoubleArray(size)
        val yy = DoubleArray(size)
        private val all = arrayOf(weight, x, y, xx, yy)

        fun add(at: Int, w: Double, dx: Double, dy: Double, kept: Double) {
            for (sums in all) sums[at] *= kept
            weight[at] += w
            x[at] += w * dx
            y[at] += w * dy
            xx[at] += w * dx * dx
            yy[at] += w * dy * dy
        }

        fun set(other: Sums) {
            for (i in all.indices) other.all[i].copyInto(all[i])
        }
    }

    /** What is known at one moment. The letters of one key share its presses: [keys] is by [KeyGeometry.keyIndexOf]. */
    private class Known {
        val keys = Sums(26)
        val quarters = Sums(4)
        private var allX = 0.0
        private var allY = 0.0

        fun set(other: Known) {
            keys.set(other.keys)
            quarters.set(other.quarters)
            val n = keys.weight.sum() + ALL_KEYS_PRIOR
            allX = keys.x.sum() / n
            allY = keys.y.sum() / n
        }

        /** The key's own shift and spread. */
        fun own(key: Int): Aim {
            val weight = keys.weight[key]
            val n = weight + KEY_PRIOR
            val shiftX = (keys.x[key] + KEY_PRIOR * allX) / n
            val shiftY = (keys.y[key] + KEY_PRIOR * allY) / n
            val squaresX = max(0.0, keys.xx[key] - 2 * shiftX * keys.x[key] + weight * shiftX * shiftX)
            val squaresY = max(0.0, keys.yy[key] - 2 * shiftY * keys.y[key] + weight * shiftY * shiftY)
            return Aim(
                shiftX = shiftX,
                shiftY = shiftY,
                spreadX = sqrt((squaresX + KEY_PRIOR * Aim.SPREAD_X * Aim.SPREAD_X) / n),
                spreadY = sqrt((squaresY + KEY_PRIOR * Aim.SPREAD_Y * Aim.SPREAD_Y) / n),
            )
        }

        fun quickX(quarter: Int): Double = quarters.x[quarter] / (quarters.weight[quarter] + QUARTER_PRIOR)

        fun quickY(quarter: Int): Double = quarters.y[quarter] / (quarters.weight[quarter] + QUARTER_PRIOR)
    }

    private val now = Known()
    private val whenOpened = Known()
    private val quarterOf = IntArray(26) {
        (if (geometry.keyX(it) > geometry.rowWidth / 2) 1 else 0) +
            if (geometry.keyY(it) > geometry.maxLetterRowY - SwipeGeometry.ROW_ASPECT) 2 else 0
    }

    /** How many presses the aim points come from. */
    var presses = 0
        private set

    /** The presses after this are in another field. */
    fun openField() = whenOpened.set(now)

    /** A press at ([x], [y]), in the coordinates of [KeyGeometry], that was meant for the letter [meant] (`a`..`z`). */
    fun add(meant: Char, x: Double, y: Double) {
        val key = geometry.keyIndexOf(meant)
        val quarter = quarterOf[key]
        val dx = (x - geometry.keyX(key)) / geometry.rowWidth
        val dy = (y - geometry.keyY(key)) / SwipeGeometry.ROW_ASPECT
        val own = whenOpened.own(key)
        val restX = dx - own.shiftX
        val restY = dy - own.shiftY
        val far = hypot((restX - whenOpened.quickX(quarter)) / own.spreadX, (restY - whenOpened.quickY(quarter)) / own.spreadY)
        if (!(far < 2 * FULL_WEIGHT_WITHIN)) return
        val weight = if (far < FULL_WEIGHT_WITHIN) 1.0 else FULL_WEIGHT_WITHIN / far
        now.keys.add(key, weight, dx, dy, KEPT_BY_KEY)
        now.quarters.add(quarter, weight, restX, restY, KEPT_BY_QUARTER)
        presses++
    }

    /** By letter, the aim points for a field that opens now. */
    fun aims(): List<Aim> {
        val known = Known().apply { set(now) }
        return List(26) { letter ->
            val own = known.own(geometry.keyIndexOf('a' + letter))
            own.copy(shiftX = own.shiftX + known.quickX(quarterOf[letter]), shiftY = own.shiftY + known.quickY(quarterOf[letter]))
        }
    }

    companion object {
        /** What the mean of all keys counts for a key, in presses. */
        private const val KEY_PRIOR = 20.0

        /** What the painted middles count for the mean of all keys. */
        private const val ALL_KEYS_PRIOR = 30.0

        /** What no shift at all counts for a quarter of the board. */
        private const val QUARTER_PRIOR = 5.0
        private const val KEPT_BY_KEY = 0.99
        private const val KEPT_BY_QUARTER = 0.95

        /** In standard deviations. A press counts less beyond this, and not at all beyond twice as much. */
        private const val FULL_WEIGHT_WITHIN = 2.5

        /**
         * After this many more presses of a letter, all the ones before them together count less than one new press:
         * they need not be read.
         */
        val PRESSES_THAT_COUNT: Int = ceil(ln(1 - KEPT_BY_KEY) / ln(KEPT_BY_KEY)).toInt()
    }
}
