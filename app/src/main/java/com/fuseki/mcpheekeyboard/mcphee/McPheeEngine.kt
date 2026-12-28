package com.fuseki.mcpheekeyboard.mcphee

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.text.Normalizer
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.system.measureTimeMillis

/**
 * Thin Kotlin coroutine, cache, and persistence shell over the canonical Rust `mcphee-core`
 * engine (`libmcphee_jni.so`).
 *
 * All Hunspell parsing/lookup, Viterbi phrase decoding, frequency/bigram contextual ranking,
 * region split/merge fixes, Harper grammar checking, personal-style diagnostics, repetition
 * (`echo`/`obscure`) detection, capitalization analysis, word-origin reporting, and lazy
 * etymology thesaurus lookups execute inside Rust `mcphee-core` (shared identically with Web WASM).
 */
class McPheeEngine(
    private val assetLoader: McPheeAssetLoader,
    private val storage: McPheeStorage,
    private val logger: McPheeLogger,
) : AutoCloseable {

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

    @Serializable
    private data class ConvertCapsResponse(
        val text: String,
        val changes: List<JsonElement> = emptyList(),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val stateLock = Any()
    private val thesaurusLock = Any()

    @Volatile
    private var nativeHandle: Long = 0L

    private var ownedHunspellHandles: List<Long> = emptyList()

    @Volatile
    private var thesaurusLoaded: Boolean = false

    @Volatile
    private var initInfo: McPheeInitInfo? = null

    @Volatile
    private var storageKey: String = DEFAULT_STORAGE_KEY

    @Volatile
    private var dictGeneration: Long = 0L

    private val customWords = HashSet<String>()
    private var customForms: List<String> = emptyList()
    private var contactForms: List<String> = emptyList()
    private val ignoredWords = HashSet<String>()
    private val notRareWords = HashSet<String>()
    private val repeatExemptWords = HashSet<String>()
    private val personalTypos = LinkedHashMap<String, String>()
    private val ignoredRepeats = HashSet<String>()
    private val ignoredOriginSuggestions = HashSet<String>()
    private var personalFormIndex: PersonalFormIndex = PersonalFormIndex.EMPTY

    private val analyzeCache = object : LinkedHashMap<AnalyzeCacheKey, McPheeAnalysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AnalyzeCacheKey, McPheeAnalysis>?): Boolean =
            size > MAX_ANALYZE_CACHE_ENTRIES
    }
    private val imeCache = object : LinkedHashMap<ImeCacheKey, McPheeImeCheck>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ImeCacheKey, McPheeImeCheck>?): Boolean =
            size > MAX_IME_CACHE_ENTRIES
    }

    @Volatile
    var initDurationMs: Long = 0L
        private set

    @Volatile
    var lastAnalyzeDurationMs: Long = 0L
        private set

    private fun invalidateAnalysisCachesLocked() {
        dictGeneration++
        analyzeCache.clear()
        imeCache.clear()
    }

    suspend fun initialize(
        customDictStorageKey: String = DEFAULT_STORAGE_KEY,
        defaultProfile: String = "standard",
    ): McPheeInitInfo {
        initInfo?.let { return it }
        return withContext(Dispatchers.Default) {
            synchronized(stateLock) {
                initInfo?.let { return@withContext it }
            }
            var createdHandle = 0L
            var ownedHandles: List<Long> = emptyList()
            var has2026 = false
            val elapsed = measureTimeMillis {
                coroutineScope {
                    val specDef = async { McPheeSpec.load(assetLoader) }
                    val dictsDef = async {
                        if (assetLoader is AndroidMcPheeAssetLoader) {
                            val pair = SharedHunspellCache.loadShared(assetLoader)
                            Triple(pair.primary, pair.dict2026, emptyList<Long>())
                        } else {
                            val pDef = async {
                                HunspellDictionary.parseBytes(
                                    id = "en_US",
                                    affBytes = assetLoader.readBytes("vendor/typo/en_US.aff"),
                                    dicBytes = assetLoader.readBytes("vendor/typo/en_US.dic"),
                                )
                            }
                            val d26Def = async {
                                runCatching {
                                    HunspellDictionary.parseBytes(
                                        id = "en_US_2026",
                                        affBytes = assetLoader.readBytes("vendor/typo/en_US_2026.aff"),
                                        dicBytes = assetLoader.readBytes("vendor/typo/en_US_2026.dic"),
                                    )
                                }.getOrNull()
                            }
                            val p = pDef.await()
                            val d26 = d26Def.await()
                            val owned = buildList {
                                add(p.nativeHandle)
                                if (d26 != null) add(d26.nativeHandle)
                            }
                            Triple(p, d26, owned)
                        }
                    }
                    val freqDef = async { assetLoader.readBytes("vendor/wordfreq/en-30k.txt") }
                    val bigramDef = async { assetLoader.readBytes("vendor/wordfreq/en-bigrams.txt") }
                    val originsDef = async { assetLoader.readBytes("vendor/etymology/en-origins.txt") }
                    val namesDef = async { assetLoader.readBytes("vendor/names/common-names-en.txt") }
                    val harperDef = async { HarperGrammarBridge.ensureLoaded() }

                    specDef.await()
                    val (primary, dict2026, owned) = dictsDef.await()
                    val freqBytes = freqDef.await()
                    val bigramBytes = bigramDef.await()
                    val originsBytes = originsDef.await()
                    val namesBytes = namesDef.await()
                    harperDef.await()

                    val handle = McpheeNativeBridge.createEngine()
                    try {
                        McpheeNativeBridge.attachHunspell(handle, is2026 = false, dictHandle = primary.nativeHandle)
                        if (dict2026 != null) {
                            McpheeNativeBridge.attachHunspell(handle, is2026 = true, dictHandle = dict2026.nativeHandle)
                            has2026 = true
                        }
                        McpheeNativeBridge.loadAsset(handle, "freq", freqBytes)
                        McpheeNativeBridge.loadAsset(handle, "bigrams", bigramBytes)
                        McpheeNativeBridge.loadAsset(handle, "origins", originsBytes)
                        McpheeNativeBridge.loadAsset(handle, "names", namesBytes)
                    } catch (t: Throwable) {
                        McpheeNativeBridge.destroyEngine(handle)
                        owned.forEach(McpheeNativeBridge::destroyHunspell)
                        throw t
                    }
                    createdHandle = handle
                    ownedHandles = owned
                }
            }
            val info = synchronized(stateLock) {
                initInfo?.let { existing ->
                    McpheeNativeBridge.destroyEngine(createdHandle)
                    ownedHandles.forEach(McpheeNativeBridge::destroyHunspell)
                    return@synchronized existing
                }
                storageKey = customDictStorageKey
                nativeHandle = createdHandle
                ownedHunspellHandles = ownedHandles
                loadPersistedListsLocked()
                syncStateToRustLocked(defaultProfile)
                initDurationMs = elapsed
                val checkerIds = buildList {
                    if (has2026) add("spell2026")
                    add("spell")
                    add("harper")
                    add("unknown")
                    add("culture")
                    add("echo")
                    add("obscureRepeat")
                    add("sentenceCapitalization")
                    add("terminalPunctuation")
                    add("caps")
                    add("doublespace")
                    add("origin")
                }
                val created = McPheeInitInfo(
                    version = ENGINE_VERSION,
                    checkers = checkerIds,
                    customWords = customWords.size,
                    ignoredWords = ignoredWords.size,
                    notRareWords = notRareWords.size,
                )
                initInfo = created
                created
            }
            logger.info("McPhee native Rust initialized: version=${info.version} initMs=$elapsed customWords=${info.customWords} profile=$defaultProfile")
            info
        }
    }

    suspend fun analyze(
        text: String,
        profile: String = "standard",
        caret: Int? = null,
        includeFixes: Boolean = true,
        includeCaps: Boolean = true,
    ): McPheeAnalysis {
        val handle = requireHandle()
        val gen = dictGeneration
        val key = AnalyzeCacheKey(text, profile, caret, includeFixes, includeCaps, gen)
        synchronized(stateLock) {
            analyzeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        return withContext(Dispatchers.Default) {
            coroutineContext.ensureActive()
            val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
            lateinit var result: McPheeAnalysis
            val elapsed = measureTimeMillis {
                val args = buildJsonObject {
                    put("text", JsonPrimitive(safeText))
                    put("profile", JsonPrimitive(profile))
                    if (caret != null) put("caret", JsonPrimitive(caret))
                    put("includeFixes", JsonPrimitive(includeFixes))
                    put("includeCaps", JsonPrimitive(includeCaps))
                }
                val raw = McpheeNativeBridge.dispatch(handle, "analyzeAndroid", args)
                    ?: throw IllegalStateException("MCPHEE_ANALYZE_NULL")
                result = json.decodeFromJsonElement(raw)
            }
            coroutineContext.ensureActive()
            result.grammarFailure?.let { place ->
                logger.error("HARPER_LINT_FAILED profile=$profile len=${text.length} at=$place")
            }
            lastAnalyzeDurationMs = elapsed
            synchronized(stateLock) {
                if (dictGeneration == gen) {
                    analyzeCache[key] = result
                }
            }
            result
        }
    }

    suspend fun analyzeForIme(
        text: String,
        profile: String = "standard",
        caret: Int? = null,
        backwardCaret: Int = text.length,
        includeCaps: Boolean = false,
    ): McPheeImeCheck {
        val handle = requireHandle()
        val gen = dictGeneration
        val key = ImeCacheKey(text, profile, caret, backwardCaret, includeCaps, gen)
        synchronized(stateLock) {
            imeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        return withContext(Dispatchers.Default) {
            coroutineContext.ensureActive()
            val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
            lateinit var result: McPheeImeCheck
            val elapsed = measureTimeMillis {
                val args = buildJsonObject {
                    put("text", JsonPrimitive(safeText))
                    put("profile", JsonPrimitive(profile))
                    if (caret != null) put("caret", JsonPrimitive(caret))
                    put("backwardCaret", JsonPrimitive(backwardCaret))
                    put("includeCaps", JsonPrimitive(includeCaps))
                }
                val raw = McpheeNativeBridge.dispatch(handle, "analyzeForIme", args)
                    ?: throw IllegalStateException("MCPHEE_IME_ANALYZE_NULL")
                result = json.decodeFromJsonElement(raw)
            }
            coroutineContext.ensureActive()
            result.analysis.grammarFailure?.let { place ->
                logger.error("HARPER_LINT_FAILED profile=$profile len=${text.length} at=$place")
            }
            lastAnalyzeDurationMs = elapsed
            synchronized(stateLock) {
                if (dictGeneration == gen) {
                    imeCache[key] = result
                    val aKey = AnalyzeCacheKey(text, profile, caret, includeFixes = true, includeCaps = includeCaps, dictGen = gen)
                    analyzeCache[aKey] = result.analysis
                }
            }
            result
        }
    }

    suspend fun nearestBackwardFix(
        text: String,
        caret: Int,
        profile: String = "standard",
    ): McPheeBackwardFix = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        val handle = requireHandle()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("text", JsonPrimitive(safeText))
            put("caret", JsonPrimitive(caret))
            put("profile", JsonPrimitive(profile))
        }
        val raw = McpheeNativeBridge.dispatch(handle, "nearestBackwardFixAndroid", args)
            ?: throw IllegalStateException("MCPHEE_BACKWARD_FIX_NULL")
        coroutineContext.ensureActive()
        json.decodeFromJsonElement(raw)
    }

    suspend fun planLocalFix(
        text: String,
        profile: String = "standard",
    ): McPheeLocalFixPlan = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        val handle = requireHandle()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("text", JsonPrimitive(safeText))
            put("profile", JsonPrimitive(profile))
        }
        val raw = McpheeNativeBridge.dispatch(handle, "planLocalFixAndroid", args)
            ?: throw IllegalStateException("MCPHEE_LOCAL_FIX_NULL")
        coroutineContext.ensureActive()
        json.decodeFromJsonElement(raw)
    }

    suspend fun addCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty()) {
            customWords.add(key)
            saveListLocked(storageKey, customWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun removeCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (customWords.remove(key)) {
            saveListLocked(storageKey, customWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun ignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty()) {
            ignoredWords.add(key)
            saveListLocked("$storageKey:ignored", ignoredWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (ignoredWords.remove(key)) {
            saveListLocked("$storageKey:ignored", ignoredWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreAll(): List<String> = synchronized(stateLock) {
        ignoredWords.clear()
        saveListLocked("$storageKey:ignored", ignoredWords)
        syncStateToRustLocked()
        invalidateAnalysisCachesLocked()
        emptyList()
    }

    suspend fun ignoreRepeat(norm: String): List<String> = synchronized(stateLock) {
        val key = repeatKey(norm)
        if (key.isNotEmpty()) {
            ignoredRepeats.add(key)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        ignoredRepeats.sorted()
    }

    suspend fun clearSessionRepeats(): Unit = synchronized(stateLock) {
        ignoredRepeats.clear()
        syncStateToRustLocked()
        invalidateAnalysisCachesLocked()
    }

    suspend fun markNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty()) {
            notRareWords.add(key)
            saveListLocked("$storageKey:notrare", notRareWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun unmarkNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (notRareWords.remove(key)) {
            saveListLocked("$storageKey:notrare", notRareWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun markRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty()) {
            repeatExemptWords.add(key)
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        repeatExemptWords.sorted()
    }

    suspend fun unmarkRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (repeatExemptWords.remove(key)) {
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        repeatExemptWords.sorted()
    }

    suspend fun setPersonalTypo(wrong: String, right: String): Map<String, String> = synchronized(stateLock) {
        val lk = spellingKey(wrong)
        val rv = right.trim()
        if (lk.isNotEmpty() && rv.isNotEmpty() && lk != spellingKey(rv)) {
            personalTypos[lk] = rv
            saveMapLocked("$storageKey:personal_typos", personalTypos)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        LinkedHashMap(personalTypos)
    }

    suspend fun removePersonalTypo(wrong: String): Map<String, String> = synchronized(stateLock) {
        val lk = spellingKey(wrong)
        if (personalTypos.remove(lk) != null) {
            saveMapLocked("$storageKey:personal_typos", personalTypos)
            syncStateToRustLocked()
            invalidateAnalysisCachesLocked()
        }
        LinkedHashMap(personalTypos)
    }

    /**
     * Replaces in-memory personal knowledge sets from the authoritative PersonalKnowledgeStore
     * without bouncing back through storage writes.
     */
    fun applyPersonalKnowledge(
        custom: Collection<String>,
        contacts: Collection<String>,
        ignored: Set<String>,
        notRare: Set<String>,
        typos: Map<String, String>,
        repeatExempt: Set<String>,
        formIndex: PersonalFormIndex? = null,
    ) = synchronized(stateLock) {
        customWords.clear()
        (custom + contacts).forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(customWords::add) }
        customForms = custom.toList()
        contactForms = contacts.toList()
        ignoredWords.clear()
        ignored.forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(ignoredWords::add) }
        notRareWords.clear()
        notRare.forEach { w -> pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(notRareWords::add) }
        repeatExemptWords.clear()
        repeatExempt.forEach { w -> pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(repeatExemptWords::add) }
        personalTypos.clear()
        typos.forEach { (k, v) ->
            val lk = spellingKey(k)
            val rv = v.trim()
            if (lk.isNotEmpty() && rv.isNotEmpty() && lk != spellingKey(rv)) {
                personalTypos[lk] = rv
            }
        }
        if (formIndex != null) {
            personalFormIndex = formIndex
        }
        syncStateToRustLocked()
        invalidateAnalysisCachesLocked()
    }

    fun setPersonalFormIndex(index: PersonalFormIndex) = synchronized(stateLock) {
        personalFormIndex = index
        syncStateToRustLocked()
        invalidateAnalysisCachesLocked()
    }

    suspend fun wordOrigin(word: String): McPheeOriginInfo? = withContext(Dispatchers.Default) {
        val handle = requireHandle()
        val args = buildJsonObject { put("word", JsonPrimitive(word)) }
        val raw = McpheeNativeBridge.dispatch(handle, "wordOrigin", args)
        if (raw == null || raw is JsonNull) null else json.decodeFromJsonElement(raw)
    }

    private fun ensureThesaurusLoaded(handle: Long) {
        if (thesaurusLoaded) return
        synchronized(thesaurusLock) {
            if (thesaurusLoaded) return
            val bytes = assetLoader.readBytes("vendor/etymology/en-thesaurus.txt")
            McpheeNativeBridge.loadAsset(handle, "thesaurus", bytes)
            thesaurusLoaded = true
        }
    }

    suspend fun wordAncestry(word: String): McPheeWordAncestry? = withContext(Dispatchers.Default) {
        val handle = requireHandle()
        ensureThesaurusLoaded(handle)
        val args = buildJsonObject { put("word", JsonPrimitive(word)) }
        val raw = McpheeNativeBridge.dispatch(handle, "wordAncestry", args)
        if (raw == null || raw is JsonNull) null else json.decodeFromJsonElement(raw)
    }

    suspend fun lookupSynonyms(
        word: String,
        prevWord: String = "",
    ): McPheeSynonymLookup? = withContext(Dispatchers.Default) {
        val handle = requireHandle()
        ensureThesaurusLoaded(handle)
        val args = buildJsonObject {
            put("word", JsonPrimitive(word))
            put("prevWord", JsonPrimitive(prevWord))
        }
        val raw = McpheeNativeBridge.dispatch(handle, "lookupSynonyms", args)
        if (raw == null || raw is JsonNull) null else json.decodeFromJsonElement(raw)
    }

    suspend fun normalizeContextualSynonyms(
        word: String,
        rawLlmOutput: String,
    ): List<McPheeSynonymGroup>? = withContext(Dispatchers.Default) {
        val handle = requireHandle()
        ensureThesaurusLoaded(handle)
        val args = buildJsonObject {
            put("word", JsonPrimitive(word))
            put("rawText", JsonPrimitive(rawLlmOutput))
        }
        val raw = McpheeNativeBridge.dispatch(handle, "normalizeContextualSynonyms", args)
        if (raw == null || raw is JsonNull) null else json.decodeFromJsonElement(raw)
    }

    suspend fun convertCaps(
        text: String,
        styleId: String,
        profile: String = "standard",
    ): McPheeCapsConversion = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        val handle = requireHandle()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("text", JsonPrimitive(safeText))
            put("styleId", JsonPrimitive(styleId))
            put("opts", buildJsonObject { put("profile", JsonPrimitive(profile)) })
        }
        val raw = McpheeNativeBridge.dispatch(handle, "convertCaps", args)
            ?: throw IllegalStateException("MCPHEE_CONVERT_CAPS_NULL")
        coroutineContext.ensureActive()
        val resp = json.decodeFromJsonElement<ConvertCapsResponse>(raw)
        McPheeCapsConversion(text = resp.text, changeCount = resp.changes.size)
    }

    suspend fun originReport(
        text: String,
        profile: String = "standard",
    ): McPheeOriginReport = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        val handle = requireHandle()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("text", JsonPrimitive(safeText))
            put("opts", buildJsonObject { put("profile", JsonPrimitive(profile)) })
        }
        val raw = McpheeNativeBridge.dispatch(handle, "originReport", args)
            ?: throw IllegalStateException("MCPHEE_ORIGIN_REPORT_NULL")
        coroutineContext.ensureActive()
        json.decodeFromJsonElement(raw)
    }

    suspend fun ignoreOriginSuggestion(word: String): Unit = synchronized(stateLock) {
        val lower = spellingKey(word)
        if (lower.isNotEmpty()) {
            ignoredOriginSuggestions.add(lower)
            syncStateToRustLocked()
        }
    }

    suspend fun dictSummary(): McPheeDictSummary = synchronized(stateLock) {
        McPheeDictSummary(
            customWords = customWords.sorted(),
            ignoredWords = ignoredWords.sorted(),
            notRareWords = notRareWords.sorted(),
            personalTypos = LinkedHashMap(personalTypos),
            repeatExemptWords = repeatExemptWords.sorted(),
        )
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
        val handleToFree: Long
        val hunspellsToFree: List<Long>
        synchronized(stateLock) {
            handleToFree = nativeHandle
            nativeHandle = 0L
            hunspellsToFree = ownedHunspellHandles
            ownedHunspellHandles = emptyList()
            initInfo = null
            analyzeCache.clear()
            imeCache.clear()
        }
        synchronized(thesaurusLock) {
            thesaurusLoaded = false
        }
        McpheeNativeBridge.destroyEngine(handleToFree)
        hunspellsToFree.forEach(McpheeNativeBridge::destroyHunspell)
    }

    private fun requireHandle(): Long {
        val h = nativeHandle
        check(h > 0L) { "McPheeEngine is not initialized" }
        return h
    }

    private fun syncStateToRustLocked(defaultProfile: String? = null) {
        val h = nativeHandle
        if (h <= 0L) return
        val cfg = buildJsonObject {
            if (defaultProfile != null) put("defaultProfile", JsonPrimitive(defaultProfile))
            put("customWords", JsonArray(customWords.map(::JsonPrimitive)))
            put("customForms", JsonArray(customForms.map(::JsonPrimitive)))
            put("contactForms", JsonArray(contactForms.map(::JsonPrimitive)))
            put("ignoredWords", JsonArray(ignoredWords.map(::JsonPrimitive)))
            put("notRareWords", JsonArray(notRareWords.map(::JsonPrimitive)))
            put("repeatExemptWords", JsonArray(repeatExemptWords.map(::JsonPrimitive)))
            put("ignoredRepeats", JsonArray(ignoredRepeats.map(::JsonPrimitive)))
            put("ignoredOriginSuggestions", JsonArray(ignoredOriginSuggestions.map(::JsonPrimitive)))
            put(
                "personalTypos",
                JsonObject(personalTypos.mapValues { JsonPrimitive(it.value) }),
            )
            put("personalStyle", json.encodeToJsonElement(personalFormIndex.toBundle()))
        }
        McpheeNativeBridge.dispatch(h, "configure", cfg)
    }

    private fun loadPersistedListsLocked() {
        customWords.clear()
        ignoredWords.clear()
        notRareWords.clear()
        repeatExemptWords.clear()
        personalTypos.clear()
        readList(storageKey).forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(customWords::add) }
        readList("$storageKey:ignored").forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(ignoredWords::add) }
        readList("$storageKey:notrare").forEach { w ->
            pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(notRareWords::add)
        }
        readList("$storageKey:repeat_exempt").forEach { w ->
            pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(repeatExemptWords::add)
        }
        readMap("$storageKey:personal_typos").forEach { (k, v) ->
            val lk = spellingKey(k)
            val rv = v.trim()
            if (lk.isNotEmpty() && rv.isNotEmpty() && lk != spellingKey(rv)) {
                personalTypos[lk] = rv
            }
        }
    }

    private fun readList(key: String): List<String> {
        val raw = storage.getItem(key) ?: return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }.getOrElse { emptyList() }
    }

    private fun readMap(key: String): Map<String, String> {
        val raw = storage.getItem(key) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrElse { emptyMap() }
    }

    private fun saveListLocked(key: String, words: Set<String>) {
        runCatching {
            storage.setItem(key, json.encodeToString(words.sorted()))
        }
    }

    private fun saveMapLocked(key: String, entries: Map<String, String>) {
        runCatching {
            storage.setItem(key, json.encodeToString(entries))
        }
    }

    companion object {
        const val DEFAULT_STORAGE_KEY = "mcphee_keyboard_mcphee"
        val ENGINE_VERSION: String
            get() = "${McPheeSpec.get().version}-rust"

        private const val MAX_ANALYZE_CACHE_ENTRIES = 12
        private const val MAX_IME_CACHE_ENTRIES = 6
        private val COMBINING_RE = Regex("[\\u0300-\\u036f]")

        private fun spellingKey(word: String): String =
            word.lowercase(Locale.US).replace('\u2019', '\'')

        private fun normWord(word: String): String {
            val nfd = Normalizer.normalize(word, Normalizer.Form.NFD)
            return COMBINING_RE.replace(nfd, "").lowercase(Locale.US).replace('\u2019', '\'')
        }

        private fun repeatKey(phrase: String): String =
            phrase.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { normWord(it) }

        private fun pluralKey(norm: String): String {
            if (norm.length <= 3 || !norm.endsWith("s") || norm.endsWith("ss") || norm.endsWith("us") || norm.endsWith("is")) {
                return norm
            }
            if (norm.endsWith("ies") && norm.length > 4) return norm.dropLast(3) + "y"
            return norm.dropLast(1)
        }
    }
}
