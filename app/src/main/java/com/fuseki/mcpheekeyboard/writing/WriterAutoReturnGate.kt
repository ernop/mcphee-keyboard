package com.fuseki.mcpheekeyboard.writing

/**
 * Which editor may take a Writer draft back without a tap. Several editors can share an app, a
 * field id and the text Writer opened with (two empty compose boxes, or fields without an id), so
 * the automatic return belongs to one editor session: the first editor another app starts after
 * Send Back, and only when it is the draft's own field. This app's own editors, Writer's included,
 * and window-focus starts without an editor do not count. Any other editor ends the automatic
 * return, and the draft waits for Apply Writer.
 */
internal class WriterAutoReturnGate {
    private var session = 0L
    private var tracked: WriterHandoff.PendingReturn? = null
    private var claim = UNCLAIMED

    /**
     * Reports an input start; [sameEditor] marks a restart of the editor already started, which
     * stays the same session. Returns true when this start ends the automatic return of [pending].
     */
    fun onInputStart(
        pending: WriterHandoff.PendingReturn?,
        pkg: String?,
        fieldId: Int,
        isEditor: Boolean,
        ownApp: Boolean,
        sameEditor: Boolean,
    ): Boolean {
        if (!sameEditor) session++
        if (pending !== tracked) {
            tracked = pending
            claim = UNCLAIMED
        }
        if (pending == null || ownApp || !isEditor || claim == ENDED || claim == session) return false
        if (claim == UNCLAIMED && pkg == pending.hostPackage && fieldId == pending.hostFieldId) {
            claim = session
            return false
        }
        claim = ENDED
        return true
    }

    /** Whether [pending] may be written back without a tap in the editor started last. */
    fun allows(pending: WriterHandoff.PendingReturn): Boolean =
        pending === tracked && claim == session

    private companion object {
        const val UNCLAIMED = -1L
        const val ENDED = -2L
    }
}
