package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The word check takes every letter to be pressed where the user aims for its key, as the borders between the keys do. */
class MergedKeyTouchCalibrationTest {

    /** 12 presses for each of [letters], [shiftFor] units to the right of the painted middle of its key. */
    private fun presses(geometry: KeyGeometry, letters: Iterable<Char>, shiftFor: (Char) -> Float): List<Triple<Char, Float, Float>> =
        letters.flatMap { letter ->
            (0 until 12).map { n ->
                Triple(letter, geometry.keyX(letter - 'a') + shiftFor(letter) + (n % 5 - 2) * 0.04f, geometry.keyY(letter - 'a') + 0.05f)
            }
        }

    private fun suggester(geometry: KeyGeometry, profile: TouchCalibration.Profile) =
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
            .apply { updateLayoutGeometry(geometry, profile) }

    @Test
    fun everyLetterOfAMergedKeySitsWhereThatKeyIsPressed() {
        val geometry = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        assertEquals("eqrw", geometry.mergedGroupOf('w').toList().sorted().joinToString(""))
        // Meant for any letter of a key, a press says where that key is pressed.
        val profile = learnedFrom(presses(geometry, "weatinos".toList()) { 0.15f }, geometry)
        val suggester = suggester(geometry, profile)
        for (letter in 'a'..'z') {
            val i = letter - 'a'
            val center = suggester.calibratedKeyCenterForTest(letter)
            assertEquals("$letter across", geometry.keyX(i) + profile.aims[i].shiftX * geometry.rowWidth, center.x.toDouble(), 1e-5)
            assertEquals("$letter down", geometry.keyY(i) + profile.aims[i].shiftY * SwipeGeometry.ROW_ASPECT, center.y.toDouble(), 1e-5)
            assertTrue("$letter $center", center.x > geometry.keyX(i) + 0.05f)
            for (other in geometry.mergedGroupOf(letter)) {
                assertEquals("letter $other beside $letter", center, suggester.calibratedKeyCenterForTest(other))
            }
        }
    }

    @Test
    fun keysWithOneLetterEachHaveAimPointsOfTheirOwn() {
        val geometry = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val suggester = suggester(geometry, learnedFrom(presses(geometry, 'a'..'z') { if (it == 'w') -0.3f else 0.15f }, geometry))
        val (w, e) = "we".map { suggester.calibratedKeyCenterForTest(it).x - geometry.keyX(it - 'a') }
        assertTrue("w $w, e $e", w < 0f && e > 0f)
    }

    @Test
    fun withNothingLearnedEveryLetterSitsInThePaintedMiddleOfItsKey() {
        val geometry = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        val suggester = suggester(geometry, TouchCalibration.EMPTY)
        for (letter in 'a'..'z') {
            assertEquals(SwipePoint(geometry.keyX(letter - 'a'), geometry.keyY(letter - 'a')), suggester.calibratedKeyCenterForTest(letter))
        }
    }
}
