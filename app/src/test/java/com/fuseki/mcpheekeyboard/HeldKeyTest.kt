package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LongPressSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Holding a key opens its ordered subkey list on `(n - 1) / 2` and slides monotonically left/right without wrapping or edge-teleporting. */
class HeldKeyTest {

    private companion object {
        /** Phone width at 3 px/dp, matching KeyboardView's 30dp long-press step. */
        const val WIDTH = 1080
        const val STEP = 90f
    }

    private fun hold(key: KeyDef, x: Float, width: Int = WIDTH): LongPressSelection {
        val characters = key.effectiveLongPressChars().map { it.toString() }
        val default = key.defaultLongPressIndex()
        return LongPressSelection(
            characters = characters,
            defaultIndex = default,
            openedAt = x,
            stepWidth = STEP,
            viewWidth = width.toFloat(),
        )
    }

    private fun keysWithPopups(test: (String, KeyDef, List<Float>) -> Unit) {
        for (design in PrefsStore.QwertyDesign.entries) {
            for (row in KeyboardLayout.QWERTY.getRows(false, design)) {
                val total = row.sumOf { it.width.toDouble() }
                var left = 0.0
                for (key in row) {
                    val width = key.width / total * WIDTH
                    if (!key.isSpacer && !key.isSpecial && key.effectiveLongPressChars().isNotEmpty()) {
                        test("${design.id} ${key.label}", key, (1..9).map { (left + width * it / 10).toFloat() })
                    }
                    left += width
                }
            }
        }
    }

    @Test
    fun aFingerThatStaysGetsTheDeterministicCenterLeftDefault() {
        var keys = 0
        keysWithPopups { name, key, places ->
            val opts = key.effectiveLongPressChars()
            val expectedIdx = if (opts.length <= 1) 0 else (opts.length - 1) / 2
            assertEquals("$name default index", expectedIdx, key.defaultLongPressIndex())
            val expected = opts[expectedIdx].toString()
            for (x in places) {
                val held = hold(key, x)
                assertEquals("$name at $x", expected, held.selected)
                // Standard 8dp (24px) thumb tremor never misfires when uncompressed; even near bezels,
                // tremor within 0.6 * compressed step stays steady on the default.
                val safeLeft = held.leftStep * 0.6f
                val safeRight = held.rightStep * 0.6f
                for (tremble in listOf(safeRight * 0.4f, -safeLeft * 0.5f, safeRight * 0.9f, -safeLeft * 0.9f)) {
                    assertFalse("$name at $x + $tremble", held.moveTo(x + tremble))
                }
                if (held.leftStep >= 40f && held.rightStep >= 40f) {
                    for (tremble in listOf(8f, -12f, 20f, -24f)) {
                        assertFalse("$name at $x + $tremble", held.moveTo(x + tremble))
                    }
                }
                assertEquals("$name at $x", expected, held.selected)
            }
            keys++
        }
        assertTrue("$keys", keys > 250)
    }

    @Test
    fun slidingReachesEveryCharacterOfThePopupMonotonicallyWithNoWrap() {
        keysWithPopups { name, key, places ->
            val opts = key.effectiveLongPressChars().map { it.toString() }
            for (x in places) {
                val reached = HashSet<String>()
                for (dir in listOf(-1f, 1f)) {
                    val held = hold(key, x)
                    val defaultIdx = held.index
                    reached.add(held.selected)
                    val stepMag = minOf(2f, minOf(held.leftStep, held.rightStep) * 0.4f).coerceAtLeast(0.5f)
                    val step = dir * stepMag
                    val bezel = if (dir < 0f) 0f else WIDTH.toFloat()
                    val overshoot = if (dir < 0f) -120f else WIDTH + 120f
                    val way = generateSequence(x) { it + step }
                        .takeWhile { it >= 0f && it <= WIDTH }
                        .toList() + listOf(bezel, overshoot)
                    var prevIdx = defaultIdx
                    for (at in way) {
                        held.moveTo(at)
                        // Strictly monotonic step-by-step: never jumps backwards, skips a slot, or wraps.
                        if (dir > 0f) {
                            assertTrue(
                                "$name at $x sliding right jumped ($prevIdx -> ${held.index})",
                                held.index in prevIdx..(prevIdx + 1),
                            )
                        } else {
                            assertTrue(
                                "$name at $x sliding left jumped ($prevIdx -> ${held.index})",
                                held.index in (prevIdx - 1)..prevIdx,
                            )
                        }
                        prevIdx = held.index
                        reached.add(held.selected)
                    }
                    // Clamped firmly at the outer end (never loops back around).
                    val expectedEnd = if (dir < 0f) 0 else opts.lastIndex
                    assertEquals("$name at $x end for dir=$dir", expectedEnd, held.index)
                }
                assertEquals("$name at $x", opts.toSet(), reached)
            }
        }
    }

    @Test
    fun leftEdgeFourLetterKeyNeverTeleportsBackwardWhenSlidingRight() {
        val qwer = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
            .flatten().single { it.mergedChars == "qwer" }
        assertEquals("qwer", qwer.effectiveLongPressChars())
        assertEquals(1, qwer.defaultLongPressIndex()) // 2nd of 4 ('w'), not 3rd ('e')

        // Finger opens near the left bezel (x = 70px on 1080px screen) — previously sliding right teleported to 'q'!
        val held = hold(qwer, 70f)
        assertEquals("w", held.selected)
        // Small slide right (+65px) steps cleanly to 'e' (never back to 'q')
        assertTrue(held.moveTo(135f))
        assertEquals("e", held.selected)
        // Continuing right steps cleanly to 'r' and clamps there (never wraps to 'q')
        assertTrue(held.moveTo(230f))
        assertEquals("r", held.selected)
        assertFalse(held.moveTo(500f))
        assertEquals("r", held.selected)
        // Sliding back left steps monotonically r -> e -> w -> q and clamps at 'q'
        assertTrue(held.moveTo(135f))
        assertEquals("e", held.selected)
        assertTrue(held.moveTo(70f))
        assertEquals("w", held.selected)
        assertTrue(held.moveTo(15f))
        assertEquals("q", held.selected)
        assertFalse(held.moveTo(0f))
        assertEquals("q", held.selected)
    }

    @Test
    fun threeSubkeyMergedKeyStartsOnMiddleAndSlidesCleanlyLeftOrRight() {
        val dfb = KeyboardLayout.QWERTY.getRows(false, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
            .flatten().single { it.mergedChars == "dfb" }
        assertEquals("dfb", dfb.effectiveLongPressChars())
        assertEquals(1, dfb.defaultLongPressIndex()) // middle of 3 ('f')

        val held = hold(dfb, 470f)
        assertEquals("f", held.selected)
        assertTrue(held.moveTo(470f - 62f))
        assertEquals("d", held.selected)
        // Hysteresis prevents flicker when nudging slightly right while still on 'd'
        assertFalse(held.moveTo(470f - 45f))
        assertEquals("d", held.selected)
        // Sliding past center returns to 'f', then right to 'b'
        assertTrue(held.moveTo(470f))
        assertEquals("f", held.selected)
        assertTrue(held.moveTo(470f + 62f))
        assertEquals("b", held.selected)
    }

    @Test
    fun keycapsDoNotDrawSecondaryLongPressOrFlickCornerHints() {
        val view = ServiceSource.main.resolve("ui/KeyboardView.kt").readText()
        assertFalse("KeyboardView should not draw flickHint corner notes", "keyDef.flickHint" in view)
        assertFalse("KeyboardView should not draw longPressChars corner notes", "keyDef.longPressChars.first()" in view)
        assertFalse("Unused hintPaint should be removed", "hintPaint" in view)
    }
}
