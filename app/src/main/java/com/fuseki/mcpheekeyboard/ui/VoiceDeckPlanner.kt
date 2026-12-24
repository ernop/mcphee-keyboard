package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import java.util.Locale

/** What the button beside Cancel does with the words on the deck. */
enum class VoiceBackButton(val label: String, val description: String) {
    UNDO("Undo", "Remove last dictated segment"),
    DROP("Drop", "Remove unconfirmed words"),
    LAST("Last", "Show last dictation"),
    NONE("Undo", "No dictated segment to remove"),
}

/** What a dictation shows in the tool area, as pure Kotlin. */
object VoiceDeckPlanner {

    fun statusLine(session: VoiceSessionSnapshot, nowMs: Long): String {
        val parts = ArrayList<String>()
        parts += when (session.state) {
            VoiceSessionState.STARTING -> "\u25cf Starting\u2026"
            VoiceSessionState.LISTENING -> "\u25cf Listening"
            VoiceSessionState.REARMING -> "\u25cf Listening\u2026"
            VoiceSessionState.PAUSED -> "\u23f8 Paused"
            VoiceSessionState.FINISHING -> "\u25cf Finalizing\u2026"
            VoiceSessionState.INTERRUPTED -> "\u26a0 ${session.errorMessage}"
            VoiceSessionState.IDLE -> return ""
        }
        val startedAtMs = session.timing?.startedAtMs
        if (session.isCapturing && startedAtMs != null) {
            val seconds = (nowMs - startedAtMs).coerceAtLeast(0L) / 1000L
            parts += String.format(Locale.US, "%d:%02d", seconds / 60L, seconds % 60L)
        }
        if (session.hasAnyText) parts += if (session.wordCount == 1) "1 word" else "${session.wordCount} words"
        val unconfirmed = session.draft.unconfirmedWords
        if (unconfirmed > 0) parts += "$unconfirmed unconfirmed"
        when (session.origin) {
            VoiceDraftOrigin.DICTATED -> Unit
            VoiceDraftOrigin.RECOVERED -> parts += "recovered draft"
            VoiceDraftOrigin.LAST_DICTATION -> parts += "last dictation"
        }
        return parts.joinToString("  \u00b7  ")
    }

    fun backButton(session: VoiceSessionSnapshot, hasLastDictation: Boolean): VoiceBackButton {
        val last = session.segments.lastOrNull()
        return when {
            last != null -> if (last.confirmed) VoiceBackButton.UNDO else VoiceBackButton.DROP
            hasLastDictation && session.isCapturing && !session.hasAnyText -> VoiceBackButton.LAST
            else -> VoiceBackButton.NONE
        }
    }
}
