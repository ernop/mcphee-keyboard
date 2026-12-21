package com.fuseki.mcpheekeyboard.writing

/**
 * Which Writing Archive entry the Writer's text belongs to. Each draft has its own [Entry], and a
 * save reads and records the id of the entry it was started for, so a save still in flight after
 * the draft is replaced reaches only its own draft. The text Undo brings back returns with its own
 * entry, never into the one open when Undo is tapped.
 */
class WriterDraftSession(draftId: Long? = null) {
    /** One draft's archive entry; [id] stays null until the draft's first save makes the entry. */
    class Entry(id: Long? = null) {
        @Volatile
        var id: Long? = id
    }

    var entry = Entry(draftId)
        private set
    val draftId: Long? get() = entry.id
    var undoText: String? = null
        private set
    private var undoEntry: Entry? = null
    val undoDraftId: Long? get() = undoEntry?.id

    /** Undo would bring back another draft rather than earlier text of this one. */
    val undoIsOtherDraft: Boolean
        get() = undoText != null && undoEntry !== entry

    fun deleted(id: Long) {
        if (entry.id == id) entry.id = null
        undoEntry?.let { if (it.id == id) it.id = null }
    }

    /** Starts a new draft for [newDraftId]. [previousText] stays one Undo away when it holds writing. */
    fun replace(previousText: String, newText: String, newDraftId: Long?) {
        val previous = entry
        entry = Entry(newDraftId)
        if (previousText.isNotBlank() && previousText != newText) keepUndo(previousText, previous) else clearUndo()
    }

    /** Earlier text of this draft. */
    fun recordUndo(before: String) = keepUndo(before, entry)

    /**
     * Keeps [text], another draft with its own [draftEntry], one Undo away when Undo holds nothing
     * else and the editor shows other text ([shownText]). Returns whether it was kept.
     */
    fun offerOtherDraft(text: String, draftEntry: Entry, shownText: String): Boolean {
        if (undoText != null || text.isBlank() || text == shownText) return false
        keepUndo(text, draftEntry)
        return true
    }

    /** Puts back a saved Undo; text of another draft gets an entry of its own. */
    fun restoreUndo(text: String, id: Long?, otherDraft: Boolean) =
        keepUndo(text, if (otherDraft) Entry(id) else entry)

    fun clearUndo() {
        undoText = null
        undoEntry = null
    }

    /** The text to put back, or null. Text of another draft reopens that draft with its entry. */
    fun undo(): String? {
        val text = undoText ?: return null
        undoEntry?.let { entry = it }
        clearUndo()
        return text
    }

    private fun keepUndo(text: String, owner: Entry) {
        undoText = text
        undoEntry = owner
    }
}
