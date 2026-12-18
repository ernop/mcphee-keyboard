package com.fuseki.mcpheekeyboard.telemetry

import java.util.concurrent.atomic.AtomicLong

/**
 * Generates collision-free causal operation IDs linking every keyboard edit, auto-correction,
 * suggestion accept, swipe commit, voice commit, AI apply, and UI click to any subsequent
 * revert, undo, or downstream outcome.
 */
object TelemetryIds {
    private val seq = AtomicLong(0L)

    fun newOperationId(prefix: String = "op"): String {
        val ts = System.currentTimeMillis().toString(36)
        val n = seq.incrementAndGet().toString(36)
        return "${prefix}_${ts}_$n"
    }
}
