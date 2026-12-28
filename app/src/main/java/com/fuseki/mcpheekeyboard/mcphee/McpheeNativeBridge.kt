package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File

/**
 * Single unified JNI bridge to `libmcphee_jni.so` (canonical Rust `mcphee-core` + `harper-core`).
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

    fun buildDigest(): String {
        ensureLoaded()
        return nativeBuildDigest()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("MCPHEE_JNI_DIGEST_EMPTY")
    }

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
        val raw = nativeDispatch(engineHandle, req)
            ?: throw IllegalStateException("MCPHEE_JNI_DISPATCH_NULL: cmd=$cmd")
        val env = json.decodeFromString<DispatchEnvelope>(raw)
        if (!env.ok) {
            throw IllegalStateException("MCPHEE_JNI_CMD_FAILED ($cmd): ${env.error}")
        }
        return env.result
    }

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

    @JvmStatic
    private external fun nativeBuildDigest(): String?

    @JvmStatic
    private external fun nativeCreateEngine(): Long

    @JvmStatic
    private external fun nativeDestroyEngine(handle: Long)

    @JvmStatic
    private external fun nativeEngineAttachHunspell(engineHandle: Long, is2026: Boolean, dictHandle: Long): Boolean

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
