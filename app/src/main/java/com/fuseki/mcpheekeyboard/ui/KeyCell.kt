package com.fuseki.mcpheekeyboard.ui

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A key drawn where its borders are: a convex [shape] in px, its corners in order, clockwise on the screen, and the
 * user's [aim] for it.
 */
class KeyCell(val shape: List<Point>, val aim: Point) {

    data class Point(val x: Float, val y: Float)

    /** A round corner: a part of the circle round ([x], [y]) that begins in the direction [from] and goes on clockwise by [sweep], in degrees. */
    data class Corner(val x: Float, val y: Float, val radius: Float, val from: Float, val sweep: Float)

    /** How far something drawn reaches from the place it is drawn at, in px; to the left and up that is negative. */
    data class Ink(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        /** The farthest it reaches in a [direction] of length 1. */
        fun towards(direction: Point): Float = max(direction.x * left, direction.x * right) + max(direction.y * top, direction.y * bottom)
    }

    val left: Float = shape.minOf { it.x }
    val top: Float = shape.minOf { it.y }
    val right: Float = shape.maxOf { it.x }
    val bottom: Float = shape.maxOf { it.y }

    /** The middle of its area. */
    val middle: Point = middleOf(shape)

    fun contains(x: Float, y: Float): Boolean = contains(shape, x, y)

    /** From its nearest border to [place]; 0 within the key. */
    fun distanceTo(place: Point): Float = if (contains(place.x, place.y)) 0f else
        edges().minOf { (p, q) -> onEdge(p, q, place).let { hypot(it.x - place.x, it.y - place.y) } }

    /** From where to where it reaches across at the height [y], between its [top] and its [bottom]. */
    fun spanAt(y: Float): Pair<Float, Float> {
        val crossed = edges().filter { (p, q) -> y in min(p.y, q.y)..max(p.y, q.y) }
            .flatMap { (p, q) -> if (p.y == q.y) listOf(p.x, q.x) else listOf(p.x + (y - p.y) / (q.y - p.y) * (q.x - p.x)) }
        return crossed.min() to crossed.max()
    }

    /**
     * The corners of its outline as round as [radius], in order; straight lines join them. The outline goes round all that a disc
     * of this size can cover within the key. So where a border cuts off only the tip of a corner, one round corner is left there
     * and not two sharp ones. In a key too narrow for the disc it is a smaller one.
     */
    fun roundCorners(radius: Float): List<Corner> {
        var disc = radius
        var middles = movedIn { disc }
        if (middles.size < 2) {
            // Every convex shape has room for one of this size, and none for one of twice the size.
            disc = areaOf(shape) / edges().map { (p, q) -> hypot(q.x - p.x, q.y - p.y) }.sum()
            middles = movedIn { disc }
        }
        val directions = middles.indices.map { i ->
            val out = outward(middles[i], middles[(i + 1) % middles.size])
            Math.toDegrees(atan2(out.y, out.x).toDouble()).toFloat()
        }
        return middles.mapIndexed { i, middle ->
            val from = directions[(i + middles.size - 1) % middles.size]
            val turn = (directions[i] - from + 360f) % 360f
            // No corner turns by more than half a circle. This is a straight line, and rounding turned it back a little.
            Corner(middle.x, middle.y, disc, from, sweep = if (turn > 270f) 0f else turn)
        }
    }

    /** The place nearest to [wanted] at which [ink] is within the key and [margin] away from its borders; null if the key has no room for it. */
    fun placeFor(ink: Ink, margin: Float, wanted: Point): Point? {
        val places = movedIn { out -> ink.towards(out) + margin }
        if (places.size > 2 && contains(places, wanted.x, wanted.y)) return wanted
        return places.indices.map { onEdge(places[it], places[(it + 1) % places.size], wanted) }
            .minByOrNull { hypot(it.x - wanted.x, it.y - wanted.y) }
    }

    /** The middle of all places at which [ink] is within the key and [margin] away from its borders; null if the key has no room for it. */
    fun middlePlaceFor(ink: Ink, margin: Float): Point? = movedIn { out -> ink.towards(out) + margin }.takeIf { it.size > 2 }?.let(::middleOf)

    /** What is left of the shape when each border moves in, by [how] much for its direction out of the key; empty if that is nothing. */
    private fun movedIn(how: (Point) -> Float): List<Point> {
        val left = edges().fold(shape) { left, (p, q) ->
            val out = outward(p, q)
            cut(left, out.x, out.y, out.x * p.x + out.y * p.y - how(out))
        }
        // Corners that fall together have no direction between them.
        return left.filterIndexed { i, p -> left[(i + 1) % left.size].let { hypot(it.x - p.x, it.y - p.y) } > 0.05f }
    }

    private fun edges(): List<Pair<Point, Point>> = shape.indices.map { shape[it] to shape[(it + 1) % shape.size] }.filter { (p, q) -> p != q }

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
        private fun contains(shape: List<Point>, x: Float, y: Float): Boolean {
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

        /** The direction out of a shape at its edge from [p] to [q], of length 1. */
        private fun outward(p: Point, q: Point): Point = hypot(q.x - p.x, q.y - p.y).let { Point((q.y - p.y) / it, (p.x - q.x) / it) }

        /** The point nearest to [to] on the edge from [p] to [q]. */
        private fun onEdge(p: Point, q: Point, to: Point): Point {
            val dx = q.x - p.x
            val dy = q.y - p.y
            val part = (((to.x - p.x) * dx + (to.y - p.y) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
            return Point(p.x + dx * part, p.y + dy * part)
        }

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
