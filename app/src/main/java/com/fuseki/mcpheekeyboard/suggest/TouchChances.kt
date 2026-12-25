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
    spread: MeantWordRule.Spread,
    strayPresses: Float,
) {
    private val sx = spread.x * geometry.rowWidth
    private val sy = spread.y * SwipeGeometry.ROW_ASPECT
    private val aimed = 1.0 - strayPresses
    private val stray = strayPresses / geometry.lettersArea
    private val peak = aimed / (2.0 * PI * sx * sy)
    private val onlyStray = ln(stray).toFloat()

    /** From this many standard deviations (squared, halved) on, the spread adds less than a ten-thousandth. */
    private val beyond = ln(peak / stray) + 9.2

    /** Whether a press on the key of [letter], at [point] if that is known, may have been meant for Space. */
    fun mayMeanSpace(letter: Char, point: SwipePoint?): Boolean = geometry.mayMeanSpace(letter, point)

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

    /** By key and letter meant, the mean chance of the points of the key. */
    private val onKeys: FloatArray by lazy {
        val table = FloatArray(26 * 26)
        for (key in 0 until 26) {
            val room = geometry.roomOf(key)
            for (letter in 0 until 26) {
                var onKey = 0.0
                for (strip in room.strips) {
                    val across = below((strip.right - centerX[letter]) / sx) - below((strip.left - centerX[letter]) / sx)
                    val down = below((strip.bottom - centerY[letter]) / sy) - below((strip.top - centerY[letter]) / sy)
                    onKey += aimed * across * down
                }
                table[key * 26 + letter] = ln(stray + onKey / room.area).toFloat()
            }
        }
        table
    }

    companion object {
        /** The share of a normal spread below [z] standard deviations (Abramowitz and Stegun 26.2.17, within 1e-7). */
        internal fun below(z: Float): Double {
            val t = 1.0 / (1.0 + 0.2316419 * abs(z))
            val tail = exp(-0.5 * z * z) / kotlin.math.sqrt(2.0 * PI) *
                t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
            return if (z >= 0) 1.0 - tail else tail
        }
    }
}
