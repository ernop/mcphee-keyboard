package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.SerializationException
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

    val isLoaded: Boolean get() = loadedVersion != null

    /**
     * The error code of the native scoring failure that switched candidate scoring off for this
     * process, or null while it works. Typing goes on without grammar evidence once it is set.
     */
    @Volatile
    var scoringFailure: String? = null
        private set

    @Volatile
    private var scoringFailureListener: ((String) -> Unit)? = null

    /**
     * Tells [listener] once, with the error code, when candidate scoring fails and is switched off;
     * a failure that came before the listener (during warm-up) is told at once.
     */
    @Synchronized
    fun setScoringFailureListener(listener: ((String) -> Unit)?) {
        scoringFailureListener = listener
        scoringFailure?.let { code -> listener?.invoke(code) }
    }

    @JvmStatic
    private external fun nativeLint(text: String, profile: String): String?

    @JvmStatic
    private external fun nativeScoreCandidates(
        prefixClause: String,
        suffixClause: String,
        candidatesJson: String,
    ): String?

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
            val warmup = nativeLint("Warmup check.", "standard")
                ?: throw IllegalStateException("HARPER_JNI_WARMUP_NULL: nativeLint warmup returned null")
            if (warmup.isEmpty()) {
                throw IllegalStateException("HARPER_JNI_WARMUP_EMPTY: nativeLint warmup returned empty string")
            }
            // Builds candidate scoring's own linter here, so the first scored key press does not. A
            // failure here switches scoring off like any other; grammar linting does not depend on it.
            if (nativeScoreCandidates("Warmup", "", "[\"check\"]") == null) {
                reportScoringFailure("HARPER_JNI_SCORE_WARMUP_NULL")
            }
            loadedVersion = ver
            return ver
        }
    }

    /**
     * Replaces any unpaired UTF-16 surrogate with U+FFFD (1 UTF-16 code unit -> 1 UTF-16 code unit)
     * before JNI CESU-8 conversion so valid surrogate pairs stay intact and every subsequent UTF-16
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

    fun lint(text: String, profile: String = "standard"): List<HarperIssue> {
        if (text.isBlank()) return emptyList()
        ensureLoaded()
        val safeText = sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val rawJson = nativeLint(safeText, profile)
            ?: throw IllegalStateException("HARPER_JNI_LINT_NULL: nativeLint returned null")
        if (rawJson == "[]" || rawJson.isEmpty()) return emptyList()
        return json.decodeFromString(rawJson)
    }

    /**
     * Scores candidate words in local clause context (`prefixClause` + cand + `suffixClause`).
     * Returns one score delta in bits per candidate (lower/negative = better grammatical fit;
     * positive = grammar lint or POS mismatch penalty).
     */
    fun scoreCandidates(
        prefixClause: String,
        suffixClause: String = "",
        candidates: List<String>,
    ): FloatArray {
        if (candidates.isEmpty()) return FloatArray(0)
        ensureLoaded()
        return scoreCandidatesLoaded(prefixClause, suffixClause, candidates)
    }

    /**
     * Key-press variant, the one failure boundary for candidate scoring: null while Harper is still
     * loading (cold start never blocks a key press) and after a native failure, which is reported
     * once through [onScoringFailure], kept in [scoringFailure], and switches scoring off for the
     * process, so every caller sees the same "no grammar evidence" instead of one throwing.
     */
    fun scoreCandidatesIfLoaded(
        prefixClause: String,
        suffixClause: String = "",
        candidates: List<String>,
    ): FloatArray? {
        if (!isLoaded || scoringFailure != null || candidates.isEmpty()) return null
        val rawJson = nativeScoreJson(prefixClause, suffixClause, candidates)
        if (rawJson == null) {
            reportScoringFailure("HARPER_JNI_SCORE_NULL")
            return null
        }
        val scores = try {
            json.decodeFromString<List<Float>>(rawJson)
        } catch (err: SerializationException) {
            reportScoringFailure("HARPER_JNI_SCORE_JSON_INVALID")
            return null
        }
        if (scores.size != candidates.size) {
            reportScoringFailure("HARPER_JNI_SCORE_SIZE_MISMATCH")
            return null
        }
        return scores.toFloatArray()
    }

    private fun scoreCandidatesLoaded(
        prefixClause: String,
        suffixClause: String,
        candidates: List<String>,
    ): FloatArray {
        val rawJson = nativeScoreJson(prefixClause, suffixClause, candidates)
            ?: throw IllegalStateException("HARPER_JNI_SCORE_NULL: nativeScoreCandidates returned null")
        val list: List<Float> = json.decodeFromString(rawJson)
        return list.toFloatArray()
    }

    /** The native scorer's JSON array, or null when it failed (bad input, poisoned lock, panic). */
    private fun nativeScoreJson(prefixClause: String, suffixClause: String, candidates: List<String>): String? {
        val safePrefix = sanitizeUnpairedSurrogatesPreservingOffsets(prefixClause)
        val safeSuffix = sanitizeUnpairedSurrogatesPreservingOffsets(suffixClause)
        val candsJson = json.encodeToString(candidates.map { sanitizeUnpairedSurrogatesPreservingOffsets(it) })
        return nativeScoreCandidates(safePrefix, safeSuffix, candsJson)
    }

    @Synchronized
    private fun reportScoringFailure(code: String) {
        if (scoringFailure != null) return
        scoringFailure = code
        scoringFailureListener?.invoke(code)
    }

    /** Test seam: the failure as the native scorer would cause it. */
    internal fun failScoringForTest(code: String) = reportScoringFailure(code)

    internal fun resetScoringFailureForTest() {
        scoringFailure = null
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
