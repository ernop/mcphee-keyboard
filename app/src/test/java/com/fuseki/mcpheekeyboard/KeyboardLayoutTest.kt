package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardLayoutTest {

    @Test
    fun onlyLetterKeysCountTowardStartingASwipeInTheMiddleOfATappedWord() {
        val row = KeyboardLayout.QWERTY.getRows(qwertyDesign = PrefsStore.QwertyDesign.COMPACT_14_LOCAL).first()
        fun key(code: Int) = row.single { it.code == code }
        val rb = key('r'.code)
        val m = key('m'.code)
        val left = key(KeyCode.LEFT)
        val right = key(KeyCode.RIGHT)

        // A tap wandering over the interior arrows reaches only one letter key.
        val wander = KeyboardHitTester.LetterKeyVisits(rb)
        listOf(left, right, rb, left).forEach(wander::visit)
        assertEquals(1, wander.count)
        assertFalse(
            "rb → ← → → → rb must stay a tap",
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 0.40f,
                totalGridDist = 2.40f,
                inActiveTapWord = true,
                distinctKeysVisited = wander.count,
                durationMs = 180L,
            ),
        )

        // A glide over the same arrows from rb to m and back still counts both letters each time.
        val glide = KeyboardHitTester.LetterKeyVisits(rb)
        listOf(left, right, m, right, left, rb).forEach(glide::visit)
        assertEquals(3, glide.count)
        assertTrue(
            KeyboardHitTester.shouldStartSwipe(
                leftStartKey = true,
                netGridDist = 0.40f,
                totalGridDist = 2.40f,
                inActiveTapWord = true,
                distinctKeysVisited = glide.count,
                durationMs = 180L,
            ),
        )
    }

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
            val expected = when (mainLayout) {
                KeyboardLayout.QWERTY -> 4.55f
                KeyboardLayout.SYMBOLS_1 -> 1.9f
                else -> 4.5f
            }
            assertEquals("${mainLayout.name} spacebar width", expected, spaceKey.width, 1e-4f)
        }
        assertEquals("QWERTY bottom row should have 6 spacious keys", 6, qwerty.last().size)
        val flatNumber = KeyboardLayout.NUMBER.getRows(false).flatten().filter { !it.isSpacer }
        assertTrue("NUMBER layout should include FORWARD_DELETE", flatNumber.any { it.code == KeyCode.FORWARD_DELETE })

        for (layout in KeyboardLayout.entries) {
            val flat = layout.getRows(false).flatten()
            assertTrue("${layout.name} should not have keyboard switcher icon", flat.none { it.label == "\u2328" })
        }

        // Every field can be left by its action and corrected, whichever board it brings up.
        val fieldBoards = PrefsStore.QwertyDesign.entries.map { it.id to KeyboardLayout.QWERTY.getRows(false, it) } +
            (KeyboardLayout.entries - KeyboardLayout.QWERTY).map { it.name to it.getRows(false) }
        for ((name, rows) in fieldBoards) {
            assertEquals("$name Enter", 1, rows.flatten().count { it.code == KeyCode.ENTER })
            assertEquals("$name Backspace", 1, rows.flatten().count { it.code == KeyCode.DELETE })
        }
        fun placeOf(layout: KeyboardLayout, code: Int) = layout.getRows(false).withIndex()
            .firstNotNullOf { (r, row) -> row.indexOfFirst { it.code == code }.takeIf { it >= 0 }?.let { r to it } }
        for (code in listOf(KeyCode.ENTER, KeyCode.DELETE, '0'.code, '5'.code)) {
            assertEquals("the pads have it in one place", placeOf(KeyboardLayout.NUMBER, code), placeOf(KeyboardLayout.PHONE, code))
        }

        for (includeNum in listOf(false, true)) {
            for (row in KeyboardLayout.QWERTY.getRows(includeNum)) {
                val sum = row.sumOf { it.width.toDouble() }
                assertEquals("QWERTY (num=$includeNum) row width should sum to 10.0", 10.0, sum, 1e-4)
            }
        }
        val sym1Rows = KeyboardLayout.SYMBOLS_1.getRows(false)
        assertEquals(4, sym1Rows.size)
        for ((idx, row) in sym1Rows.withIndex()) {
            assertEquals("SYMBOLS_1 row $idx width sum", 10.0, row.sumOf { it.width.toDouble() }, 1e-4)
        }
        // Verify vertical computer numpad block: 7-8-9 / 4-5-6 / 1-2-3 / 0-. aligned in columns
        assertEquals(listOf("7", "8", "9"), sym1Rows[0].filter { it.label in "0".."9" }.map { it.label })
        assertEquals(listOf("4", "5", "6"), sym1Rows[1].filter { it.label in "0".."9" }.map { it.label })
        assertEquals(listOf("1", "2", "3"), sym1Rows[2].filter { it.label in "0".."9" }.map { it.label })
        assertEquals(listOf("0"), sym1Rows[3].filter { it.label in "0".."9" }.map { it.label })
        for (digit in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9")) {
            val key = sym1Rows.flatten().first { it.label == digit }
            assertTrue("Numpad digit $digit should be large (>= 1.4f)", key.width >= 1.4f)
        }
        val zeroKey = sym1Rows[3].first { it.label == "0" }
        assertTrue("Numpad 0 should be double-wide (>= 2.8f)", zeroKey.width >= 2.8f)
        // Verify core punctuation & full symbol coverage across SYMBOLS_1 + SYMBOLS_2
        val sym1Labels = sym1Rows.flatten().map { it.label }.toSet()
        for (ch in listOf("@", "#", "$", "-", "(", ")", ":", "/", "\"", "'", "!", "?", ",", ".")) {
            assertTrue("SYMBOLS_1 missing punctuation $ch", ch in sym1Labels)
        }
        val allSymLabels = sym1Labels + KeyboardLayout.SYMBOLS_2.getRows(false).flatten().map { it.label }
        for (ch in listOf("+", "*", ";", "%", "&", "=", "_", "<", ">", "\\", "|", "~", "`", "^", "{", "}", "[", "]")) {
            assertTrue("Symbols pages missing $ch", ch in allSymLabels)
        }

        val sym2Rows = KeyboardLayout.SYMBOLS_2.getRows(false)
        assertEquals(10.0, sym2Rows[0].sumOf { it.width.toDouble() }, 1e-4)
        assertEquals(9.0, sym2Rows[1].sumOf { it.width.toDouble() }, 1e-4)
        assertEquals(10.0, sym2Rows[2].sumOf { it.width.toDouble() }, 1e-4)
        assertEquals(10.0, sym2Rows[3].sumOf { it.width.toDouble() }, 1e-4)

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
                PrefsStore.QwertyDesign.QWERTY_NAV,
                PrefsStore.QwertyDesign.ERGO_PERSONAL,
                -> 5
                else -> 4
            }
            val expectedRowWeight = when (design) {
                PrefsStore.QwertyDesign.MERGE_03_JK -> 9.0
                PrefsStore.QwertyDesign.MERGE_08_NAV,
                PrefsStore.QwertyDesign.MERGE_10,
                -> 8.0
                PrefsStore.QwertyDesign.MERGE_06,
                PrefsStore.QwertyDesign.MERGE_13,
                -> 7.0
                PrefsStore.QwertyDesign.COMPACT_16,
                PrefsStore.QwertyDesign.ULTRA_17,
                PrefsStore.QwertyDesign.ULTRA_18,
                -> 5.0
                PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
                PrefsStore.QwertyDesign.COMPACT_15_ARC,
                PrefsStore.QwertyDesign.COMPACT_16_ARC,
                PrefsStore.QwertyDesign.COMPACT_14_VOWEL,
                PrefsStore.QwertyDesign.COMPACT_16_LOCAL,
                PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
                PrefsStore.QwertyDesign.COMPACT_14_LOCAL,
                PrefsStore.QwertyDesign.COMPACT_16_RAISED,
                PrefsStore.QwertyDesign.COMPACT_15_VOWEL,
                -> 100.0
                PrefsStore.QwertyDesign.ERGO_PERSONAL -> 8.4
                else -> 10.0
            }
            for (includeNum in listOf(false, true)) {
                val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = includeNum, qwertyDesign = design)
                val expectedRowCount = expectedBaseRowCount + if (includeNum) 1 else 0
                assertEquals("${design.id} (num=$includeNum) row count", expectedRowCount, rows.size)
                for ((rIdx, row) in rows.withIndex()) {
                    val sum = row.sumOf { it.width.toDouble() }
                    val isNumRow = includeNum && ((design == PrefsStore.QwertyDesign.QWERTY_NAV && rIdx == 1) ||
                        (design != PrefsStore.QwertyDesign.QWERTY_NAV && rIdx == 0))
                    val expectedSum = if (isNumRow) 10.0 else expectedRowWeight
                    assertEquals("${design.id} (num=$includeNum) row $rIdx weight sum", expectedSum, sum, 1e-3)
                }
                val flat = rows.flatten().filter { !it.isSpacer }
                val letters = flat.flatMap { it.representedLetters().toList() }.toSet()
                assertEquals("${design.id} missing alphabet letters", alphabet, letters)
                assertTrue("${design.id} needs Shift", flat.any { it.code == KeyCode.SHIFT })
                assertTrue("${design.id} needs Backspace", flat.any { it.code == KeyCode.DELETE })
                assertTrue("${design.id} needs Del", flat.any { it.code == KeyCode.FORWARD_DELETE })
                assertTrue("${design.id} needs Space", flat.any { it.code == KeyCode.SPACE })
                assertTrue("${design.id} needs Enter", flat.any { it.code == KeyCode.ENTER })

                if (design.hasTopLevelNav) {
                    for (arrow in listOf(KeyCode.LEFT, KeyCode.RIGHT, KeyCode.UP, KeyCode.DOWN)) {
                        assertTrue("${design.id} must expose $arrow top-level", flat.any { it.code == arrow })
                    }
                    if (!design.isCombinableSeries) {
                        val shiftKey = flat.first { it.code == KeyCode.SHIFT }
                        assertTrue("${design.id} Shift should be <= 1.0u, got ${shiftKey.width}", shiftKey.width <= 1.0f + 1e-4f)
                    }
                }
            }

            // KeyGeometry must produce finite coordinates for all 26 letters
            val geom = KeyboardLayout.computeKeyGeometry(design)
            for (i in 0 until 26) {
                assertTrue("${design.id} keyX[$i] finite", geom.keyX(i).isFinite())
                assertTrue("${design.id} keyY[$i] finite", geom.keyY(i).isFinite())
            }
        }

        // QN exposes direct top-level word-nav and Home/End
        val a2Flat = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.QWERTY_NAV).flatten()
        assertTrue(a2Flat.any { it.code == KeyCode.WORD_LEFT })
        assertTrue(a2Flat.any { it.code == KeyCode.WORD_RIGHT })
        assertTrue(a2Flat.any { it.code == KeyCode.HOME })
        assertTrue(a2Flat.any { it.code == KeyCode.END })

        // No middle-dot separators remain on any merged key label across any layout design.
        for (design in PrefsStore.QwertyDesign.entries) {
            val flat = KeyboardLayout.QWERTY.getRows(false, design).flatten()
            for (k in flat) {
                assertFalse(
                    "$design key '${k.label}' must not contain middle-dot separator",
                    '\u00b7' in k.label,
                )
            }
            // Compact/merged boards with `?` showing `!` corner hint must not duplicate `!` on `.`.
            val qKey = flat.firstOrNull { it.label == "?" }
            val dotKey = flat.firstOrNull { it.label == "." }
            if (qKey != null && qKey.longPressChars.startsWith("!") && dotKey != null) {
                assertFalse(
                    "$design '.' must not duplicate '!' hint already shown on '?'",
                    dotKey.longPressChars.startsWith("!"),
                )
            }
        }

        // C8N, C10, C13 uniform Lab invariants
        val c8nRows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.MERGE_08_NAV)
        assertEquals("qzx", c8nRows[0][0].mergedChars)
        assertEquals("we", c8nRows[0][1].mergedChars)
        assertEquals("a", c8nRows[1][0].label)
        assertEquals("ij", c8nRows[1][5].mergedChars)
        assertEquals("l", c8nRows[2][5].label)
        assertTrue("C8N Row 1 must be 8 equal 1.0u keys", c8nRows[1].size == 8 && c8nRows[1].all { kotlin.math.abs(it.width - 1.0f) < 1e-4f })
        assertEquals("C8N Row 2 has 8 keys with compact 10% Shift", 8, c8nRows[2].size)
        assertEquals(0.80f, c8nRows[2][0].width, 1e-4f)

        val expectedLetterKeyCounts = mapOf(
            PrefsStore.QwertyDesign.MERGE_08_NAV to 18,
            PrefsStore.QwertyDesign.MERGE_10 to 16,
            PrefsStore.QwertyDesign.MERGE_13 to 13,
        )
        for ((design, expectedCount) in expectedLetterKeyCounts) {
            val rows = KeyboardLayout.QWERTY.getRows(false, design)
            val flat = rows.flatten()
            assertEquals("$design letter key count", expectedCount, flat.count { it.isLetterKey })
            assertEquals("$design must preserve 3 letter rows", 3, rows.count { r -> r.any { it.isLetterKey } })
            val vowelKeys = listOf('a', 'e', 'i', 'o', 'u').map { v -> flat.indexOfFirst { v in it.representedLetters() } }
            assertEquals("$design must keep all 5 vowels on 5 distinct keys", 5, vowelKeys.toSet().size)
            val r0 = rows[0]
            assertEquals("$design Row 0 must end with ⌫", KeyCode.DELETE, r0.last().code)
            val r1 = rows[1]
            assertTrue("$design Row 1 must start with a", 'a' in r1.first().representedLetters())
            assertTrue("$design Row 1 must hold i·j", r1.any { 'i' in it.representedLetters() && 'j' in it.representedLetters() })
            assertTrue("$design Row 1 must end with ? then Del", r1[r1.lastIndex - 1].label == "?" && r1.last().code == KeyCode.FORWARD_DELETE)
            val r1W = r1.first().width
            assertTrue("$design Row 1 keys must have equal width", r1.all { kotlin.math.abs(it.width - r1W) < 1e-3f })
            val r2 = rows[2]
            val r2Sum = r2.sumOf { it.width.toDouble() }
            assertEquals("$design Row 2 must start with compact 10% Shift", KeyCode.SHIFT, r2.first().code)
            assertEquals("$design Row 2 Shift must be 10% of row", 0.10, r2.first().width / r2Sum, 1e-3)
            val r3 = rows[3]
            assertEquals("$design Row 3 must be 7-key ?123 ◀W W▶ Space ← → ↵", 7, r3.size)
        }

        // C16, C17, C18 uniform giant-key invariants
        val ultraC9Specs = listOf(
            Triple(PrefsStore.QwertyDesign.COMPACT_16, 10, 4),
            Triple(PrefsStore.QwertyDesign.ULTRA_17, 9, 4),
            Triple(PrefsStore.QwertyDesign.ULTRA_18, 8, 5),
        )
        for ((design, expectedCount, maxAllowedPerKey) in ultraC9Specs) {
            val rows = KeyboardLayout.QWERTY.getRows(false, design)
            val flat = rows.flatten()
            assertEquals("$design letter key count", expectedCount, flat.count { it.isLetterKey })
            assertEquals("$design must preserve 3 letter rows", 3, rows.count { r -> r.any { it.isLetterKey } })
            val maxPerKey = flat.maxOf { it.representedLetters().length }
            assertTrue("$design max letters/key should be <= $maxAllowedPerKey, got $maxPerKey", maxPerKey <= maxAllowedPerKey)
            val vowelKeys = listOf('a', 'e', 'i', 'o', 'u').map { v -> flat.indexOfFirst { v in it.representedLetters() } }
            assertEquals("$design must keep all 5 vowels on 5 distinct keys", 5, vowelKeys.toSet().size)
            for (rIdx in 0..1) {
                val w0 = rows[rIdx].first().width
                assertTrue("$design Row $rIdx keys must have equal width", rows[rIdx].all { kotlin.math.abs(it.width - w0) < 1e-3f })
            }
            assertEquals("$design Row 0 must end with ⌫", KeyCode.DELETE, rows[0].last().code)
            assertTrue("$design Row 1 must end with ? then Del", rows[1][rows[1].lastIndex - 1].label == "?" && rows[1].last().code == KeyCode.FORWARD_DELETE)
        }

        // C16A Astra invariants
        val astraRows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        assertEquals(4, astraRows.size)
        assertEquals(10, astraRows.flatten().count { it.isLetterKey })
        assertEquals(18.0f, astraRows[0].last().width, 1e-4f)
        assertEquals(13.0f, astraRows[1][4].width, 1e-4f)
        assertEquals(14.0f, astraRows[1].last().width, 1e-4f)
        assertEquals(KeyCode.WORD_LEFT, astraRows[2][0].code)
        assertEquals(KeyCode.WORD_RIGHT, astraRows[2][1].code)
        assertEquals(6, astraRows[3].size)
        assertEquals(KeyCode.SHIFT, astraRows[3][1].code)
        assertEquals(10.0f, astraRows[3][1].width, 1e-4f)
        assertEquals(KeyCode.LEFT, astraRows[3][3].code)
        assertEquals(KeyCode.RIGHT, astraRows[3][4].code)
        assertEquals(listOf(15.0f, 10.0f, 43.0f, 10.0f, 10.0f, 12.0f), astraRows[3].map { it.width })

        // C14V (Vowel Split) invariants
        assertEquals(12, KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_14_VOWEL).flatten().count { it.isLetterKey })
        assertTrue(
            "C14V max letters per key must be <= 3",
            KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_14_VOWEL).flatten()
                .filter { it.isLetterKey }.all { it.representedLetters().length <= 3 },
        )

        // Five compact refinements (C16X, C15R, C14Q, C16H, C15V)
        for (refined in listOf(
            PrefsStore.QwertyDesign.COMPACT_16_LOCAL,
            PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            PrefsStore.QwertyDesign.COMPACT_14_LOCAL,
            PrefsStore.QwertyDesign.COMPACT_16_RAISED,
            PrefsStore.QwertyDesign.COMPACT_15_VOWEL,
        )) {
            val rows = KeyboardLayout.QWERTY.getRows(false, refined)
            assertEquals(4, rows.size)
            val flat = rows.flatten()
            assertTrue("$refined Shift <= 9%", flat.first { it.code == KeyCode.SHIFT }.width <= 9f)
            assertTrue("$refined Backspace >= 15%", flat.first { it.code == KeyCode.DELETE }.width >= 15f)
            assertTrue("$refined Del >= 12%", flat.first { it.code == KeyCode.FORWARD_DELETE }.width >= 12f)
            assertTrue("$refined Space >= 46%", flat.first { it.code == KeyCode.SPACE }.width >= 46f)
        }
        assertTrue(
            "C16H must raise Space onto R2",
            KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_RAISED)[2].any { it.code == KeyCode.SPACE },
        )
        assertEquals(0, KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_15_VOWEL)[0].count { it.isLetterKey })
        for (singleLineDesign in listOf(PrefsStore.QwertyDesign.COMPACT_14_LOCAL, PrefsStore.QwertyDesign.COMPACT_15_VOWEL)) {
            assertTrue(
                "$singleLineDesign max letters per key must be <= 3",
                KeyboardLayout.QWERTY.getRows(false, singleLineDesign).flatten()
                    .filter { it.isLetterKey }.all { it.representedLetters().length <= 3 },
            )
        }
        assertTrue(
            "C15R must dedicate a single-letter 'r' key",
            KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R).flatten()
                .any { it.label == "r" && it.representedLetters() == "r" },
        )

        // Authoritative touch-interval rect placement: seams match exact interval fractions, outer edges keep full gap.
        val r3Rects = KeyboardHitTester.computeRowKeyRects(
            widths = floatArrayOf(15f, 15f, 40f, 15f, 15f),
            isSpacers = booleanArrayOf(false, false, false, false, false),
            totalWidth = 448f,
            rowTop = 200f,
            rowHeight = 74f,
            gapPx = 3f,
        )
        assertEquals(5, r3Rects.size)
        assertEquals(3f, r3Rects[0].left, 1e-4f)
        assertEquals(445f, r3Rects[4].right, 1e-4f)
        // Shared seam between ?123 and ← is exact 15% of 448 = 67.2dp, and Space spans exact 30%..70% (134.4..313.6).
        assertEquals(67.2f, (r3Rects[0].right + r3Rects[1].left) * 0.5f, 1e-4f)
        assertEquals(134.4f, (r3Rects[1].right + r3Rects[2].left) * 0.5f, 1e-4f)
        assertEquals(313.6f, (r3Rects[2].right + r3Rects[3].left) * 0.5f, 1e-4f)
        assertEquals(3f, r3Rects[2].left - r3Rects[1].right, 1e-4f)

        // Backspace swipe-left threshold stays sensible on 10-col QWERTY and caps cleanly on wide superkey boards.
        val classicThr = KeyboardHitTester.resolveBackspaceWordDeleteThresholdPx(unitWidthPx = 44.8f * 2.25f, density = 2.25f)
        val c16Thr = KeyboardHitTester.resolveBackspaceWordDeleteThresholdPx(unitWidthPx = 90f * 2.25f, density = 2.25f)
        assertEquals(44.8f * 2.25f * 1.15f, classicThr, 1e-2f)
        assertEquals(62f * 2.25f, c16Thr, 1e-2f)

        // Letters and commas never slide-retarget onto adjacent word-jump / nav keys.
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget('n'.code, 'n'.code, KeyCode.WORD_LEFT),
        )
        assertEquals(
            KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT,
            KeyboardHitTester.resolveMoveRetarget(','.code, ','.code, KeyCode.WORD_RIGHT),
        )

        // Flick actions are explicitly declared via flickActionCode on A1/A3 arrows, never only via flickHint.
        val a1Arrows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.QWERTY_INVERTED)
            .flatten().filter { it.code in KeyCode.ARROWS }
        assertTrue("A1 arrows must declare explicit flickActionCode", a1Arrows.all { it.flickActionCode != 0 })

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

    @Test
    fun mergedKeysExposeOnlyKeycapLettersInVisualOrderWithSmartUnderThumbDefault() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val mergedKeys = KeyboardLayout.QWERTY.getRows(false, design).flatten().filter { it.mergedChars.length >= 2 }
            for (k in mergedKeys) {
                assertEquals(
                    "$design ${k.label}: merged keys must not carry redundant/extra longPressChars",
                    "",
                    k.longPressChars,
                )
                val opts = k.effectiveLongPressChars()
                assertEquals(
                    "$design ${k.label}: long-press options must match keycap letters in exact visual order",
                    k.mergedChars.lowercase(),
                    opts,
                )
                val defIdx = k.defaultLongPressIndex()
                assertTrue("$design ${k.label}: defaultLongPressIndex in bounds", defIdx in opts.indices)
                assertNotEquals(
                    "$design ${k.label}: merged default long-press should target a non-primary letter",
                    k.primaryLetter,
                    opts[defIdx],
                )
            }
        }

        // Verify concrete C9 & C10-C15 thoughtful defaults (highest-freq non-primary letter in visual order)
        val c9ByMerged = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.MERGE_08_NAV)
            .flatten().filter { it.mergedChars.length >= 2 }.associateBy { it.mergedChars }
        assertEquals("we", c9ByMerged.getValue("we").effectiveLongPressChars())
        assertEquals('w', c9ByMerged.getValue("we").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("gv", c9ByMerged.getValue("gv").effectiveLongPressChars())
        assertEquals('v', c9ByMerged.getValue("gv").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("ij", c9ByMerged.getValue("ij").effectiveLongPressChars())
        assertEquals('j', c9ByMerged.getValue("ij").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("ok", c9ByMerged.getValue("ok").effectiveLongPressChars())
        assertEquals('k', c9ByMerged.getValue("ok").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("yuh", c9ByMerged.getValue("yuh").effectiveLongPressChars())
        assertEquals('u', c9ByMerged.getValue("yuh").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("qzx", c9ByMerged.getValue("qzx").effectiveLongPressChars())

        val c10ByMerged = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.MERGE_10)
            .flatten().filter { it.mergedChars.length >= 2 }.associateBy { it.mergedChars }
        assertEquals("ijgv", c10ByMerged.getValue("ijgv").effectiveLongPressChars())
        assertEquals('g', c10ByMerged.getValue("ijgv").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })
        assertEquals("ml", c10ByMerged.getValue("ml").effectiveLongPressChars())
        assertEquals('m', c10ByMerged.getValue("ml").let { it.effectiveLongPressChars()[it.defaultLongPressIndex()] })

        // Alphabetical-within-key ordering keeps keycap and long-press options strictly 1:1.
        assertEquals("qxz", c9ByMerged.getValue("qzx").orderedMergedChars(alphabetical = true))
        assertEquals("huy", c9ByMerged.getValue("yuh").orderedMergedChars(alphabetical = true))
        assertEquals("huy", c9ByMerged.getValue("yuh").effectiveLongPressChars(alphabetical = true))
        assertEquals('u', c9ByMerged.getValue("yuh").let { it.effectiveLongPressChars(true)[it.defaultLongPressIndex(true)] })
        assertEquals("gijv", c10ByMerged.getValue("ijgv").orderedMergedChars(alphabetical = true))
        assertEquals("gijv", c10ByMerged.getValue("ijgv").effectiveLongPressChars(alphabetical = true))
        assertEquals('g', c10ByMerged.getValue("ijgv").let { it.effectiveLongPressChars(true)[it.defaultLongPressIndex(true)] })
        assertEquals("lm", c10ByMerged.getValue("ml").orderedMergedChars(alphabetical = true))
        assertEquals('m', c10ByMerged.getValue("ml").let { it.effectiveLongPressChars(true)[it.defaultLongPressIndex(true)] })
    }

    @Test
    fun uniformBoardLetterSizingAndDotFreeFormatting() {
        val base = 24f
        val small = 15.5f
        val tallH = 57.8f

        // Dot-free formatting: 1-3 chars stay on one line, 4-6 chars split cleanly across two stacked lines.
        assertEquals("WE" to null, KeyboardHitTester.formatMergedKeyLines("we", uppercase = true))
        assertEquals("yuh" to null, KeyboardHitTester.formatMergedKeyLines("yuh", uppercase = false))
        assertEquals("QW" to "ER", KeyboardHitTester.formatMergedKeyLines("qwer", uppercase = true))
        assertEquals("ZXA" to "CS", KeyboardHitTester.formatMergedKeyLines("zxacs", uppercase = true))
        assertEquals("DIJ" to "GFN", KeyboardHitTester.formatMergedKeyLines("dijgfn", uppercase = true))
        assertEquals("ADF" to "GIJ", KeyboardHitTester.formatMergedKeyLines("adfgij", uppercase = true))

        // Uniform board-level letter ceiling: 10-col CLASSIC stays moderate, wide 1-line boards scale boldly,
        // and 2-line boards lock to a single clean height ceiling shared by every letter key.
        val classicCeiling = KeyboardHitTester.resolveBoardLetterCeilingPx(39.3f, tallH, base, hasTwoLineKeys = false)
        val c14OneLineCeiling = KeyboardHitTester.resolveBoardLetterCeilingPx(66f, tallH, base, hasTwoLineKeys = false)
        val c16TwoLineCeiling = KeyboardHitTester.resolveBoardLetterCeilingPx(66f, tallH, base, hasTwoLineKeys = true)
        val compactTwoLineCeiling = KeyboardHitTester.resolveBoardLetterCeilingPx(66f, 46f, base, hasTwoLineKeys = true)

        assertTrue("10-col ceiling should stay ~25-26dp, got $classicCeiling", classicCeiling in 24f..26.5f)
        assertTrue("Wide 1-line board ceiling should scale to ~32dp, got $c14OneLineCeiling", c14OneLineCeiling in 31f..33.5f)
        assertTrue("2-line uniform ceiling should sit at ~41% height (~23.7dp), got $c16TwoLineCeiling", c16TwoLineCeiling in 22.5f..25f)
        assertTrue("COMPACT 2-line ceiling scales down proportionally", compactTwoLineCeiling < c16TwoLineCeiling && compactTwoLineCeiling >= 18f)

        // Special keys (Del, ?123, ◀W, ←) resolve legible sizes without exceeding key height.
        val arrowSz = KeyboardHitTester.resolveSpecialKeyTextSizePx(tallH, small, labelLength = 1)
        val wordJumpSz = KeyboardHitTester.resolveSpecialKeyTextSizePx(tallH, small, labelLength = 2)
        val symSz = KeyboardHitTester.resolveSpecialKeyTextSizePx(tallH, small, labelLength = 4)
        assertTrue("Single arrow symbol >= 23dp, got $arrowSz", arrowSz >= 23f)
        assertTrue("2-char ◀W / Del >= 16.5dp, got $wordJumpSz", wordJumpSz >= 16.5f)
        assertTrue("4-char ?123 >= 15.5dp, got $symSz", symSz >= 15.5f)

        // Visual recognition options: vowel/rare classification, Gestalt-safe spread centers, and 2-line offset.
        for (v in listOf('a', 'e', 'i', 'o', 'u', 'A', 'E')) {
            assertEquals(KeyboardHitTester.LetterVisualRole.VOWEL, KeyboardHitTester.classifyLetterVisualRole(v))
        }
        for (r in listOf('q', 'z', 'x', 'j', 'v', 'k', 'Q', 'Z')) {
            assertEquals(KeyboardHitTester.LetterVisualRole.RARE, KeyboardHitTester.classifyLetterVisualRole(r))
        }
        for (n in listOf('t', 'n', 's', 'r', 'd', 'l', 'm')) {
            assertEquals(KeyboardHitTester.LetterVisualRole.NORMAL, KeyboardHitTester.classifyLetterVisualRole(n))
        }

        val spread2 = KeyboardHitTester.resolveSpreadCharCentersX(keyCenterX = 50f, keyWidthPx = 80f, charCount = 2, textSizePx = 24f)
        assertEquals(2, spread2.size)
        val intraStep2 = spread2[1] - spread2[0]
        val edgeMargin2 = spread2[0] - (50f - 40f)
        assertTrue("2-char spread must keep border-to-border gap > intra-key step", edgeMargin2 * 2f > intraStep2)

        val spread3 = KeyboardHitTester.resolveSpreadCharCentersX(keyCenterX = 50f, keyWidthPx = 80f, charCount = 3, textSizePx = 24f)
        assertEquals(3, spread3.size)
        assertEquals(50f, spread3[1], 1e-4f)
        val intraStep3 = spread3[1] - spread3[0]
        val edgeMargin3 = spread3[0] - (50f - 40f)
        assertTrue("3-char spread must keep border-to-border gap > intra-key step", edgeMargin3 * 2f > intraStep3)

        val paddleSpread = KeyboardHitTester.resolveSpreadCharCentersX(keyCenterX = 100f, keyWidthPx = 200f, charCount = 2, textSizePx = 24f)
        assertTrue("Wide paddle spread caps step cleanly", (paddleSpread[1] - paddleSpread[0]) <= 24f * 1.49f)

        val compactOff = KeyboardHitTester.resolveTwoLineHalfOffsetPx(tallH, 23.7f, spread = false)
        val spreadOff = KeyboardHitTester.resolveTwoLineHalfOffsetPx(tallH, 23.7f, spread = true)
        assertTrue("Spread 2-line vertical offset exceeds compact without clipping", spreadOff > compactOff && spreadOff <= tallH * 0.25f)
    }
}
