package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.VoiceBackButton
import com.fuseki.mcpheekeyboard.ui.VoiceDeckPlanner
import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDeckPlannerTest {

    private val said = listOf(VoiceSegment("Three words said."))
    private val withTail = said + VoiceSegment("and two", confirmed = false)
    private val timing = VoiceTiming(startedAtMs = 10_000L)

    private fun session(
        state: VoiceSessionState,
        segments: List<VoiceSegment> = said,
        partial: String = "",
        origin: VoiceDraftOrigin = VoiceDraftOrigin.DICTATED,
        error: String? = null,
        timing: VoiceTiming? = this.timing,
    ) = VoiceSessionSnapshot(
        sessionId = 1L,
        state = state,
        segments = segments,
        currentPartial = partial,
        errorMessage = error,
        origin = origin,
        timing = timing,
    )

    private fun status(session: VoiceSessionSnapshot, nowMs: Long = 10_000L) =
        VoiceDeckPlanner.statusLine(session, nowMs).split("  \u00b7  ")

    @Test
    fun theStatusLineStatesTheStateTheTimeAndTheWords() {
        assertEquals(listOf("\u25cf Listening", "1:05", "3 words"), status(session(VoiceSessionState.LISTENING), nowMs = 75_900L))
        assertEquals(listOf("\u25cf Listening", "0:00"), status(session(VoiceSessionState.LISTENING, segments = emptyList())))
        assertEquals(listOf("\u25cf Listening\u2026", "0:02", "1 word"), status(session(VoiceSessionState.REARMING, listOf(VoiceSegment("One."))), nowMs = 12_000L))
        assertEquals("the clock stops with the microphone", listOf("\u23f8 Paused", "3 words"), status(session(VoiceSessionState.PAUSED), nowMs = 75_900L))
        assertEquals("", VoiceDeckPlanner.statusLine(VoiceSessionSnapshot(), 10_000L))
        // Speaking on from a recovered draft, whose start nobody knows.
        assertEquals(listOf("\u25cf Listening", "3 words"), status(session(VoiceSessionState.LISTENING, timing = null)))
    }

    @Test
    fun theStatusLineStatesErrorsUnconfirmedWordsAndWhereADraftComesFrom() {
        val failed = session(VoiceSessionState.INTERRUPTED, withTail, error = "Speech network error")
        assertEquals(listOf("\u26a0 Speech network error", "5 words", "2 unconfirmed"), status(failed))
        assertEquals(listOf("\u23f8 Paused", "3 words", "recovered draft"), status(session(VoiceSessionState.PAUSED, origin = VoiceDraftOrigin.RECOVERED)))
        assertEquals(listOf("\u23f8 Paused", "3 words", "last dictation"), status(session(VoiceSessionState.PAUSED, origin = VoiceDraftOrigin.LAST_DICTATION)))
        assertFalse(status(session(VoiceSessionState.PAUSED)).any { "unconfirmed" in it })
    }

    @Test
    fun theBackButtonDropsAnUnconfirmedTailUndoesASegmentOrOpensTheLastDictation() {
        fun back(session: VoiceSessionSnapshot, last: Boolean) = VoiceDeckPlanner.backButton(session, hasLastDictation = last)
        val silent = session(VoiceSessionState.LISTENING, segments = emptyList())
        for (last in listOf(true, false)) {
            assertEquals(VoiceBackButton.UNDO, back(session(VoiceSessionState.LISTENING), last))
            assertEquals(VoiceBackButton.DROP, back(session(VoiceSessionState.INTERRUPTED, withTail), last))
            assertEquals("a later segment covers the tail", VoiceBackButton.UNDO, back(session(VoiceSessionState.PAUSED, withTail + said), last))
            assertEquals("words on their way", VoiceBackButton.NONE, back(silent.copy(currentPartial = "new"), last))
            assertEquals("last words on their way", VoiceBackButton.NONE, back(silent.copy(state = VoiceSessionState.FINISHING), last))
        }
        assertEquals(VoiceBackButton.LAST, back(silent, last = true))
        assertEquals(VoiceBackButton.NONE, back(silent, last = false))
        assertTrue(VoiceBackButton.entries.all { it.label.isNotBlank() && it.description.isNotBlank() })
    }
}
