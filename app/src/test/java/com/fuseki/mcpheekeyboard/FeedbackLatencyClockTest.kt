package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.FeedbackLatencyClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackLatencyClockTest {

    @Test
    fun latenciesRunFromTheInputComputationAndStripOfThisSession() {
        val clock = FeedbackLatencyClock()
        clock.onInput(1_000L)
        clock.onComputed(1_100L)
        clock.onRendered(1_150L)
        val trigger = clock.triggerFor(1_150L)
        assertEquals(1_000L, trigger)
        assertEquals(1_100L, clock.computedFor(1_150L, trigger))
        assertEquals(1_000L, clock.shownForAt(2_150L))

        // A computation from before the latest input did not answer it.
        clock.onInput(2_000L)
        assertNull(clock.computedFor(2_050L, clock.triggerFor(2_050L)))
    }

    @Test
    fun aClosedSessionsTimesNeverStartTheNextSessionsLatencies() {
        val clock = FeedbackLatencyClock()
        clock.onInput(1_000L)
        clock.onComputed(1_100L)
        clock.onRendered(1_150L)
        clock.onSessionClosed()

        // The keyboard opens again 113 s later and shows a strip before anything is typed.
        assertNull(clock.shownForAt(114_000L))
        clock.onComputed(114_050L)
        clock.onRendered(114_090L)
        assertNull(clock.triggerFor(114_090L))
        assertEquals(910L, clock.shownForAt(115_000L))

        // The session's first input starts its latencies again.
        clock.onInput(116_000L)
        clock.onComputed(116_080L)
        val trigger = clock.triggerFor(116_120L)
        assertEquals(116_000L, trigger)
        assertEquals(116_080L, clock.computedFor(116_120L, trigger))
    }
}
