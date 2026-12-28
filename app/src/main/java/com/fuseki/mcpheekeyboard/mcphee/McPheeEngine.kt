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
import java.security.MessageDigest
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
    private data class CapsChangeDto(
        val start: Int,
        val end: Int,
        val to: String,
    )

    @Serializable
    private data class ConvertCapsResponse(
        val text: String = "",
        val changes: List<CapsChangeDto> = emptyList(),
    )

    @Serializable
    private data class NativeStatsDto(
        val version: String,
        val baseDictionaryPolicy: String = "",
        val specDigest: String = "",
        val harperVersion: String? = null,
    )

    @Serializable
    private data class CheckerCatalogDto(
        val id: String,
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
            lateinit var nativeStats: NativeStatsDto
            lateinit var checkerIds: List<String>
            val elapsed = measureTimeMillis {
                coroutineScope {
                    val specDef = async { McPheeSpec.load(assetLoader) }
                    val packagedDigestDef = async {
                        computeSpecDigest(
                            assetLoader.readBytes(McPheeSpec.ASSET_PATH),
                            assetLoader.readBytes(McPheeSpec.VOCABULARY_PATH),
                        )
                    }
                    val dict2026Def = async {
                        if (assetLoader is AndroidMcPheeAssetLoader) {
                            SharedHunspellCache.loadShared(assetLoader).dict2026 to emptyList<Long>()
                        } else {
                            val d26 = SharedHunspellCache.parseCanonical(assetLoader).dict2026
                            d26 to listOf(d26.nativeHandle)
                        }
                    }
                    val freqDef = async { assetLoader.readBytes("vendor/wordfreq/en-30k.txt") }
                    val bigramDef = async { assetLoader.readBytes("vendor/wordfreq/en-bigrams.txt") }
                    val originsDef = async { assetLoader.readBytes("vendor/etymology/en-origins.txt") }
                    val namesDef = async { assetLoader.readBytes("vendor/names/common-names-en.txt") }
                    val harperDef = async { HarperGrammarBridge.ensureLoaded() }

                    specDef.await()
                    val packagedSpecDigest = packagedDigestDef.await()
                    val (dict2026, owned) = dict2026Def.await()
                    val freqBytes = freqDef.await()
                    val bigramBytes = bigramDef.await()
                    val originsBytes = originsDef.await()
                    val namesBytes = namesDef.await()
                    harperDef.await()

                    val handle = McpheeNativeBridge.createEngine()
                    try {
                        McpheeNativeBridge.attachHunspell(handle, is2026 = true, dictHandle = dict2026.nativeHandle)
                        McpheeNativeBridge.loadAsset(handle, "freq", freqBytes)
                        McpheeNativeBridge.loadAsset(handle, "bigrams", bigramBytes)
                        McpheeNativeBridge.loadAsset(handle, "origins", originsBytes)
                        McpheeNativeBridge.loadAsset(handle, "names", namesBytes)

                        val statsEl = McpheeNativeBridge.dispatch(handle, "stats")
                            ?: throw IllegalStateException("MCPHEE_STATS_NULL")
                        nativeStats = json.decodeFromJsonElement(statsEl)
                        check(nativeStats.specDigest == packagedSpecDigest) {
                            "MCPHEE_SPEC_DIGEST_MISMATCH: native=${nativeStats.specDigest} packaged=$packagedSpecDigest"
                        }
                        val checkersEl = McpheeNativeBridge.dispatch(handle, "availableCheckers")
                            ?: throw IllegalStateException("MCPHEE_CHECKERS_NULL")
                        checkerIds = json.decodeFromJsonElement<List<CheckerCatalogDto>>(checkersEl).map { it.id }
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
                syncFullStateToRustLocked(defaultProfile)
                initDurationMs = elapsed
                val created = McPheeInitInfo(
                    version = "${nativeStats.version}-rust",
                    checkers = checkerIds,
                    customWords = customWords.size,
                    ignoredWords = ignoredWords.size,
                    notRareWords = notRareWords.size,
                    specDigest = nativeStats.specDigest,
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
        withheld: Boolean = false,
    ): McPheeAnalysis {
        val handle = requireHandle()
        val gen = dictGeneration
        val key = if (withheld) null else AnalyzeCacheKey(text, profile, caret, includeFixes, includeCaps, gen)
        if (key != null) {
            synchronized(stateLock) {
                analyzeCache[key]?.let {
                    lastAnalyzeDurationMs = 0L
                    return it
                }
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
            if (key != null) {
                synchronized(stateLock) {
                    if (dictGeneration == gen) {
                        analyzeCache[key] = result
                    }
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
        withheld: Boolean = false,
    ): McPheeImeCheck {
        val handle = requireHandle()
        val gen = dictGeneration
        val key = if (withheld) null else ImeCacheKey(text, profile, caret, backwardCaret, includeCaps, gen)
        if (key != null) {
            synchronized(stateLock) {
                imeCache[key]?.let {
                    lastAnalyzeDurationMs = 0L
                    return it
                }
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
            if (key != null) {
                synchronized(stateLock) {
                    if (dictGeneration == gen) {
                        imeCache[key] = result
                        val aKey = AnalyzeCacheKey(text, profile, caret, includeFixes = true, includeCaps = includeCaps, dictGen = gen)
                        analyzeCache[aKey] = result.analysis
                    }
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
        val plan = json.decodeFromJsonElement<McPheeLocalFixPlan>(raw)
        plan.grammarFailure?.let { place ->
            logger.error("HARPER_LINT_FAILED profile=$profile len=${text.length} at=$place")
        }
        val patchedText = applyUtf16EditsPreservingOriginal(
            original = text,
            spans = plan.edits.map { Triple(it.start, it.end, it.to) },
        )
        plan.copy(text = patchedText)
    }

    suspend fun addCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty() && key !in customWords) {
            val next = HashSet(customWords).apply { add(key) }
            configureRustPatchLocked(buildJsonObject { put("customWords", JsonArray(next.map(::JsonPrimitive))) })
            customWords.add(key)
            saveListLocked(storageKey, customWords)
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun removeCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key in customWords) {
            val next = HashSet(customWords).apply { remove(key) }
            configureRustPatchLocked(buildJsonObject { put("customWords", JsonArray(next.map(::JsonPrimitive))) })
            customWords.remove(key)
            saveListLocked(storageKey, customWords)
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun ignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty() && key !in ignoredWords) {
            val next = HashSet(ignoredWords).apply { add(key) }
            configureRustPatchLocked(buildJsonObject { put("ignoredWords", JsonArray(next.map(::JsonPrimitive))) })
            ignoredWords.add(key)
            saveListLocked("$storageKey:ignored", ignoredWords)
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key in ignoredWords) {
            val next = HashSet(ignoredWords).apply { remove(key) }
            configureRustPatchLocked(buildJsonObject { put("ignoredWords", JsonArray(next.map(::JsonPrimitive))) })
            ignoredWords.remove(key)
            saveListLocked("$storageKey:ignored", ignoredWords)
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreAll(): List<String> = synchronized(stateLock) {
        if (ignoredWords.isEmpty()) return@synchronized emptyList()
        configureRustPatchLocked(buildJsonObject { put("ignoredWords", JsonArray(emptyList())) })
        ignoredWords.clear()
        saveListLocked("$storageKey:ignored", ignoredWords)
        invalidateAnalysisCachesLocked()
        emptyList()
    }

    suspend fun ignoreRepeat(norm: String): List<String> = synchronized(stateLock) {
        val key = repeatKey(norm)
        if (key.isNotEmpty() && key !in ignoredRepeats) {
            val next = HashSet(ignoredRepeats).apply { add(key) }
            configureRustPatchLocked(buildJsonObject { put("ignoredRepeats", JsonArray(next.map(::JsonPrimitive))) })
            ignoredRepeats.add(key)
            invalidateAnalysisCachesLocked()
        }
        ignoredRepeats.sorted()
    }

    suspend fun clearSessionRepeats(): Unit = synchronized(stateLock) {
        if (ignoredRepeats.isEmpty()) return@synchronized
        configureRustPatchLocked(buildJsonObject { put("ignoredRepeats", JsonArray(emptyList())) })
        ignoredRepeats.clear()
        invalidateAnalysisCachesLocked()
    }

    suspend fun markNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty() && key !in notRareWords) {
            val next = HashSet(notRareWords).apply { add(key) }
            configureRustPatchLocked(buildJsonObject { put("notRareWords", JsonArray(next.map(::JsonPrimitive))) })
            notRareWords.add(key)
            saveListLocked("$storageKey:notrare", notRareWords)
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun unmarkNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key in notRareWords) {
            val next = HashSet(notRareWords).apply { remove(key) }
            configureRustPatchLocked(buildJsonObject { put("notRareWords", JsonArray(next.map(::JsonPrimitive))) })
            notRareWords.remove(key)
            saveListLocked("$storageKey:notrare", notRareWords)
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun markRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty() && key !in repeatExemptWords) {
            val next = HashSet(repeatExemptWords).apply { add(key) }
            configureRustPatchLocked(buildJsonObject { put("repeatExemptWords", JsonArray(next.map(::JsonPrimitive))) })
            repeatExemptWords.add(key)
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
            invalidateAnalysisCachesLocked()
        }
        repeatExemptWords.sorted()
    }

    suspend fun unmarkRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key in repeatExemptWords) {
            val next = HashSet(repeatExemptWords).apply { remove(key) }
            configureRustPatchLocked(buildJsonObject { put("repeatExemptWords", JsonArray(next.map(::JsonPrimitive))) })
            repeatExemptWords.remove(key)
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
            invalidateAnalysisCachesLocked()
        }
        repeatExemptWords.sorted()
    }

    suspend fun setPersonalTypo(wrong: String, right: String): Map<String, String> = synchronized(stateLock) {
        val lk = spellingKey(wrong)
        val rv = right.trim()
        if (lk.isNotEmpty() && rv.isNotEmpty() && lk != spellingKey(rv) && personalTypos[lk] != rv) {
            val next = LinkedHashMap(personalTypos).apply { put(lk, rv) }
            configureRustPatchLocked(
                buildJsonObject {
                    put("personalTypos", JsonObject(next.mapValues { JsonPrimitive(it.value) }))
                },
            )
            personalTypos[lk] = rv
            saveMapLocked("$storageKey:personal_typos", personalTypos)
            invalidateAnalysisCachesLocked()
        }
        LinkedHashMap(personalTypos)
    }

    suspend fun removePersonalTypo(wrong: String): Map<String, String> = synchronized(stateLock) {
        val lk = spellingKey(wrong)
        if (lk in personalTypos) {
            val next = LinkedHashMap(personalTypos).apply { remove(lk) }
            configureRustPatchLocked(
                buildJsonObject {
                    put("personalTypos", JsonObject(next.mapValues { JsonPrimitive(it.value) }))
                },
            )
            personalTypos.remove(lk)
            saveMapLocked("$storageKey:personal_typos", personalTypos)
            invalidateAnalysisCachesLocked()
        }
        LinkedHashMap(personalTypos)
    }

    /**
     * Replaces in-memory personal knowledge sets from the authoritative PersonalKnowledgeStore
     * atomically (committing to Rust first so a rejected style bundle leaves Kotlin unchanged).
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
        val nextCustomWords = HashSet<String>().apply {
            (custom + contacts).forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(::add) }
        }
        val nextCustomForms = custom.toList()
        val nextContactForms = contacts.toList()
        val nextIgnored = HashSet<String>().apply {
            ignored.forEach { w -> spellingKey(w).takeIf { it.isNotEmpty() }?.let(::add) }
        }
        val nextNotRare = HashSet<String>().apply {
            notRare.forEach { w -> pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(::add) }
        }
        val nextRepeatExempt = HashSet<String>().apply {
            repeatExempt.forEach { w -> pluralKey(normWord(w)).takeIf { it.isNotEmpty() }?.let(::add) }
        }
        val nextTypos = LinkedHashMap<String, String>().apply {
            typos.forEach { (k, v) ->
                val lk = spellingKey(k)
                val rv = v.trim()
                if (lk.isNotEmpty() && rv.isNotEmpty() && lk != spellingKey(rv)) {
                    put(lk, rv)
                }
            }
        }
        val nextFormIndex = formIndex ?: personalFormIndex
        val patch = buildJsonObject {
            put("customWords", JsonArray(nextCustomWords.map(::JsonPrimitive)))
            put("customForms", JsonArray(nextCustomForms.map(::JsonPrimitive)))
            put("contactForms", JsonArray(nextContactForms.map(::JsonPrimitive)))
            put("ignoredWords", JsonArray(nextIgnored.map(::JsonPrimitive)))
            put("notRareWords", JsonArray(nextNotRare.map(::JsonPrimitive)))
            put("repeatExemptWords", JsonArray(nextRepeatExempt.map(::JsonPrimitive)))
            put("personalTypos", JsonObject(nextTypos.mapValues { JsonPrimitive(it.value) }))
            put("personalStyle", json.encodeToJsonElement(nextFormIndex.toBundle()))
        }
        configureRustPatchLocked(patch)
        customWords.clear()
        customWords.addAll(nextCustomWords)
        customForms = nextCustomForms
        contactForms = nextContactForms
        ignoredWords.clear()
        ignoredWords.addAll(nextIgnored)
        notRareWords.clear()
        notRareWords.addAll(nextNotRare)
        repeatExemptWords.clear()
        repeatExemptWords.addAll(nextRepeatExempt)
        personalTypos.clear()
        personalTypos.putAll(nextTypos)
        personalFormIndex = nextFormIndex
        invalidateAnalysisCachesLocked()
    }

    fun setPersonalFormIndex(index: PersonalFormIndex) = synchronized(stateLock) {
        val patch = buildJsonObject {
            put("personalStyle", json.encodeToJsonElement(index.toBundle()))
        }
        configureRustPatchLocked(patch)
        personalFormIndex = index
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
            put(
                "opts",
                buildJsonObject {
                    put("profile", JsonPrimitive(profile))
                    put("excludeMode", JsonPrimitive("core"))
                },
            )
        }
        val raw = McpheeNativeBridge.dispatch(handle, "convertCaps", args)
            ?: throw IllegalStateException("MCPHEE_CONVERT_CAPS_NULL")
        coroutineContext.ensureActive()
        val resp = json.decodeFromJsonElement<ConvertCapsResponse>(raw)
        val patchedText = applyUtf16EditsPreservingOriginal(
            original = text,
            spans = resp.changes.map { Triple(it.start, it.end, it.to) },
        )
        McPheeCapsConversion(text = patchedText, changeCount = resp.changes.size)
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
            put(
                "opts",
                buildJsonObject {
                    put("profile", JsonPrimitive(profile))
                    put("excludeMode", JsonPrimitive("core"))
                },
            )
        }
        val raw = McpheeNativeBridge.dispatch(handle, "originReport", args)
            ?: throw IllegalStateException("MCPHEE_ORIGIN_REPORT_NULL")
        coroutineContext.ensureActive()
        json.decodeFromJsonElement(raw)
    }

    suspend fun ignoreOriginSuggestion(word: String): Unit = synchronized(stateLock) {
        val lower = spellingKey(word)
        if (lower.isNotEmpty() && lower !in ignoredOriginSuggestions) {
            val next = HashSet(ignoredOriginSuggestions).apply { add(lower) }
            configureRustPatchLocked(
                buildJsonObject { put("ignoredOriginSuggestions", JsonArray(next.map(::JsonPrimitive))) },
            )
            ignoredOriginSuggestions.add(lower)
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

    internal fun cacheSizesForTest(): Pair<Int, Int> = synchronized(stateLock) {
        analyzeCache.size to imeCache.size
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

    private fun configureRustPatchLocked(patch: JsonObject) {
        val h = nativeHandle
        if (h <= 0L) return
        McpheeNativeBridge.dispatch(h, "configure", patch)
    }

    private fun syncFullStateToRustLocked(defaultProfile: String? = null) {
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
        configureRustPatchLocked(cfg)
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
        private val WORD_RE = Regex("[\\p{L}\\p{M}\\p{N}_]+(?:['\\u2019][\\p{L}\\p{M}\\p{N}_]+)*")

        internal fun computeSpecDigest(rulesBytes: ByteArray, vocabBytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(rulesBytes)
            md.update(byteArrayOf(0))
            md.update(vocabBytes)
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Applies non-overlapping UTF-16 replacement spans directly onto [original], keeping all
         * untouched characters (including any unpaired UTF-16 surrogates) byte-for-byte intact.
         */
        internal fun applyUtf16EditsPreservingOriginal(
            original: String,
            spans: List<Triple<Int, Int, String>>,
        ): String {
            if (spans.isEmpty()) return original
            val sorted = spans.sortedWith(compareBy<Triple<Int, Int, String>> { it.first }.thenBy { it.second })
            val n = original.length
            var cursor = 0
            for ((start, end, _) in sorted) {
                require(start in 0..n && end in start..n && start >= cursor) {
                    "MCPHEE_INVALID_EDIT_SPAN: [$start, $end) after $cursor in len=$n"
                }
                require(!splitsSurrogatePair(original, start) && !splitsSurrogatePair(original, end)) {
                    "MCPHEE_SURROGATE_BOUNDARY_SPLIT: [$start, $end)"
                }
                cursor = end
            }
            val out = StringBuilder(n + 16)
            cursor = 0
            for ((start, end, replacement) in sorted) {
                if (start > cursor) out.append(original, cursor, start)
                out.append(replacement)
                cursor = end
            }
            if (cursor < n) out.append(original, cursor, n)
            return out.toString()
        }

        private fun splitsSurrogatePair(s: String, idx: Int): Boolean =
            idx > 0 && idx < s.length && Character.isHighSurrogate(s[idx - 1]) && Character.isLowSurrogate(s[idx])

        private fun normalizePlain(s: String): String {
            val nfc = if (Normalizer.isNormalized(s, Normalizer.Form.NFC)) s else Normalizer.normalize(s, Normalizer.Form.NFC)
            return if ('\u2019' in nfc) nfc.replace('\u2019', '\'') else nfc
        }

        private fun spellingKey(word: String): String =
            normalizePlain(word).lowercase(Locale.US)

        private fun normWord(word: String): String {
            val n = spellingKey(word)
            return if (n.endsWith("'s") && n.length > 2) n.dropLast(2) else n
        }

        private fun pluralKey(norm: String): String =
            if (norm.codePointCount(0, norm.length) > 4 && norm.endsWith("s") && !norm.endsWith("ss")) {
                norm.dropLast(1)
            } else {
                norm
            }

        private fun repeatKey(value: String): String {
            val tokens = WORD_RE.findAll(value).map { spellingKey(it.value) }.toList()
            return if (tokens.size > 1) tokens.joinToString(" ") else pluralKey(normWord(value))
        }
    }
}
