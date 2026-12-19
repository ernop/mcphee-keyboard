package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RelayoutAndMergedKeyTest {

    private fun buildBaseBoxes(
        rows: List<List<com.fuseki.mcpheekeyboard.ui.KeyDef>>,
        totalW: Float = 1008f,
        marginH: Float = 11f,
        marginV: Float = 24f,
        keyH: Float = 132f,
    ): List<List<TouchCalibration.Box>> {
        var y = marginV
        return rows.map { row ->
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
            val nonSpacerCount = row.count { !it.isSpacer }
            val availW = totalW - marginH * (nonSpacerCount + 1)
            var x = marginH
            val out = row.map { def ->
                val w = (def.width / totalWeight) * availW
                val box = TouchCalibration.Box(x, y, x + w, y + keyH)
                x += if (def.isSpacer) w else w + marginH
                box
            }
            y += keyH + marginV
            out
        }
    }

    private fun polygonArea(poly: List<TouchCalibration.Point2D>): Float {
        var area2 = 0.0
        val n = poly.size
        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[(i + 1) % n]
            area2 += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return (abs(area2) * 0.5).toFloat()
    }

    @Test
    fun voronoiFixesAAndLOversizingAndKDiagonalCutOnA2AndWorksOnAllNineDesigns() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            val samples = mutableListOf<Triple<Char, Float, Float>>()
            for (ch in 'a'..'z') {
                val idx = ch - 'a'
                val kx = geom.keyX(idx)
                val ky = geom.keyY(idx)
                val count = when (ch) {
                    'e', 't', 'a', 'i', 'o', 's', 'n' -> 350
                    'k', 'j', 'p', 'v' -> 40
                    else -> 100
                }
                val dx = if (ch in "eoitlr") -0.18f else 0.02f
                val dy = if (ch in "io") 0.10f else -0.05f
                repeat(count) { samples.add(Triple(ch, kx + dx, ky + dy)) }
            }
            val profile = TouchCalibration.buildFromSamples(samples, geom)
            assertTrue("${design.name} calibration profile should be ready", profile.isReady)

            val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
            val boxes = buildBaseBoxes(rows)
            val layout = TouchCalibration.buildVoronoiLayout(
                keyDefs = rows,
                baseBoxes = boxes,
                profile = profile,
                marginPx = 11f,
                shiftScale = 0.45f,
                verticalMarginPx = 24f,
            )
            assertNotNull("${design.name} must produce a valid VoronoiLayout", layout)
            layout!!
            assertTrue("${design.name} should have >=22 letter cells, got ${layout.cells.size}", layout.cells.size >= 22)

            for (cell in layout.cells) {
                assertTrue("${design.name} cell ${cell.ch} >=3 vertices", cell.polygon.size >= 3)
                assertTrue(
                    "${design.name} cell ${cell.ch} centroid inside polygon",
                    TouchCalibration.pointInConvexPolygon(cell.centroidX, cell.centroidY, cell.polygon),
                )
                for (other in layout.cells) {
                    if (other === cell) continue
                    assertFalse(
                        "${design.name} cell ${cell.ch} overlapped ${other.ch}",
                        TouchCalibration.pointInConvexPolygon(other.centroidX, other.centroidY, cell.polygon),
                    )
                }
            }

            if (design == PrefsStore.QwertyDesign.A2_NAV_STRIP || design == PrefsStore.QwertyDesign.CLASSIC) {
                val aCell = layout.cells.first { it.ch == 'a' }
                val lCell = layout.cells.first { it.ch == 'l' }
                val kCell = layout.cells.first { it.ch == 'k' }
                val aBase = boxes[aCell.rowIndex][aCell.colIndex]
                val lBase = boxes[lCell.rowIndex][lCell.colIndex]
                val kBase = boxes[kCell.rowIndex][kCell.colIndex]
                val kBaseArea = kBase.width * kBase.height
                val kArea = polygonArea(kCell.polygon)

                assertTrue(
                    "${design.name} 'a' width (${aCell.bounds.width}) must not balloon across edge spacer (base=${aBase.width})",
                    aCell.bounds.width <= aBase.width * 1.28f,
                )
                assertTrue(
                    "${design.name} 'l' width (${lCell.bounds.width}) must not balloon across edge spacer (base=${lBase.width})",
                    lCell.bounds.width <= lBase.width * 1.28f,
                )
                assertTrue(
                    "${design.name} 'k' area ($kArea) must stay healthy vs base ($kBaseArea), not diagonally chopped",
                    kArea >= kBaseArea * 0.72f,
                )
            }
        }
    }

    @Test
    fun mergedKeysDisambiguateExactWordsAndPrefixesAtZeroEditCost() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )
        val r2Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.R2_MERGED_QWERTY)
        assertTrue(r2Geom.hasMergedKeys)
        assertEquals('w', r2Geom.partnerOf('q'))
        assertEquals('q', r2Geom.partnerOf('w'))
        assertEquals('x', r2Geom.partnerOf('z'))
        assertEquals('z', r2Geom.partnerOf('x'))
        assertEquals('k', r2Geom.partnerOf('j'))
        assertEquals('j', r2Geom.partnerOf('k'))
        assertEquals(0f, r2Geom.distance('q', 'w'), 1e-5f)
        assertEquals(0f, r2Geom.distance('z', 'x'), 1e-5f)
        assertEquals(0f, r2Geom.distance('j', 'k'), 1e-5f)

        suggester.updateLayoutGeometry(r2Geom)

        // Merged [q·w] emits 'w': "wuick" -> "quick", "wuite" -> "quite", "wuestion" -> "question"
        val quickSugs = suggester.suggest("wuick")
        assertTrue("Expected 'quick' at rank 0, got $quickSugs", quickSugs.firstOrNull()?.word == "quick")
        assertTrue("Expected 'quick' to auto-commit on Space", quickSugs.first().autoCommit)

        val quiteSugs = suggester.suggest("wuite")
        assertEquals("quite", quiteSugs.firstOrNull()?.word)
        assertTrue(quiteSugs.first().autoCommit)

        // Merged [z·x] emits 'x': "xero" -> "zero", "xone" -> "zone", while "exit" stays exact!
        val zeroSugs = suggester.suggest("xero")
        assertEquals("zero", zeroSugs.firstOrNull()?.word)
        assertTrue(zeroSugs.first().autoCommit)

        val exitSugs = suggester.suggest("exit")
        assertFalse("Valid word 'exit' must not auto-replace", exitSugs.firstOrNull()?.autoCommit == true)

        // Merged [j·k] emits 'k': "kump" -> "jump", "kust" -> "just"
        val justSugs = suggester.suggest("kust")
        assertEquals("just", justSugs.firstOrNull()?.word)
        assertTrue(justSugs.first().autoCommit)

        // Prefix completion across merged key: typing "[z·x]er" ("xer") immediately suggests "zero"
        val zeroPrefix = suggester.suggest("xer")
        assertTrue("Expected 'zero' in merged prefix suggestions for 'xer', got $zeroPrefix", zeroPrefix.any { it.word == "zero" })

        val quickPrefix = suggester.suggest("wui")
        assertTrue("Expected 'quick' or 'quite' in merged prefix suggestions for 'wui', got $quickPrefix", quickPrefix.any { it.word == "quick" || it.word == "quite" })

        // R5_ERNEST_SPLIT merges [q·z] (primary 'z'): "zuick" -> "quick", "zuestion" -> "question", while "zero" stays exact!
        val r5Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.R5_ERNEST_SPLIT)
        assertEquals('q', r5Geom.partnerOf('z'))
        assertEquals('z', r5Geom.partnerOf('q'))
        suggester.updateLayoutGeometry(r5Geom)
        val r5Quick = suggester.suggest("zuick")
        assertEquals("quick", r5Quick.firstOrNull()?.word)
        assertTrue(r5Quick.first().autoCommit)
        val r5Zero = suggester.suggest("zero")
        assertFalse("Valid word 'zero' must not auto-replace", r5Zero.firstOrNull()?.autoCommit == true)
    }

    @Test
    fun kalqGeometryUsesKalqNeighborsForSpatialCorrection() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )
        val kalqGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.R4_KALQ)
        val qwertyGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.A2_NAV_STRIP)
        suggester.updateLayoutGeometry(kalqGeom)

        // On KALQ, 'i' and 'e' are horizontal neighbors (dist = 1.0), unlike QWERTY where they are far apart.
        assertTrue("On KALQ, 'i' and 'e' must be adjacent", kalqGeom.distance('i', 'e') <= 1.15f)
        assertTrue("On QWERTY, 'i' and 'e' must be far apart", qwertyGeom.distance('i', 'e') >= 4.5f)

        fun kalqPt(ch: Char) = SwipePoint(kalqGeom.keyX(ch - 'a'), kalqGeom.keyY(ch - 'a'))
        val nearEPt = SwipePoint(
            (kalqGeom.keyX('i' - 'a') + kalqGeom.keyX('e' - 'a')) * 0.5f,
            kalqGeom.keyY('e' - 'a'),
        )
        // Short 3-letter slip "thi" ranks "the" #1 on KALQ:
        val thiSugs = suggester.suggest("thi", tapPoints = listOf(kalqPt('t'), kalqPt('h'), nearEPt))
        assertEquals("KALQ spatial slip 'thi' -> 'the'", "the", thiSugs.firstOrNull()?.word)

        // Longer KALQ neighbor slip "thire" -> "there" auto-commits at Space boundary:
        val thirePts = listOf(kalqPt('t'), kalqPt('h'), nearEPt, kalqPt('r'), kalqPt('e'))
        val thireSugs = suggester.suggestForBoundary("thire", tapPoints = thirePts)
        assertEquals("KALQ spatial slip 'thire' -> 'there'", "there", thireSugs.firstOrNull()?.word)
        assertTrue("Expected 'thire' -> 'there' to auto-commit on KALQ", thireSugs.first().autoCommit)
    }
}
