package com.fuseki.mcpheekeyboard.ui

import kotlin.math.abs

data class KeyHitBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isSpacer: Boolean,
)

/**
 * Pure-Kotlin hit testing and swipe initiation geometry shared by [KeyboardView] and JVM tests.
 */
object KeyboardHitTester {

    fun findNearestKey(
        rows: List<List<KeyHitBox>>,
        x: Float,
        y: Float,
        viewHeight: Float,
        marginPx: Float,
    ): Pair<Int, Int> {
        if (rows.isEmpty()) return -1 to -1
        val vBound = marginPx * 4f
        if (y < -vBound || y > viewHeight + vBound) return -1 to -1

        var bestRow = -1
        var bestRowDist = Float.POSITIVE_INFINITY
        for (rowIdx in rows.indices) {
            val row = rows[rowIdx]
            var refBox: KeyHitBox? = null
            for (box in row) {
                if (!box.isSpacer) {
                    refBox = box
                    break
                }
            }
            if (refBox == null) continue
            val centerY = (refBox.top + refBox.bottom) * 0.5f
            val distY = abs(y - centerY)
            if (distY < bestRowDist) {
                bestRowDist = distY
                bestRow = rowIdx
            }
        }
        if (bestRow < 0) return -1 to -1

        val targetRow = rows[bestRow]
        var bestCol = -1
        var bestGap = Float.POSITIVE_INFINITY
        var bestCenterDist = Float.POSITIVE_INFINITY

        for (colIdx in targetRow.indices) {
            val box = targetRow[colIdx]
            if (box.isSpacer) continue
            if (x >= box.left && x <= box.right) {
                return bestRow to colIdx
            }
            val gap = if (x < box.left) box.left - x else x - box.right
            val centerDist = abs(x - (box.left + box.right) * 0.5f)
            if (gap < bestGap - 1e-4f || (abs(gap - bestGap) <= 1e-4f && centerDist < bestCenterDist)) {
                bestGap = gap
                bestCenterDist = centerDist
                bestCol = colIdx
            }
        }
        return if (bestCol >= 0) bestRow to bestCol else -1 to -1
    }

    fun shouldStartSwipe(
        leftStartKey: Boolean,
        netDistPx: Float,
        totalDistPx: Float,
        unitW: Float,
    ): Boolean {
        if (unitW <= 0f) return false
        return (leftStartKey && netDistPx >= unitW * 0.95f && totalDistPx >= unitW * 1.05f) ||
            netDistPx >= unitW * 1.25f
    }
}
