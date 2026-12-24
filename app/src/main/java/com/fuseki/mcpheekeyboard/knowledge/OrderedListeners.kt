package com.fuseki.mcpheekeyboard.knowledge

import android.util.Log

/**
 * Those who follow a state that several threads change. They are told one at a time, and each is given
 * the state as it is at that moment, so none gets an older state after a newer one.
 */
internal class OrderedListeners<T>(private val state: () -> T) {
    private val listeners = LinkedHashSet<(T) -> Unit>()

    /** [listener] is given the present state at once. */
    @Synchronized
    fun add(listener: (T) -> Unit) {
        listeners.add(listener)
        listener(state())
    }

    /** To call after every change: on return each listener has that change, or a newer one. */
    @Synchronized
    fun tell() {
        for (listener in listeners.toList()) {
            // The change is saved by now: a listener that fails must stop neither the caller nor the others.
            runCatching { listener(state()) }
                .onFailure { Log.e("OrderedListeners", "LISTENER_FAILED ${it.javaClass.simpleName}") }
        }
    }
}
