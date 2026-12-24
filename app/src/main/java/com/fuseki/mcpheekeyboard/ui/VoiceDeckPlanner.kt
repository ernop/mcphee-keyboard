package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot

/** What the button beside Cancel does with the words on the deck. */
enum class VoiceBackButton(val label: String, val description: String) {
    UNDO("Undo", "Remove last dictated segment"),
    LAST("Last", "Show last dictation"),
    NONE("Undo", "No dictated segment to remove"),
}

/** What a dictation shows in the tool area, as pure Kotlin. */
object VoiceDeckPlanner {

    fun backButton(session: VoiceSessionSnapshot, hasLastDictation: Boolean): VoiceBackButton = when {
        session.hasFinalizedText -> VoiceBackButton.UNDO
        hasLastDictation && session.isCapturing && !session.hasAnyText -> VoiceBackButton.LAST
        else -> VoiceBackButton.NONE
    }
}
