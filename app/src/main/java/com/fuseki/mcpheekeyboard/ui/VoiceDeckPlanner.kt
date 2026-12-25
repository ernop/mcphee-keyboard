package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import java.util.Locale

/** How much of the tool area a dictation takes. */
enum class VoiceDeckMode {
    HIDDEN,

    /** One chip among the suggestions, while the user types or is in another field. */
    CHIP,

    /** Status, transcript and buttons, in place of the tool and suggestion rows. */
    DECK,
}

/** What the button beside Cancel does with the words on the deck. */
enum class VoiceBackButton(val label: String, val description: String) {
    UNDO("Undo", "Remove last dictated segment"),
    DROP("Drop", "Remove unconfirmed words"),
    LAST("Last", "Show last dictation"),
    NONE("Undo", "No dictated segment to remove"),
}

/** What a dictation shows in the tool area, as pure Kotlin. */
object VoiceDeckPlanner {

    /** A draft that was set aside leaves the rows to typing; without a suggestion row it has no place for a chip. */
    fun mode(session: VoiceSessionSnapshot, showSuggestionRow: Boolean): VoiceDeckMode = when {
        !session.isActive || (session.setAside && !session.hasAnyText) -> VoiceDeckMode.HIDDEN
        session.setAside && showSuggestionRow -> VoiceDeckMode.CHIP
        else -> VoiceDeckMode.DECK
    }

    fun chipLabel(session: VoiceSessionSnapshot): String = "Dictation (${session.wordCount}w)"

    fun statusLine(session: VoiceSessionSnapshot, nowMs: Long): String {
        val parts = ArrayList<String>()
        parts += when (session.state) {
            // What is said before the microphone opens is not heard, at the start as between two sessions.
            VoiceSessionState.STARTING, VoiceSessionState.REARMING -> "\u25cf Starting\u2026"
            VoiceSessionState.LISTENING -> "\u25cf Listening"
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
        val unconfirmed = session.draft.unconfirmedPlaces.size
        if (unconfirmed > 0) parts += "$unconfirmed unconfirmed"
        when (session.origin) {
            VoiceDraftOrigin.DICTATED -> Unit
            VoiceDraftOrigin.RECOVERED -> parts += "recovered draft"
            VoiceDraftOrigin.LAST_DICTATION -> parts += "last dictation"
        }
        return parts.joinToString("  \u00b7  ")
    }

    /** The words on the deck. Those still being recognized come last; like the ones kept from before, nothing confirmed them. */
    fun transcript(session: VoiceSessionSnapshot): VoiceDraft {
        val draft = session.draft
        if (session.currentPartial.isEmpty()) return draft
        val before = if (draft.text.isEmpty()) "" else "${draft.text} "
        val text = before + session.currentPartial
        return VoiceDraft(text, draft.unconfirmed + listOf(before.length until text.length))
    }

    fun backButton(session: VoiceSessionSnapshot, hasLastDictation: Boolean): VoiceBackButton {
        val last = session.segments.lastOrNull()
        return when {
            session.currentPartial.isNotEmpty() -> VoiceBackButton.UNDO
            last != null -> if (last.confirmed) VoiceBackButton.UNDO else VoiceBackButton.DROP
            hasLastDictation && session.isCapturing -> VoiceBackButton.LAST
            else -> VoiceBackButton.NONE
        }
    }
}
