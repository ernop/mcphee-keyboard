package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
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
 * What the native side answers about one text: its [value], or in [failure] the place in the native
 * code where the check of this text panicked. The next text is checked as usual.
 */
@Serializable
class HarperAnswer<T>(
    @SerialName("Ok") val value: T? = null,
    @SerialName("Err") val failure: String? = null,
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

    /** Held for as long as loading takes, so nothing a key press needs may wait for it. */
    private val loadLock = Any()

    /**
     * True while candidate scoring has a linter. A check that panics loses its linter, and building the
     * next takes too long for a key press: words typed meanwhile go without grammar evidence, as they
     * do before the library is loaded.
     */
    @Volatile
    private var scoringReady = false

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Builds the next scoring linter; tests wait for it. */
    internal var scoringRenewal: Job? = null
        private set

    private var scoringFailureListener: ((String) -> Unit)? = null

    /** Failures nobody was told of yet: the warm-up comes before the service that listens. */
    private val untoldFailures = ArrayList<String>()

    /** Tells [listener] the code of every candidate scoring failure, also of those from before it was set. */
    @Synchronized
    fun setScoringFailureListener(listener: ((String) -> Unit)?) {
        scoringFailureListener = listener
        if (listener == null) return
        untoldFailures.forEach(listener)
        untoldFailures.clear()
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
        synchronized(loadLock) {
            loadedVersion?.let { return it }
            loadNativeLibrary()
            val ver = nativeVersion()?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("HARPER_JNI_VERSION_EMPTY: nativeVersion returned null/blank")
            // Warm up Harper's curated FST dictionary & Brill POS tagger off the Main thread during init.
            lintLoaded("Warmup check.", "standard").failure?.let { place ->
                throw IllegalStateException("HARPER_JNI_WARMUP_FAILED: $place")
            }
            // A failure here is reported like that of a word; grammar linting does not depend on it.
            warmUpScoring()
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

    fun lint(text: String, profile: String = "standard"): HarperAnswer<List<HarperIssue>> {
        if (text.isBlank()) return HarperAnswer(emptyList())
        ensureLoaded()
        return lintLoaded(sanitizeUnpairedSurrogatesPreservingOffsets(text), profile)
    }

    private fun lintLoaded(safeText: String, profile: String): HarperAnswer<List<HarperIssue>> =
        json.decodeFromString(
            nativeLint(safeText, profile)
                ?: throw IllegalStateException("HARPER_JNI_LINT_NULL: nativeLint returned null"),
        )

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
        val answer: HarperAnswer<List<Float>> = json.decodeFromString(
            nativeScoreJson(prefixClause, suffixClause, candidates)
                ?: throw IllegalStateException("HARPER_JNI_SCORE_NULL: nativeScoreCandidates returned null"),
        )
        return answer.value?.toFloatArray() ?: throw IllegalStateException("HARPER_SCORE_PANIC ${answer.failure}")
    }

    /**
     * Key-press variant, the one failure boundary for candidate scoring: null ("no grammar evidence")
     * while there is no linter to score with, and for a word whose scoring fails. The listener is told
     * of that failure, and later words are scored again as soon as the next linter is built.
     */
    fun scoreCandidatesIfLoaded(
        prefixClause: String,
        suffixClause: String = "",
        candidates: List<String>,
    ): FloatArray? {
        if (!isLoaded || candidates.isEmpty()) return null
        if (scoringReady) {
            scoresOrReport(prefixClause, suffixClause, candidates)?.let { return it }
            scoringReady = false
        }
        renewScoring()
        return null
    }

    @Synchronized
    private fun renewScoring() {
        if (scoringRenewal?.isActive == true) return
        scoringRenewal = background.launch { warmUpScoring() }
    }

    /** The first score builds candidate scoring's linter where there is none. */
    private fun warmUpScoring() {
        scoringReady = scoresOrReport("Warmup", "", listOf("check")) != null
    }

    private fun scoresOrReport(prefixClause: String, suffixClause: String, candidates: List<String>): FloatArray? {
        val rawJson = nativeScoreJson(prefixClause, suffixClause, candidates)
        if (rawJson == null) {
            reportScoringFailure("HARPER_JNI_SCORE_NULL")
            return null
        }
        val answer = try {
            json.decodeFromString<HarperAnswer<List<Float>>>(rawJson)
        } catch (err: SerializationException) {
            reportScoringFailure("HARPER_JNI_SCORE_JSON_INVALID")
            return null
        }
        if (answer.failure != null) {
            reportScoringFailure("HARPER_SCORE_PANIC ${answer.failure}")
            return null
        }
        if (answer.value?.size != candidates.size) {
            reportScoringFailure("HARPER_JNI_SCORE_SIZE_MISMATCH")
            return null
        }
        return answer.value.toFloatArray()
    }

    /** The native scorer's JSON answer, or null when a JNI call failed. */
    private fun nativeScoreJson(prefixClause: String, suffixClause: String, candidates: List<String>): String? {
        val safePrefix = sanitizeUnpairedSurrogatesPreservingOffsets(prefixClause)
        val safeSuffix = sanitizeUnpairedSurrogatesPreservingOffsets(suffixClause)
        val candsJson = json.encodeToString(candidates.map { sanitizeUnpairedSurrogatesPreservingOffsets(it) })
        return nativeScoreCandidates(safePrefix, safeSuffix, candsJson)
    }

    @Synchronized
    private fun reportScoringFailure(code: String) {
        val listener = scoringFailureListener
        if (listener == null) untoldFailures.add(code) else listener(code)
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
