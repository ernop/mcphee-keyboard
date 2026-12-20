package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardLayoutTest {

    @Test
    fun allLayoutsHaveValidRowsAndEssentialKeys() {
        val qwerty = KeyboardLayout.QWERTY.getRows(includeNumberRow = false)
        assertEquals(4, qwerty.size)
        assertEquals(5, KeyboardLayout.QWERTY.getRows(includeNumberRow = true).size)

        val flatQwerty = qwerty.flatten().filter { !it.isSpacer }
        assertTrue(flatQwerty.any { it.code == KeyCode.SHIFT })
        assertTrue(flatQwerty.any { it.code == KeyCode.DELETE })
        assertTrue(flatQwerty.any { it.code == KeyCode.FORWARD_DELETE })
        assertTrue(flatQwerty.any { it.code == KeyCode.SYMBOLS })
        assertTrue(flatQwerty.any { it.code == KeyCode.SPACE })
        assertTrue(flatQwerty.any { it.code == KeyCode.ENTER })
        assertFalse("Nav moved to stationary utility bar (Issue 06)", flatQwerty.any { it.code == KeyCode.NAV })
        val nav = KeyboardLayout.NAV.getRows(false).flatten().map { it.code }
        for (code in listOf(
            KeyCode.LEFT, KeyCode.RIGHT, KeyCode.UP, KeyCode.DOWN,
            KeyCode.WORD_LEFT, KeyCode.WORD_RIGHT,
            KeyCode.HOME, KeyCode.END,
            KeyCode.SELECT_TOGGLE,
            KeyCode.ERR_PREV, KeyCode.ERR_NEXT,
            KeyCode.DEL_WORD_BEFORE, KeyCode.DEL_WORD, KeyCode.DEL_WORD_AFTER,
            KeyCode.LETTERS, KeyCode.SPACE, KeyCode.DELETE, KeyCode.FORWARD_DELETE, KeyCode.ENTER,
        )) {
            assertTrue("NAV missing $code", code in nav)
        }
        assertFalse("NAV must not duplicate top-bar Cut/Copy/Paste (Issue 07)", KeyCode.CUT in nav || KeyCode.COPY in nav)

        for (symLayout in listOf(KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val flat = symLayout.getRows(false).flatten().filter { !it.isSpacer }
            assertTrue("${symLayout.name} should have Backspace", flat.any { it.code == KeyCode.DELETE })
            assertTrue("${symLayout.name} should have Del", flat.any { it.code == KeyCode.FORWARD_DELETE })
        }

        for (mainLayout in listOf(KeyboardLayout.QWERTY, KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val spaceKey = mainLayout.getRows(false).flatten().first { it.code == KeyCode.SPACE }
            val expected = if (mainLayout == KeyboardLayout.QWERTY) 4.55f else 4.5f
            assertEquals("${mainLayout.name} spacebar width", expected, spaceKey.width, 1e-4f)
        }
        assertEquals("QWERTY bottom row should have 6 spacious keys", 6, qwerty.last().size)
        val flatNumber = KeyboardLayout.NUMBER.getRows(false).flatten().filter { !it.isSpacer }
        assertTrue("NUMBER layout should include FORWARD_DELETE", flatNumber.any { it.code == KeyCode.FORWARD_DELETE })

        for (layout in KeyboardLayout.entries) {
            val flat = layout.getRows(false).flatten()
            assertTrue("${layout.name} should not have keyboard switcher icon", flat.none { it.label == "\u2328" })
        }

        for (includeNum in listOf(false, true)) {
            for (row in KeyboardLayout.QWERTY.getRows(includeNum)) {
                val sum = row.sumOf { it.width.toDouble() }
                assertEquals("QWERTY (num=$includeNum) row width should sum to 10.0", 10.0, sum, 1e-4)
            }
        }
        for (symLayout in listOf(KeyboardLayout.SYMBOLS_1, KeyboardLayout.SYMBOLS_2)) {
            val rows = symLayout.getRows(false)
            assertEquals(10.0, rows[0].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(9.0, rows[1].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(10.0, rows[2].sumOf { it.width.toDouble() }, 1e-4)
            assertEquals(10.0, rows[3].sumOf { it.width.toDouble() }, 1e-4)
        }

        for (layout in KeyboardLayout.entries) {
            val rows = layout.getRows(false)
            assertTrue("${layout.name} should have rows", rows.isNotEmpty())
            for (row in rows) {
                assertTrue("${layout.name} row total weight > 0", row.sumOf { it.width.toDouble() } > 0.0)
            }
        }
    }

    @Test
    fun hitTesterEliminatesDeadGuttersSpacersAndGuardsTinyJitter() {
        val margin = 3f
        val keyH = 44f
        val unitW = 40f
        val totalW = 10f * unitW + 11f * margin

        val boxes = KeyboardLayout.QWERTY.getRows(includeNumberRow = false).mapIndexed { rIdx, row ->
            val y = margin + rIdx * (keyH + margin)
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
            val nonSpacerCount = row.count { !it.isSpacer }
            val availW = totalW - margin * (nonSpacerCount + 1)
            var x = margin
            row.map { kd ->
                val w = (kd.width / totalWeight) * availW
                val box = KeyHitBox(x, y, x + w, y + keyH, kd.isSpacer)
                x += if (kd.isSpacer) w else w + margin
                box
            }
        }
        val extraPad = 14f
        val viewH = 4 * keyH + 5 * margin + extraPad

        // 1. Horizontal 3px gutter between 'q' (col 0) and 'w' (col 1) never returns -1.
        val qRight = boxes[0][0].right
        val wLeft = boxes[0][1].left
        assertEquals(0 to 0, KeyboardHitTester.findNearestKey(boxes, qRight + 0.5f, keyH * 0.5f, viewH, margin))
        assertEquals(0 to 1, KeyboardHitTester.findNearestKey(boxes, wLeft - 0.5f, keyH * 0.5f, viewH, margin))

        // 2. Vertical 3px gutter between row 0 and row 1 resolves to nearest row's key.
        val row0Bottom = boxes[0][0].bottom
        assertEquals(0, KeyboardHitTester.findNearestKey(boxes, wLeft + 10f, row0Bottom + 0.5f, viewH, margin).first)
        assertEquals(1, KeyboardHitTester.findNearestKey(boxes, wLeft + 10f, boxes[1][1].top - 0.5f, viewH, margin).first)

        // 3. Row 1 edge spacers resolve cleanly to 'a' (col 1) on left and 'l' (col 9) on right.
        val row1Y = (boxes[1][1].top + boxes[1][1].bottom) * 0.5f
        assertEquals(1 to 1, KeyboardHitTester.findNearestKey(boxes, 1f, row1Y, viewH, margin))
        assertEquals(1 to 9, KeyboardHitTester.findNearestKey(boxes, totalW - 1f, row1Y, viewH, margin))

        // 4. Touch inside the bottom 14px cushion directly under Spacebar hits Spacebar.
        val spaceIdx = KeyboardLayout.QWERTY.getRows(false).last().indexOfFirst { it.code == KeyCode.SPACE }
        val spaceBox = boxes[3][spaceIdx]
        val cushionY = spaceBox.bottom + 10f
        assertEquals(3 to spaceIdx, KeyboardHitTester.findNearestKey(boxes, (spaceBox.left + spaceBox.right) * 0.5f, cushionY, viewH, margin))

        // 5. Anisotropic key-grid swipe classifier: fresh/chained short swipes ("We", "were") fire cleanly;
        //    mid-tap-word short thumb rolls ("i+moi", "rh+we") stay taps while genuine multi-key glides fire.
        assertFalse(KeyboardHitTester.shouldStartSwipe(leftStartKey = true, netGridDist = 0.22f, totalGridDist = 0.25f))
        assertTrue(KeyboardHitTester.shouldStartSwipe(leftStartKey = true, netGridDist = 1.10f, totalGridDist = 1.15f))
        assertTrue(KeyboardHitTester.shouldStartSwipe(leftStartKey = false, netGridDist = 1.30f, totalGridDist = 1.30f))
        assertFalse(
            "Mid-word 1.08u thumb roll (i+moi) must stay a tap",
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 1.07f,
                totalGridDist = 1.08f,
                inActiveTapWord = true,
                distinctKeysVisited = 2,
                durationMs = 80L,
            ),
        )
        assertFalse(
            "Mid-word 2.55u brief 2-key roll must stay a tap",
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 2.25f,
                totalGridDist = 2.55f,
                inActiveTapWord = true,
                distinctKeysVisited = 2,
                durationMs = 95L,
            ),
        )
        assertTrue(
            "Intentional multi-key glide after tapped word (I -> think) must still swipe",
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 2.30f,
                totalGridDist = 6.82f,
                inActiveTapWord = true,
                distinctKeysVisited = 5,
                durationMs = 340L,
            ),
        )
        assertTrue(
            "Intentional 3-key 2.3u glide mid-word with real duration must swipe",
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 2.15f,
                totalGridDist = 2.30f,
                inActiveTapWord = true,
                distinctKeysVisited = 3,
                durationMs = 180L,
            ),
        )

        // 6. Del-to-Send protection: Del never slides onto Enter, no key slides into Enter, and sliding off Enter cancels.
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.FORWARD_DELETE, KeyCode.FORWARD_DELETE, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.FORWARD_DELETE, KeyCode.FORWARD_DELETE, '.'.code),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget('.'.code, '.'.code, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.CANCEL_PRESS,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.ENTER, KeyCode.ENTER, KeyCode.FORWARD_DELETE),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.CANCEL_PRESS,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.ENTER, 0, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.SWITCH_TO_TARGET,
            KeyboardHitTester.resolveMoveRetarget('a'.code, 'a'.code, 's'.code),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.SWITCH_TO_TARGET,
            KeyboardHitTester.resolveMoveRetarget('a'.code, 's'.code, 'a'.code),
        )
    }

    @Test
    fun longPressPopupLayoutConstrainsNarrowWindowsWithoutCoerceInCrash() {
        // Normal phone width: keeps preferred cell width and clamps within edge margins.
        val wide = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = 1080,
            anchorCenterXInView = 1040f,
            itemCount = 7,
            preferredCellWidthPx = 114,
            horizontalPaddingPx = 24,
            edgeMarginPx = 12,
        )
        assertEquals(114, wide.cellWidthPx)
        assertEquals(7 * 114 + 24, wide.totalWidthPx)
        assertEquals(1080 - wide.totalWidthPx - 12, wide.xInViewPx)

        // Narrow split-screen width (< ~282dp): shrinks cells instead of throwing on inverted coerceIn bounds.
        val narrow = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = 240,
            anchorCenterXInView = 220f,
            itemCount = 8,
            preferredCellWidthPx = 38,
            horizontalPaddingPx = 8,
            edgeMarginPx = 4,
        )
        assertTrue("Narrow popup cell width should shrink cleanly", narrow.cellWidthPx in 1 until 38)
        assertTrue("Narrow popup must fit inside view", narrow.xInViewPx >= 0 && narrow.xInViewPx + narrow.totalWidthPx <= 240)

        // Ultra-narrow and zero-width edge cases must never throw.
        val tiny = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = 16,
            anchorCenterXInView = 8f,
            itemCount = 8,
            preferredCellWidthPx = 38,
            horizontalPaddingPx = 8,
            edgeMarginPx = 10,
        )
        assertTrue(tiny.cellWidthPx >= 1)
        assertTrue(tiny.xInViewPx >= 0)

        val zero = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = 0,
            anchorCenterXInView = Float.NaN,
            itemCount = 4,
            preferredCellWidthPx = 38,
            horizontalPaddingPx = 8,
            edgeMarginPx = 4,
        )
        assertEquals(0, zero.xInViewPx)
        assertEquals(38, zero.cellWidthPx)
    }

    @Test
    fun allRedesignModesHaveExactRowWeightsAndFullAlphabet() {
        val alphabet = ('a'..'z').toSet()

        for (design in PrefsStore.QwertyDesign.entries) {
            assertEquals(design, PrefsStore.QwertyDesign.fromId(design.id))
            val expectedBaseRowCount = when (design) {
                PrefsStore.QwertyDesign.A2_NAV_STRIP,
                PrefsStore.QwertyDesign.R1_BIG8_QUASI,
                PrefsStore.QwertyDesign.R4_KALQ,
                PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
                -> 5
                else -> 4
            }
            val expectedRowWeight = when (design) {
                PrefsStore.QwertyDesign.C1_COMB_1,
                PrefsStore.QwertyDesign.C2_COMB_2,
                PrefsStore.QwertyDesign.C3_COMB_3,
                PrefsStore.QwertyDesign.C3S_RARE_SUPER,
                PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                -> 9.0
                PrefsStore.QwertyDesign.C4_COMB_4,
                PrefsStore.QwertyDesign.R1_BIG8_QUASI,
                -> 8.0
                PrefsStore.QwertyDesign.C6_COMB_6,
                PrefsStore.QwertyDesign.C8_COMB_8,
                PrefsStore.QwertyDesign.C9_SUPER_NAV,
                -> 7.0
                PrefsStore.QwertyDesign.C10_C9_6COL,
                PrefsStore.QwertyDesign.C11_C9_6COL_15K,
                PrefsStore.QwertyDesign.C12_C9_6COL_14K,
                -> 6.0
                PrefsStore.QwertyDesign.C13_C9_5COL_13K,
                PrefsStore.QwertyDesign.C14_C9_5COL_12K,
                -> 5.0
                PrefsStore.QwertyDesign.C15_C9_4COL_10K,
                -> 4.0
                PrefsStore.QwertyDesign.R3_SPLIT_QWERTY -> 9.6
                PrefsStore.QwertyDesign.R4_KALQ -> 8.5
                PrefsStore.QwertyDesign.R5_ERNEST_SPLIT -> 8.4
                else -> 10.0
            }
            for (includeNum in listOf(false, true)) {
                val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = includeNum, qwertyDesign = design)
                val expectedRowCount = expectedBaseRowCount + if (includeNum) 1 else 0
                assertEquals("${design.name} (num=$includeNum) row count", expectedRowCount, rows.size)
                for ((rIdx, row) in rows.withIndex()) {
                    val sum = row.sumOf { it.width.toDouble() }
                    val isNumRow = includeNum && ((design == PrefsStore.QwertyDesign.A2_NAV_STRIP && rIdx == 1) ||
                        (design != PrefsStore.QwertyDesign.A2_NAV_STRIP && rIdx == 0))
                    val expectedSum = if (isNumRow) 10.0 else expectedRowWeight
                    assertEquals("${design.name} (num=$includeNum) row $rIdx weight sum", expectedSum, sum, 1e-3)
                }
                val flat = rows.flatten().filter { !it.isSpacer }
                val letters = flat.flatMap { it.representedLetters().toList() }.toSet()
                assertEquals("${design.name} missing alphabet letters", alphabet, letters)
                assertTrue("${design.name} needs Shift", flat.any { it.code == KeyCode.SHIFT })
                assertTrue("${design.name} needs Backspace", flat.any { it.code == KeyCode.DELETE })
                assertTrue("${design.name} needs Del", flat.any { it.code == KeyCode.FORWARD_DELETE })
                assertTrue("${design.name} needs Space", flat.any { it.code == KeyCode.SPACE })
                assertTrue("${design.name} needs Enter", flat.any { it.code == KeyCode.ENTER })

                if (design.hasTopLevelNav) {
                    for (arrow in listOf(KeyCode.LEFT, KeyCode.RIGHT, KeyCode.UP, KeyCode.DOWN)) {
                        assertTrue("${design.name} must expose $arrow top-level", flat.any { it.code == arrow })
                    }
                    // Shift shrunk to <= 1.0u in A1/A2/A3 10-col nav designs; C9 uses 1.35u to align ↑ over ↓.
                    if (!design.isCombinableSeries) {
                        val shiftKey = flat.first { it.code == KeyCode.SHIFT }
                        assertTrue("${design.name} Shift should be <= 1.0u, got ${shiftKey.width}", shiftKey.width <= 1.0f + 1e-4f)
                    }
                }
            }

            // KeyGeometry must produce finite coordinates for all 26 letters
            val geom = KeyboardLayout.computeKeyGeometry(design)
            for (i in 0 until 26) {
                assertTrue("${design.name} keyX[$i] finite", geom.keyX(i).isFinite())
                assertTrue("${design.name} keyY[$i] finite", geom.keyY(i).isFinite())
            }
        }

        // A2 exposes direct top-level word-nav and Home/End; A3 exposes left rail word-nav + Select
        val a2Flat = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.A2_NAV_STRIP).flatten()
        assertTrue(a2Flat.any { it.code == KeyCode.WORD_LEFT })
        assertTrue(a2Flat.any { it.code == KeyCode.WORD_RIGHT })
        assertTrue(a2Flat.any { it.code == KeyCode.HOME })
        assertTrue(a2Flat.any { it.code == KeyCode.END })

        val a3Flat = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.A3_ONE_HANDED).flatten()
        assertTrue(a3Flat.any { it.code == KeyCode.WORD_LEFT })
        assertTrue(a3Flat.any { it.code == KeyCode.WORD_RIGHT })
        assertTrue(a3Flat.any { it.code == KeyCode.SELECT_TOGGLE })

        // C9 invariants: Row 1 starts with a·q and ends with z·x (all 7×1.0u), Row 2 shrinks Shift
        // to ~half (0.68u) and puts equal-width Del (1.40u) left of Backspace (1.40u), ↑/↓ removed,
        // Row 3 keeps ← → contiguously, ? immediately left of ., ! off main face, no bottom-row ✕w.
        val c9Rows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.C9_SUPER_NAV)
        val c9Flat = c9Rows.flatten()
        assertTrue("C9 must omit ↑ and ↓", c9Flat.none { it.code == KeyCode.UP || it.code == KeyCode.DOWN })

        val row1 = c9Rows[1]
        assertEquals("aq", row1.first().mergedChars)
        assertEquals("zx", row1.last().mergedChars)
        assertTrue("C9 Row 1 must be 7 full-width 1.0u keys", row1.size == 7 && row1.all { kotlin.math.abs(it.width - 1.0f) < 1e-4f })

        val row2 = c9Rows[2]
        assertTrue("C9 Shift must be shrunk to <= 0.70u", row2.first().code == KeyCode.SHIFT && row2.first().width <= 0.70f)
        val delIdx = row2.indexOfFirst { it.code == KeyCode.FORWARD_DELETE }
        val bkspIdx = row2.indexOfFirst { it.code == KeyCode.DELETE }
        assertTrue("C9 Del must sit on Row 2 immediately left of Backspace", delIdx >= 0 && bkspIdx == delIdx + 1)
        assertEquals("C9 Del and Backspace must have equal width", row2[delIdx].width, row2[bkspIdx].width, 1e-4f)
        assertTrue("C9 Del/Backspace should each be >= 1.35u wide", row2[delIdx].width >= 1.35f)

        val row3 = c9Rows[3]
        val leftIdx = row3.indexOfFirst { it.code == KeyCode.LEFT }
        assertTrue(
            "C9 Row 3 must place ← → contiguously",
            leftIdx >= 0 && row3[leftIdx + 1].code == KeyCode.RIGHT,
        )
        val qIdx = row3.indexOfFirst { it.label == "?" }
        val dotIdx = row3.indexOfFirst { it.label == "." }
        assertTrue("C9 ? must sit immediately left of .", qIdx >= 0 && dotIdx == qIdx + 1)
        assertTrue("C9 ! must be moved off main face into submenu/long-press", c9Flat.none { it.label == "!" })
        assertTrue("C9 ✕w lives on suggestion strip, not bottom row", row3.none { it.code == KeyCode.DEL_WORD })

        // C10-C15 deeper C9 family invariants: strictly preserve Ernest's revised C9 layout structure —
        // 3 letter rows (Row 0 starts w·e and ends p, Row 1 starts a·q, Row 2 has half-width Shift + letters +
        // equal-width Del immediately left of ⌫), Row 3 keeps ?123 ← → , Space ? . ↵ with no ↑/↓ or ! on main face.
        val expectedLetterKeyCounts = mapOf(
            PrefsStore.QwertyDesign.C10_C9_6COL to 16,
            PrefsStore.QwertyDesign.C11_C9_6COL_15K to 15,
            PrefsStore.QwertyDesign.C12_C9_6COL_14K to 14,
            PrefsStore.QwertyDesign.C13_C9_5COL_13K to 13,
            PrefsStore.QwertyDesign.C14_C9_5COL_12K to 12,
            PrefsStore.QwertyDesign.C15_C9_4COL_10K to 10,
        )
        for ((design, expectedCount) in expectedLetterKeyCounts) {
            val rows = KeyboardLayout.QWERTY.getRows(false, design)
            val flat = rows.flatten()
            assertEquals("$design letter key count", expectedCount, flat.count { it.isLetterKey })
            assertEquals("$design must preserve 3 letter rows like C9", 3, rows.count { r -> r.any { it.isLetterKey } })
            assertTrue("$design Row 0 must start with w·e group", "we" in rows[0].first().mergedChars)
            assertTrue("$design Row 0 must end with p top-right", 'p' in rows[0].last().representedLetters())
            assertTrue("$design Row 1 must start with a·q group", "aq" in rows[1].first().mergedChars)
            assertTrue("$design must omit ↑/↓", flat.none { it.code == KeyCode.UP || it.code == KeyCode.DOWN })
            assertTrue("$design must omit ! from main face", flat.none { it.label == "!" })
            assertTrue("$design ✕w lives on suggestion strip", flat.none { it.code == KeyCode.DEL_WORD })
            val r2 = rows[2]
            val r2Sum = r2.sumOf { it.width.toDouble() }.toFloat()
            assertTrue("$design Row 2 must start with shrunk Shift (<=10% row)", r2.first().code == KeyCode.SHIFT && r2.first().width / r2Sum <= 0.105f)
            assertTrue("$design Row 2 must keep letters between Shift and Del", r2.any { it.isLetterKey })
            val dIdx = r2.indexOfFirst { it.code == KeyCode.FORWARD_DELETE }
            val bIdx = r2.indexOfFirst { it.code == KeyCode.DELETE }
            assertTrue("$design Del immediately left of ⌫ on Row 2", dIdx >= 0 && bIdx == dIdx + 1)
            assertEquals("$design equal-width Del and ⌫", r2[dIdx].width, r2[bIdx].width, 1e-4f)
            val r3 = rows[3]
            val leftI = r3.indexOfFirst { it.code == KeyCode.LEFT }
            assertTrue("$design Row 3 must place ← → contiguously like C9", leftI >= 0 && r3.getOrNull(leftI + 1)?.code == KeyCode.RIGHT)
            val qI = r3.indexOfFirst { it.label == "?" }
            val dotI = r3.indexOfFirst { it.label == "." }
            assertTrue("$design ? must sit immediately left of . on Row 3", qI >= 0 && dotI == qI + 1)
        }

        // Arrow keys never slide-retarget onto Enter or Delete
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.RIGHT, KeyCode.RIGHT, KeyCode.ENTER),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(KeyCode.UP, KeyCode.UP, KeyCode.DELETE),
        )
    }
}
