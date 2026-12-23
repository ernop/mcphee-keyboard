package com.fuseki.mcpheekeyboard.trainer

import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process event bridge allowing [com.fuseki.mcpheekeyboard.KeyboardService] to report exact
 * decoder candidates, raw tap counts, backspace taps vs hold-repeats, and touched key labels to
 * [KeyboardTrainerActivity] during an active verified trainer run.
 */
object TrainerLiveBridge {

    data class WordTelemetryEvent(
        val runId: String,
        val layoutId: String,
        val rawTyped: String,
        val committedText: String,
        val top1Candidate: String?,
        val offeredCandidates: List<String>,
        val chipRescued: Boolean,
        val rawTaps: Int,
        val backspaceTaps: Int,
        val backspaceRepeats: Int,
        val touchedKeyLabels: List<String>,
    )

    interface Listener {
        fun onTrainerWordCommitted(event: WordTelemetryEvent)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun register(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    fun publishWordCommitted(event: WordTelemetryEvent) {
        for (l in listeners) {
            l.onTrainerWordCommitted(event)
        }
    }
}
