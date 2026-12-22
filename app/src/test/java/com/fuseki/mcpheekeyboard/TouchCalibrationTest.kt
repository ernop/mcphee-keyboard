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
            Triple('e', SwipeGeometry.DEFAULT_GEOMETRY.keyX('e' - 'a') - 0.2f, SwipeGeometry.DEFAULT_GEOMETRY.keyY('e' - 'a'))
        }
        val profile = TouchCalibration.buildFromSamples(samples)
        assertFalse(profile.isReady)
        assertEquals(TouchCalibration.MIN_TOTAL_SAMPLES - 1, profile.totalSamples)
    }

    @Test
    fun filtersSpacebarOutliersAndGrossSlipsAndDampsBiases() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        val bX = SwipeGeometry.DEFAULT_GEOMETRY.keyX('b' - 'a')
        val bY = SwipeGeometry.DEFAULT_GEOMETRY.keyY('b' - 'a')
        val pX = SwipeGeometry.DEFAULT_GEOMETRY.keyX('p' - 'a')
        val pY = SwipeGeometry.DEFAULT_GEOMETRY.keyY('p' - 'a')
        val sX = SwipeGeometry.DEFAULT_GEOMETRY.keyX('s' - 'a')
        val sY = SwipeGeometry.DEFAULT_GEOMETRY.keyY('s' - 'a')

        repeat(60) { samples.add(Triple('b', bX + 0.12f, bY + 0.02f)) }
        repeat(60) { samples.add(Triple('p', pX - 0.28f, pY)) }
        repeat(60) { samples.add(Triple('s', sX, sY - 0.25f)) }

        // Corrupt Spacebar-band drag outliers labeled 'b' must be discarded.
        repeat(40) { samples.add(Triple('b', bX, TouchCalibration.SPACEBAR_OUTLIER_Y + 0.5f)) }
        // Gross wrong-key slips (> MAX_CLEAN_ABS_DX) must be discarded.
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

        assertTrue("b should shift slightly right, got ${bCal!!.biasX}", bCal.biasX in 0.04f..0.14f)
        assertTrue("Spacebar outliers must not drag b down, got ${bCal.biasY}", bCal.biasY < 0.04f)
        assertTrue("p should shift left within clamp, got ${pCal!!.biasX}", pCal.biasX in -0.26f..-0.10f)
        assertTrue("s should shift upward in row-height units, got ${sCal!!.biasY}", sCal.biasY in -0.24f..-0.05f)
    }

    @Test
    fun voronoiLayoutMorphs2DBordersWithoutOverlapOrAnchorIntrusion() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        for (ch in 'a'..'z') {
            val idx = ch - 'a'
            val kx = SwipeGeometry.DEFAULT_GEOMETRY.keyX(idx)
            val ky = SwipeGeometry.DEFAULT_GEOMETRY.keyY(idx)
            val count = when (ch) {
                'e', 't', 'a', 's', 'o', 'i', 'n' -> 320
                'q', 'x', 'z', 'j' -> 12
                else -> 90
            }
            val dx = when (ch) {
                'q' -> 0.30f
                'p', 'm' -> -0.25f
                'e', 'r', 't', 'd' -> -0.12f
                'y', 'u', 'b' -> 0.12f
                else -> 0.0f
            }
            val dy = if (ch in "easdrcx") -0.22f else 0.02f
            repeat(count) { samples.add(Triple(ch, kx + dx, ky + dy)) }
        }
        val profile = TouchCalibration.buildFromSamples(samples)
        assertTrue(profile.isReady)

        for (includeNumbers in listOf(false, true)) {
            val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = includeNumbers)
            val totalW = 1008f
            val margin = 9f
            val keyH = 132f
            var y = margin
            val baseBoxes = rows.map { row ->
                val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
                val nonSpacerCount = row.count { !it.isSpacer }
                val availW = totalW - margin * (nonSpacerCount + 1)
                var x = margin
                val out = row.map { def ->
                    val w = (def.width / totalWeight) * availW
                    val box = TouchCalibration.Box(x, y, x + w, y + keyH)
                    x += if (def.isSpacer) w else w + margin
                    box
                }
                y += keyH + margin
                out
            }

            val layout = TouchCalibration.buildVoronoiLayout(rows, baseBoxes, profile, margin)
            assertNotNull("Expected VoronoiLayout for includeNumbers=$includeNumbers", layout)
            layout!!
            assertEquals(26, layout.cells.size)

            // Every cell must have >= 3 vertices, resolve 1:1 at its own centroid, never contain another cell's centroid,
            // and never intrude into Shift or Backspace rectangles.
            for (cell in layout.cells) {
                assertTrue("Cell ${cell.ch} must have >=3 vertices", cell.polygon.size >= 3)
                assertTrue(
                    "Cell ${cell.ch} centroid must lie inside its polygon",
                    TouchCalibration.pointInConvexPolygon(cell.centroidX, cell.centroidY, cell.polygon),
                )
                assertEquals(
                    cell.rowIndex to cell.colIndex,
                    TouchCalibration.findVoronoiKey(layout, cell.centroidX, cell.centroidY, margin),
                )
                for (other in layout.cells) {
                    if (other === cell) continue
                    assertFalse(
                        "Cell ${cell.ch} overlapped centroid of ${other.ch}",
                        TouchCalibration.pointInConvexPolygon(other.centroidX, other.centroidY, cell.polygon),
                    )
                }
                for (pt in cell.polygon) {
                    val inShift = pt.x < layout.shiftRight - 0.5f && pt.y > layout.zRowTop + 0.5f
                    val inBksp = pt.x > layout.bkspLeft + 0.5f && pt.y > layout.zRowTop + 0.5f
                    assertFalse("Cell ${cell.ch} intruded into Shift at $pt", inShift)
                    assertFalse("Cell ${cell.ch} intruded into Backspace at $pt", inBksp)
                }
            }

            // Upward-biased 's' top border should rise above its uniform baseline top edge.
            val sCell = layout.cells.first { it.ch == 's' }
            val sBaseTop = baseBoxes[sCell.rowIndex][sCell.colIndex].top
            assertTrue(
                "Upward-biased 's' should morph top border upward (${sCell.bounds.top} < $sBaseTop)",
                sCell.bounds.top < sBaseTop,
            )

            // Damped visual Voronoi (shiftScale=0.45f) moves borders less than full hitbox Voronoi (1.0f),
            // and anisotropic Gboard H/V gutters (5dp H, 11dp V) keep cells disjoint and clean.
            val visualLayout = TouchCalibration.buildVoronoiLayout(
                rows,
                baseBoxes,
                profile,
                marginPx = margin,
                shiftScale = 0.45f,
                verticalMarginPx = margin * 2.2f,
            )!!
            val fullP = layout.cells.first { it.ch == 'p' }
            val visP = visualLayout.cells.first { it.ch == 'p' }
            val basePCenterX = baseBoxes[fullP.rowIndex][fullP.colIndex].centerX
            assertTrue(
                "Damped visual site should shift strictly less than full hitbox site (${visP.siteX} vs ${fullP.siteX} from $basePCenterX)",
                kotlin.math.abs(visP.siteX - basePCenterX) < kotlin.math.abs(fullP.siteX - basePCenterX),
            )
            for (vCell in visualLayout.cells) {
                assertTrue("Anisotropic Voronoi cell ${vCell.ch} must have >=3 vertices", vCell.polygon.size >= 3)
            }
            // Lower half of the wide vertical gutter between zxcvbnm and Spacebar must yield null (Spacebar owns it).
            val vMargin = margin * 2.2f
            val bCell = visualLayout.cells.first { it.ch == 'b' }
            val lowerGutterHit = TouchCalibration.findVoronoiKey(
                layout = visualLayout,
                x = bCell.centroidX,
                y = visualLayout.letterBottom + vMargin * 0.75f,
                marginPx = margin,
                exactPolygonFirst = true,
                verticalMarginPx = vMargin,
            )
            assertEquals("Lower half of Row2-Spacebar gutter must not be claimed by Voronoi letter keys", null, lowerGutterHit)
            val upperGutterHit = TouchCalibration.findVoronoiKey(
                layout = visualLayout,
                x = bCell.centroidX,
                y = visualLayout.letterBottom + vMargin * 0.25f,
                marginPx = margin,
                exactPolygonFirst = true,
                verticalMarginPx = vMargin,
            )
            assertTrue("Upper half of Row2 gutter must still resolve to a Row2 letter", upperGutterHit != null)

            // Hint anchor on pitched-roof 'a' must lie inside its polygon bounds.
            val aCell = layout.cells.first { it.ch == 'a' }
            val (hx, hy) = TouchCalibration.hintAnchorForPolygon(
                aCell.polygon,
                aCell.bounds,
                aCell.centroidX,
                hintHeightPx = 22f,
                insetPx = 10f,
            )
            assertTrue("Hint anchor x=$hx should stay inside 'a' horizontal span", hx in aCell.bounds.left..aCell.bounds.right)
            assertTrue("Hint anchor y=$hy should stay inside 'a' vertical span", hy in aCell.bounds.top..aCell.bounds.bottom)
        }
    }

    @Test
    fun invisibleVerticalHitboxShiftCatchesHighTapOnLowerRow() {
        val margin = 9f
        val wBox = KeyHitBox(100f, 9f, 200f, 129f, isSpacer = false)
        val sBox = KeyHitBox(100f, 120f, 200f, 240f, isSpacer = false)
        val rows = listOf(listOf(wBox), listOf(sBox))

        val hit = KeyboardHitTester.findNearestKey(rows, 150f, 126f, viewHeight = 250f, marginPx = margin)
        assertEquals(1 to 0, hit)

        val hitUpper = KeyboardHitTester.findNearestKey(rows, 150f, 121f, viewHeight = 250f, marginPx = margin)
        assertEquals(0 to 0, hitUpper)
    }

    @Test
    fun hintAnchorHandlesNarrowCellsAndRejectsNonFiniteInputsSafely() {
        // Cell narrower than 2 * insetPx (e.g., < 9dp when inset is 4.5dp) must never crash coerceIn.
        val narrowBox = TouchCalibration.Box(left = 10f, top = 20f, right = 16f, bottom = 60f)
        val narrowPoly = listOf(
            TouchCalibration.Point2D(10f, 20f),
            TouchCalibration.Point2D(16f, 20f),
            TouchCalibration.Point2D(16f, 60f),
            TouchCalibration.Point2D(10f, 60f),
        )
        val (hx, hy) = TouchCalibration.hintAnchorForPolygon(
            polygon = narrowPoly,
            bounds = narrowBox,
            centroidX = 13f,
            hintHeightPx = 12f,
            insetPx = 10f,
        )
        assertTrue("Narrow hint X must be finite and inside bounds, got $hx", hx.isFinite() && hx in narrowBox.left..narrowBox.right)
        assertTrue("Narrow hint Y must be finite and inside bounds, got $hy", hy.isFinite() && hy in narrowBox.top..narrowBox.bottom)

        // Empty polygon and NaN inputs must also stay finite without throwing.
        val (emptyX, emptyY) = TouchCalibration.hintAnchorForPolygon(
            polygon = emptyList(),
            bounds = TouchCalibration.Box(0f, 0f, 50f, 50f),
            centroidX = 25f,
            hintHeightPx = 10f,
            insetPx = 5f,
        )
        assertTrue(emptyX.isFinite() && emptyY.isFinite())

        val (nanX, nanY) = TouchCalibration.hintAnchorForPolygon(
            polygon = narrowPoly,
            bounds = narrowBox,
            centroidX = Float.NaN,
            hintHeightPx = 10f,
            insetPx = 5f,
        )
        assertTrue(nanX.isFinite() && nanY.isFinite())
    }

    @Test
    fun rejectsNonFiniteCalibrationSamplesAggregatesAndPolygonQueries() {
        // NaN/Infinity aggregates must be dropped instead of poisoning calibration clamps.
        val aggs = listOf(
            TouchCalibration.RawKeyAggregate('a', 50, Double.NaN, 0.0, 1.0, 1.0),
            TouchCalibration.RawKeyAggregate('s', 50, Double.POSITIVE_INFINITY, 0.0, 1.0, 1.0),
            TouchCalibration.RawKeyAggregate('d', 50, 5.0, 0.0, 2.0, 1.0),
        )
        val profile = TouchCalibration.buildProfile(aggs)
        assertTrue(profile.isReady)
        assertEquals(50, profile.totalSamples)
        assertEquals(1, profile.calibratedKeys)
        assertEquals(null, profile.forChar('a'))
        assertEquals(null, profile.forChar('s'))
        val dCal = profile.forChar('d')
        assertNotNull(dCal)
        assertTrue(dCal!!.biasX.isFinite() && dCal.biasY.isFinite() && dCal.widthWeight.isFinite())

        // NaN samples in buildFromSamples must be skipped rather than passing NaN comparisons.
        val eX = SwipeGeometry.DEFAULT_GEOMETRY.keyX('e' - 'a')
        val eY = SwipeGeometry.DEFAULT_GEOMETRY.keyY('e' - 'a')
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        repeat(50) { samples.add(Triple('e', eX + 0.1f, eY)) }
        samples.add(Triple('e', Float.NaN, eY))
        samples.add(Triple('e', eX, Float.POSITIVE_INFINITY))
        val fromSamples = TouchCalibration.buildFromSamples(samples)
        assertEquals(50, fromSamples.totalSamples)
        assertTrue(fromSamples.forChar('e')!!.biasX.isFinite())

        // Polygon containment and Voronoi lookup must return false/null on NaN/Infinity coordinates.
        val square = listOf(
            TouchCalibration.Point2D(0f, 0f),
            TouchCalibration.Point2D(100f, 0f),
            TouchCalibration.Point2D(100f, 100f),
            TouchCalibration.Point2D(0f, 100f),
        )
        assertTrue(TouchCalibration.pointInConvexPolygon(50f, 50f, square))
        assertFalse(TouchCalibration.pointInConvexPolygon(Float.NaN, 50f, square))
        assertFalse(TouchCalibration.pointInConvexPolygon(50f, Float.NaN, square))
        assertFalse(TouchCalibration.pointInConvexPolygon(Float.POSITIVE_INFINITY, 50f, square))
    }
}
