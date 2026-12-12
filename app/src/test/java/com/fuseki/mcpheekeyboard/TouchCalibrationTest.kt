package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchCalibrationTest {

    @Test
    fun requiresMinimumSamplesBeforeActivating() {
        val samples = List(TouchCalibration.MIN_TOTAL_SAMPLES - 1) {
            Triple('e', SwipeGeometry.keyX('e' - 'a') - 0.2f, SwipeGeometry.keyY('e' - 'a'))
        }
        val profile = TouchCalibration.buildFromSamples(samples)
        assertFalse(profile.isReady)
        assertEquals(TouchCalibration.MIN_TOTAL_SAMPLES - 1, profile.totalSamples)
    }

    @Test
    fun filtersSpacebarOutliersAndGrossSlipsAndDampsBiases() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        val bX = SwipeGeometry.keyX('b' - 'a')
        val bY = SwipeGeometry.keyY('b' - 'a')
        val pX = SwipeGeometry.keyX('p' - 'a')
        val pY = SwipeGeometry.keyY('p' - 'a')
        val sX = SwipeGeometry.keyX('s' - 'a')
        val sY = SwipeGeometry.keyY('s' - 'a')

        // Clean taps for b (slight +0.12 right), p (-0.28 left), s (-0.25 canonical Y = -0.20 rowH).
        repeat(60) { samples.add(Triple('b', bX + 0.12f, bY + 0.02f)) }
        repeat(60) { samples.add(Triple('p', pX - 0.28f, pY)) }
        repeat(60) { samples.add(Triple('s', sX, sY - 0.25f)) }

        // Corrupt Spacebar-band drag outliers labeled 'b' (must be discarded, never dragging biasY down).
        repeat(40) { samples.add(Triple('b', bX, TouchCalibration.SPACEBAR_OUTLIER_Y + 0.5f)) }
        // Gross wrong-key slip (> MAX_CLEAN_ABS_DX) must be discarded.
        repeat(30) { samples.add(Triple('p', pX - 2.0f, pY)) }

        val profile = TouchCalibration.buildFromSamples(samples)
        assertTrue(profile.isReady)
        assertEquals(180, profile.totalSamples)
        assertEquals(3, profile.calibratedKeys)

        val bCal = profile.forChar('b')
        val pCal = profile.forChar('p')
        val sCal = profile.forChar('s')
        assertNotNull(bCal)
        assertNotNull(pCal)
        assertNotNull(sCal)

        assertTrue("b should shift slightly right, got ${bCal!!.biasX}", bCal.biasX in 0.04f..0.12f)
        assertTrue("Spacebar outliers must not drag b down, got ${bCal.biasY}", bCal.biasY < 0.04f)
        assertTrue("p should shift left within clamp, got ${pCal!!.biasX}", pCal.biasX in -0.22f..-0.10f)
        assertTrue("s should shift upward in row-height units, got ${sCal!!.biasY}", sCal.biasY in -0.20f..-0.05f)
    }

    @Test
    fun adaptedRowsPreserveFlushSpanMinimumWidthAndZeroOverlap() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        // Skew frequencies and biases sharply across top row (q..p).
        val topRowLetters = "qwertyuiop"
        for (ch in topRowLetters) {
            val idx = ch - 'a'
            val kx = SwipeGeometry.keyX(idx)
            val ky = SwipeGeometry.keyY(idx)
            val count = when (ch) {
                'e', 't', 'o', 'i' -> 300
                'q', 'p' -> 15
                else -> 80
            }
            val dx = when (ch) {
                'q' -> 0.35f
                'p' -> -0.35f
                'e', 'r', 't' -> -0.15f
                'y', 'u' -> 0.15f
                else -> 0.0f
            }
            val dy = if (ch in "ert") -0.30f else 0.15f
            repeat(count) { samples.add(Triple(ch, kx + dx, ky + dy)) }
        }
        val profile = TouchCalibration.buildFromSamples(samples)
        assertTrue(profile.isReady)

        val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false)
        val totalW = 1008f
        val margin = 9f
        val keyH = 132f

        for (rowIdx in 0..2) {
            val row = rows[rowIdx]
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
            val nonSpacerCount = row.count { !it.isSpacer }
            val availW = totalW - margin * (nonSpacerCount + 1)
            val baseY = margin + rowIdx * (keyH + margin)
            var x = margin
            val baseBoxes = row.map { def ->
                val w = (def.width / totalWeight) * availW
                val box = TouchCalibration.Box(x, baseY, x + w, baseY + keyH)
                x += if (def.isSpacer) w else w + margin
                box
            }

            val adapted = TouchCalibration.adaptRowBoxes(
                row = row,
                baseBoxes = baseBoxes,
                profile = profile,
                marginPx = margin,
                verticalShiftScale = 0.25f,
                maxVerticalShiftPx = margin * 0.35f,
            )
            assertEquals(baseBoxes.size, adapted.size)

            // Non-letter anchors (Shift, Backspace, spacers) remain untouched.
            for (i in row.indices) {
                if (row[i].isSpecial || row[i].isSpacer) {
                    assertEquals(baseBoxes[i], adapted[i])
                }
            }

            val letterIndices = row.indices.filter { !row[it].isSpecial && !row[it].isSpacer }
            val firstIdx = letterIndices.first()
            val lastIdx = letterIndices.last()
            assertEquals(baseBoxes[firstIdx].left, adapted[firstIdx].left, 0.01f)
            assertEquals(baseBoxes[lastIdx].right, adapted[lastIdx].right, 0.01f)

            val unitW = baseBoxes[firstIdx].width
            for (k in letterIndices.indices) {
                val cur = adapted[letterIndices[k]]
                assertTrue("key width must stay >= 73% of uniform unit", cur.width >= unitW * 0.73f)
                assertTrue("visible vertical shift must stay within margin*0.35", kotlin.math.abs(cur.top - baseY) <= margin * 0.35f + 0.01f)
                if (k > 0) {
                    val prev = adapted[letterIndices[k - 1]]
                    assertEquals(margin, cur.left - prev.right, 0.05f)
                }
            }
        }
    }

    @Test
    fun invisibleVerticalHitboxShiftCatchesHighTapOnLowerRow() {
        val margin = 9f
        val keyH = 120f
        // Row 0 ('w') uniform at y=[9..129]; Row 1 ('s') invisibly shifted up by 18px to y=[120..240].
        val wBox = KeyHitBox(100f, 9f, 200f, 129f, isSpacer = false)
        val sBox = KeyHitBox(100f, 120f, 200f, 240f, isSpacer = false)
        val rows = listOf(listOf(wBox), listOf(sBox))

        // Tap at y=126 sits inside both boxes; Voronoi center distance to s (center=180 -> 54) vs w (center=69 -> 57) picks 's'.
        val hit = KeyboardHitTester.findNearestKey(rows, 150f, 126f, viewHeight = 250f, marginPx = margin)
        assertEquals(1 to 0, hit)

        // Tap at y=121 is closer to w (center=69 -> 52) than s (center=180 -> 59) so 'w' still wins cleanly.
        val hitUpper = KeyboardHitTester.findNearestKey(rows, 150f, 121f, viewHeight = 250f, marginPx = margin)
        assertEquals(0 to 0, hitUpper)
    }
}
