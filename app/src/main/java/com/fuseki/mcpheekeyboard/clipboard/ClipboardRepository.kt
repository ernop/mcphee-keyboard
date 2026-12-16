package com.fuseki.mcpheekeyboard.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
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

    private val _phrases = MutableStateFlow<List<PhraseItem>>(emptyList())
    val phrases: StateFlow<List<PhraseItem>> = _phrases.asStateFlow()

    // 0 = keep ALL clips forever in SQLite (no automatic pruning).
    @Volatile
    var maxHistorySize: Int = UNLIMITED_HISTORY

    // True while the active IME input field is a password or incognito field.
    @Volatile
    private var suppressAutomaticCapture: Boolean = false

    private val suppressionTracker = ClipboardSuppressionTracker()

    @Volatile
    private var lastCapturedText: String? = null

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        captureCurrentClipboard(sourceApp = null)
    }

    init {
        systemClipboard.addPrimaryClipChangedListener(clipListener)
        scope.launch {
            runCatching {
                refreshRecent()
                refreshPhrases()
            }.onFailure { err ->
                Log.e(TAG, "CLIP_INIT_REFRESH_FAILED err=${err.javaClass.simpleName}")
            }
        }
    }

    /**
     * Updates incognito/password suppression. When leaving a suppressed field, fingerprints the
     * current primary clip first so an unmarked host Cut/Copy never leaks into SQLite on the next field.
     */
    fun setAutomaticCaptureSuppressed(suppressed: Boolean) {
        val wasSuppressed = suppressAutomaticCapture
        if (wasSuppressed && !suppressed) {
            markCurrentClipboardSuppressed()
        }
        suppressAutomaticCapture = suppressed
    }

    /** Pre-suppresses known text (by SHA-256 digest only) before delegating Cut/Copy to a host app. */
    fun suppressContent(content: String?) {
        if (content.isNullOrBlank()) return
        suppressionTracker.suppressClip(timestampMs = null, text = content)
    }

    /** Records the current OS primary clip's timestamp and digest so it stays excluded across field changes. */
    fun markCurrentClipboardSuppressed() {
        val descTimestamp = try {
            systemClipboard.primaryClipDescription?.timestamp?.takeIf { it > 0L }
        } catch (_: Throwable) {
            null
        }
        val text = try {
            val clip = systemClipboard.primaryClip
            if (clip == null || isSensitiveDescription(clip.description) || clip.itemCount == 0) {
                null
            } else {
                clip.getItemAt(0).coerceToText(appContext)?.toString()
            }
        } catch (_: Throwable) {
            null
        }
        if (descTimestamp != null || !text.isNullOrBlank()) {
            suppressionTracker.suppressClip(timestampMs = descTimestamp, text = text)
        }
    }

    /**
     * Reads the current system clipboard when the IME has focus/visibility.
     * On Android 10+, IMEs can only read the clipboard while their window has input focus.
     * Skips clips marked sensitive (`EXTRA_IS_SENSITIVE`) before coercing text, skips automatic
     * capture while focused on password or incognito fields (fingerprinting any clip created there),
     * and preserves exclusion for suppressed clips across subsequent field switches.
     */
    fun captureCurrentClipboard(sourceApp: String?) {
        if (suppressAutomaticCapture) {
            markCurrentClipboardSuppressed()
            return
        }
        var clipTimestamp: Long? = null
        val text = try {
            val clip = systemClipboard.primaryClip ?: return
            if (isSensitiveDescription(clip.description)) return
            clipTimestamp = clip.description.timestamp.takeIf { it > 0L }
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
        if (isEphemeralBrowserBlobUrl(text)) return
        if (suppressionTracker.shouldSuppress(clipTimestamp, text)) return
        suppressionTracker.onNormalClipObserved(clipTimestamp, text)
        if (text == lastCapturedText) return
        lastCapturedText = text

        scope.launch {
            runCatching {
                store.saveOrBump(text, sourceApp, maxHistorySize)
                refreshRecent()
            }.onFailure { err ->
                Log.e(TAG, "CLIP_SAVE_FAILED err=${err.javaClass.simpleName}")
            }
        }
    }

    /** Returns true when the current OS primary clip carries Android's sensitive flag (password/OTP). */
    fun hasSensitivePrimaryClip(): Boolean {
        return try {
            isSensitiveDescription(systemClipboard.primaryClipDescription)
        } catch (_: Throwable) {
            false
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

    fun copyToSystemClipboard(content: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText("McPhee Keyboard", content)
        if (sensitive) {
            val extras = PersistableBundle().apply {
                putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clip.description.extras = extras
            suppressionTracker.suppressClip(timestampMs = null, text = content)
        } else {
            lastCapturedText = content
        }
        systemClipboard.setPrimaryClip(clip)
        if (sensitive) {
            markCurrentClipboardSuppressed()
        }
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

    suspend fun savePhrase(shortcut: String, body: String): Long = withContext(Dispatchers.IO) {
        val id = store.savePhrase(shortcut, body)
        refreshPhrases()
        id
    }

    suspend fun togglePhrasePinned(phraseId: Long): Boolean = withContext(Dispatchers.IO) {
        val next = store.togglePhrasePin(phraseId)
        refreshPhrases()
        next
    }

    suspend fun deletePhrase(phraseId: Long) = withContext(Dispatchers.IO) {
        store.deletePhrase(phraseId)
        refreshPhrases()
    }

    private fun refreshRecent() {
        _recentClips.value = store.getRecent(DRAWER_LIMIT)
    }

    private fun refreshPhrases() {
        _phrases.value = store.getAllPhrases()
    }

    companion object {
        private const val TAG = "ClipboardRepository"
        private const val UNLIMITED_HISTORY = 0
        private const val DRAWER_LIMIT = 200
        private const val MAX_CLIP_CHARS = 65_536
        const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

        fun isSensitiveClipFlag(isSensitiveExtra: Boolean, legacySensitiveExtra: Boolean): Boolean =
            isSensitiveExtra || legacySensitiveExtra

        /** Browser `URL.createObjectURL(...)` strings are tab-local RAM handles and unusable in other apps. */
        fun isEphemeralBrowserBlobUrl(text: String): Boolean =
            text.trimStart().startsWith("blob:", ignoreCase = true)

        internal fun isSensitiveDescription(desc: ClipDescription?): Boolean {
            val extras = desc?.extras ?: return false
            val apiFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)
            } else {
                false
            }
            val compatFlag = extras.getBoolean(EXTRA_IS_SENSITIVE_COMPAT, false)
            return isSensitiveClipFlag(apiFlag, compatFlag)
        }

        @Volatile
        private var instance: ClipboardRepository? = null

        fun getInstance(context: Context): ClipboardRepository {
            return instance ?: synchronized(this) {
                instance ?: ClipboardRepository(context).also { instance = it }
            }
        }
    }
}
