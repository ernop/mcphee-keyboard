package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Where a finger that means a letter lands on one board: spread round the middle of the letter's key as the
 * user presses it ([centerX], [centerY]), and in a small share of presses anywhere on the letters. All
 * chances are densities, for one square unit of the board's coordinates.
 */
internal class TouchChances(
    private val geometry: KeyGeometry,
    private val centerX: FloatArray,
    private val centerY: FloatArray,
    rule: MeantWordRule,
) {
    private val sx = rule.spread.x * geometry.rowWidth
    private val sy = rule.spread.y * SwipeGeometry.ROW_ASPECT
    private val aimed = 1.0 - rule.strayPresses
    private val stray = rule.strayPresses / (geometry.rowWidth * (geometry.maxLetterRowY + SwipeGeometry.ROW_ASPECT))
    private val peak = aimed / (2.0 * PI * sx * sy)
    private val onlyStray = ln(stray).toFloat()

    /** From this many standard deviations (squared, halved) on, the spread adds less than a ten-thousandth. */
    private val beyond = ln(peak / stray) + 9.2

    /** Where the row of the key that types [letter] is. */
    fun keyY(letter: Char): Float = geometry.keyY(letter - 'a')

    /** True so low on the letters that a press at [y] may have been meant for the Space below them. */
    fun isAboveSpace(y: Float): Boolean = y > geometry.maxLetterRowY - LOW_ROWS * SwipeGeometry.ROW_ASPECT

    /** Writes to [into], from [at] on, the log of the chance of a press at [point] for each letter meant. */
    fun ofPoint(point: SwipePoint, into: FloatArray, at: Int) {
        for (letter in 0 until 26) {
            val dx = (point.x - centerX[letter]) / sx
            val dy = (point.y - centerY[letter]) / sy
            val off = 0.5 * (dx * dx + dy * dy)
            into[at + letter] = if (off > beyond) onlyStray else ln(stray + peak * exp(-off)).toFloat()
        }
    }

    /** The same for a press known only by the letter it typed, [typed] (`a`..`z`): it was somewhere on that key. */
    fun ofKey(typed: Char, into: FloatArray, at: Int) = onKeys.copyInto(into, at, (typed - 'a') * 26, (typed - 'a' + 1) * 26)

    /** By key and letter meant, the mean chance of the points of the key. Keys meet halfway between their middles. */
    private val onKeys: FloatArray by lazy {
        val table = FloatArray(26 * 26)
        for (key in 0 until 26) {
            val x = geometry.keyX(key)
            val y = geometry.keyY(key)
            val row = (0 until 26).filter { geometry.keyY(it) == y }.map { geometry.keyX(it) }
            val left = row.filter { it < x }.maxOrNull()?.let { (x - it) / 2 }
            val right = row.filter { it > x }.minOrNull()?.let { (it - x) / 2 }
            // The outer half of the last key of a row is as wide as the inner one, and a lone key one unit wide.
            val toLeft = left ?: right ?: 0.5f
            val toRight = right ?: left ?: 0.5f
            val halfRow = SwipeGeometry.ROW_ASPECT / 2
            val area = (toLeft + toRight) * SwipeGeometry.ROW_ASPECT
            for (letter in 0 until 26) {
                val across = below((x + toRight - centerX[letter]) / sx) - below((x - toLeft - centerX[letter]) / sx)
                val down = below((y + halfRow - centerY[letter]) / sy) - below((y - halfRow - centerY[letter]) / sy)
                table[key * 26 + letter] = ln(stray + aimed * across * down / area).toFloat()
            }
        }
        table
    }

    companion object {
        /** The lowest letter row, from its middle on up by this many rows. */
        private const val LOW_ROWS = 0.72f

        /** The share of a normal spread below [z] standard deviations (Abramowitz and Stegun 26.2.17, within 1e-7). */
        internal fun below(z: Float): Double {
            val t = 1.0 / (1.0 + 0.2316419 * abs(z))
            val tail = exp(-0.5 * z * z) / kotlin.math.sqrt(2.0 * PI) *
                t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
            return if (z >= 0) 1.0 - tail else tail
        }
    }
}
