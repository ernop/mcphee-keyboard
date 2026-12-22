package com.fuseki.mcpheekeyboard.telemetry

/**
 * The monotonic times suggestion latencies are measured from: the last input that asked for new
 * suggestions, the last finished suggestion computation, and the last rendered strip.
 *
 * A latency runs from a time inside the telemetry session that records it. Closing a session
 * forgets all three, so the next session's first strip has no input behind it until one happens,
 * and no latency counts the time the keyboard was closed.
 */
class FeedbackLatencyClock {
    private var inputMonoMs: Long = 0L
    private var computedMonoMs: Long = 0L
    private var renderedMonoMs: Long = 0L

    fun onInput(monoMs: Long) {
        inputMonoMs = monoMs
    }

    fun onComputed(monoMs: Long) {
        computedMonoMs = monoMs
    }

    fun onRendered(monoMs: Long) {
        renderedMonoMs = monoMs
    }

    fun onSessionClosed() {
        inputMonoMs = 0L
        computedMonoMs = 0L
        renderedMonoMs = 0L
    }

    /** The input behind a strip rendered at [renderedAtMonoMs]; null when none in this session came before it. */
    fun triggerFor(renderedAtMonoMs: Long): Long? = inputMonoMs.takeIf { it > 0L && it <= renderedAtMonoMs }

    /** The computation behind a strip rendered at [renderedAtMonoMs], at or after its [trigger]. */
    fun computedFor(renderedAtMonoMs: Long, trigger: Long?): Long? = computedMonoMs.takeIf {
        it > 0L && (trigger == null || it >= trigger) && it <= renderedAtMonoMs
    }

    /** How long this session's last rendered strip had been shown at [clickMonoMs]; null when none was. */
    fun shownForAt(clickMonoMs: Long): Long? =
        if (renderedMonoMs > 0L && clickMonoMs >= renderedMonoMs) clickMonoMs - renderedMonoMs else null
}
