package com.fuseki.mcpheekeyboard.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.FileProvider
import com.fuseki.mcpheekeyboard.image.PngStorageHelper
import com.fuseki.mcpheekeyboard.toldWhenNotStored
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Coordinates system clipboard monitoring and persistent SQLite clip history.
 * Never logs clip text to Logcat; logs only bounded status/error codes.
 */
class ClipboardRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val toTell = Channel<String>(Channel.UNLIMITED)

    /** What the keyboard has to say, once each, about clips and phrases that could not be kept or read. */
    val notices: Flow<String> = toTell.receiveAsFlow()

    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + toldWhenNotStored { toTell.trySend("Clip not saved: $it") })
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

    private val lastCopy = LastSeenCopy()

    private val imagesDir: File
        get() = File(appContext.filesDir, IMAGE_DIR_NAME).apply { mkdirs() }

    private val _hasPrimaryClip = MutableStateFlow(false)
    val hasPrimaryClip: StateFlow<Boolean> = _hasPrimaryClip.asStateFlow()

    /** The text of the current clip when its app has marked it as private, else null. Kept in memory only. */
    var privateClip: String? = null
        private set

    fun refreshAvailability() {
        _hasPrimaryClip.value = systemClipboard.hasPrimaryClip()
        privateClip = if (hasSensitivePrimaryClip()) primaryClipText() else null
    }

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        refreshAvailability()
        captureCurrentClipboard(sourceApp = null)
    }

    init {
        systemClipboard.addPrimaryClipChangedListener(clipListener)
        scope.launch {
            refreshRecent()
            refreshPhrases()
            if (store.replaced) toTell.trySend("Clips and phrases damaged: old file kept, new one in use")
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

    /**
     * Records the current OS primary clip's timestamp and digest so it stays excluded across field changes.
     * A copy already seen in an ordinary field is not private: copied again, it has to be taken again.
     */
    fun markCurrentClipboardSuppressed() {
        val descTimestamp = try {
            systemClipboard.primaryClipDescription?.timestamp?.takeIf { it > 0L }
        } catch (_: Throwable) {
            null
        }
        val fingerprintText = try {
            val clip = systemClipboard.primaryClip
            if (clip == null || isSensitiveDescription(clip.description) || clip.itemCount == 0) {
                null
            } else {
                val item = clip.getItemAt(0)
                item.uri?.toString()?.takeIf { it.isNotBlank() }
                    ?: item.coerceToText(appContext)?.toString()
            }
        } catch (_: Throwable) {
            null
        }
        if (lastCopy.isLastSeen(descTimestamp, fingerprintText)) return
        if (descTimestamp != null || !fingerprintText.isNullOrBlank()) {
            suppressionTracker.suppressClip(timestampMs = descTimestamp, text = fingerprintText)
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
        val clip = try {
            systemClipboard.primaryClip ?: return
        } catch (se: SecurityException) {
            Log.w(TAG, "Clipboard access denied by OS background restriction")
            return
        } catch (t: Throwable) {
            Log.e(TAG, "Clipboard read error: ${t.javaClass.simpleName}")
            return
        }
        if (isSensitiveDescription(clip.description) || clip.itemCount == 0) return
        val clipTimestamp = clip.description.timestamp.takeIf { it > 0L }
        val item = clip.getItemAt(0)
        val itemUriStr = item.uri?.toString()
        if (detectImageMime(clip.description, item.uri) != null) {
            if (suppressionTracker.shouldSuppress(clipTimestamp, itemUriStr)) return
            val imageCapture = openPrimaryImageStream(clip.description, item)
            if (imageCapture != null) {
                suppressionTracker.onNormalClipObserved(clipTimestamp, itemUriStr)
                val (stream, mime, uriKey) = imageCapture
                if (!lastCopy.markSeen(clip.description.timestamp, uriKey)) {
                    runCatching { stream.close() }
                    return
                }
                scope.launch { readImage(stream)?.let { keepImage(it, mime, sourceApp) } }
            }
            return
        }

        val text = try {
            item.coerceToText(appContext)?.toString()
        } catch (se: SecurityException) {
            Log.w(TAG, "Clipboard text read denied by OS")
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Clipboard text coerce error: ${t.javaClass.simpleName}")
            null
        } ?: return

        if (text.isBlank()) return
        if (isEphemeralBrowserBlobUrl(text)) return
        if (suppressionTracker.shouldSuppress(clipTimestamp, text)) return
        suppressionTracker.onNormalClipObserved(clipTimestamp, text)
        if (!lastCopy.markSeen(clip.description.timestamp, text)) return

        keepText(text, sourceApp)
    }

    private fun keepText(text: String, sourceApp: String?) {
        scope.launch {
            store.saveOrBump(text, sourceApp, maxHistorySize)
            refreshRecent()
        }
    }

    /** Returns true when the current OS primary clip holds a non-sensitive, non-suppressed image URI. */
    fun hasImagePrimaryClip(): Boolean {
        return try {
            val clip = systemClipboard.primaryClip ?: return false
            if (isSensitiveDescription(clip.description) || clip.itemCount == 0) return false
            val clipTimestamp = clip.description.timestamp.takeIf { it > 0L }
            val item = clip.getItemAt(0)
            if (suppressionTracker.shouldSuppress(clipTimestamp, item.uri?.toString())) return false
            detectImageMime(clip.description, item.uri) != null
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Immediately captures the current OS primary clipboard image (if present) and returns the
     * persisted [ClipItem], so tapping Row 1 Paste right after copying an image works in 1 tap.
     */
    suspend fun capturePrimaryImageNow(sourceApp: String?): ClipItem? {
        if (suppressAutomaticCapture) return null
        val clip = runCatching { systemClipboard.primaryClip }.getOrNull() ?: return null
        if (isSensitiveDescription(clip.description) || clip.itemCount == 0) return null
        val clipTimestamp = clip.description.timestamp.takeIf { it > 0L }
        val item = clip.getItemAt(0)
        val itemUriStr = item.uri?.toString()
        if (suppressionTracker.shouldSuppress(clipTimestamp, itemUriStr)) return null
        val capture = openPrimaryImageStream(clip.description, item) ?: return null
        suppressionTracker.onNormalClipObserved(clipTimestamp, itemUriStr)
        val (stream, mime, uriKey) = capture
        lastCopy.markSeen(clip.description.timestamp, uriKey)
        return withContext(Dispatchers.IO) { readImage(stream)?.let { keepImage(it, mime, sourceApp) } }
    }

    private fun openPrimaryImageStream(
        desc: ClipDescription,
        item: ClipData.Item,
    ): Triple<InputStream, String, String>? {
        val uri = item.uri ?: return null
        val mime = detectImageMime(desc, uri) ?: return null
        val stream = try {
            appContext.contentResolver.openInputStream(uri)
        } catch (se: SecurityException) {
            Log.w(TAG, "CLIP_IMAGE_OPEN_DENIED")
            null
        } catch (t: Throwable) {
            Log.e(TAG, "CLIP_IMAGE_OPEN_FAILED err=${t.javaClass.simpleName}")
            null
        } ?: return null
        return Triple(stream, mime, uri.toString())
    }

    private fun detectImageMime(desc: ClipDescription, uri: Uri?): String? {
        if (uri == null) return null
        for (i in 0 until desc.mimeTypeCount) {
            val mt = desc.getMimeType(i)?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
            if (mt.startsWith("image/") && mt != "image/*") return mt
        }
        val resolved = runCatching { appContext.contentResolver.getType(uri) }
            .getOrNull()?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        if (resolved.startsWith("image/") && resolved != "image/*") return resolved
        for (i in 0 until desc.mimeTypeCount) {
            val mt = desc.getMimeType(i)?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
            if (mt == "image/*") return "image/png"
        }
        return null
    }

    /** The picture another app offers, or null when that app does not deliver it. */
    private fun readImage(stream: InputStream): ByteArray? = runCatching {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_IMAGE_BYTES) {
                    Log.w(TAG, "CLIP_IMAGE_TOO_LARGE bytes>$MAX_IMAGE_BYTES")
                    return null
                }
                out.write(buf, 0, n)
            }
            out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }.onFailure { Log.e(TAG, "CLIP_IMAGE_READ_FAILED err=${it.javaClass.simpleName}") }.getOrNull()

    private fun keepImage(bytes: ByteArray, mime: String, sourceApp: String?): ClipItem {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val effectiveMime = bounds.outMimeType
            ?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?.lowercase(Locale.US)
            ?: mime
        val ext = ClipItem.imageExtensionForMime(effectiveMime)
        val shaHex = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .take(12)
            .joinToString("") { "%02x".format(it) }
        val targetFile = File(imagesDir, "$shaHex.$ext")
        if (!targetFile.exists() || targetFile.length() != bytes.size.toLong()) {
            PngStorageHelper.writeInPlace(targetFile) { it.writeBytes(bytes) }
        }
        val (saved, evictedPaths) = store.saveOrBumpImage(
            imagePath = targetFile.absolutePath,
            mimeType = effectiveMime,
            imageWidth = bounds.outWidth.coerceAtLeast(0),
            imageHeight = bounds.outHeight.coerceAtLeast(0),
            sourceApp = sourceApp,
            maxUnpinnedImages = MAX_UNPINNED_IMAGES,
        )
        for (evicted in evictedPaths) {
            if (evicted != targetFile.absolutePath) {
                runCatching { File(evicted).delete() }
            }
        }
        refreshRecent()
        return saved
    }

    fun getFileProviderUri(clip: ClipItem): Uri? {
        val path = clip.imagePath ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        }.onFailure { err ->
            Log.e(TAG, "CLIP_FILE_PROVIDER_FAILED err=${err.javaClass.simpleName}")
        }.getOrNull()
    }

    /** Counts as a new copy, which moves the image to the top: only the newest unpinned images are kept. */
    fun copyImageToSystemClipboard(uri: Uri) {
        systemClipboard.setPrimaryClip(ClipData.newUri(appContext.contentResolver, "McPhee Image", uri))
    }

    /**
     * Returns true when the current OS primary clip carries Android's sensitive flag (password/OTP),
     * or fails closed (returns true) when clipboard metadata cannot be inspected.
     */
    fun hasSensitivePrimaryClip(): Boolean {
        return try {
            isSensitiveDescription(systemClipboard.primaryClipDescription)
        } catch (t: Throwable) {
            Log.w(TAG, "CLIP_SENSITIVE_CHECK_FAIL_CLOSED err=${t.javaClass.simpleName}")
            true
        }
    }

    /** The text of the current OS primary clip as a paste writes it, one item below the other; null when it cannot be read. */
    fun primaryClipText(): String? = try {
        systemClipboard.primaryClip?.let { clip ->
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text }.joinToString("\n")
        }
    } catch (t: Throwable) {
        Log.e(TAG, "Clipboard text read error: ${t.javaClass.simpleName}")
        null
    }

    suspend fun getRecentClips(limit: Int = 8): List<ClipItem> = withContext(Dispatchers.IO) {
        store.getRecent(limit)
    }

    /** The clips whose line in the history contains [query]; all of them for a blank one. */
    suspend fun searchClips(query: String): List<ClipItem> = withContext(Dispatchers.IO) {
        store.getAll().filter { it.isFoundBy(query) }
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
        val deletedPath = store.deleteById(clipId)
        if (!deletedPath.isNullOrBlank()) {
            runCatching { File(deletedPath).delete() }
        }
        refreshRecent()
    }

    suspend fun clearUnpinned() = withContext(Dispatchers.IO) {
        val deletedPaths = store.clearUnpinned()
        for (path in deletedPaths) {
            runCatching { File(path).delete() }
        }
        refreshRecent()
    }

    fun copyToSystemClipboard(content: String, sensitive: Boolean = false): Boolean {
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
        }
        systemClipboard.setPrimaryClip(clip)
        val live = systemClipboard.primaryClip ?: return false
        if (live.itemCount != 1) return false
        if (!matchesCopy(content, sensitive, live.getItemAt(0).text, isSensitiveDescription(live.description))) {
            return false
        }
        if (sensitive) {
            suppressionTracker.suppressClip(live.description.timestamp, content)
        } else {
            lastCopy.markSeen(live.description.timestamp, content)
        }
        _hasPrimaryClip.value = true
        return true
    }

    /** History receives only confirmed, non-private copies. */
    fun copyAndRecord(content: String, sourceApp: String?): Boolean {
        if (content.isEmpty() || !copyToSystemClipboard(content)) return false
        if (content.isNotBlank()) keepText(content, sourceApp)
        return true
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
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_UNPINNED_IMAGES = 30
        private const val IMAGE_DIR_NAME = "clipboard_images"
        const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

        fun isSensitiveClipFlag(isSensitiveExtra: Boolean, legacySensitiveExtra: Boolean): Boolean =
            isSensitiveExtra || legacySensitiveExtra

        /** Browser `URL.createObjectURL(...)` strings are tab-local RAM handles and unusable in other apps. */
        fun isEphemeralBrowserBlobUrl(text: String): Boolean =
            text.trimStart().startsWith("blob:", ignoreCase = true)

        internal fun matchesCopy(expected: String, sensitive: Boolean, actual: CharSequence?, marked: Boolean) =
            actual?.toString() == expected && marked == sensitive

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
