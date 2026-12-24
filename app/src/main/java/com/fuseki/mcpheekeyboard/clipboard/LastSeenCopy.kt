package com.fuseki.mcpheekeyboard.clipboard

/**
 * The copy last seen on the system clipboard. The clipboard is read at every field start, so one copy
 * comes by many times: it enters the history once and does not return after it was deleted there. The
 * same content copied again is a new copy, told apart by the time the system gives each one.
 */
class LastSeenCopy {
    private var seen: Pair<Long, String>? = null

    /** Marks this copy as seen; false when it already was the last one. */
    @Synchronized
    fun markSeen(copiedAtMs: Long, content: String): Boolean {
        val copy = copiedAtMs to content
        if (copy == seen) return false
        seen = copy
        return true
    }

    /** Whether this is the copy marked last. */
    @Synchronized
    fun isLastSeen(copiedAtMs: Long?, content: String?): Boolean = (copiedAtMs to content) == seen
}
