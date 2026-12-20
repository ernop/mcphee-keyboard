package com.fuseki.mcpheekeyboard.telemetry

/**
 * Decides, from observed editor outcomes, when the text in the field becomes a new message.
 *
 * A message ends only when the editor applied the send action AND the sent text was then seen to
 * leave the field (the app cleared it, or the user changed it). A rejected action, a Search/Next
 * action that leaves the same text in place, or a field that cannot be read right after the send
 * keeps the same message, so a later draft row for that text (a retried send, or the unsent text
 * still in the field at session close) carries the same message id and personal learning counts
 * it once. Separately sent messages always get separate ids, so repeating the same words in two
 * messages still counts twice.
 */
class MessageIdentity(private val newId: () -> String) {

    var currentId: String = newId()
        private set

    private var retainedSentText: String? = null

    /** True after an applied send whose text stayed (or may have stayed) in the field; cleared once the field changes. */
    val awaitingFieldChange: Boolean get() = retainedSentText != null

    /** Starts a fresh message (new field, Clear all, or a consumed send). */
    fun startNew() {
        currentId = newId()
        retainedSentText = null
    }

    /**
     * Applies the observed result of an editor send action for [currentId].
     *
     * @param sentText border-scrubbed text recorded as sent, or null when it was not captured
     * @param fieldTextAfter border-scrubbed field text read back after the action, or null if
     *   unreadable; unreadable text proves nothing, so the send stays pending like retained text
     * @return true when a new message started
     */
    fun onSendResult(applied: Boolean, sentText: String?, fieldTextAfter: String?): Boolean {
        if (!applied) return false
        val sent = sentText?.trim()?.takeIf { it.isNotEmpty() }
        if (sent == null) {
            // Nothing captured for this send: an earlier pending send keeps deciding by what the
            // field shows next. With nothing pending, the applied send ends the message.
            if (retainedSentText != null) return false
            startNew()
            return true
        }
        if (fieldTextAfter == null || fieldTextAfter.trim() == sent) {
            retainedSentText = sent
            return false
        }
        startNew()
        return true
    }

    /**
     * Reports field text observed after a pending send (on selection updates, and just before the
     * next send or session-close draft is recorded). Unreadable text ([text] == null) proves
     * nothing, so the message stays open.
     *
     * @return true when a new message started
     */
    fun onFieldTextObserved(text: String?): Boolean {
        val retained = retainedSentText ?: return false
        if (text == null || text.trim() == retained) return false
        startNew()
        return true
    }
}
