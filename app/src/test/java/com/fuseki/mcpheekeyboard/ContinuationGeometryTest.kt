package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.ContinuationAdvice
import com.fuseki.mcpheekeyboard.ui.ContinuationGeometry
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuationGeometryTest {

    private fun buildC16A(widthPx: Float = 1080f, density: Float = 2.75f): Pair<List<List<com.fuseki.mcpheekeyboard.ui.KeyDef>>, List<List<com.fuseki.mcpheekeyboard.ui.KeyHitBox>>> {
        val rows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        val heights = rows.indices.map { 148f * KeyboardLayout.rowHeightScale(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, rows[it], it == rows.lastIndex) }
        val boxes = KeyboardHitTester.paintRows(rows, heights, widthPx, gapX = 4f * density, lastRowGapX = 3f * density, gapY = 6f * density)
        return rows to boxes
    }

    @Test
    fun anchorsDonorCoresAndSpecialKeysAreStrictlyImmutableAcrossModes() {
        val density = 2.75f
        val (rows, boxes) = buildC16A(1080f, density)
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        var allMask = 0
        for (c in 'a'..'z') allMask = allMask or (1 shl geom.keyIndexOf(c))
        // Exact-live: 't' and 'e' ('qwer' key); protected adds 's'; all other letter keys unprotected dead.
        val exactMask = (1 shl geom.keyIndexOf('t')) or (1 shl geom.keyIndexOf('e'))
        val possibleMask = exactMask or (1 shl geom.keyIndexOf('s'))
        val advice = ContinuationAdvice(
            exactLongerCount = 2,
            exactKeys = exactMask,
            possibleKeys = possibleMask,
            allLetterKeys = allMask,
        )

        // OFF returns null
        assertNull(
            ContinuationGeometry.build(rows, boxes, geom, advice, PrefsStore.ContinuationCueMode.OFF, density, 11f, 16.5f, allowExpansion = true),
        )

        // FADE never transfers any hit
        val fade = ContinuationGeometry.build(rows, boxes, geom, advice, PrefsStore.ContinuationCueMode.FADE, density, 11f, 16.5f, allowExpansion = true)
        assertNotNull(fade)
        assertTrue(fade!!.transferStrips.isEmpty())
        assertTrue(fade.deadCount > 0)

        // FADE_AND_EXPAND transfers strictly from dead donor edges outside centered protected cores
        val exp = ContinuationGeometry.build(rows, boxes, geom, advice, PrefsStore.ContinuationCueMode.FADE_AND_EXPAND, density, 11f, 16.5f, allowExpansion = true)
        assertNotNull(exp)
        assertTrue("expected shared-edge transfer strips on wide C16A keys", exp!!.transferStrips.isNotEmpty())

        for (r in rows.indices) {
            for (c in rows[r].indices) {
                val kd = rows[r][c]
                val hb = boxes[r][c]
                if (hb.isSpacer) continue
                val pos = r to c
                val cx = (hb.left + hb.right) * 0.5f
                val cy = (hb.top + hb.bottom) * 0.5f

                // 1. Original anchor ALWAYS stays with original owner
                val anchorHit = exp.resolveHit(cx, cy, pos)
                assertEquals("anchor moved for ${kd.label}", pos, anchorHit.owner)
                assertFalse(anchorHit.transferred)

                if (!kd.isLetterKey) {
                    // 2. Non-letter special keys are completely untouched
                    assertNull(exp.keyStates[pos])
                    assertNull(exp.visualBoxes[pos])
                    for ((px, py) in listOf(hb.left + 1f to cy, hb.right - 1f to cy, cx to hb.top + 1f, cx to hb.bottom - 1f)) {
                        val hit = exp.resolveHit(px, py, pos)
                        assertEquals(pos, hit.owner)
                        assertFalse(hit.transferred)
                    }
                    continue
                }

                val st = exp.keyStates[pos]
                val vb = exp.visualBoxes[pos]!!
                if (st == ContinuationGeometry.KeyVisualState.EXACT_LIVE) {
                    // 3. Exact-live visual box strictly contains its entire pre-advice base box
                    assertTrue(vb.left <= hb.left + 1e-4f)
                    assertTrue(vb.top <= hb.top + 1e-4f)
                    assertTrue(vb.right >= hb.right - 1e-4f)
                    assertTrue(vb.bottom >= hb.bottom - 1e-4f)
                } else if (st == ContinuationGeometry.KeyVisualState.DEAD_UNPROTECTED) {
                    // 4. Donor core (at least min(dim, max(80%, 48dp))) is 100% protected from hit transfer
                    val core = exp.donorCoreBoxes[pos]!!
                    val w = hb.right - hb.left
                    val h = hb.bottom - hb.top
                    assertTrue(core.width >= minOf(w, maxOf(w * 0.80f, 48f * density)) - 0.5f)
                    assertTrue(core.height >= minOf(h, maxOf(h * 0.80f, 48f * density)) - 0.5f)
                    val coreSamples = listOf(
                        core.centerX to core.centerY,
                        core.left + 0.5f to core.top + 0.5f,
                        core.right - 0.5f to core.bottom - 0.5f,
                    )
                    for ((px, py) in coreSamples) {
                        val hit = exp.resolveHit(px, py, pos)
                        assertEquals("core point stolen on ${kd.label}", pos, hit.owner)
                        assertFalse(hit.transferred)
                    }
                    // 5. All 4 corner squares of donor stay with donor (never diagonal / corner theft)
                    for ((px, py) in listOf(
                        hb.left + 0.5f to hb.top + 0.5f,
                        hb.right - 0.5f to hb.top + 0.5f,
                        hb.left + 0.5f to hb.bottom - 0.5f,
                        hb.right - 0.5f to hb.bottom - 0.5f,
                    )) {
                        val hit = exp.resolveHit(px, py, pos)
                        assertEquals("corner stolen on ${kd.label}", pos, hit.owner)
                        assertFalse(hit.transferred)
                    }
                }
            }
        }

        // 6. Verify actual transfer occurs cleanly inside a strip
        val strip = exp.transferStrips.first()
        val hit = exp.resolveHit(strip.box.centerX, strip.box.centerY, strip.donor)
        assertEquals(strip.winner, hit.owner)
        assertTrue(hit.transferred)
        assertEquals(strip.donor, hit.originalOwner)
    }

    @Test
    fun narrowClassicKeysBelow48dpAllowZeroHorizontalTransferAndNullWhenNeutral() {
        val density = 3.0f // 48dp = 144px; 10-col QWERTY on 1080px has ~96px wide keys (< 144px!)
        val rows = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val heights = rows.indices.map { 140f } // height also < 144px
        val boxes = KeyboardHitTester.paintRows(rows, heights, 1080f, gapX = 12f, lastRowGapX = 9f, gapY = 18f)
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        var allMask = 0
        for (c in 'a'..'z') allMask = allMask or (1 shl geom.keyIndexOf(c))
        val advice = ContinuationAdvice(1, 1 shl geom.keyIndexOf('e'), 1 shl geom.keyIndexOf('e'), allMask)
        val snap = ContinuationGeometry.build(rows, boxes, geom, advice, PrefsStore.ContinuationCueMode.FADE_AND_EXPAND, density, 12f, 18f, allowExpansion = true)
        assertNotNull(snap)
        assertTrue("keys smaller than 48dp must yield zero transfer strips", snap!!.transferStrips.isEmpty())

        // Exact subset with all keys 1-edit-protected still highlights exact keys in green (0 dead fades, 0 transfers)
        val greenOnly = ContinuationGeometry.build(
            rows, boxes, geom,
            ContinuationAdvice(2, 1 shl geom.keyIndexOf('e'), allMask, allMask),
            PrefsStore.ContinuationCueMode.FADE_AND_EXPAND, density, 12f, 18f, allowExpansion = true,
        )
        assertNotNull(greenOnly)
        assertEquals(1, greenOnly!!.exactLiveCount)
        assertEquals(0, greenOnly.deadCount)
        assertTrue(greenOnly.transferStrips.isEmpty())

        // Zero exact matches, >= 6 exact matches, or all letter keys exact yield null snapshot
        assertNull(ContinuationGeometry.build(rows, boxes, geom, ContinuationAdvice(0, 0, allMask, allMask), PrefsStore.ContinuationCueMode.FADE, density, 12f, 18f, false))
        assertNull(ContinuationGeometry.build(rows, boxes, geom, ContinuationAdvice(6, allMask, allMask, allMask), PrefsStore.ContinuationCueMode.FADE, density, 12f, 18f, false))
        assertNull(ContinuationGeometry.build(rows, boxes, geom, ContinuationAdvice(2, allMask, allMask, allMask), PrefsStore.ContinuationCueMode.FADE, density, 12f, 18f, false))
    }
}
