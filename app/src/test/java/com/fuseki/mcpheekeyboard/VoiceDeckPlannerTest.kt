package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.VoiceBackButton
import com.fuseki.mcpheekeyboard.ui.VoiceDeckPlanner
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDeckPlannerTest {

    private val said = VoiceSessionSnapshot(sessionId = 1L, state = VoiceSessionState.LISTENING, finalizedSegments = listOf("Three words said."))

    @Test
    fun theBackButtonUndoesASegmentOrOpensTheLastDictation() {
        fun back(session: VoiceSessionSnapshot, last: Boolean) = VoiceDeckPlanner.backButton(session, hasLastDictation = last)
        val silent = said.copy(finalizedSegments = emptyList())
        for (last in listOf(true, false)) {
            assertEquals(VoiceBackButton.UNDO, back(said, last))
            assertEquals(VoiceBackButton.UNDO, back(said.copy(state = VoiceSessionState.PAUSED), last))
            assertEquals("words on their way", VoiceBackButton.NONE, back(silent.copy(currentPartial = "new"), last))
            assertEquals("last words on their way", VoiceBackButton.NONE, back(silent.copy(state = VoiceSessionState.FINISHING), last))
        }
        assertEquals(VoiceBackButton.LAST, back(silent, last = true))
        assertEquals(VoiceBackButton.NONE, back(silent, last = false))
        assertTrue(VoiceBackButton.entries.all { it.label.isNotBlank() && it.description.isNotBlank() })
    }
}
