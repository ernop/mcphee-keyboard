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
            val expectedLetterCells = rows.flatten().count { it.isLetterKey }
            assertEquals(
                "${design.name} Voronoi cell count must match letter keys",
                expectedLetterCells,
                layout.cells.size,
            )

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

            // Letter cells stop at every control key (interior arrows on Q12, Shift, Del, Space).
            for ((r, row) in rows.withIndex()) {
                for ((c, def) in row.withIndex()) {
                    if (def.isLetterKey || def.isSpacer) continue
                    val box = boxes[r][c]
                    for (cell in layout.cells) {
                        for (pt in cell.polygon) {
                            assertFalse(
                                "${design.name} cell ${cell.ch} reached into ${def.label} at $pt",
                                pt.x > box.left + 1f && pt.x < box.right - 1f && pt.y > box.top + 1f && pt.y < box.bottom - 1f,
                            )
                        }
                    }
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

    @Test
    fun progressiveCombinableSeriesDisambiguatesAllPairsAndKWaySuperkeys() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )
        suggester.updateUserLists(customWords = listOf("zram", "jing", "shaq"), ignoredWords = emptyList())

        // C1 (1 pair: q·w -> emits 'w')
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C1_COMB_1))
        assertEquals("quick", suggester.suggestForBoundary("wuick").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("wuick").first().autoCommit)
        assertFalse(suggester.suggestForBoundary("work").firstOrNull()?.autoCommit == true)

        // C3 (3 pairs: q·w, i·j, z·x -> emits 'w', 'i', 'x')
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C3_COMB_3))
        assertEquals("just", suggester.suggestForBoundary("iust").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("iust").first().autoCommit)
        assertEquals("zero", suggester.suggestForBoundary("xero").firstOrNull()?.word)

        // C3S (4-way Rare Superkey j·q·x·z -> emits 'j', keeping all 22 other letters pure)
        val c3sGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C3S_RARE_SUPER)
        assertEquals("jqxz", c3sGeom.mergedGroupOf('q'))
        assertEquals(0f, c3sGeom.distance('j', 'z'), 1e-5f)
        assertEquals(0f, c3sGeom.distance('q', 'x'), 1e-5f)
        suggester.updateLayoutGeometry(c3sGeom)
        assertEquals("question", suggester.suggestForBoundary("juestion").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("juestion").first().autoCommit)
        assertEquals("zero", suggester.suggestForBoundary("jero").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("jero").first().autoCommit)
        assertEquals("exit", suggester.suggestForBoundary("ejit").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("ejit").first().autoCommit)
        assertFalse("Exact valid word 'just' must not auto-replace", suggester.suggestForBoundary("just").firstOrNull()?.autoCommit == true)
        assertEquals("zram", suggester.suggestForBoundary("jram").firstOrNull()?.word)
        assertTrue("Prefix 'jues' on C3S should suggest 'question'", suggester.suggest("jues").any { it.word == "question" })

        // C4 (8-col 4 pairs: a·q, i·j, y·u, z·x -> "mu" must auto-commit to "my" even though "mu" is in dictionary!)
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C4_COMB_4))
        assertTrue("needsBoundaryAutoCorrectCheck must allow merged 'mu'", suggester.needsBoundaryAutoCorrectCheck("mu"))
        val mySugs = suggester.suggestForBoundary("mu")
        assertEquals("my", mySugs.firstOrNull()?.word)
        assertTrue("Expected 'mu' -> 'my' to auto-commit on C4", mySugs.first().autoCommit)
        assertEquals("quick", suggester.suggestForBoundary("auick").firstOrNull()?.word)
        assertEquals("you", suggester.suggestForBoundary("uou").firstOrNull()?.word)

        // C6 (7-col 6 pairs: a·q, w·e, i·j, o·k, y·u, z·x)
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C6_COMB_6))
        assertEquals("we", suggester.suggestForBoundary("ee").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("ee").first().autoCommit)
        assertEquals("work", suggester.suggestForBoundary("eoro").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("eoro").first().autoCommit)
        assertEquals("question", suggester.suggestForBoundary("auestion").firstOrNull()?.word)
        assertEquals("knowledge", suggester.suggestForBoundary("onoeledge").firstOrNull()?.word)

        // C8 & C9 (18-key Super-QWERTY with 3-way y·u·h + a·q, w·e, g·v, i·j, o·k, z·x)
        for (design in listOf(PrefsStore.QwertyDesign.C8_COMB_8, PrefsStore.QwertyDesign.C9_SUPER_NAV)) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            assertEquals("yuh", geom.mergedGroupOf('u'))
            suggester.updateLayoutGeometry(geom)
            assertEquals("very", suggester.suggestForBoundary("gerh").firstOrNull()?.word)
            assertTrue(suggester.suggestForBoundary("gerh").first().autoCommit)
            // "everything" hits 7 merged/superkey taps in one 10-letter word (proving zero maxSlots cliff!)
            val everythingSugs = suggester.suggestForBoundary("egerhthing")
            assertEquals("everything", everythingSugs.firstOrNull()?.word)
            assertTrue("Expected 7-merge 'everything' to auto-commit on $design", everythingSugs.first().autoCommit)
            assertFalse("Valid word 'good' must stay exact on $design", suggester.suggestForBoundary("good").firstOrNull()?.autoCommit == true)
        }

        // C10-C21 strictly C9-structured superkey family (16k down to 5-vowel 5k)
        val deeperC9Designs = listOf(
            PrefsStore.QwertyDesign.C10_C9_6COL,
            PrefsStore.QwertyDesign.C11_C9_6COL_15K,
            PrefsStore.QwertyDesign.C12_C9_6COL_14K,
            PrefsStore.QwertyDesign.C13_C9_5COL_13K,
            PrefsStore.QwertyDesign.C14_C9_5COL_12K,
            PrefsStore.QwertyDesign.C15_C9_4COL_10K,
            PrefsStore.QwertyDesign.C16_C9_10K,
            PrefsStore.QwertyDesign.C16_ASTRA_C,
            PrefsStore.QwertyDesign.C16B_CENTERED,
            PrefsStore.QwertyDesign.C16C_ASTRA,
            PrefsStore.QwertyDesign.C16D_DOWN,
            PrefsStore.QwertyDesign.C16L_LOW,
            PrefsStore.QwertyDesign.L10_LOW_DECK,
            PrefsStore.QwertyDesign.K12_VOWEL_SPLIT,
            PrefsStore.QwertyDesign.C16X_LOCAL,
            PrefsStore.QwertyDesign.C15R_SPLIT_R,
            PrefsStore.QwertyDesign.Q12_LOCAL,
            PrefsStore.QwertyDesign.C16R_RAISED,
            PrefsStore.QwertyDesign.Q11_VOWEL_ROW,
            PrefsStore.QwertyDesign.C17_C9_9K,
            PrefsStore.QwertyDesign.C18_C9_8K,
            PrefsStore.QwertyDesign.C19_C9_7K,
            PrefsStore.QwertyDesign.C20_C9_6K,
            PrefsStore.QwertyDesign.C21_C9_5K,
        )
        for (design in deeperC9Designs) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            suggester.updateLayoutGeometry(geom)
            // Build the primary-key tap string for each real word using this layout's exact primary key codes
            val rows = KeyboardLayout.QWERTY.getRows(false, design)
            val charToPrimary = HashMap<Char, Char>(26)
            for (k in rows.flatten()) {
                val p = k.primaryLetter ?: continue
                for (ch in k.representedLetters()) {
                    charToPrimary[ch] = p
                }
            }
            fun tapFor(word: String): String = word.map { charToPrimary.getValue(it) }.joinToString("")
            for (target in listOf("everything", "question", "keyboard", "people", "because", "different", "important")) {
                val tapped = tapFor(target)
                val sugs = suggester.suggestForBoundary(tapped)
                assertEquals("$design failed to decode '$target' from '$tapped' (got ${sugs.take(3).map { it.word }})", target, sugs.firstOrNull()?.word)
                assertTrue("$design should auto-commit '$target' from '$tapped'", sugs.first().autoCommit || tapped == target)
            }
            // Single-letter words "a" and "I" must always stay accessible via their primary superkey codes
            assertEquals('a', charToPrimary['a'])
            assertEquals('i', charToPrimary['i'])
        }
    }

    @Test
    fun tiedMergedCandidatesDoNotAutoCommitWithoutMargin() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C6_COMB_6))
        // Two equally scored custom words ("ewe" and "wee") share the exact C6 tap key sequence "eee".
        suggester.updateUserLists(customWords = listOf("ewe", "wee"), ignoredWords = emptyList())
        val sugs = suggester.suggestForBoundary("eee")
        assertTrue("Expected both tied custom candidates visible", sugs.any { it.word == "ewe" } && sugs.any { it.word == "wee" })
        assertFalse(
            "Tied merged custom candidates with zero score margin must never auto-commit arbitrarily",
            sugs.first().autoCommit,
        )
    }
}
