package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.CaretsInFlight
import com.fuseki.mcpheekeyboard.mcphee.KeystrokeEchoes
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystrokeEchoesTest {
    @Test
    fun eachKeystrokesEchoIsTheKeyboardsOwn() {
        val echoes = KeystrokeEchoes()
        echoes.expect(6, reported = 5)
        echoes.expect(7, reported = 5)
        assertEquals(CaretsInFlight(all = setOf(6, 7), certain = setOf(6, 7)), echoes.inFlight())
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
        assertEquals(CaretsInFlight(all = setOf(8, 7), certain = emptySet()), echoes.inFlight())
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

    private fun typedAndErasedThenFixed(): TextEditPlanner.PendingCaretAnchor {
        // At "teh| the" (caret 3): four letters typed and erased before any report, then teh -> the.
        val echoes = KeystrokeEchoes()
        for (caret in listOf(4, 5, 6, 7, 6, 5, 4)) echoes.expect(caret, reported = 3)
        echoes.expect(3, reported = 3)
        return TextEditPlanner.postEditAnchor(
            preCaret = 3,
            deletedBefore = 3,
            insertedText = "the",
            lastReportedCaret = 3,
            inFlight = echoes.inFlight(),
            expectedPrecedingText = "the",
            nowMs = 1000L,
            echoGraceMs = 600L,
        )
    }

    @Test
    fun aDelayedEchoOfAnErasedLetterKeepsTheFixsAnchor() {
        val anchor = typedAndErasedThenFixed()
        val after = anchor.onSelectionUpdate(7, 7, nowMs = 1100L)
        assertNotNull(after)
        assertFalse(after!!.settled)
    }

    @Test
    fun aCachedCaretAtAnErasedLettersPlaceCannotRunTheRevert() {
        // A move to "the the|" reads the same as that echo; with no live caret, the revert must not
        // run there and turn the second "the" into "teh".
        val anchor = typedAndErasedThenFixed().onSelectionUpdate(7, 7, nowMs = 1100L)!!
        assertFalse(anchor.verifyAtExecution(liveCaret = 7, caretIsLiveFromEditor = false, textBeforeCursor = "the the", nowMs = 1200L))
        assertTrue(anchor.verifyAtExecution(liveCaret = 3, caretIsLiveFromEditor = false, textBeforeCursor = "the", nowMs = 1200L))
    }

    @Test
    fun aCachedCaretAtAKeystrokeEchoStillToComeCanRunTheRevert() {
        // Typing two letters after the reported caret 3 and then accepting a fix: the cache may still
        // show 4 when Backspace comes, and 4 can only be the keyboard's own echo.
        val echoes = KeystrokeEchoes()
        echoes.expect(4, reported = 3)
        echoes.expect(5, reported = 3)
        val anchor = TextEditPlanner.postEditAnchor(
            preCaret = 5,
            deletedBefore = 5,
            insertedText = "hello",
            lastReportedCaret = 3,
            inFlight = echoes.inFlight(),
            expectedPrecedingText = "hello",
            nowMs = 1000L,
            echoGraceMs = 600L,
        )
        assertTrue(anchor.verifyAtExecution(liveCaret = 4, caretIsLiveFromEditor = false, textBeforeCursor = "hello", nowMs = 1200L))
        assertFalse(anchor.verifyAtExecution(liveCaret = 4, caretIsLiveFromEditor = true, textBeforeCursor = "hello", nowMs = 1200L))
    }
}
