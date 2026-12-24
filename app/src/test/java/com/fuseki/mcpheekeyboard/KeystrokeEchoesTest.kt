package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.KeystrokeEchoes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystrokeEchoesTest {
    @Test
    fun eachKeystrokesEchoIsTheKeyboardsOwn() {
        val echoes = KeystrokeEchoes()
        echoes.expect(6, reported = 5)
        echoes.expect(7, reported = 5)
        assertEquals(setOf(6, 7), echoes.carets())
        assertTrue(echoes.consume(6))
        assertTrue(echoes.consume(7))
        assertTrue(echoes.isEmpty)
    }

    @Test
    fun oneReportForSeveralKeystrokesTakesThoseBeforeItToo() {
        val echoes = KeystrokeEchoes()
        echoes.expect(6, reported = 5)
        echoes.expect(7, reported = 5)
        assertTrue(echoes.consume(7))
        assertFalse(echoes.consume(6))
    }

    @Test
    fun aLetterTypedAndErasedBeforeAnyReportLeavesNoneExpected() {
        // Typing s and erasing it may be reported as nothing; an insertion by the app that then puts the
        // caret where the s was is not an echo.
        val echoes = KeystrokeEchoes()
        echoes.expect(8, reported = 7)
        echoes.expect(7, reported = 7)
        assertFalse(echoes.consume(8))
    }

    @Test
    fun aLetterTypedAndErasedStaysInFlightForEditsThatFollow() {
        // Its report may still come, delivered on its own or together with the erase, and a suggestion
        // accepted meanwhile must not take it for a move of someone else's.
        val echoes = KeystrokeEchoes()
        echoes.expect(8, reported = 7)
        echoes.expect(7, reported = 7)
        assertEquals(setOf(8, 7), echoes.carets())
        assertFalse(echoes.isEmpty)
        echoes.clear()
        assertTrue(echoes.isEmpty)
    }

    @Test
    fun anEchoTakesTheCaretsInFlightBeforeIt() {
        val echoes = KeystrokeEchoes()
        echoes.expect(8, reported = 7)
        echoes.expect(7, reported = 7)
        echoes.expect(8, reported = 7)
        assertTrue(echoes.consume(8))
        assertTrue(echoes.isEmpty)
    }

    @Test
    fun aRepeatedCaretTakesEveryKeystrokeUpToItsLast() {
        val echoes = KeystrokeEchoes()
        echoes.expect(6, reported = 4)
        echoes.expect(5, reported = 4)
        echoes.expect(6, reported = 4)
        assertTrue(echoes.consume(6))
        assertFalse(echoes.consume(5))
    }

    @Test
    fun withNoCollapsedReportEveryKeystrokeIsExpected() {
        val echoes = KeystrokeEchoes()
        echoes.expect(3, reported = null)
        assertTrue(echoes.consume(3))
    }
}
