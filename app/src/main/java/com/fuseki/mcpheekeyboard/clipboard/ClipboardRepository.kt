package com.fuseki.mcpheekeyboard.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates system clipboard monitoring and persistent SQLite clip history.
 * Never logs clip text to Logcat; logs only bounded status/error codes.
 */
class ClipboardRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = ClipboardStore(appContext)
    private val systemClipboard =
        appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val _recentClips = MutableStateFlow<List<ClipItem>>(emptyList())
    val recentClips: StateFlow<List<ClipItem>> = _recentClips.asStateFlow()

    @Volatile
    var maxHistorySize: Int = DEFAULT_MAX_UNPINNED

    @Volatile
    private var lastCapturedText: String? = null

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentClipboard(sourceApp = null)
    }

    init {
        systemClipboard.addPrimaryClipChangedListener(clipListener)
        scope.launch {
            refreshRecent()
        }
    }

    /**
     * Reads the current system clipboard when the IME has focus/visibility.
     * On Android 10+, IMEs can only read the clipboard while their window has input focus.
     */
    fun captureCurrentClipboard(sourceApp: String?) {
        val text = try {
            val clip = systemClipboard.primaryClip ?: return
            if (clip.itemCount == 0) return
            clip.getItemAt(0).coerceToText(appContext)?.toString()
        } catch (se: SecurityException) {
            Log.w(TAG, "Clipboard access denied by OS background restriction")
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Clipboard read error: ${t.javaClass.simpleName}")
            null
        } ?: return

        if (text.isBlank()) return
        if (text.length > MAX_CLIP_CHARS) return
        if (text == lastCapturedText) return
        lastCapturedText = text

        scope.launch {
            store.saveOrBump(text, sourceApp, maxHistorySize)
            refreshRecent()
        }
    }

    suspend fun getAllClips(): List<ClipItem> = withContext(Dispatchers.IO) {
        store.getAll()
    }

    suspend fun getRecentClips(limit: Int = 8): List<ClipItem> = withContext(Dispatchers.IO) {
        store.getRecent(limit)
    }

    suspend fun searchClips(query: String): List<ClipItem> = withContext(Dispatchers.IO) {
        store.search(query)
    }

    suspend fun getLastClip(): ClipItem? = withContext(Dispatchers.IO) {
        store.getLastClip()
    }

    suspend fun togglePinned(clipId: Long): Boolean = withContext(Dispatchers.IO) {
        val next = store.togglePin(clipId)
        refreshRecent()
        next
    }

    suspend fun deleteClip(clipId: Long) = withContext(Dispatchers.IO) {
        store.deleteById(clipId)
        refreshRecent()
    }

    suspend fun clearUnpinned() = withContext(Dispatchers.IO) {
        store.clearUnpinned()
        refreshRecent()
    }

    fun copyToSystemClipboard(content: String) {
        lastCapturedText = content
        val clip = ClipData.newPlainText("McPhee Keyboard", content)
        systemClipboard.setPrimaryClip(clip)
    }

    /** Copies [content] to the system clipboard and stores/bumps it in persistent paste history. */
    fun copyAndRecord(content: String, sourceApp: String?) {
        if (content.isEmpty()) return
        lastCapturedText = content
        val clip = ClipData.newPlainText("McPhee Keyboard", content)
        systemClipboard.setPrimaryClip(clip)
        if (content.isNotBlank() && content.length <= MAX_CLIP_CHARS) {
            scope.launch {
                store.saveOrBump(content, sourceApp, maxHistorySize)
                refreshRecent()
            }
        }
    }

    private fun refreshRecent() {
        _recentClips.value = store.getRecent(QUICK_BAR_LIMIT)
    }

    companion object {
        private const val TAG = "ClipboardRepository"
        private const val DEFAULT_MAX_UNPINNED = 150
        private const val QUICK_BAR_LIMIT = 15
        private const val MAX_CLIP_CHARS = 65_536

        @Volatile
        private var instance: ClipboardRepository? = null

        fun getInstance(context: Context): ClipboardRepository {
            return instance ?: synchronized(this) {
                instance ?: ClipboardRepository(context).also { instance = it }
            }
        }
    }
}
