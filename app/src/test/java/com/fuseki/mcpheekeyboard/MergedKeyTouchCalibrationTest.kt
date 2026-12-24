package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Touch calibration moves every letter of a merged key with that key, in the tap decoder. */
class MergedKeyTouchCalibrationTest {

    private class LetterKey(val emits: Char, val letters: String)

    private fun letterKeys(design: PrefsStore.QwertyDesign): List<LetterKey> =
        KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
            .flatten()
            .filter { it.isLetterKey }
            .map { LetterKey(it.primaryLetter!!, it.representedLetters()) }

    /** 12 presses per key, recorded as the device does: under the one letter the key emits. */
    private fun pressesRight(
        design: PrefsStore.QwertyDesign,
        shiftFor: (Char) -> Float?,
    ): List<Triple<Char, Float, Float>> {
        val geometry = KeyboardLayout.computeKeyGeometry(design)
        return letterKeys(design).flatMap { key ->
            val shift = shiftFor(key.emits) ?: return@flatMap emptyList()
            val i = key.emits - 'a'
            (0 until 12).map { n -> Triple(key.emits, geometry.keyX(i) + shift + (n % 5 - 2) * 0.04f, geometry.keyY(i) + 0.05f) }
        }
    }

    private fun suggester() =
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)

    @Test
    fun everyLetterOfAMergedKeySitsWhereThatKeyIsPressed() {
        val design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val geometry = KeyboardLayout.computeKeyGeometry(design)
        val keys = letterKeys(design)
        val qwer = keys.single { 'w' in it.letters }
        assertEquals("qwer", qwer.letters)
        assertEquals('e', qwer.emits)
        // `t` gets no presses, so its key keeps the painted center.
        val profile = TouchCalibration.buildFromSamples(pressesRight(design) { if (it == 't') null else 0.15f }, geometry)
        assertTrue(profile.isReady)

        val suggester = suggester()
        suggester.updateLayoutGeometry(geometry, profile)
        for (key in keys) {
            val i = key.emits - 'a'
            val center = suggester.calibratedKeyCenterForTest(key.emits)
            if (key.emits == 't') {
                assertEquals(geometry.keyX(i), center.x, 0f)
                assertEquals(geometry.keyY(i), center.y, 0f)
                continue
            }
            val cal = profile.forKey(key.letters)!!
            assertSame(profile.forChar(key.emits), cal)
            assertTrue(cal.biasX > 0f)
            assertEquals(geometry.keyX(i) + cal.biasX, center.x, 1e-6f)
            for (letter in key.letters) {
                assertEquals("letter $letter of ${key.letters}", center, suggester.calibratedKeyCenterForTest(letter))
            }
        }
    }

    @Test
    fun keysWithOneLetterEachKeepTheirOwnCalibration() {
        val design = PrefsStore.QwertyDesign.QWERTY_CLASSIC
        val geometry = KeyboardLayout.computeKeyGeometry(design)
        val profile = TouchCalibration.buildFromSamples(pressesRight(design) { if (it == 'w') -0.15f else 0.15f }, geometry)
        val suggester = suggester()
        suggester.updateLayoutGeometry(geometry, profile)
        val w = suggester.calibratedKeyCenterForTest('w')
        val e = suggester.calibratedKeyCenterForTest('e')
        assertEquals(geometry.keyX('w' - 'a') + profile.forChar('w')!!.biasX, w.x, 1e-6f)
        assertEquals(geometry.keyX('e' - 'a') + profile.forChar('e')!!.biasX, e.x, 1e-6f)
        assertTrue(profile.forChar('w')!!.biasX < 0f && profile.forChar('e')!!.biasX > 0f)
        assertNotEquals(w, e)
    }

    @Test
    fun aKeysCalibrationIsTheEntryUnderTheOneLetterItRecords() {
        val geometry = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        val recorded = TouchCalibration.buildFromSamples(
            pressesRight(PrefsStore.QwertyDesign.COMPACT_16_ASTRA) { 0.1f },
            geometry,
        )
        assertSame(recorded.forChar('e'), recorded.forKey("qwer"))
        assertNull(recorded.forChar('w'))
        assertNull(TouchCalibration.EMPTY.forKey("qwer"))

        // Presses of one key under two of its letters cannot come from one layout revision.
        val e = geometry.keyX('e' - 'a')
        val y = geometry.keyY('e' - 'a')
        val split = TouchCalibration.buildFromSamples(
            List(20) { Triple('w', e, y) } + List(20) { Triple('e', e, y) },
            geometry,
        )
        assertThrows(IllegalStateException::class.java) { split.forKey("qwer") }
    }
}
