package com.fuseki.mcpheekeyboard.writing

/**
 * Which Writing Archive entry the Writer's text belongs to. Each replacement of the draft starts a
 * new session, so an archive save still in flight cannot attach its entry to the new draft. The
 * text Undo brings back returns to its own entry, never into the one open when Undo is tapped.
 */
internal class WriterDraftSession(draftId: Long? = null) {
    /** What a save started now needs, so its result reaches only the session it was started in. */
    data class SaveTicket(val draftId: Long?, val generation: Long)

    var draftId: Long? = draftId
        private set
    var undoText: String? = null
        private set
    var undoDraftId: Long? = null
        private set
    private var generation = 0L

    fun ticket(): SaveTicket = SaveTicket(draftId, generation)

    /** A finished save names its session's entry; a later session ignores it. */
    fun saved(ticket: SaveTicket, savedId: Long) {
        if (ticket.generation == generation) draftId = savedId
    }

    fun deleted(id: Long) {
        if (draftId == id) draftId = null
        if (undoDraftId == id) undoDraftId = null
    }

    /** Starts the session of [newDraftId]. [previousText] stays one Undo away when it holds writing. */
    fun replace(previousText: String, newText: String, newDraftId: Long?) {
        val previousId = draftId
        generation++
        draftId = newDraftId
        if (previousText.isNotBlank() && previousText != newText) recordUndo(previousText, previousId) else clearUndo()
    }

    /** [before] is earlier text of the entry [id], by default this draft's own. */
    fun recordUndo(before: String, id: Long? = draftId) {
        undoText = before
        undoDraftId = id
    }

    fun clearUndo() {
        undoText = null
        undoDraftId = null
    }

    /** The text to put back, or null. Text of another entry reopens that entry's session. */
    fun undo(): String? {
        val text = undoText ?: return null
        val id = undoDraftId
        clearUndo()
        if (id != draftId) {
            generation++
            draftId = id
        }
        return text
    }
}
