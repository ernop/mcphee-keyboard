package com.fuseki.mcpheekeyboard.mcphee

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.Closeable
import java.util.concurrent.Executors
import kotlin.system.measureTimeMillis

/**
 * Hosts the canonical `mcphee.js` library inside an embedded QuickJS runtime.
 *
 * All QuickJS evaluations execute on a dedicated normal-priority single-threaded executor
 * so cgroups background throttling cannot stall typing analysis, and untrusted user text
 * passes via host function slots (`__arg0`..`__arg2`) rather than JS code interpolation.
 */
class McPheeEngine(
    private val assetLoader: McPheeAssetLoader,
    private val storage: McPheeStorage,
    private val logger: McPheeLogger,
) : Closeable {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val mutex = Mutex()
    private val threadDispatcher: ExecutorCoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcphee-quickjs").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }.asCoroutineDispatcher()

    private var quickJs: QuickJs? = null
    private var initInfo: McPheeInitInfo? = null

    private data class AnalyzeCacheKey(
        val text: String,
        val profile: String,
        val caret: Int?,
        val includeFixes: Boolean,
        val includeCaps: Boolean,
        val dictGen: Long,
    )

    private data class ImeCacheKey(
        val text: String,
        val profile: String,
        val caret: Int?,
        val backwardCaret: Int,
        val includeCaps: Boolean,
        val dictGen: Long,
    )

    private val cacheLock = Any()
    @Volatile
    private var dictGeneration: Long = 0L
    private val analyzeCache = object : LinkedHashMap<AnalyzeCacheKey, McPheeAnalysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AnalyzeCacheKey, McPheeAnalysis>?): Boolean =
            size > MAX_ANALYZE_CACHE_ENTRIES
    }
    private val imeCache = object : LinkedHashMap<ImeCacheKey, McPheeImeCheck>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ImeCacheKey, McPheeImeCheck>?): Boolean =
            size > MAX_IME_CACHE_ENTRIES
    }

    private fun invalidateAnalysisCaches() {
        synchronized(cacheLock) {
            dictGeneration++
            analyzeCache.clear()
            imeCache.clear()
        }
    }

    @Volatile
    private var pendingArg0: String? = null
    @Volatile
    private var pendingArg1: String? = null
    @Volatile
    private var pendingArg2: String? = null

    @Volatile
    var initDurationMs: Long = 0L
        private set

    @Volatile
    var lastAnalyzeDurationMs: Long = 0L
        private set

    val isInitialized: Boolean
        get() = initInfo != null

    val currentVersion: String?
        get() = initInfo?.version

    suspend fun initialize(
        customDictStorageKey: String = DEFAULT_STORAGE_KEY,
        defaultProfile: String = "standard",
    ): McPheeInitInfo = mutex.withLock {
        initInfo?.let { return it }

        withContext(threadDispatcher) {
            val engine = QuickJs.create(jobDispatcher = threadDispatcher)
            try {
                // Hunspell affix parsing + bigram Viterbi need more than QuickJS's 256 KB default stack.
                engine.maxStackSize = 4L * 1024L * 1024L
                engine.memoryLimit = 256L * 1024L * 1024L

                registerHostBindings(engine)
                evaluateBootstrapShims(engine)

                val initConfig = buildJsonObject {
                    put("affUrl", JsonPrimitive("vendor/typo/en_US.aff"))
                    put("dicUrl", JsonPrimitive("vendor/typo/en_US.dic"))
                    put("affUrl2026", JsonPrimitive("vendor/typo/en_US_2026.aff"))
                    put("dicUrl2026", JsonPrimitive("vendor/typo/en_US_2026.dic"))
                    put("freqUrl", JsonPrimitive("vendor/wordfreq/en-30k.txt"))
                    put("bigramUrl", JsonPrimitive("vendor/wordfreq/en-bigrams.txt"))
                    put("originsUrl", JsonPrimitive("vendor/etymology/en-origins.txt"))
                    put("customDictStorageKey", JsonPrimitive(customDictStorageKey))
                    put("profile", JsonPrimitive(defaultProfile))
                }.toString()

                lateinit var rawResult: String
                val elapsed = measureTimeMillis {
                    rawResult = callBridge1(engine, "await globalThis.initMcPhee(__arg0())", initConfig)
                }
                initDurationMs = elapsed
                val info = json.decodeFromString(McPheeInitInfo.serializer(), rawResult)
                quickJs = engine
                initInfo = info
                logger.info("McPhee initialized: version=${info.version} initMs=$elapsed customWords=${info.customWords}")
                info
            } catch (t: Throwable) {
                runCatching { engine.close() }
                logger.error("McPhee initialization failed", t)
                throw t
            }
        }
    }

    suspend fun analyze(
        text: String,
        profile: String = "standard",
        caret: Int? = null,
        includeFixes: Boolean = true,
        includeCaps: Boolean = true,
    ): McPheeAnalysis {
        val gen = dictGeneration
        val key = AnalyzeCacheKey(text, profile, caret, includeFixes, includeCaps, gen)
        synchronized(cacheLock) {
            analyzeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        val result = withInitializedEngine { engine ->
            val optsJson = buildJsonObject {
                put("profile", JsonPrimitive(profile))
                put("includeFixes", JsonPrimitive(includeFixes))
                put("includeCaps", JsonPrimitive(includeCaps))
                if (caret != null) {
                    put("caret", JsonPrimitive(caret))
                }
            }.toString()

            lateinit var raw: String
            val elapsed = measureTimeMillis {
                raw = callBridge2(engine, "globalThis.analyzeText(__arg0(), __arg1())", text, optsJson)
            }
            lastAnalyzeDurationMs = elapsed
            json.decodeFromString(McPheeAnalysis.serializer(), raw)
        }
        synchronized(cacheLock) {
            if (dictGeneration == gen) {
                analyzeCache[key] = result
            }
        }
        return result
    }

    /**
     * Single-pass IME check returning both [McPheeAnalysis] and [McPheeBackwardFix] from one
     * `sw.analyze()` invocation, skipping `capsReport` unless the Caps panel needs it.
     */
    suspend fun analyzeForIme(
        text: String,
        profile: String = "standard",
        caret: Int? = null,
        backwardCaret: Int = text.length,
        includeCaps: Boolean = false,
    ): McPheeImeCheck {
        val gen = dictGeneration
        val key = ImeCacheKey(text, profile, caret, backwardCaret, includeCaps, gen)
        synchronized(cacheLock) {
            imeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        val result = withInitializedEngine { engine ->
            val optsJson = buildJsonObject {
                put("profile", JsonPrimitive(profile))
                put("includeFixes", JsonPrimitive(true))
                put("includeCaps", JsonPrimitive(includeCaps))
                put("backwardCaret", JsonPrimitive(backwardCaret))
                if (caret != null) {
                    put("caret", JsonPrimitive(caret))
                }
            }.toString()

            lateinit var raw: String
            val elapsed = measureTimeMillis {
                raw = callBridge2(engine, "globalThis.analyzeForIme(__arg0(), __arg1())", text, optsJson)
            }
            lastAnalyzeDurationMs = elapsed
            json.decodeFromString(McPheeImeCheck.serializer(), raw)
        }
        synchronized(cacheLock) {
            if (dictGeneration == gen) {
                imeCache[key] = result
                val analyzeKey = AnalyzeCacheKey(text, profile, caret, includeFixes = true, includeCaps = includeCaps, dictGen = gen)
                analyzeCache[analyzeKey] = result.analysis
            }
        }
        return result
    }

    suspend fun nearestBackwardFix(
        text: String,
        caret: Int,
        profile: String = "standard",
    ): McPheeBackwardFix = withInitializedEngine { engine ->
        val optsJson = buildJsonObject {
            put("profile", JsonPrimitive(profile))
        }.toString()
        val raw = callBridge3(
            engine,
            "globalThis.nearestBackwardFix(__arg0(), Number(__arg1()), __arg2())",
            text,
            caret.toString(),
            optsJson,
        )
        json.decodeFromString(McPheeBackwardFix.serializer(), raw)
    }

    suspend fun planLocalFix(
        text: String,
        profile: String = "standard",
    ): McPheeLocalFixPlan = withInitializedEngine { engine ->
        val optsJson = buildJsonObject {
            put("profile", JsonPrimitive(profile))
        }.toString()
        val raw = callBridge2(engine, "globalThis.planLocalFix(__arg0(), __arg1())", text, optsJson)
        json.decodeFromString(McPheeLocalFixPlan.serializer(), raw)
    }

    suspend fun addCustomWord(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.addCustomWord(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun removeCustomWord(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.removeCustomWord(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun ignoreWord(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.ignoreWord(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun unignoreWord(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.unignoreWord(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun unignoreAll(): List<String> = withInitializedEngine { engine ->
        val raw = engine.evaluate<String>("globalThis.unignoreAll()", "bridge.js")
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun ignoreRepeat(norm: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.ignoreRepeat(__arg0())", norm)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun clearSessionRepeats(): Unit = withInitializedEngine { engine ->
        engine.evaluate<String>("globalThis.clearSessionRepeats()", "bridge.js")
        invalidateAnalysisCaches()
        return@withInitializedEngine
    }

    suspend fun markNotRare(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.markNotRare(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun unmarkNotRare(word: String): List<String> = withInitializedEngine { engine ->
        val raw = callBridge1(engine, "globalThis.unmarkNotRare(__arg0())", word)
        invalidateAnalysisCaches()
        json.decodeFromString(raw)
    }

    suspend fun convertCaps(
        text: String,
        styleId: String,
        profile: String = "standard",
    ): McPheeCapsConversion = withInitializedEngine { engine ->
        val optsJson = buildJsonObject {
            put("profile", JsonPrimitive(profile))
        }.toString()
        val raw = callBridge3(engine, "globalThis.convertCaps(__arg0(), __arg1(), __arg2())", text, styleId, optsJson)
        json.decodeFromString(McPheeCapsConversion.serializer(), raw)
    }

    suspend fun originReport(
        text: String,
        profile: String = "standard",
    ): McPheeOriginReport = withInitializedEngine { engine ->
        val optsJson = buildJsonObject {
            put("profile", JsonPrimitive(profile))
        }.toString()
        val raw = callBridge2(engine, "globalThis.originReport(__arg0(), __arg1())", text, optsJson)
        json.decodeFromString(McPheeOriginReport.serializer(), raw)
    }

    suspend fun ignoreOriginSuggestion(word: String): Unit = withInitializedEngine { engine ->
        callBridge1(engine, "globalThis.ignoreOriginSuggestion(__arg0())", word)
        return@withInitializedEngine
    }

    suspend fun dictSummary(): McPheeDictSummary = withInitializedEngine { engine ->
        val raw = engine.evaluate<String>("globalThis.dictSummary()", "bridge.js")
        json.decodeFromString(McPheeDictSummary.serializer(), raw)
    }

    fun metrics(): McPheeEngineMetrics? {
        val ver = initInfo?.version ?: return null
        return McPheeEngineMetrics(
            version = ver,
            initDurationMs = initDurationMs,
            lastAnalyzeDurationMs = lastAnalyzeDurationMs,
        )
    }

    override fun close() {
        runCatching {
            quickJs?.close()
            quickJs = null
            initInfo = null
        }
        threadDispatcher.close()
    }

    private suspend fun <T> withInitializedEngine(block: suspend (QuickJs) -> T): T = mutex.withLock {
        val engine = quickJs ?: throw IllegalStateException("McPheeEngine is not initialized")
        withContext(threadDispatcher) {
            block(engine)
        }
    }

    private fun registerHostBindings(engine: QuickJs) {
        engine.function<String, String>("__readAsset") { path ->
            assetLoader.readText(path)
        }
        engine.function<String, String?>("__storageGet") { key ->
            storage.getItem(key)
        }
        engine.function("__storageSet") { args ->
            val key = args.getOrNull(0)?.toString() ?: return@function null
            val value = args.getOrNull(1)?.toString() ?: ""
            storage.setItem(key, value)
            null
        }
        engine.function<String, Boolean>("__storageRemove") { key ->
            storage.removeItem(key)
            true
        }
        engine.function("__log") { args ->
            val level = args.getOrNull(0)?.toString() ?: "info"
            val msg = args.getOrNull(1)?.toString() ?: ""
            if (level == "error" || level == "warn") {
                logger.error("JS[$level]: $msg")
            } else {
                logger.info("JS[$level]: $msg")
            }
            null
        }
        engine.function("__arg0") { _: Array<Any?> -> pendingArg0 }
        engine.function("__arg1") { _: Array<Any?> -> pendingArg1 }
        engine.function("__arg2") { _: Array<Any?> -> pendingArg2 }
    }

    private suspend fun evaluateBootstrapShims(engine: QuickJs) {
        val shimJs = """
            globalThis.window = globalThis;
            globalThis.localStorage = {
              getItem: function(k) { return __storageGet(String(k)); },
              setItem: function(k, v) { __storageSet(String(k), String(v)); },
              removeItem: function(k) { __storageRemove(String(k)); }
            };
            globalThis.fetch = function(url) {
              try {
                var body = __readAsset(String(url));
                return Promise.resolve({
                  ok: true,
                  status: 200,
                  text: function() { return Promise.resolve(body); },
                  json: function() { return Promise.resolve(JSON.parse(body)); }
                });
              } catch (err) {
                return Promise.reject(err);
              }
            };
            globalThis.console = {
              log: function() {},
              warn: function(m) { __log("warn", String(m || "")); },
              error: function(m) { __log("error", String(m || "")); }
            };
            // Do not stub setTimeout: McPhee.create()'s yieldTask() resolves via Promise.resolve() when setTimeout is undefined.
            // Evaluate top-level var scripts via indirect eval so Typo and McPhee bind onto globalThis.
            (0, eval)(__readAsset("vendor/typo/typo.min.js"));
            (0, eval)(__readAsset("mcphee.js"));
            (0, eval)(__readAsset("mcphee_bridge.js"));
            "ok";
        """.trimIndent()
        engine.evaluate<String>(shimJs, "bootstrap.js")
    }

    private suspend fun callBridge1(engine: QuickJs, expr: String, arg0: String): String {
        pendingArg0 = arg0
        return try {
            engine.evaluate<String>(expr, "bridge.js")
        } finally {
            pendingArg0 = null
        }
    }

    private suspend fun callBridge2(engine: QuickJs, expr: String, arg0: String, arg1: String): String {
        pendingArg0 = arg0
        pendingArg1 = arg1
        return try {
            engine.evaluate<String>(expr, "bridge.js")
        } finally {
            pendingArg0 = null
            pendingArg1 = null
        }
    }

    private suspend fun callBridge3(
        engine: QuickJs,
        expr: String,
        arg0: String,
        arg1: String,
        arg2: String,
    ): String {
        pendingArg0 = arg0
        pendingArg1 = arg1
        pendingArg2 = arg2
        return try {
            engine.evaluate<String>(expr, "bridge.js")
        } finally {
            pendingArg0 = null
            pendingArg1 = null
            pendingArg2 = null
        }
    }

    companion object {
        const val DEFAULT_STORAGE_KEY = "mcphee_keyboard_mcphee"
        private const val MAX_ANALYZE_CACHE_ENTRIES = 12
        private const val MAX_IME_CACHE_ENTRIES = 6
    }
}
