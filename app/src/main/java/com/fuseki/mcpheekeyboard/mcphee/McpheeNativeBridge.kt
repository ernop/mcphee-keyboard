package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.lang.ref.PhantomReference
import java.lang.ref.ReferenceQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * API-28-compatible native handle reaper (since `java.lang.ref.Cleaner` requires API 33+).
 * Owners may still call `close()` explicitly; if GC collects an unclosed wrapper (e.g. in tests
 * or replaced `PersonalTypingModel` instances), the daemon thread frees the native handle once.
 */
internal object NativeHandleReaper {

    internal class Cleanup(
        private val destroyFn: (Long) -> Unit,
        private val handle: Long,
    ) {
        private val freed = AtomicBoolean(false)

        fun freeOnce() {
            if (handle > 0L && freed.compareAndSet(false, true)) {
                runCatching { destroyFn(handle) }
            }
        }
    }

    private class HandleRef(
        referent: Any,
        queue: ReferenceQueue<Any>,
        val cleanup: Cleanup,
    ) : PhantomReference<Any>(referent, queue)

    private val queue = ReferenceQueue<Any>()
    private val live = ConcurrentHashMap.newKeySet<HandleRef>()

    init {
        Thread(
            {
                while (true) {
                    val ref = try {
                        queue.remove() as? HandleRef
                    } catch (_: InterruptedException) {
                        continue
                    }
                    if (ref != null) {
                        live.remove(ref)
                        ref.cleanup.freeOnce()
                    }
                }
            },
            "mcphee-native-reaper",
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun register(owner: Any, handle: Long, destroyFn: (Long) -> Unit): Cleanup {
        val cleanup = Cleanup(destroyFn, handle)
        if (handle > 0L) {
            live.add(HandleRef(owner, queue, cleanup))
        }
        return cleanup
    }
}

/**
 * Single unified JNI bridge to `libmcphee_jni.so` (canonical Rust `mcphee-core` + `mcphee-typing` +
 * `harper-core`).
 *
 * - On Android (ART/Dalvik): loads `libmcphee_jni.so` from `jniLibs/arm64-v8a/` via `System.loadLibrary`.
 * - On host JVM tests: loads `mcphee-jni/target/release/libmcphee_jni.so` via `System.load`.
 * Fails loudly if the native library is missing or if a native call fails.
 */
object McpheeNativeBridge {

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    private data class DispatchEnvelope(
        val ok: Boolean = false,
        val result: JsonElement? = null,
        val error: String? = null,
    )

    private val loadLock = Any()

    @Volatile
    private var loaded = false

    val isLoaded: Boolean get() = loaded

    fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            loadNativeLibrary()
            loaded = true
        }
    }

    /**
     * Replaces any unpaired UTF-16 surrogate with U+FFFD (1 UTF-16 code unit -> 1 UTF-16 code unit)
     * before JNI UTF-8 conversion so valid surrogate pairs stay intact and every subsequent UTF-16
     * offset returned by Rust maps 1:1 onto the original Java/Kotlin [String].
     */
    internal fun sanitizeUnpairedSurrogatesPreservingOffsets(text: String): String {
        var sb: StringBuilder? = null
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < n && Character.isLowSurrogate(text[i + 1])) {
                    sb?.append(ch)?.append(text[i + 1])
                    i += 2
                } else {
                    if (sb == null) {
                        sb = StringBuilder(n)
                        sb.append(text, 0, i)
                    }
                    sb.append('\uFFFD')
                    i += 1
                }
            } else if (Character.isLowSurrogate(ch)) {
                if (sb == null) {
                    sb = StringBuilder(n)
                    sb.append(text, 0, i)
                }
                sb.append('\uFFFD')
                i += 1
            } else {
                sb?.append(ch)
                i += 1
            }
        }
        return sb?.toString() ?: text
    }

    private fun unwrapEnvelope(raw: String?, context: String): JsonElement? {
        if (raw == null) throw IllegalStateException("MCPHEE_JNI_NULL: $context")
        val env = json.decodeFromString<DispatchEnvelope>(raw)
        if (!env.ok) {
            val err = env.error ?: "unknown error"
            throw IllegalStateException("MCPHEE_JNI_CMD_FAILED ($context): $err")
        }
        return env.result
    }

    fun buildDigest(): String {
        ensureLoaded()
        return nativeBuildDigest()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("MCPHEE_JNI_DIGEST_EMPTY")
    }

    // ---------- McPheeEngine & SharedAssets ----------

    fun createEngine(): Long {
        ensureLoaded()
        val h = nativeCreateEngine()
        check(h > 0L) { "MCPHEE_JNI_CREATE_ENGINE_FAILED" }
        return h
    }

    fun destroyEngine(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroyEngine(handle)
        }
    }

    fun attachHunspell(engineHandle: Long, is2026: Boolean, dictHandle: Long) {
        ensureLoaded()
        val ok = nativeEngineAttachHunspell(engineHandle, is2026, dictHandle)
        check(ok) { "MCPHEE_JNI_ATTACH_HUNSPELL_FAILED (engine=$engineHandle, is2026=$is2026, dict=$dictHandle)" }
    }

    fun createSharedAssets(
        en30kBytes: ByteArray,
        bigramsBytes: ByteArray,
        namesBytes: ByteArray,
        hunspellHandle: Long,
    ): Long {
        ensureLoaded()
        val h = nativeCreateSharedAssets(en30kBytes, bigramsBytes, namesBytes, hunspellHandle)
        check(h > 0L) { "MCPHEE_JNI_CREATE_SHARED_ASSETS_FAILED" }
        return h
    }

    fun destroySharedAssets(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroySharedAssets(handle)
        }
    }

    fun engineAttachSharedAssets(engineHandle: Long, sharedHandle: Long) {
        ensureLoaded()
        val ok = nativeEngineAttachSharedAssets(engineHandle, sharedHandle)
        check(ok) { "MCPHEE_JNI_ATTACH_SHARED_ASSETS_FAILED (engine=$engineHandle, shared=$sharedHandle)" }
    }

    fun loadAsset(engineHandle: Long, kind: String, data: ByteArray): JsonElement {
        ensureLoaded()
        val raw = nativeLoadAsset(engineHandle, kind, data)
            ?: throw IllegalStateException("MCPHEE_JNI_LOAD_ASSET_NULL: kind=$kind")
        val env = json.decodeFromString<DispatchEnvelope>(raw)
        if (!env.ok) {
            throw IllegalStateException("MCPHEE_JNI_LOAD_ASSET_FAILED ($kind): ${env.error}")
        }
        return env.result ?: JsonObject(emptyMap())
    }

    fun dispatch(engineHandle: Long, cmd: String, args: JsonElement = JsonObject(emptyMap())): JsonElement? {
        ensureLoaded()
        val req = buildJsonObject {
            put("cmd", JsonPrimitive(cmd))
            put("args", args)
        }.toString()
        return unwrapEnvelope(nativeDispatch(engineHandle, req), "dispatch/$cmd")
    }

    // ---------- Hunspell ----------

    fun createHunspell(id: String, affBytes: ByteArray, dicBytes: ByteArray): Long {
        ensureLoaded()
        val h = nativeCreateHunspell(id, affBytes, dicBytes)
        check(h > 0L) { "MCPHEE_JNI_CREATE_HUNSPELL_FAILED (id=$id)" }
        return h
    }

    fun destroyHunspell(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroyHunspell(handle)
        }
    }

    fun hunspellContains(handle: Long, word: String): Boolean {
        ensureLoaded()
        return nativeHunspellContains(handle, sanitizeUnpairedSurrogatesPreservingOffsets(word))
    }

    fun hunspellIsSuggestable(handle: Long, lower: String): Boolean {
        ensureLoaded()
        return nativeHunspellIsSuggestable(handle, sanitizeUnpairedSurrogatesPreservingOffsets(lower))
    }

    fun hunspellHasLowercase(handle: Long, lower: String): Boolean {
        ensureLoaded()
        return nativeHunspellHasLowercase(handle, sanitizeUnpairedSurrogatesPreservingOffsets(lower))
    }

    fun hunspellHasCapitalized(handle: Long, lower: String): Boolean {
        ensureLoaded()
        return nativeHunspellHasCapitalized(handle, sanitizeUnpairedSurrogatesPreservingOffsets(lower))
    }

    fun hunspellCapitalizedDisplay(handle: Long, lower: String): String? {
        ensureLoaded()
        return nativeHunspellCapitalizedDisplay(handle, sanitizeUnpairedSurrogatesPreservingOffsets(lower))
    }

    fun hunspellIsNoSuggestLower(handle: Long, lower: String): Boolean {
        ensureLoaded()
        return nativeHunspellIsNoSuggestLower(handle, sanitizeUnpairedSurrogatesPreservingOffsets(lower))
    }

    fun hunspellClassifyBatch(handle: Long, wordsJoined: String): String {
        ensureLoaded()
        return nativeHunspellClassifyBatch(handle, sanitizeUnpairedSurrogatesPreservingOffsets(wordsJoined))
            ?: throw IllegalStateException("MCPHEE_JNI_CLASSIFY_BATCH_NULL")
    }

    fun hunspellExportSuggestable(handle: Long, minLen: Int, maxLen: Int): String {
        ensureLoaded()
        return nativeHunspellExportSuggestable(handle, minLen, maxLen)
            ?: throw IllegalStateException("MCPHEE_JNI_EXPORT_SUGGESTABLE_NULL")
    }

    fun hunspellExportCapitalized(handle: Long): String {
        ensureLoaded()
        return nativeHunspellExportCapitalized(handle)
            ?: throw IllegalStateException("MCPHEE_JNI_EXPORT_CAPITALIZED_NULL")
    }

    // ---------- PersonalTypingModel ----------

    fun createEmptyPersonalModel(): Long {
        ensureLoaded()
        val h = nativeCreateEmptyPersonalModel()
        check(h > 0L) { "MCPHEE_JNI_CREATE_PERSONAL_MODEL_FAILED" }
        return h
    }

    fun personalModelCollectCandidates(batchJson: String): List<String> {
        ensureLoaded()
        val raw = nativePersonalModelCollectCandidates(sanitizeUnpairedSurrogatesPreservingOffsets(batchJson))
            ?: throw IllegalStateException("MCPHEE_JNI_COLLECT_CANDIDATES_NULL")
        return json.decodeFromString(raw)
    }

    fun buildPersonalModel(
        batchJson: String,
        verifiedWordsJson: String? = null,
        suggesterHandle: Long = 0L,
        customJson: String? = null,
        ignoredJson: String? = null,
        contactsJson: String? = null,
    ): Long {
        ensureLoaded()
        val h = nativeBuildPersonalModel(
            sanitizeUnpairedSurrogatesPreservingOffsets(batchJson),
            verifiedWordsJson?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
            suggesterHandle,
            customJson?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
            ignoredJson?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
            contactsJson?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
        )
        check(h > 0L) { "MCPHEE_JNI_BUILD_PERSONAL_MODEL_FAILED" }
        return h
    }

    fun personalModelWithout(handle: Long, removedJson: String): Long {
        ensureLoaded()
        return nativePersonalModelWithout(handle, sanitizeUnpairedSurrogatesPreservingOffsets(removedJson))
    }

    fun destroyPersonalModel(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroyPersonalModel(handle)
        }
    }

    fun personalModelSummary(handle: Long): String {
        ensureLoaded()
        return nativePersonalModelSummary(handle)
            ?: throw IllegalStateException("MCPHEE_JNI_PERSONAL_SUMMARY_NULL")
    }

    fun personalModelQuery(handle: Long, cmd: String, args: JsonElement = JsonObject(emptyMap())): JsonElement? {
        ensureLoaded()
        val req = buildJsonObject {
            put("cmd", JsonPrimitive(cmd))
            put("args", args)
        }.toString()
        return unwrapEnvelope(
            nativePersonalModelQuery(handle, sanitizeUnpairedSurrogatesPreservingOffsets(req)),
            "personal/$cmd",
        )
    }

    // ---------- SwipeDecoder ----------

    fun createSwipeDecoderFromShared(sharedHandle: Long, geomSpecJson: String?, geomTag: Long): Long {
        ensureLoaded()
        val h = nativeCreateSwipeDecoderFromShared(sharedHandle, geomSpecJson, geomTag)
        check(h > 0L) { "MCPHEE_JNI_CREATE_SWIPE_SHARED_FAILED" }
        return h
    }

    fun createSwipeDecoderFromAssets(
        en30kText: String,
        bigramsText: String,
        hunspellHandle: Long,
        commonNamesText: String,
        geomSpecJson: String?,
        geomTag: Long,
    ): Long {
        ensureLoaded()
        val h = nativeCreateSwipeDecoderFromAssets(
            en30kText,
            bigramsText,
            hunspellHandle,
            commonNamesText,
            geomSpecJson,
            geomTag,
        )
        check(h > 0L) { "MCPHEE_JNI_CREATE_SWIPE_ASSETS_FAILED" }
        return h
    }

    fun destroySwipeDecoder(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroySwipeDecoder(handle)
        }
    }

    fun swipeDecode(
        handle: Long,
        pointsXY: FloatArray,
        previousWord: String?,
        maxResults: Int,
        recentContextJson: String?,
    ): String {
        ensureLoaded()
        return nativeSwipeDecode(
            handle,
            pointsXY,
            previousWord?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
            maxResults,
            recentContextJson?.let(::sanitizeUnpairedSurrogatesPreservingOffsets),
        ) ?: throw IllegalStateException("MCPHEE_JNI_SWIPE_DECODE_NULL")
    }

    fun swipeCommand(handle: Long, cmd: String, args: JsonElement = JsonObject(emptyMap())): JsonElement? {
        ensureLoaded()
        val req = buildJsonObject {
            put("cmd", JsonPrimitive(cmd))
            put("args", args)
        }.toString()
        return unwrapEnvelope(
            nativeSwipeCommand(handle, sanitizeUnpairedSurrogatesPreservingOffsets(req)),
            "swipe/$cmd",
        )
    }

    // ---------- TapWordSuggester ----------

    fun createTapSuggesterFromShared(
        sharedHandle: Long,
        ruleJson: String,
        webListText: String,
        oneLetterText: String,
        geomSpecJson: String?,
    ): Long {
        ensureLoaded()
        val h = nativeCreateTapSuggesterFromShared(sharedHandle, ruleJson, webListText, oneLetterText, geomSpecJson)
        check(h > 0L) { "MCPHEE_JNI_CREATE_TAP_SHARED_FAILED" }
        return h
    }

    fun createTapSuggesterFromAssets(
        en30kText: String,
        bigramsText: String,
        hunspellHandle: Long,
        ruleJson: String,
        commonNamesText: String,
        webListText: String,
        oneLetterText: String,
        geomSpecJson: String?,
    ): Long {
        ensureLoaded()
        val h = nativeCreateTapSuggesterFromAssets(
            en30kText,
            bigramsText,
            hunspellHandle,
            ruleJson,
            commonNamesText,
            webListText,
            oneLetterText,
            geomSpecJson,
        )
        check(h > 0L) { "MCPHEE_JNI_CREATE_TAP_ASSETS_FAILED" }
        return h
    }

    fun destroyTapSuggester(handle: Long) {
        if (handle > 0L && loaded) {
            nativeDestroyTapSuggester(handle)
        }
    }

    fun tapCommand(handle: Long, cmd: String, args: JsonElement = JsonObject(emptyMap())): JsonElement? {
        ensureLoaded()
        val req = buildJsonObject {
            put("cmd", JsonPrimitive(cmd))
            put("args", args)
        }.toString()
        return unwrapEnvelope(
            nativeTapCommand(handle, sanitizeUnpairedSurrogatesPreservingOffsets(req)),
            "tap/$cmd",
        )
    }

    // ---------- Stateless Typing Utilities ----------

    fun typingUtil(cmd: String, args: JsonElement = JsonObject(emptyMap())): JsonElement? {
        ensureLoaded()
        val req = buildJsonObject {
            put("cmd", JsonPrimitive(cmd))
            put("args", args)
        }.toString()
        val raw = nativeTypingUtil(sanitizeUnpairedSurrogatesPreservingOffsets(req))
            ?: throw IllegalStateException("MCPHEE_JNI_TYPING_UTIL_NULL: $cmd")
        val env = json.decodeFromString<DispatchEnvelope>(raw)
        if (!env.ok) {
            val err = env.error ?: "unknown error"
            if (err.startsWith("ONE_LETTER_WORDS_LINE") || err.startsWith("MEANT_WORD_") || err.startsWith("WHILE_TYPING_MISSING")) {
                throw IllegalArgumentException(err)
            }
            throw IllegalStateException("MCPHEE_JNI_CMD_FAILED (typingUtil/$cmd): $err")
        }
        return env.result
    }

    fun placesIn(from: List<String>, to: List<String>): IntArray {
        val args = buildJsonObject {
            put("from", JsonArray(from.map(::JsonPrimitive)))
            put("to", JsonArray(to.map(::JsonPrimitive)))
        }
        val res = typingUtil("placesIn", args) ?: return IntArray(0)
        return json.decodeFromJsonElement<IntArray>(res)
    }

    // ---------- Harper ----------

    fun harperLint(text: String, profile: String): String? {
        ensureLoaded()
        return nativeHarperLint(text, profile)
    }

    fun harperScoreCandidates(prefixClause: String, suffixClause: String, candidatesJson: String): String? {
        ensureLoaded()
        return nativeHarperScoreCandidates(prefixClause, suffixClause, candidatesJson)
    }

    fun harperVersion(): String? {
        ensureLoaded()
        return nativeHarperVersion()
    }

    // ---------- Native declarations ----------

    @JvmStatic
    private external fun nativeBuildDigest(): String?

    @JvmStatic
    private external fun nativeCreateEngine(): Long

    @JvmStatic
    private external fun nativeDestroyEngine(handle: Long)

    @JvmStatic
    private external fun nativeEngineAttachHunspell(engineHandle: Long, is2026: Boolean, dictHandle: Long): Boolean

    @JvmStatic
    private external fun nativeCreateSharedAssets(
        en30kBytes: ByteArray,
        bigramsBytes: ByteArray,
        namesBytes: ByteArray,
        hunspellHandle: Long,
    ): Long

    @JvmStatic
    private external fun nativeDestroySharedAssets(handle: Long)

    @JvmStatic
    private external fun nativeEngineAttachSharedAssets(engineHandle: Long, sharedHandle: Long): Boolean

    @JvmStatic
    private external fun nativeLoadAsset(engineHandle: Long, kind: String, data: ByteArray): String?

    @JvmStatic
    private external fun nativeDispatch(engineHandle: Long, reqJson: String): String?

    @JvmStatic
    private external fun nativeCreateHunspell(id: String, affBytes: ByteArray, dicBytes: ByteArray): Long

    @JvmStatic
    private external fun nativeDestroyHunspell(handle: Long)

    @JvmStatic
    private external fun nativeHunspellContains(handle: Long, word: String): Boolean

    @JvmStatic
    private external fun nativeHunspellIsSuggestable(handle: Long, lower: String): Boolean

    @JvmStatic
    private external fun nativeHunspellHasLowercase(handle: Long, lower: String): Boolean

    @JvmStatic
    private external fun nativeHunspellHasCapitalized(handle: Long, lower: String): Boolean

    @JvmStatic
    private external fun nativeHunspellCapitalizedDisplay(handle: Long, lower: String): String?

    @JvmStatic
    private external fun nativeHunspellIsNoSuggestLower(handle: Long, lower: String): Boolean

    @JvmStatic
    private external fun nativeHunspellClassifyBatch(handle: Long, wordsJoined: String): String?

    @JvmStatic
    private external fun nativeHunspellExportSuggestable(handle: Long, minLen: Int, maxLen: Int): String?

    @JvmStatic
    private external fun nativeHunspellExportCapitalized(handle: Long): String?

    @JvmStatic
    private external fun nativeCreateEmptyPersonalModel(): Long

    @JvmStatic
    private external fun nativePersonalModelCollectCandidates(batchJson: String): String?

    @JvmStatic
    private external fun nativeBuildPersonalModel(
        batchJson: String,
        verifiedWordsJson: String?,
        suggesterHandle: Long,
        customJson: String?,
        ignoredJson: String?,
        contactsJson: String?,
    ): Long

    @JvmStatic
    private external fun nativePersonalModelWithout(handle: Long, removedJson: String): Long

    @JvmStatic
    private external fun nativeDestroyPersonalModel(handle: Long)

    @JvmStatic
    private external fun nativePersonalModelSummary(handle: Long): String?

    @JvmStatic
    private external fun nativePersonalModelQuery(handle: Long, reqJson: String): String?

    @JvmStatic
    private external fun nativeCreateSwipeDecoderFromShared(
        sharedHandle: Long,
        geomSpecJson: String?,
        geomTag: Long,
    ): Long

    @JvmStatic
    private external fun nativeCreateSwipeDecoderFromAssets(
        en30kText: String,
        bigramsText: String,
        hunspellHandle: Long,
        commonNamesText: String,
        geomSpecJson: String?,
        geomTag: Long,
    ): Long

    @JvmStatic
    private external fun nativeDestroySwipeDecoder(handle: Long)

    @JvmStatic
    private external fun nativeSwipeDecode(
        handle: Long,
        pointsXY: FloatArray,
        previousWord: String?,
        maxResults: Int,
        recentContextJson: String?,
    ): String?

    @JvmStatic
    private external fun nativeSwipeCommand(handle: Long, reqJson: String): String?

    @JvmStatic
    private external fun nativeCreateTapSuggesterFromShared(
        sharedHandle: Long,
        ruleJson: String,
        webListText: String,
        oneLetterText: String,
        geomSpecJson: String?,
    ): Long

    @JvmStatic
    private external fun nativeCreateTapSuggesterFromAssets(
        en30kText: String,
        bigramsText: String,
        hunspellHandle: Long,
        ruleJson: String,
        commonNamesText: String,
        webListText: String,
        oneLetterText: String,
        geomSpecJson: String?,
    ): Long

    @JvmStatic
    private external fun nativeDestroyTapSuggester(handle: Long)

    @JvmStatic
    private external fun nativeTapCommand(handle: Long, reqJson: String): String?

    @JvmStatic
    private external fun nativeTypingUtil(reqJson: String): String?

    @JvmStatic
    private external fun nativeHarperLint(text: String, profile: String): String?

    @JvmStatic
    private external fun nativeHarperScoreCandidates(
        prefixClause: String,
        suffixClause: String,
        candidatesJson: String,
    ): String?

    @JvmStatic
    private external fun nativeHarperVersion(): String?

    private fun loadNativeLibrary() {
        val vmName = System.getProperty("java.vm.name").orEmpty()
        if (vmName.equals("Dalvik", ignoreCase = true)) {
            System.loadLibrary("mcphee_jni")
            return
        }
        val candidates = listOf(
            File("mcphee-jni/target/release/libmcphee_jni.so"),
            File("../mcphee-jni/target/release/libmcphee_jni.so"),
        )
        val hostLib = candidates.firstOrNull { it.isFile }
            ?: throw UnsatisfiedLinkError(
                "MCPHEE_HOST_LIB_MISSING: build host native lib with ./scripts/build-mcphee-jni.sh " +
                    "(checked ${candidates.joinToString { it.absolutePath }})",
            )
        System.load(hostLib.absolutePath)
    }
}
