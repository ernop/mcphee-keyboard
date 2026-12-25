package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.AimPointsInUse
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AimPointsInUseTest {
    private val aimPoints = AimPointsInUse()
    private val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private fun after(presses: Int, keys: String = "classic") = TouchCalibration.Profile(presses = presses, geometryKey = keys)

    @Test
    fun theFirstOnesComeIntoUseAtOnce() {
        assertTrue(aimPoints.none)
        assertFalse("nothing is read yet", aimPoints.openField())
        assertTrue(aimPoints.learned(after(0), classic))
        assertFalse("nobody has typed on these keys yet, and that is known now", aimPoints.none)
    }

    @Test
    fun aFieldThatOpensWithTheSameOnesChangesNothing() {
        assertTrue(aimPoints.learned(after(100), classic))
        assertEquals(after(100) to classic, aimPoints.profile to aimPoints.geometry)
        assertFalse("they are in use already", aimPoints.openField())
    }

    @Test
    fun otherOnesWaitForTheNextField() {
        aimPoints.learned(after(100), classic)
        assertFalse(aimPoints.learned(after(150), classic))
        assertFalse(aimPoints.learned(after(200), classic))
        assertEquals(after(100), aimPoints.profile)
        assertTrue(aimPoints.openField())
        assertEquals(after(200), aimPoints.profile)
        assertFalse(aimPoints.openField())
        // Nothing was typed since.
        assertFalse(aimPoints.learned(after(200), classic))
        assertFalse(aimPoints.openField())
    }

    @Test
    fun anotherLayoutBeginsWithItsPaintedKeys() {
        aimPoints.learned(after(100), classic)
        aimPoints.learned(after(150), classic)
        aimPoints.forget()
        assertTrue(aimPoints.none)
        assertFalse("what was read last was measured on the other keys", aimPoints.openField())
        assertTrue(aimPoints.learned(after(30, "astra"), astra))
        assertEquals(after(30, "astra") to astra, aimPoints.profile to aimPoints.geometry)
    }
}
