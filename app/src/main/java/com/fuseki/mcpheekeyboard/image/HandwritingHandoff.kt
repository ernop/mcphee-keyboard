package com.fuseki.mcpheekeyboard.image

/**
 * Process-local handoff between [com.fuseki.mcpheekeyboard.KeyboardService],
 * [com.fuseki.mcpheekeyboard.writing.WritingComposerActivity], and [HandwritingOutputActivity]
 * so opening Handwritten PNG Studio carries the typed text and host app context, and tapping
 * `Send PNG` commits the generated PNG straight back into the active host app via `commitContent`.
 */
object HandwritingHandoff {

    enum class InitialMode { LOCAL, AI }

    data class LaunchContext(
        val hostPackage: String?,
        val hostFieldId: Int,
        val text: String,
        val initialMode: InitialMode = InitialMode.LOCAL,
        val launchedAtMs: Long = System.currentTimeMillis(),
    )

    data class PendingPngReturn(
        val hostPackage: String?,
        val hostFieldId: Int,
        val pngFilePath: String,
        val label: String,
        val returnedAtMs: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var launchContext: LaunchContext? = null

    @Volatile
    private var pendingPngReturn: PendingPngReturn? = null

    fun setLaunchContext(ctx: LaunchContext) {
        launchContext = ctx
    }

    fun consumeLaunchContext(): LaunchContext? {
        val current = launchContext
        launchContext = null
        return current
    }

    fun setPendingPngReturn(ret: PendingPngReturn) {
        pendingPngReturn = ret
    }

    fun peekPendingPngReturn(): PendingPngReturn? = pendingPngReturn

    fun clearPendingPngReturn() {
        pendingPngReturn = null
    }
}
