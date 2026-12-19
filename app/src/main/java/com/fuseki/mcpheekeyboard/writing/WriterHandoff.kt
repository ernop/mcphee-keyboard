package com.fuseki.mcpheekeyboard.writing

/**
 * Process-local handoff between [com.fuseki.mcpheekeyboard.KeyboardService] and
 * [WritingComposerActivity] so opening Full-Screen Writer pulls the active host field cleanly
 * and tapping `Send Back` returns the edited text fail-closed (never silently overwriting
 * an unrelated field).
 */
object WriterHandoff {

    data class LaunchContext(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val caretStart: Int,
        val caretEnd: Int,
        val profile: String,
        val launchedAtMs: Long = System.currentTimeMillis(),
    )

    data class PendingReturn(
        val hostPackage: String?,
        val hostFieldId: Int,
        val originalText: String,
        val editedText: String,
        val returnedAtMs: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var launchContext: LaunchContext? = null

    @Volatile
    private var pendingReturn: PendingReturn? = null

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

    fun clearPendingReturn() {
        pendingReturn = null
    }
}
