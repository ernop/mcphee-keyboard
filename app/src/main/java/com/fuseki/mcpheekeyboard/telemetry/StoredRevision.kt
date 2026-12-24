package com.fuseki.mcpheekeyboard.telemetry

/**
 * One `message_revisions` text as it is stored. With a [baseId] the text starts with the first
 * [prefixLen] characters of that revision's text and ends with its last [suffixLen]; [text] is what
 * stands between them. Without one, [text] is all of it. Lengths count UTF-16 units.
 */
data class StoredRevision(
    val textLen: Int,
    val text: String,
    val baseId: Long? = null,
    val prefixLen: Int? = null,
    val suffixLen: Int? = null,
)

/** Stores each text of a message as its difference from the text stored before it. */
class RevisionChain {
    private class Stored(val messageId: String, val revisionId: Long, val text: String)

    private var last: Stored? = null

    /** [insert] writes the row and returns its id; a write that fails leaves the chain as it was. */
    fun store(messageId: String, text: String, insert: (StoredRevision) -> Long) {
        val base = last?.takeIf { it.messageId == messageId }
        val change = TextChange.between(base?.text.orEmpty(), text)
        val stored = if (base == null || change.prefixLen + change.suffixLen == 0) {
            StoredRevision(text.length, text)
        } else {
            StoredRevision(text.length, change.inserted, base.revisionId, change.prefixLen, change.suffixLen)
        }
        last = Stored(messageId, insert(stored), text)
    }
}
