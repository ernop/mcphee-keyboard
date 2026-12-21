package com.fuseki.mcpheekeyboard.writing

/**
 * Process-local handoff between [com.fuseki.mcpheekeyboard.KeyboardService] and
 * [WritingComposerActivity]. Opening Full-Screen Writer carries the host field's whole text, and
 * `Send Back` leaves the edited text pending until the keyboard reads the host field back as that
 * text. The keyboard reads and replaces host fields only through
 * [com.fuseki.mcpheekeyboard.mcphee.FieldEditing]'s whole-field proof, never through a window that
 * may be partial.
 */
object WriterHandoff {

    /** [originalText] is the host field's whole text, proven complete when Writer opened. */
    data class LaunchContext(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val caretStart: Int,
        val caretEnd: Int,
        val profile: String,
        val launchedAtMs: Long = System.currentTimeMillis(),
    )

    /**
     * A sent-back draft waiting to reach its field. It stays until delivered or replaced by a newer
     * Send Back; [draftEntry] is its Writing Archive entry, so reopening the draft keeps updating it.
     */
    data class PendingReturn(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val editedText: String,
        val draftEntry: WriterDraftSession.Entry,
        val returnedAtMs: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var launchContext: LaunchContext? = null

    @Volatile
    private var pendingReturn: PendingReturn? = null

    /**
     * Which editor may take [pendingReturn] back without a tap. Kept here, for as long as the
     * pending draft lives, so a recreated keyboard service cannot start the automatic return over.
     */
    internal val autoReturnGate = WriterAutoReturnGate()

    fun setLaunchContext(ctx: LaunchContext) {
        launchContext = ctx
    }

    fun consumeLaunchContext(): LaunchContext? {
        val current = launchContext
        launchContext = null
        return current
    }

    fun setPendingReturn(ret: PendingReturn) {
        pendingReturn = ret
    }

    fun peekPendingReturn(): PendingReturn? = pendingReturn

    /** Clears the pending draft only if it is still [expected], never a newer Send Back. */
    fun clearPendingReturnIfMatches(expected: PendingReturn): Boolean {
        if (pendingReturn != expected) return false
        pendingReturn = null
        return true
    }
}
