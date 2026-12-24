package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.OwnSelections
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnSelectionsTest {
    @Test
    fun twoMovesBeforeEitherEchoAreBothTheKeyboardsOwn() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        own.expect(9, 12, current = 2 to 2)
        assertTrue(own.consume(5, 5))
        assertTrue(own.consume(9, 12))
        assertFalse(own.consume(9, 12))
    }

    @Test
    fun oneReportForSeveralMovesTakesThoseBeforeItToo() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        own.expect(9, 9, current = 2 to 2)
        assertTrue(own.consume(9, 9))
        assertFalse(own.consume(5, 5))
    }

    @Test
    fun anyOtherSelectionLeavesNoneExpected() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        own.expect(9, 9, current = 2 to 2)
        assertFalse(own.consume(7, 7))
        assertFalse(own.consume(9, 9))
    }

    @Test
    fun aMoveToWhereTheSelectionAlreadyIsIsNotExpected() {
        val own = OwnSelections()
        own.expect(2, 2, current = 2 to 2)
        assertFalse(own.consume(2, 2))
        own.expect(5, 5, current = 2 to 2)
        own.expect(5, 5, current = 2 to 2)
        assertTrue(own.consume(5, 5))
        assertFalse(own.consume(5, 5))
    }

    @Test
    fun aRoundTripBackToTheLastReportLeavesNoneExpected() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        own.expect(2, 2, current = 2 to 2)
        assertFalse(own.consume(5, 5))
    }

    @Test
    fun aMoveBackAfterItsEchoIsExpected() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        assertTrue(own.consume(5, 5))
        own.expect(2, 2, current = 5 to 5)
        assertTrue(own.consume(2, 2))
    }

    @Test
    fun aRepeatedSelectionTakesEveryMoveUpToItsLast() {
        val own = OwnSelections()
        own.expect(5, 5, current = 0 to 0)
        own.expect(9, 9, current = 0 to 0)
        own.expect(5, 5, current = 0 to 0)
        assertTrue(own.consume(5, 5))
        assertFalse(own.consume(9, 9))
    }

    @Test
    fun clearingLeavesNoneExpected() {
        val own = OwnSelections()
        own.expect(5, 5, current = 2 to 2)
        own.clear()
        assertFalse(own.consume(5, 5))
    }
}
