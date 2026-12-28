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
 * Facade over the unified `libmcphee_jni.so` native library's `harper-core` offline English grammar
 * engine and candidate scorer. Preserves the exact panic-isolation and non-blocking renewal contract
 * for live typing while sharing one native `.so` with [McPheeEngine].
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
     * next takes long: words typed meanwhile go without grammar evidence, as they do before the library
     * is loaded.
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

    fun ensureLoaded(): String {
        loadedVersion?.let { return it }
        synchronized(loadLock) {
            loadedVersion?.let { return it }
            McpheeNativeBridge.ensureLoaded()
            val ver = McpheeNativeBridge.harperVersion()?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("HARPER_JNI_VERSION_EMPTY: nativeHarperVersion returned null/blank")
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

    internal fun sanitizeUnpairedSurrogatesPreservingOffsets(text: String): String =
        McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)

    fun lint(text: String, profile: String = "standard"): HarperAnswer<List<HarperIssue>> {
        if (text.isBlank()) return HarperAnswer(emptyList())
        ensureLoaded()
        return lintLoaded(sanitizeUnpairedSurrogatesPreservingOffsets(text), profile)
    }

    private fun lintLoaded(safeText: String, profile: String): HarperAnswer<List<HarperIssue>> =
        json.decodeFromString(
            McpheeNativeBridge.harperLint(safeText, profile)
                ?: throw IllegalStateException("HARPER_JNI_LINT_NULL: nativeHarperLint returned null"),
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
                ?: throw IllegalStateException("HARPER_JNI_SCORE_NULL: nativeHarperScoreCandidates returned null"),
        )
        return answer.value?.toFloatArray() ?: throw IllegalStateException("HARPER_SCORE_PANIC ${answer.failure}")
    }

    /**
     * The variant for typing, the one failure boundary for candidate scoring: null ("no grammar evidence")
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

    private fun nativeScoreJson(prefixClause: String, suffixClause: String, candidates: List<String>): String? {
        val safePrefix = sanitizeUnpairedSurrogatesPreservingOffsets(prefixClause)
        val safeSuffix = sanitizeUnpairedSurrogatesPreservingOffsets(suffixClause)
        val candsJson = json.encodeToString(candidates.map { sanitizeUnpairedSurrogatesPreservingOffsets(it) })
        return McpheeNativeBridge.harperScoreCandidates(safePrefix, safeSuffix, candsJson)
    }

    @Synchronized
    private fun reportScoringFailure(code: String) {
        val listener = scoringFailureListener
        if (listener == null) untoldFailures.add(code) else listener(code)
    }
}
