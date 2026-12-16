package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class HarperIssue(
    val start: Int,
    val end: Int,
    val rule: String,
    val kind: String,
    val message: String,
    val suggestions: List<String> = emptyList(),
)

/**
 * JNI bridge to the native Rust `harper-core` offline English grammar engine (`libharper_jni.so`).
 *
 * - On Android (ART/Dalvik): loads `libharper_jni.so` from `jniLibs/arm64-v8a/` via `System.loadLibrary`.
 * - On host JVM tests: loads `harper-jni/target/release/libharper_jni.so` via `System.load`.
 * Fails loudly if the native library cannot be loaded so missing binaries are never hidden silently.
 */
object HarperGrammarBridge {

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var loadedVersion: String? = null

    @JvmStatic
    private external fun nativeLint(text: String, profile: String): String?

    @JvmStatic
    private external fun nativeVersion(): String?

    fun ensureLoaded(): String {
        loadedVersion?.let { return it }
        synchronized(this) {
            loadedVersion?.let { return it }
            loadNativeLibrary()
            val ver = nativeVersion()?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("HARPER_JNI_VERSION_EMPTY: nativeVersion returned null/blank")
            // Warm up Harper's curated FST dictionary & Brill POS tagger off the Main thread during init.
            nativeLint("Warmup check.", "standard")
            loadedVersion = ver
            return ver
        }
    }

    fun lint(text: String, profile: String = "standard"): List<HarperIssue> {
        if (text.isBlank()) return emptyList()
        ensureLoaded()
        val rawJson = nativeLint(text, profile)
            ?: throw IllegalStateException("HARPER_JNI_LINT_NULL: nativeLint returned null")
        if (rawJson == "[]" || rawJson.isEmpty()) return emptyList()
        return json.decodeFromString(rawJson)
    }

    private fun loadNativeLibrary() {
        val vmName = System.getProperty("java.vm.name").orEmpty()
        if (vmName.equals("Dalvik", ignoreCase = true)) {
            System.loadLibrary("harper_jni")
            return
        }
        val candidates = listOf(
            File("harper-jni/target/release/libharper_jni.so"),
            File("../harper-jni/target/release/libharper_jni.so"),
        )
        val hostLib = candidates.firstOrNull { it.isFile }
            ?: throw UnsatisfiedLinkError(
                "HARPER_HOST_LIB_MISSING: build host native lib with ./scripts/build-harper-jni.sh " +
                    "(checked ${candidates.joinToString { it.absolutePath }})",
            )
        System.load(hostLib.absolutePath)
    }
}
