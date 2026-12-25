package com.fuseki.mcpheekeyboard.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A letter key drawn where its borders are: a convex [shape] in px, its corners in order, and the user's [aim] for it. */
class KeyCell(val shape: List<Point>, val aim: Point) {

    data class Point(val x: Float, val y: Float)

    val left: Float = shape.minOf { it.x }
    val top: Float = shape.minOf { it.y }
    val right: Float = shape.maxOf { it.x }
    val bottom: Float = shape.maxOf { it.y }

    /** The middle of its area. */
    val middle: Point = middleOf(shape)

    fun contains(x: Float, y: Float): Boolean {
        var right = false
        var left = false
        for (i in shape.indices) {
            val a = shape[i]
            val b = shape[(i + 1) % shape.size]
            val side = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (side > 1e-4f) right = true else if (side < -1e-4f) left = true
        }
        return !(right && left)
    }

    /**
     * Where the small hint in the upper right corner (`1`..`0`, `@`, `ß`) ends on the right and begins at the top, to
     * stay inside slanted borders.
     */
    fun hintCorner(hintHeight: Float, inset: Float): Point {
        val minX = left + inset
        val maxX = right - inset
        if (minX > maxX) return Point((left + right) / 2, top + min(inset, (bottom - top) / 2))
        var y = top + inset
        var x = min(rightAt(y), rightAt(y + hintHeight)) - inset
        if (x < middle.x + inset * 1.5f) {
            // A pointed top: a little lower the hint fits inside the slope.
            y = top + max(inset * 2, (bottom - top) * 0.16f)
            x = min(rightAt(y), rightAt(y + hintHeight)) - inset
        }
        return Point(x.coerceIn(minX, maxX), y)
    }

    /** How far to the right the key reaches at the height [y]; below or above it, its rightmost point. */
    private fun rightAt(y: Float): Float {
        var best = Float.NEGATIVE_INFINITY
        for (i in shape.indices) {
            val a = shape[i]
            val b = shape[(i + 1) % shape.size]
            if (y < min(a.y, b.y) || y > max(a.y, b.y)) continue
            best = max(best, if (abs(b.y - a.y) > 1e-5f) a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x) else max(a.x, b.x))
        }
        return if (best.isInfinite()) right else best
    }

    companion object {
        fun rectangle(left: Float, top: Float, right: Float, bottom: Float): List<Point> =
            listOf(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom))

        /** The part of [shape] with [a] x + [b] y up to [c]. */
        fun cut(shape: List<Point>, a: Float, b: Float, c: Float): List<Point> {
            val out = ArrayList<Point>(shape.size + 1)
            for (i in shape.indices) {
                val p = shape[i]
                val q = shape[(i + 1) % shape.size]
                val beyondP = a * p.x + b * p.y - c
                val beyondQ = a * q.x + b * q.y - c
                if (beyondP <= 0) out += p
                if (beyondP <= 0 != beyondQ <= 0) {
                    val t = beyondP / (beyondP - beyondQ)
                    out += Point(p.x + t * (q.x - p.x), p.y + t * (q.y - p.y))
                }
            }
            return out
        }

        /** In px², whichever way round the corners go. */
        fun areaOf(shape: List<Point>): Float = abs(sums(shape)[0] / 2).toFloat()

        private fun middleOf(shape: List<Point>): Point {
            val (area, x, y) = sums(shape)
            return Point((x / (3 * area)).toFloat(), (y / (3 * area)).toFloat())
        }

        /** Twice the area, and six times the area's moments across and down. */
        private fun sums(shape: List<Point>): DoubleArray {
            var area = 0.0
            var x = 0.0
            var y = 0.0
            for (i in shape.indices) {
                val p = shape[i]
                val q = shape[(i + 1) % shape.size]
                val cross = p.x.toDouble() * q.y - q.x.toDouble() * p.y
                area += cross
                x += (p.x + q.x) * cross
                y += (p.y + q.y) * cross
            }
            return doubleArrayOf(area, x, y)
        }
    }
}
