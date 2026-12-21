package com.fuseki.mcpheekeyboard.writing

/**
 * Which Writing Archive entry the Writer's text belongs to. Each replacement of the draft starts a
 * new session with its own number, so an archive save still in flight reaches only the session it
 * was started in, even when no draft has an entry yet. The text Undo brings back reopens its own
 * session, never the one open when Undo is tapped.
 */
internal class WriterDraftSession(draftId: Long? = null) {
    /** What a save started now needs, so its result reaches only the session it was started in. */
    data class SaveTicket(val draftId: Long?, val session: Long)

    var draftId: Long? = draftId
        private set
    var undoText: String? = null
        private set
    var undoDraftId: Long? = null
        private set
    private var lastSession = 0L
    private var session = 0L
    private var undoSession = 0L

    /** Undo would bring back another draft rather than earlier text of this one. */
    val undoIsOtherDraft: Boolean
        get() = undoText != null && undoSession != session

    fun ticket(): SaveTicket = SaveTicket(draftId, session)

    /** A finished save names the entry of the session it was started in. */
    fun saved(ticket: SaveTicket, savedId: Long) {
        if (ticket.session == session) draftId = savedId
        if (undoText != null && ticket.session == undoSession) undoDraftId = savedId
    }

    fun deleted(id: Long) {
        if (draftId == id) draftId = null
        if (undoDraftId == id) undoDraftId = null
    }

    /** Starts a new session for [newDraftId]. [previousText] stays one Undo away when it holds writing. */
    fun replace(previousText: String, newText: String, newDraftId: Long?) {
        val previousId = draftId
        val previousSession = session
        session = ++lastSession
        draftId = newDraftId
        if (previousText.isNotBlank() && previousText != newText) {
            undoText = previousText
            undoDraftId = previousId
            undoSession = previousSession
        } else {
            clearUndo()
        }
    }

    /** Earlier text of this draft. */
    fun recordUndo(before: String) {
        undoText = before
        undoDraftId = draftId
        undoSession = session
    }

    /** Puts back a saved Undo; text of another draft gets a session of its own. */
    fun restoreUndo(text: String, id: Long?, otherDraft: Boolean) {
        undoText = text
        undoDraftId = id
        undoSession = if (otherDraft) ++lastSession else session
    }

    fun clearUndo() {
        undoText = null
        undoDraftId = null
        undoSession = session
    }

    /** The text to put back, or null. Text of another draft reopens that draft's session and entry. */
    fun undo(): String? {
        val text = undoText ?: return null
        if (undoSession != session) {
            session = undoSession
            draftId = undoDraftId
        }
        clearUndo()
        return text
    }
}
