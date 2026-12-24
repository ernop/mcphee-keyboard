package com.fuseki.mcpheekeyboard.trainer

import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process event bridge on which [com.fuseki.mcpheekeyboard.KeyboardService] reports every key
 * press and finished word of a verified trainer run to [KeyboardTrainerActivity]. Each report comes
 * before its edit reaches the field, so the listener still sees the text the press was made in.
 */
object TrainerLiveBridge {

    /** One press of a key, or one swipe across the keys. */
    data class KeyInput(
        val runId: String,
        val layoutId: String,
        /** A [com.fuseki.mcpheekeyboard.ui.KeyCode], or the code of the typed character; 0 for a swipe. */
        val keyCode: Int,
        /** The character typed; empty for Backspace, Enter, Shift, layer keys and swipes. */
        val text: String,
        /** 0 for the press itself, then 1, 2, ... for each repeat while the key is held. */
        val repeatIndex: Int,
        val downMs: Long,
    )

    /** A word finished by Space, by punctuation or by tapping a suggestion. */
    data class FinishedWord(
        val runId: String,
        val layoutId: String,
        val rawTyped: String,
        /** What Space alone makes of [rawTyped]: the decoder's own reading. */
        val decoderWord: String,
        val committedText: String,
        val offeredCandidates: List<String>,
        /** When a suggestion was tapped; null when a key finished the word. */
        val suggestionTapMs: Long?,
    )

    interface Listener {
        fun onTrainerKey(key: KeyInput)
        fun onTrainerWord(word: FinishedWord)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun register(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    fun publishKey(key: KeyInput) {
        for (l in listeners) l.onTrainerKey(key)
    }

    fun publishWord(word: FinishedWord) {
        for (l in listeners) l.onTrainerWord(word)
    }
}
