package com.fuseki.mcpheekeyboard.mcphee

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.UserOverlay
import com.fuseki.mcpheekeyboard.suggest.hasInnerCapital
import com.fuseki.mcpheekeyboard.suggest.withFirstCapital
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.system.measureTimeMillis

/**
 * Pure native Kotlin McPhee engine (zero QuickJS/JS runtime).
 *
 * Runs the canonical `en_US_2026` Hunspell dictionary + shared `spec/rules.json`,
 * character-lattice Viterbi phrase decoding, frequency/bigram contextual ranking,
 * region split/merge fixes, repetition (`echo`/`obscure`) detection, capitalization analysis,
 * Anglo-Saxon word-origin reporting, and personal knowledge persistence directly on ART/JVM.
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

    private data class OriginData(
        val wordToCode: HashMap<String, String>,
        val angloEquivs: HashMap<String, List<String>>,
    )

    private data class Rules(
        val misspelled: Boolean,
        val unknown: Boolean,
        val doublespace: Boolean,
        val sentenceCapitalization: Boolean,
        val terminalPunctuation: Boolean,
        val echo: Boolean,
        val obscureRepeat: Boolean,
        val culture: Boolean,
        val caps: Boolean,
        val origin: Boolean,
    )

    private data class TokenWord(
        val value: String,
        val start: Int,
        val end: Int,
        val cls: String,
    )

    private data class RawIssue(
        val kind: String,
        val value: String,
        val start: Int,
        val end: Int,
        val classification: String,
        var expected: String? = null,
        var collapseTo: String? = null,
        var regionFix: McPheeFix? = null,
        var contextFix: McPheeFix? = null,
        var contextSuggestions: List<String>? = null,
        var norm: String? = null,
        var distance: Int? = null,
        var phraseWords: Int? = null,
        var capsKind: String? = null,
        var message: String? = null,
    )

    private data class CapsStart(
        val start: Int,
        val end: Int,
        val value: String,
        val startCase: String,
        val fromLineStart: Boolean,
    )

    private data class CapsGap(
        val start: Int,
        val end: Int,
        val width: Int,
    )

    private data class CapsObs(
        val starts: List<CapsStart>,
        val gaps: List<CapsGap>,
    )

    private data class CapsStyleDef(
        val id: String,
        val label: String,
        val startCase: String,
        val sentenceGap: String?,
    )

    private data class SplitCand(
        val text: String,
        val parts: List<String>,
        val cost: Double,
        val dist: Int,
        val viaBottomKey: Boolean = false,
    )

    private class EngineData(
        val spec: McPheeSpec,
        val primaryDict: HunspellDictionary,
        val dict2026: HunspellDictionary?,
        val freqRank: HashMap<String, Int>,
        val bigrams: SwipeBigramTable,
        val wordToId: HashMap<String, Int>,
        val origins: OriginData,
        val allRepRules: List<Pair<String, String>>,
        val commonNamesExact: HashSet<String>,
        val commonNamesByLower: HashMap<String, String>,
    ) {
        // Canonical base dictionary policy: en_US_2026 is the sole default base when loaded
        // (matching Web McPhee 03-checker.js), leaving legacy en_US optional only if dict2026 is absent.
        val dicts: List<HunspellDictionary> = if (dict2026 != null) listOf(dict2026) else listOf(primaryDict)
    }

    private class ScratchBuffers {
        val r0 = IntArray(HunspellDictionary.MAX_INDEX_LEN + 4)
        val r1 = IntArray(HunspellDictionary.MAX_INDEX_LEN + 4)
        val r2 = IntArray(HunspellDictionary.MAX_INDEX_LEN + 4)
    }

    private val scratchLocal = ThreadLocal.withInitial { ScratchBuffers() }
    private val json = Json { ignoreUnknownKeys = true }
    private val stateLock = Any()

    @Volatile
    private var data: EngineData? = null

    private val thesaurusLock = Any()

    @Volatile
    private var cachedThesaurus: McPheeThesaurus? = null

    @Volatile
    private var initInfo: McPheeInitInfo? = null

    @Volatile
    private var storageKey: String = DEFAULT_STORAGE_KEY

    @Volatile
    private var dictGeneration: Long = 0L

    /** Keys of the saved words and the contacts; [userForms] has how they are written. */
    private val customWords = HashSet<String>()
    private var userForms: UserOverlay = UserOverlay.EMPTY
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
            var loaded: EngineData? = null
            val elapsed = measureTimeMillis {
                loaded = coroutineScope {
                    val specDef = async { McPheeSpec.load(assetLoader) }
                    val dictsDef = async {
                        if (assetLoader is AndroidMcPheeAssetLoader) {
                            val pair = SharedHunspellCache.loadShared(assetLoader)
                            pair.primary to pair.dict2026
                        } else {
                            val pDef = async {
                                val (aff, dic) = McPheeAssetLoader.readHunspellPair(
                                    assetLoader,
                                    "vendor/typo/en_US.aff",
                                    "vendor/typo/en_US.dic",
                                )
                                HunspellDictionary.parse(aff, dic)
                            }
                            val d26Def = async {
                                runCatching {
                                    val (aff, dic) = McPheeAssetLoader.readHunspellPair(
                                        assetLoader,
                                        "vendor/typo/en_US_2026.aff",
                                        "vendor/typo/en_US_2026.dic",
                                    )
                                    HunspellDictionary.parse(aff, dic)
                                }.getOrNull()
                            }
                            pDef.await() to d26Def.await()
                        }
                    }
                    val freqDef = async {
                        val text = assetLoader.readText("vendor/wordfreq/en-30k.txt")
                        parseFreqAndIds(text)
                    }
                    val bigramDef = async {
                        val text = assetLoader.readText("vendor/wordfreq/en-bigrams.txt")
                        SwipeBigramTable.parse(text)
                    }
                    val originsDef = async {
                        parseOrigins(assetLoader.readText("vendor/etymology/en-origins.txt"))
                    }
                    val namesDef = async {
                        val names = LexiconConstants.parseCommonNames(
                            assetLoader.readText("vendor/names/common-names-en.txt"),
                        )
                        val exact = HashSet<String>(names.size * 2)
                        val byLower = HashMap<String, String>(names.size * 2)
                        for (name in names) {
                            exact.add(name)
                            byLower.putIfAbsent(name.lowercase(Locale.US), name)
                        }
                        exact to byLower
                    }
                    val harperDef = async {
                        HarperGrammarBridge.ensureLoaded()
                    }
                    val loadedSpec = specDef.await()
                    val (p, d26) = dictsDef.await()
                    val (fMap, idMap) = freqDef.await()
                    val bg = bigramDef.await()
                    val orig = originsDef.await()
                    val (namesExact, namesByLower) = namesDef.await()
                    harperDef.await()
                    val reps = LinkedHashSet<Pair<String, String>>(d26?.repRules ?: p.repRules)
                    EngineData(loadedSpec, p, d26, fMap, bg, idMap, orig, reps.toList(), namesExact, namesByLower)
                }
            }
            val engineData = loaded!!
            val info = synchronized(stateLock) {
                storageKey = customDictStorageKey
                loadPersistedListsLocked()
                data = engineData
                initDurationMs = elapsed
                val checkerIds = buildList {
                    if (engineData.dict2026 != null) add("spell2026")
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
            logger.info("McPhee native Kotlin initialized: version=${info.version} initMs=$elapsed customWords=${info.customWords} profile=$defaultProfile")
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
        val engineData = requireData()
        val gen = dictGeneration
        val key = AnalyzeCacheKey(text, profile, caret, includeFixes, includeCaps, gen)
        synchronized(stateLock) {
            analyzeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        return withContext(Dispatchers.Default) {
            val ctx = coroutineContext
            val checkCancelled: () -> Unit = { ctx.ensureActive() }
            checkCancelled()
            lateinit var result: McPheeAnalysis
            val elapsed = measureTimeMillis {
                result = analyzeCore(engineData, text, profile, caret, includeFixes, includeCaps, checkCancelled)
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
        val engineData = requireData()
        val gen = dictGeneration
        val key = ImeCacheKey(text, profile, caret, backwardCaret, includeCaps, gen)
        synchronized(stateLock) {
            imeCache[key]?.let {
                lastAnalyzeDurationMs = 0L
                return it
            }
        }
        return withContext(Dispatchers.Default) {
            val ctx = coroutineContext
            val checkCancelled: () -> Unit = { ctx.ensureActive() }
            checkCancelled()
            lateinit var result: McPheeImeCheck
            val elapsed = measureTimeMillis {
                val analysis = analyzeCore(
                    engineData,
                    text,
                    profile,
                    caret,
                    includeFixes = true,
                    includeCaps = includeCaps,
                    checkCancelled = checkCancelled,
                )
                checkCancelled()
                val backward = backwardFixFromIssues(text, analysis.issues, backwardCaret)
                result = McPheeImeCheck(analysis = analysis, backwardFix = backward)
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
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        checkCancelled()
        val engineData = requireData()
        val analysis = analyzeCore(engineData, text, profile, caret = null, includeFixes = true, includeCaps = false, checkCancelled = checkCancelled)
        checkCancelled()
        backwardFixFromIssues(text, analysis.issues, caret)
    }

    suspend fun planLocalFix(
        text: String,
        profile: String = "standard",
    ): McPheeLocalFixPlan = withContext(Dispatchers.Default) {
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        checkCancelled()
        val engineData = requireData()
        val rules = rulesForProfile(profile)
        val snap = snapshotUserSets()
        val analysis = analyzeCore(engineData, text, profile, caret = null, includeFixes = true, includeCaps = false, checkCancelled = checkCancelled)
        checkCancelled()
        val excluded = excludedRanges(text)
        val starts = if (rules.sentenceCapitalization) {
            strictSentenceStarts(text, capsObservations(engineData, text, excluded, snap, checkCancelled), excluded)
        } else {
            emptySet()
        }

        data class EditOp(
            val start: Int,
            val end: Int,
            val to: String,
            val viterbi: Boolean,
            val spacing: Boolean,
            val source: McPheeFixSource,
        )
        val rawEdits = ArrayList<EditOp>()
        for (issue in analysis.issues) {
            checkCancelled()
            var op: EditOp? = null
            when {
                (issue.kind == "word" && issue.classification == "misspelled") ||
                    issue.kind == "grammar" ||
                    issue.kind == PersonalFormIndex.KIND_STYLE_PREFERENCE -> {
                    val bf = issue.bestFix
                    if (bf != null && bf.automatic) {
                        op = EditOp(bf.start, bf.end, bf.to, bf.viterbi, spacing = false, source = bf.source)
                    }
                }
                issue.kind == "capitalization" -> {
                    val bf = issue.bestFix
                    if (bf != null) {
                        op = EditOp(bf.start, bf.end, bf.to, viterbi = false, spacing = false, source = bf.source)
                    }
                }
                issue.kind == "doublespace" -> {
                    val bf = issue.bestFix
                    if (bf != null) {
                        op = EditOp(bf.start, bf.end, bf.to, viterbi = false, spacing = true, source = bf.source)
                    }
                }
            }
            if (op != null && !op.spacing && starts.contains(op.start)) op = op.copy(to = withFirstCapital(op.to))
            if (op != null) rawEdits.add(op)
        }

        rawEdits.sortWith(compareBy<EditOp> { it.start }.thenByDescending { it.end - it.start })
        val accepted = ArrayList<EditOp>(rawEdits.size)
        var lastEnd = -1
        for (op in rawEdits) {
            if (op.start < lastEnd || op.start < 0 || op.end > text.length) continue
            if (text.substring(op.start, op.end) == op.to) continue
            accepted.add(op)
            lastEnd = op.end
        }

        val sb = StringBuilder(text)
        var wordChanges = 0
        var spaceRuns = 0
        for (i in accepted.lastIndex downTo 0) {
            val op = accepted[i]
            sb.replace(op.start, op.end, op.to)
            if (op.spacing) spaceRuns++ else wordChanges++
        }
        McPheeLocalFixPlan(
            text = sb.toString(),
            edits = accepted.map {
                McPheeFix(
                    start = it.start,
                    end = it.end,
                    to = it.to,
                    automatic = true,
                    viterbi = it.viterbi,
                    source = it.source,
                    from = text.substring(it.start, it.end),
                )
            },
            wordChangeCount = wordChanges,
            spaceRuns = spaceRuns,
        )
    }

    suspend fun addCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty()) {
            customWords.add(key)
            saveListLocked(storageKey, customWords)
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun removeCustomWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (customWords.remove(key)) {
            saveListLocked(storageKey, customWords)
            invalidateAnalysisCachesLocked()
        }
        customWords.sorted()
    }

    suspend fun ignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (key.isNotEmpty()) {
            ignoredWords.add(key)
            saveListLocked("$storageKey:ignored", ignoredWords)
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreWord(word: String): List<String> = synchronized(stateLock) {
        val key = spellingKey(word)
        if (ignoredWords.remove(key)) {
            saveListLocked("$storageKey:ignored", ignoredWords)
            invalidateAnalysisCachesLocked()
        }
        ignoredWords.sorted()
    }

    suspend fun unignoreAll(): List<String> = synchronized(stateLock) {
        ignoredWords.clear()
        saveListLocked("$storageKey:ignored", ignoredWords)
        invalidateAnalysisCachesLocked()
        emptyList()
    }

    suspend fun ignoreRepeat(norm: String): List<String> = synchronized(stateLock) {
        val key = repeatKey(norm)
        if (key.isNotEmpty()) {
            ignoredRepeats.add(key)
            invalidateAnalysisCachesLocked()
        }
        ignoredRepeats.sorted()
    }

    suspend fun clearSessionRepeats(): Unit = synchronized(stateLock) {
        ignoredRepeats.clear()
        invalidateAnalysisCachesLocked()
    }

    suspend fun markNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty()) {
            notRareWords.add(key)
            saveListLocked("$storageKey:notrare", notRareWords)
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun unmarkNotRare(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (notRareWords.remove(key)) {
            saveListLocked("$storageKey:notrare", notRareWords)
            invalidateAnalysisCachesLocked()
        }
        notRareWords.sorted()
    }

    suspend fun markRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (key.isNotEmpty()) {
            repeatExemptWords.add(key)
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
            invalidateAnalysisCachesLocked()
        }
        repeatExemptWords.sorted()
    }

    suspend fun unmarkRepeatExempt(word: String): List<String> = synchronized(stateLock) {
        val key = pluralKey(normWord(word))
        if (repeatExemptWords.remove(key)) {
            saveListLocked("$storageKey:repeat_exempt", repeatExemptWords)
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
            invalidateAnalysisCachesLocked()
        }
        LinkedHashMap(personalTypos)
    }

    suspend fun removePersonalTypo(wrong: String): Map<String, String> = synchronized(stateLock) {
        val lk = spellingKey(wrong)
        if (personalTypos.remove(lk) != null) {
            saveMapLocked("$storageKey:personal_typos", personalTypos)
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
        userForms = UserOverlay(custom, ignored, contacts)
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
        invalidateAnalysisCachesLocked()
    }

    fun setPersonalFormIndex(index: PersonalFormIndex) = synchronized(stateLock) {
        personalFormIndex = index
        invalidateAnalysisCachesLocked()
    }

    suspend fun wordOrigin(word: String): McPheeOriginInfo? = withContext(Dispatchers.Default) {
        val engineData = requireData()
        wordOrigin(engineData.origins, word)
    }

    private fun ensureThesaurus(): McPheeThesaurus {
        cachedThesaurus?.let { return it }
        synchronized(thesaurusLock) {
            cachedThesaurus?.let { return it }
            val parsed = McPheeThesaurus.parse(assetLoader.readText("vendor/etymology/en-thesaurus.txt"))
            cachedThesaurus = parsed
            return parsed
        }
    }

    suspend fun wordAncestry(word: String): McPheeWordAncestry? = withContext(Dispatchers.Default) {
        val engineData = requireData()
        val thes = ensureThesaurus()
        thes.wordAncestry(
            word = word,
            fallbackOrigin = { w -> wordOrigin(engineData.origins, w) },
            metaByCode = ORIGIN_META,
        )
    }

    suspend fun lookupSynonyms(
        word: String,
        prevWord: String = "",
    ): McPheeSynonymLookup? = withContext(Dispatchers.Default) {
        val engineData = requireData()
        val thes = ensureThesaurus()
        thes.lookup(
            word = word,
            prevWord = prevWord,
            rankOf = { w -> rankOf(engineData, w) },
            fallbackOrigin = { w -> wordOrigin(engineData.origins, w) },
            metaByCode = ORIGIN_META,
        )
    }

    suspend fun normalizeContextualSynonyms(
        word: String,
        rawLlmOutput: String,
    ): List<McPheeSynonymGroup>? = withContext(Dispatchers.Default) {
        val engineData = requireData()
        val thes = ensureThesaurus()
        thes.normalizeContextualSynonyms(
            targetWord = word,
            rawLlmText = rawLlmOutput,
            fallbackOrigin = { w -> wordOrigin(engineData.origins, w) },
            metaByCode = ORIGIN_META,
        )
    }

    suspend fun convertCaps(
        text: String,
        styleId: String,
        profile: String = "standard",
    ): McPheeCapsConversion = withContext(Dispatchers.Default) {
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        checkCancelled()
        val engineData = requireData()
        val snap = snapshotUserSets()
        val style = CAPS_STYLES.firstOrNull { it.id == styleId } ?: CAPS_STYLES.first()
        val obs = capsObservations(engineData, text, excludedRanges(text), snap, checkCancelled)
        checkCancelled()
        val changes = capsChangesFrom(text, obs, style)
        val sb = StringBuilder(text)
        for (i in changes.lastIndex downTo 0) {
            val (s, e, rep) = changes[i]
            sb.replace(s, e, rep)
        }
        McPheeCapsConversion(text = sb.toString(), changeCount = changes.size)
    }

    suspend fun originReport(
        text: String,
        profile: String = "standard",
    ): McPheeOriginReport = withContext(Dispatchers.Default) {
        val ctx = coroutineContext
        val checkCancelled: () -> Unit = { ctx.ensureActive() }
        checkCancelled()
        val engineData = requireData()
        val snap = snapshotUserSets()
        val origins = engineData.origins
        val counts = LinkedHashMap<String, Int>(ORIGIN_GROUPS.size)
        for (g in ORIGIN_GROUPS) counts[g.id] = 0

        if (origins.wordToCode.isEmpty()) {
            return@withContext McPheeOriginReport(
                groups = ORIGIN_GROUPS.map { McPheeOriginGroup(it.id, it.label, it.germanic, 0, 0) },
            )
        }

        val excluded = excludedRanges(text)
        var totalWords = 0
        var knownWords = 0
        var germanicCount = 0

        data class MutableOrigSugg(
            val word: String,
            val key: String,
            val origin: McPheeOriginInfo,
            val alternatives: List<String>,
            val start: Int,
            val spans: ArrayList<List<Int>>,
        )
        val suggMap = LinkedHashMap<String, MutableOrigSugg>()

        var iter = 0
        for (m in WORD_RE.findAll(text)) {
            if ((++iter and 0x1F) == 0) checkCancelled()
            val start = m.range.first
            val end = m.range.last + 1
            val token = m.value
            if (isRangeExcluded(excluded, start, end)) continue
            if (!isAsciiWord(token)) continue
            totalWords++
            val info = wordOrigin(origins, token) ?: continue
            knownWords++
            counts[info.group] = (counts[info.group] ?: 0) + 1
            if (info.germanic) germanicCount++

            val lower = spellingKey(token)
            if (!info.germanic && !snap.ignoredOrigins.contains(lower) && !snap.custom.contains(lower)) {
                val alts = origins.angloEquivs[lower]
                if (!alts.isNullOrEmpty()) {
                    val existing = suggMap[lower]
                    if (existing != null) {
                        existing.spans.add(listOf(start, end))
                    } else {
                        suggMap[lower] = MutableOrigSugg(
                            word = token,
                            key = lower,
                            origin = info,
                            alternatives = alts,
                            start = start,
                            spans = arrayListOf(listOf(start, end)),
                        )
                    }
                }
            }
        }

        val groupList = ORIGIN_GROUPS.map { g ->
            val cnt = counts[g.id] ?: 0
            val pct = if (knownWords > 0) ((cnt.toDouble() / knownWords) * 100.0 + 0.5).toInt() else 0
            McPheeOriginGroup(g.id, g.label, g.germanic, cnt, pct)
        }
        val suggs = suggMap.values.sortedBy { it.start }.map { s ->
            McPheeOriginSuggestion(
                word = s.word,
                key = s.key,
                origin = s.origin,
                alternatives = s.alternatives,
                count = s.spans.size,
                start = s.start,
                spans = s.spans,
            )
        }
        val germPct = if (knownWords > 0) ((germanicCount.toDouble() / knownWords) * 100.0 + 0.5).toInt() else null
        McPheeOriginReport(
            totalWords = totalWords,
            knownWords = knownWords,
            unknownWords = totalWords - knownWords,
            germanicCount = germanicCount,
            germanicPercent = germPct,
            groups = groupList,
            suggestions = suggs,
        )
    }

    suspend fun ignoreOriginSuggestion(word: String): Unit = synchronized(stateLock) {
        val lower = spellingKey(word)
        if (lower.isNotEmpty()) {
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

    override fun close() {
        synchronized(stateLock) {
            data = null
            initInfo = null
            analyzeCache.clear()
            imeCache.clear()
        }
        synchronized(thesaurusLock) {
            cachedThesaurus = null
        }
    }

    // ---- Core Native Analysis Pipeline ----

    private data class UserSetsSnapshot(
        val custom: Set<String>,
        val forms: UserOverlay,
        val ignored: Set<String>,
        val notRare: Set<String>,
        val repeatExempt: Set<String>,
        val personalTypos: Map<String, String>,
        val ignoredRepeats: Set<String>,
        val ignoredOrigins: Set<String>,
        val formIndex: PersonalFormIndex,
    )

    private fun snapshotUserSets(): UserSetsSnapshot = synchronized(stateLock) {
        UserSetsSnapshot(
            custom = HashSet(customWords),
            forms = userForms,
            ignored = HashSet(ignoredWords),
            notRare = HashSet(notRareWords),
            repeatExempt = HashSet(repeatExemptWords),
            personalTypos = HashMap(personalTypos),
            ignoredRepeats = HashSet(ignoredRepeats),
            ignoredOrigins = HashSet(ignoredOriginSuggestions),
            formIndex = personalFormIndex,
        )
    }

    private fun requireData(): EngineData =
        data ?: throw IllegalStateException("McPheeEngine is not initialized")

    private fun analyzeCore(
        engineData: EngineData,
        text: String,
        profile: String,
        caret: Int?,
        includeFixes: Boolean,
        includeCaps: Boolean,
        checkCancelled: () -> Unit = {},
    ): McPheeAnalysis {
        checkCancelled()
        val rules = rulesForProfile(profile)
        val snap = snapshotUserSets()
        val excluded = excludedRanges(text)
        val protectedSpans = if (!snap.formIndex.isEmpty) {
            snap.formIndex.findProtectedSpans(text, excluded)
        } else {
            emptyList()
        }
        val styleIssues = if (!snap.formIndex.isEmpty) {
            snap.formIndex.findStyleIssues(text, profile, excluded)
        } else {
            emptyList()
        }
        val tokenExcluded = if (protectedSpans.isEmpty() && styleIssues.isEmpty()) {
            excluded
        } else {
            val extra = ArrayList<Pair<Int, Int>>(excluded.size + protectedSpans.size + styleIssues.size)
            extra.addAll(excluded)
            for (ps in protectedSpans) {
                if (!PersonalFormIndex.isPlainStandardToken(ps.text)) {
                    extra.add(ps.start to ps.end)
                }
            }
            for (st in styleIssues) {
                extra.add(st.start to st.end)
            }
            mergeRanges(extra)
        }
        val harperExcluded = if (protectedSpans.isEmpty() && styleIssues.isEmpty()) {
            excluded
        } else {
            val extra = ArrayList<Pair<Int, Int>>(excluded.size + protectedSpans.size + styleIssues.size)
            extra.addAll(excluded)
            for (ps in protectedSpans) extra.add(ps.start to ps.end)
            for (st in styleIssues) extra.add(st.start to st.end)
            mergeRanges(extra)
        }
        checkCancelled()
        val capsObs = if (rules.caps || rules.sentenceCapitalization || includeCaps) {
            capsObservations(engineData, text, tokenExcluded, snap, checkCancelled)
        } else {
            null
        }
        checkCancelled()
        val starts = if (rules.sentenceCapitalization && capsObs != null) {
            strictSentenceStarts(text, capsObs, tokenExcluded)
        } else {
            null
        }

        val rawIssues = ArrayList<RawIssue>()
        val words = ArrayList<TokenWord>()

        var tokenIter = 0
        for (m in TOKEN_RE.findAll(text)) {
            if ((++tokenIter and 0x0F) == 0) checkCancelled()
            val start = m.range.first
            val end = m.range.last + 1
            if (isRangeExcluded(tokenExcluded, start, end)) continue
            val wordVal = m.groups[1]?.value
            if (wordVal != null) {
                val cls = classify(engineData, wordVal, snap)
                words.add(TokenWord(wordVal, start, end, cls))
                val lower = spellingKey(wordVal)
                if (snap.ignored.contains(lower)) continue
                var expected: String? = null
                if (rules.culture && wordVal == lower && !snap.custom.contains(lower) &&
                    !snap.personalTypos.containsKey(lower) && !COMMON_TYPOS.containsKey(lower)
                ) {
                    expected = cultureFix(engineData, lower)
                    if (expected == null && cls == "unknown" && lower.isNotEmpty()) {
                        expected = engineData.commonNamesByLower[lower]
                            ?: if (dictHas(engineData, titleCase(lower))) titleCase(lower) else null
                    }
                    if (expected == null && cls == "misspelled" && lower.length >= 3 && dictHas(engineData, lower.uppercase(Locale.US))) {
                        expected = lower.uppercase(Locale.US)
                    }
                }
                when {
                    expected != null -> rawIssues.add(
                        RawIssue("culture", wordVal, start, end, "culture", expected = expected),
                    )
                    cls != "ok" && ((cls == "misspelled" && rules.misspelled) || (cls == "unknown" && rules.unknown)) -> rawIssues.add(
                        RawIssue("word", wordVal, start, end, cls),
                    )
                    starts != null && (starts.contains(start) || wordVal == "i") && cls == "ok" -> rawIssues.add(
                        RawIssue("capitalization", wordVal, start, end, "capitalization"),
                    )
                }
            } else {
                val spaceVal = m.groups[2]?.value
                if (spaceVal != null && rules.doublespace) {
                    val collapseTo = classifySpaceRun(text, start, spaceVal.length)
                    if (collapseTo != null) {
                        rawIssues.add(
                            RawIssue("doublespace", spaceVal, start, end, "doublespace", collapseTo = collapseTo),
                        )
                    }
                }
            }
        }

        checkCancelled()
        val typingSpan = if (caret != null) wordAtCaret(text, caret) else null
        var grammarFailure: String? = null
        if (rules.misspelled && includeFixes) {
            addContextualSingleAndContractionIssues(engineData, text, words, rawIssues, typingSpan, snap, checkCancelled)
            attachRegionFixes(engineData, text, words, rawIssues, typingSpan, snap, checkCancelled)
            attachViterbiFixes(engineData, text, words, rawIssues, typingSpan, snap, checkCancelled)
            grammarFailure = addHarperGrammarIssues(text, profile, harperExcluded, typingSpan, rawIssues, snap, checkCancelled)
        }
        for (st in styleIssues) {
            val src = if (st.kind == PersonalFormIndex.KIND_STYLE_PREFERENCE) {
                McPheeFixSource.STYLE_PREFERENCE
            } else {
                McPheeFixSource.STYLE_CONSISTENCY
            }
            rawIssues.add(
                RawIssue(
                    kind = st.kind,
                    value = st.value,
                    start = st.start,
                    end = st.end,
                    classification = st.kind,
                    expected = st.expected,
                    contextFix = McPheeFix(
                        start = st.start,
                        end = st.end,
                        to = st.expected,
                        automatic = st.automatic,
                        viterbi = false,
                        source = src,
                        from = st.value,
                    ),
                    contextSuggestions = listOf(st.expected),
                    message = st.message,
                ),
            )
        }

        checkCancelled()
        val phraseCovered = if (rules.echo) {
            addPhraseRepetitionIssues(text, words, excluded, rawIssues, ECHO_WINDOW_WORDS, snap, checkCancelled)
        } else {
            emptySet()
        }
        if (rules.echo || rules.obscureRepeat) {
            addRepetitionIssues(engineData, words, rules, rawIssues, phraseCovered, snap, checkCancelled)
        }
        checkCancelled()
        if (rules.terminalPunctuation) {
            val trimmed = text.trimEnd { it.isWhitespace() || it in TextEditPlanner.PLACEHOLDER_CHARS }
            if (trimmed.isNotEmpty() && !TERMINAL_PUNCT_RE.containsMatchIn(trimmed) &&
                !isRangeExcluded(excluded, trimmed.length - 1, trimmed.length)
            ) {
                rawIssues.add(
                    RawIssue("punctuation", trimmed.substring(trimmed.length - 1), trimmed.length - 1, trimmed.length, "punctuation"),
                )
            }
        }
        if (rules.caps && capsObs != null) {
            val flagged = mergeRanges(rawIssues.map { it.start to it.end })
            for (c in capsDeparturesFrom(text, capsObs)) {
                if (!isRangeExcluded(flagged, c.start, c.end)) {
                    rawIssues.add(c)
                }
            }
        }

        val filtered = if (typingSpan != null) {
            rawIssues.filter { issue ->
                if (issue.start < typingSpan.first || issue.end > typingSpan.second) {
                    true
                } else {
                    issue.kind != "word" && issue.kind != "grammar" && issue.kind != "culture" && issue.kind != "capitalization" && issue.kind != "caps"
                }
            }
        } else {
            rawIssues
        }

        // Convert RawIssues into public McPheeIssue list matching canonical bridge output
        var misspelledCount = 0
        var grammarCount = 0
        var styleCount = 0
        var unknownCount = 0
        var cultureCount = 0
        var doublespaceCount = 0
        var echoCount = 0
        var obscureCount = 0
        var capsCount = 0
        var punctuationCount = 0
        var capitalizationCount = 0
        var otherCount = 0

        val out = ArrayList<McPheeIssue>(filtered.size)
        val repeatGroups = LinkedHashMap<String, MutableList<RawIssue>>()
        val seenRegionFixes = HashSet<String>()

        for (issue in filtered) {
            checkCancelled()
            val secRank = sectionOrderFor(issue.kind, issue.classification)
            when (issue.kind) {
                "echo", "obscure" -> {
                    val rKey = "${issue.kind}:${issue.norm ?: spellingKey(issue.value)}"
                    repeatGroups.getOrPut(rKey) { ArrayList() }.add(issue)
                }
                "word" -> {
                    val cls = issue.classification
                    var spanStart = issue.start
                    var spanEnd = issue.end
                    var displayVal = issue.value
                    val rf = issue.regionFix
                    if (rf != null && rf.end > rf.start) {
                        val rfKey = "${rf.start}:${rf.end}:${rf.to}"
                        if (!seenRegionFixes.add(rfKey)) continue
                        spanStart = rf.start
                        spanEnd = rf.end
                        displayVal = text.substring(spanStart, spanEnd)
                    }
                    if (cls == "misspelled") misspelledCount++ else unknownCount++
                    val (bestFix, suggestions) = if (!includeFixes) {
                        null to emptyList()
                    } else {
                        buildWordSuggestions(engineData, text, issue, snap)
                    }
                    out.add(
                        McPheeIssue(
                            id = "$cls:$spanStart:$spanEnd:$displayVal",
                            kind = "word",
                            classification = cls,
                            value = displayVal,
                            norm = spellingKey(displayVal),
                            start = spanStart,
                            end = spanEnd,
                            bestFix = bestFix,
                            suggestions = suggestions,
                            occurrences = listOf(McPheeSpan(spanStart, spanEnd, displayVal)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "grammar" -> {
                    grammarCount++
                    val primary = issue.contextFix
                    val allSuggs = ArrayList<McPheeFix>(4)
                    val seen = HashSet<String>(6)
                    if (primary != null && seen.add(primary.to)) {
                        allSuggs.add(primary)
                    }
                    issue.contextSuggestions.orEmpty().forEach { s ->
                        if (allSuggs.size < 4 && seen.add(s)) {
                            allSuggs.add(
                                McPheeFix(
                                    start = issue.start,
                                    end = issue.end,
                                    to = s,
                                    automatic = false,
                                    viterbi = false,
                                    source = McPheeFixSource.HARPER_GRAMMAR,
                                    from = issue.value,
                                ),
                            )
                        }
                    }
                    out.add(
                        McPheeIssue(
                            id = "grammar:${issue.start}:${issue.end}:${issue.value}",
                            kind = "grammar",
                            classification = "grammar",
                            value = issue.value,
                            norm = spellingKey(issue.value),
                            start = issue.start,
                            end = issue.end,
                            bestFix = primary,
                            suggestions = allSuggs,
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            message = issue.message,
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "style_preference", "style_consistency" -> {
                    styleCount++
                    val fix = issue.contextFix
                    out.add(
                        McPheeIssue(
                            id = "${issue.kind}:${issue.start}:${issue.end}:${issue.value}",
                            kind = issue.kind,
                            classification = issue.classification,
                            value = issue.value,
                            norm = spellingKey(issue.value),
                            start = issue.start,
                            end = issue.end,
                            bestFix = fix,
                            suggestions = if (fix != null) listOf(fix) else emptyList(),
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            message = issue.message,
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "culture" -> {
                    cultureCount++
                    val exp = issue.expected ?: titleCase(issue.value)
                    val fix = McPheeFix(
                        start = issue.start,
                        end = issue.end,
                        to = exp,
                        automatic = true,
                        viterbi = false,
                        source = McPheeFixSource.CULTURE,
                        from = issue.value,
                    )
                    out.add(
                        McPheeIssue(
                            id = "culture:${issue.start}:${issue.end}:${issue.value}",
                            kind = "culture",
                            classification = "culture",
                            value = issue.value,
                            norm = spellingKey(issue.value),
                            start = issue.start,
                            end = issue.end,
                            bestFix = fix,
                            suggestions = listOf(fix),
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "capitalization" -> {
                    capitalizationCount++
                    val capTo = titleCase(issue.value)
                    val fix = McPheeFix(
                        start = issue.start,
                        end = issue.end,
                        to = capTo,
                        automatic = true,
                        viterbi = false,
                        source = McPheeFixSource.CAPITALIZATION,
                        from = issue.value,
                    )
                    out.add(
                        McPheeIssue(
                            id = "capitalization:${issue.start}:${issue.end}",
                            kind = "capitalization",
                            classification = "capitalization",
                            value = issue.value,
                            norm = spellingKey(issue.value),
                            start = issue.start,
                            end = issue.end,
                            bestFix = fix,
                            suggestions = listOf(fix),
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "doublespace" -> {
                    doublespaceCount++
                    val to = issue.collapseTo ?: " "
                    val fix = McPheeFix(
                        start = issue.start,
                        end = issue.end,
                        to = to,
                        automatic = true,
                        viterbi = false,
                        source = McPheeFixSource.DOUBLE_SPACE,
                        from = issue.value,
                    )
                    out.add(
                        McPheeIssue(
                            id = "doublespace:${issue.start}:${issue.end}",
                            kind = "doublespace",
                            classification = "doublespace",
                            value = issue.value,
                            start = issue.start,
                            end = issue.end,
                            bestFix = fix,
                            suggestions = listOf(fix),
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "caps" -> {
                    capsCount++
                    val fix = issue.expected?.let {
                        McPheeFix(
                            start = issue.start,
                            end = issue.end,
                            to = it,
                            automatic = true,
                            viterbi = false,
                            source = McPheeFixSource.CAPS_STYLE,
                            from = issue.value,
                        )
                    }
                    out.add(
                        McPheeIssue(
                            id = "caps:${issue.start}:${issue.end}",
                            kind = "caps",
                            classification = "caps",
                            value = issue.value,
                            start = issue.start,
                            end = issue.end,
                            bestFix = fix,
                            suggestions = if (fix != null) listOf(fix) else emptyList(),
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            capsKind = issue.capsKind,
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                "punctuation" -> {
                    punctuationCount++
                    out.add(
                        McPheeIssue(
                            id = "punctuation:${issue.start}:${issue.end}",
                            kind = "punctuation",
                            classification = "punctuation",
                            value = issue.value,
                            start = issue.start,
                            end = issue.end,
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
                else -> {
                    otherCount++
                    out.add(
                        McPheeIssue(
                            id = "${issue.kind}:${issue.start}:${issue.end}",
                            kind = issue.kind,
                            classification = issue.classification,
                            value = issue.value,
                            start = issue.start,
                            end = issue.end,
                            occurrences = listOf(McPheeSpan(issue.start, issue.end, issue.value)),
                            count = 1,
                            sectionOrder = secRank,
                        ),
                    )
                }
            }
        }

        for ((rKey, group) in repeatGroups) {
            val first = group.first()
            if (first.kind == "echo") echoCount++ else obscureCount++
            out.add(
                McPheeIssue(
                    id = rKey,
                    kind = first.kind,
                    classification = first.classification,
                    value = first.value,
                    norm = first.norm ?: spellingKey(first.value),
                    start = first.start,
                    end = first.end,
                    bestFix = null,
                    suggestions = emptyList(),
                    occurrences = group.map { McPheeSpan(it.start, it.end, it.value) },
                    distance = first.distance,
                    phraseWords = first.phraseWords,
                    count = group.size,
                    sectionOrder = sectionOrderFor(first.kind, first.classification),
                ),
            )
        }

        out.sortWith(compareBy<McPheeIssue> { it.sectionOrder }.thenBy { it.start })

        val caps = if (includeCaps && capsObs != null) {
            buildCapsReport(text, capsObs)
        } else {
            McPheeCapsReport()
        }

        return McPheeAnalysis(
            issues = out,
            caps = caps,
            counts = McPheeIssueCounts(
                misspelled = misspelledCount,
                grammar = grammarCount,
                style = styleCount,
                unknown = unknownCount,
                culture = cultureCount,
                doublespace = doublespaceCount,
                echo = echoCount,
                obscure = obscureCount,
                caps = capsCount,
                punctuation = punctuationCount,
                capitalization = capitalizationCount,
                other = otherCount,
            ),
            wordCount = words.size,
            grammarFailure = grammarFailure,
        )
    }

    private fun backwardFixFromIssues(text: String, issues: List<McPheeIssue>, backwardCaret: Int): McPheeBackwardFix {
        if (text.isEmpty() || issues.isEmpty()) return McPheeBackwardFix(found = false)
        var best: McPheeIssue? = null
        for (issue in issues) {
            if (issue.kind != "word" && issue.kind != "grammar") continue
            if (issue.classification != "misspelled" && issue.bestFix == null) continue
            if (issue.start > backwardCaret) continue
            if (best == null || issue.start > best.start) best = issue
        }
        val target = best ?: return McPheeBackwardFix(found = false)
        val primary = target.bestFix ?: target.suggestions.firstOrNull() ?: return McPheeBackwardFix(found = false)
        val primaryKey = "${primary.start}:${primary.end}:${spellingKey(primary.to)}"
        val alternatives = ArrayList<McPheeFix>(4)
        for (cand in target.suggestions) {
            if (alternatives.size >= 4) break
            val k = "${cand.start}:${cand.end}:${spellingKey(cand.to)}"
            if (k != primaryKey) alternatives.add(cand)
        }
        return McPheeBackwardFix(
            found = true,
            issueId = target.id,
            start = primary.start,
            end = primary.end,
            from = text.substring(primary.start, primary.end),
            to = primary.to,
            automatic = primary.automatic,
            viterbi = primary.viterbi,
            source = primary.source,
            alternatives = alternatives,
        )
    }

    // ---- Dictionary, Classification & Suggestion Engine ----

    /**
     * The casing fix for a lowercase word. The curated culture lists always apply. A cased
     * vocabulary display ("Walnut", "LED") never overrides a lowercase dictionary word ("walnut",
     * "led"); upstream mcphee `03-checker.js` still applies it and needs the same rule.
     */
    private fun cultureFix(engineData: EngineData, lower: String): String? =
        CULTURE_ALLCAPS[lower]
            ?: (if (CULTURE_WORDS.contains(lower)) titleCase(lower) else null)
            ?: engineData.spec.vocabCasedByLower[lower]?.takeUnless { dictHas(engineData, lower) }

    private fun dictHas(engineData: EngineData, word: String): Boolean {
        if (engineData.spec.vocabLowercase.contains(word) || engineData.spec.vocabCasedExact.contains(word)) {
            return true
        }
        if (engineData.commonNamesExact.contains(word)) {
            return true
        }
        for (d in engineData.dicts) {
            if (d.contains(word)) return true
        }
        return false
    }

    /**
     * Catches high-confidence contextual slips that pass single-token dictionary checks (Issue 10):
     * - Standalone lowercase `"s"` -> `"a"` (adjacent key on QWERTY) between words that `a` stands
     *   between (`"I've got s pickleball event"`, not `"the s key"`).
     * - Contextual `"id"` -> `"I'd"` when followed by a modal/verb complement (`"that id love to"`).
     */
    private fun addContextualSingleAndContractionIssues(
        engineData: EngineData,
        text: String,
        words: List<TokenWord>,
        rawIssues: MutableList<RawIssue>,
        typingSpan: Pair<Int, Int>?,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ) {
        for (i in words.indices) {
            if ((i and 0x1F) == 0) checkCancelled()
            val tok = words[i]
            if (typingSpan != null && tok.start == typingSpan.first && tok.end == typingSpan.second) continue
            val lower = spellingKey(tok.value)
            if (snap.ignored.contains(lower) || snap.custom.contains(lower)) continue

            if (tok.value == "s") {
                val prev = words.getOrNull(i - 1)
                val next = words.getOrNull(i + 1)
                if (prev != null && next != null &&
                    text.substring(prev.end, tok.start) == " " && text.substring(tok.end, next.start) == " " &&
                    next.end != typingSpan?.second &&
                    isPlaceForA(engineData, spellingKey(prev.value), spellingKey(next.value))
                ) {
                    rawIssues.add(
                        RawIssue(
                            kind = "word",
                            value = tok.value,
                            start = tok.start,
                            end = tok.end,
                            classification = "misspelled",
                            contextFix = McPheeFix(
                                start = tok.start,
                                end = tok.end,
                                to = "a",
                                automatic = true,
                                viterbi = false,
                                source = McPheeFixSource.CONTEXTUAL_RULE,
                                from = tok.value,
                            ),
                        ),
                    )
                }
            } else if (lower == "id" && tok.value == "id") {
                val prevLow = if (i > 0) spellingKey(words[i - 1].value) else ""
                val nextLow = if (i + 1 < words.size) spellingKey(words[i + 1].value) else ""
                if (nextLow in ID_CONTRACTION_NEXT_VERBS && prevLow !in ID_LITERAL_PREV_WORDS) {
                    rawIssues.add(
                        RawIssue(
                            kind = "word",
                            value = tok.value,
                            start = tok.start,
                            end = tok.end,
                            classification = "misspelled",
                            contextFix = McPheeFix(
                                start = tok.start,
                                end = tok.end,
                                to = "I'd",
                                automatic = true,
                                viterbi = false,
                                source = McPheeFixSource.CONTEXTUAL_RULE,
                                from = tok.value,
                            ),
                        ),
                    )
                }
            }
        }
    }

    /** Whether `a` is likelier between these words than a lone letter that is meant. */
    private fun isPlaceForA(engineData: EngineData, prevLower: String, nextLower: String): Boolean {
        if (!hasBigram(engineData, prevLower, "a")) return false
        val alone = unigramBits(engineData, nextLower)
        // A missing pair speaks against `a` only where the word is common enough for its pairs to be listed.
        val afterA = if (hasBigram(engineData, "a", nextLower)) lmCost(engineData, "a", nextLower) else maxOf(alone, RAREST_PAIR_BITS)
        return lmCost(engineData, prevLower, "a") + afterA - alone < LONE_LETTER_BITS
    }

    /**
     * Runs the native Rust `harper-core` offline grammar checker (Brill POS tagger + curated rules)
     * on the whole text, skipping URLs/emails, the active typing word, and spans already flagged
     * by McPheeEngine's spelling/split/space passes.
     *
     * @return where the checker panicked on this text ([McPheeAnalysis.grammarFailure]), or null.
     */
    private fun addHarperGrammarIssues(
        text: String,
        profile: String,
        excluded: List<Pair<Int, Int>>,
        typingSpan: Pair<Int, Int>?,
        rawIssues: MutableList<RawIssue>,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ): String? {
        if (text.length < 4) return null
        checkCancelled()
        val answer = try {
            HarperGrammarBridge.lint(text, profile)
        } catch (err: Throwable) {
            logger.error("HARPER_LINT_FAILED profile=$profile len=${text.length}", err)
            throw err
        }
        if (answer.failure != null) {
            logger.error("HARPER_LINT_FAILED profile=$profile len=${text.length} at=${answer.failure}")
            return answer.failure
        }
        val harperIssues = checkNotNull(answer.value) { "HARPER_JNI_LINT_EMPTY: neither issues nor a failure" }
        if (harperIssues.isEmpty()) return null

        val existingSpans = rawIssues.map { it.start to it.end }
        for (h in harperIssues) {
            checkCancelled()
            if (h.start < 0 || h.end <= h.start || h.end > text.length) continue
            if (h.suggestions.isEmpty()) continue
            if (isRangeExcluded(excluded, h.start, h.end)) continue
            if (typingSpan != null && h.start < typingSpan.second && h.end > typingSpan.first) continue
            if (existingSpans.any { (s, e) -> h.start < e && h.end > s }) continue

            val spanVal = text.substring(h.start, h.end)
            val key = spellingKey(spanVal)
            if (key.isNotEmpty() && snap.ignored.contains(key)) continue
            // If user explicitly added a single custom word, do not flag it as a grammar error.
            if (spanVal.none { it.isWhitespace() } && snap.custom.contains(key)) continue

            val primaryText = h.suggestions.first()
            if (primaryText == spanVal) continue
            val isAuto = h.rule in HARPER_AUTO_RULES
            rawIssues.add(
                RawIssue(
                    kind = "grammar",
                    value = spanVal,
                    start = h.start,
                    end = h.end,
                    classification = "grammar",
                    contextFix = McPheeFix(
                        start = h.start,
                        end = h.end,
                        to = primaryText,
                        automatic = isAuto,
                        viterbi = false,
                        source = McPheeFixSource.HARPER_GRAMMAR,
                        from = spanVal,
                    ),
                    contextSuggestions = h.suggestions,
                    message = h.message,
                ),
            )
        }
        return null
    }

    private fun lookupAutofix(lower: String, snap: UserSetsSnapshot): Pair<String, McPheeFixSource>? {
        snap.personalTypos[lower]?.let { return it to McPheeFixSource.PERSONAL_TYPO }
        COMMON_TYPOS[lower]?.let { return it to McPheeFixSource.COMMON_TYPO }
        return null
    }

    private fun classify(engineData: EngineData, word: String, snap: UserSetsSnapshot): String {
        if (word.length <= 1) return "ok"
        for (c in word) {
            if (c.isDigit() || c == '_') return "ok"
        }
        val lower = spellingKey(word)
        if (snap.custom.contains(lower)) return "ok"
        if (snap.personalTypos.containsKey(lower) && (word == word.lowercase(Locale.US) || isTitleCase(word))) {
            return "misspelled"
        }
        val plain = normalizePlain(word)
        if (dictHas(engineData, plain) || dictHas(engineData, lower)) return "ok"
        if (!isAsciiWord(word)) return "unknown"
        if (isTitleCase(word) && lookupAutofix(lower, snap) != null) return "misspelled"
        if (word != word.lowercase(Locale.US)) return "unknown"
        if (engineData.spec.vocabCasedByLower.containsKey(lower)) return "unknown"
        if (lower.length >= 3 && (dictHas(engineData, titleCase(plain)) || engineData.commonNamesByLower.containsKey(lower))) {
            return "unknown"
        }
        return "misspelled"
    }

    private fun tokenOk(engineData: EngineData, word: String, snap: UserSetsSnapshot): Boolean {
        if (word.isEmpty()) return false
        val lower = spellingKey(word)
        if (lower.length == 1) return lower == "a" || lower == "i"
        if (!isAsciiWord(word)) return false
        if (snap.custom.contains(lower)) return true
        val plain = normalizePlain(word)
        if (dictHas(engineData, plain) || dictHas(engineData, lower)) return true
        val pi = pronounIForm(lower)
        if (pi != null && dictHas(engineData, pi)) return true
        return false
    }

    private fun wordFreqCost(engineData: EngineData, lower: String): Double {
        if (lower == "a" || lower == "i") return ln(4.0)
        var r = engineData.freqRank[lower]
        if ('\'' in lower) {
            val cr = CONTRACTION_FREQ_RANK[lower]
            if (cr != null && (r == null || cr < r)) r = cr
            if (r == null) r = engineData.freqRank[lower.replace("'", "")]
        }
        if (r != null && r > 0) return ln(r + 1.0)
        if (STOPWORDS.contains(lower)) return ln(50.0)
        return ln(50_000.0)
    }

    private fun candidateFreqCost(engineData: EngineData, candKey: String): Double {
        if (' ' !in candKey) return wordFreqCost(engineData, candKey)
        val parts = candKey.split(' ')
        var sum = 0.0
        for (p in parts) sum += wordFreqCost(engineData, p)
        return sum + 0.5 * (parts.size - 1)
    }

    /**
     * Truthful corpus/morphological frequency rank matching Web `03-checker.js:rankOf`
     * (with 30-rule stemmer backoff and zero synthetic rank-1 lies for `notRareWords`).
     */
    private fun rankOf(engineData: EngineData, norm: String): Int {
        var r = engineData.freqRank[norm]
        if (r == null) r = engineData.freqRank[pluralKey(norm)]
        if (r == null && '\'' in norm) {
            r = engineData.freqRank[norm.replace("'", "")]
        }
        if (r == null || r > OBSCURE_RANK) {
            for (stem in originStemCandidates(engineData.spec, norm)) {
                val sr = engineData.freqRank[stem]
                if (sr != null && sr > 0) {
                    val scaled = Math.round(sr * 2.5).toInt()
                    if (r == null || scaled < r) r = scaled
                }
            }
        }
        return r ?: 100_000
    }

    private fun splitCandidates(engineData: EngineData, lower: String, snap: UserSetsSnapshot): List<SplitCand> {
        if (lower.length < 3 || lower.length > MAX_SUGGEST_LENGTH) return emptyList()
        if (!isLowerAsciiWord(lower)) return emptyList()
        val twoWordByText = LinkedHashMap<String, SplitCand>()
        fun addTwo(cand: SplitCand) {
            val prev = twoWordByText[cand.text]
            if (prev == null || cand.cost < prev.cost) {
                twoWordByText[cand.text] = cand
            }
        }
        val maxSingleAnchorCost = ln(2501.0)
        // Pure missing-space 2-word splits ("thequick" -> "the quick")
        for (i in 1 until lower.length) {
            val a = lower.substring(0, i)
            val b = lower.substring(i)
            if (!tokenOk(engineData, a, snap) || !tokenOk(engineData, b, snap)) continue
            val cost = wordFreqCost(engineData, a) + wordFreqCost(engineData, b)
            addTwo(SplitCand(polishPronounI("$a $b"), listOf(a, b), cost, dist = 1, viaBottomKey = false))
        }
        // Bottom-row v/b/n key hit instead of Spacebar ("Onlybslight" -> "Only slight", "inbthe" -> "in the")
        for (i in 1 until lower.length - 1) {
            if (lower[i] !in "vbn") continue
            val a = lower.substring(0, i)
            val b = lower.substring(i + 1)
            if (!tokenOk(engineData, a, snap) || !tokenOk(engineData, b, snap)) continue
            val aCost = wordFreqCost(engineData, a)
            val bCost = wordFreqCost(engineData, b)
            if ((a.length == 1 && bCost > maxSingleAnchorCost) || (b.length == 1 && aCost > maxSingleAnchorCost)) continue
            addTwo(SplitCand(polishPronounI("$a $b"), listOf(a, b), aCost + bCost + 1.2, dist = 1, viaBottomKey = true))
        }
        if (twoWordByText.isNotEmpty()) {
            return twoWordByText.values.sortedWith(compareBy<SplitCand> { it.cost }.thenBy { it.text })
        }
        // Compound v/b/n-for-Space + 1-edit typo on one half ("oiecebof" -> "piece of")
        if (lower.length in 5..18) {
            val maxAnchorCost = ln(2001.0)
            val maxFixedCost = ln(5001.0)
            val compound = LinkedHashMap<String, SplitCand>()
            fun addCompound(cand: SplitCand) {
                val prev = compound[cand.text]
                if (prev == null || cand.cost < prev.cost) {
                    compound[cand.text] = cand
                }
            }
            for (i in 1 until lower.length - 1) {
                if (lower[i] !in "vbn") continue
                val a = lower.substring(0, i)
                val b = lower.substring(i + 1)
                if (tokenOk(engineData, b, snap) && a.length >= 3) {
                    val bCost = wordFreqCost(engineData, b)
                    if (bCost <= maxAnchorCost) {
                        for (aFix in editDistance1Words(engineData, a, snap)) {
                            val aCost = wordFreqCost(engineData, aFix)
                            if (aCost <= maxFixedCost) {
                                addCompound(SplitCand(polishPronounI("$aFix $b"), listOf(aFix, b), aCost + bCost + 3.2, dist = 2, viaBottomKey = true))
                            }
                        }
                    }
                }
                if (tokenOk(engineData, a, snap) && b.length >= 3) {
                    val aCost = wordFreqCost(engineData, a)
                    if (aCost <= maxAnchorCost) {
                        for (bFix in editDistance1Words(engineData, b, snap)) {
                            val bCost = wordFreqCost(engineData, bFix)
                            if (bCost <= maxFixedCost) {
                                addCompound(SplitCand(polishPronounI("$a $bFix"), listOf(a, bFix), aCost + bCost + 3.2, dist = 2, viaBottomKey = true))
                            }
                        }
                    }
                }
            }
            if (compound.isNotEmpty()) {
                return compound.values.sortedWith(compareBy<SplitCand> { it.cost }.thenBy { it.text })
            }
        }
        if (lower.length in 6..20) {
            val threeWord = ArrayList<SplitCand>()
            val maxCommonCost = ln(2501.0)
            for (p in 1 until lower.length - 1) {
                val w1 = lower.substring(0, p)
                if (!tokenOk(engineData, w1, snap) || wordFreqCost(engineData, w1) > maxCommonCost) continue
                for (q in p + 1 until lower.length) {
                    val w2 = lower.substring(p, q)
                    val w3 = lower.substring(q)
                    if (!tokenOk(engineData, w2, snap) || !tokenOk(engineData, w3, snap)) continue
                    if (wordFreqCost(engineData, w2) > maxCommonCost || wordFreqCost(engineData, w3) > maxCommonCost) continue
                    val cost = wordFreqCost(engineData, w1) + wordFreqCost(engineData, w2) + wordFreqCost(engineData, w3)
                    threeWord.add(SplitCand(polishPronounI("$w1 $w2 $w3"), listOf(w1, w2, w3), cost, dist = 2))
                }
            }
            threeWord.sortWith(compareBy<SplitCand> { it.cost }.thenBy { it.text })
            return threeWord
        }
        return emptyList()
    }

    private fun editDistance1Words(engineData: EngineData, lower: String, snap: UserSetsSnapshot): List<String> {
        if (lower.length > MAX_SUGGEST_LENGTH || !isLowerAsciiWord(lower)) return emptyList()
        val seen = HashSet<String>(16)
        val out = ArrayList<String>(16)

        fun accept(cand: String) {
            if (cand.isEmpty() || cand == lower || seen.contains(cand)) return
            if (cand.length == 1 && cand != "a" && cand != "i") return
            if (dictHas(engineData, cand) || snap.custom.contains(cand)) {
                seen.add(cand)
                out.add(cand)
                return
            }
            val pi = pronounIForm(cand)
            if (pi != null && dictHas(engineData, pi)) {
                seen.add(cand)
                out.add(pi)
            }
        }

        // Adjacent transpositions
        val chars = lower.toCharArray()
        for (t in 0 until chars.size - 1) {
            if (chars[t] == chars[t + 1]) continue
            val tmp = chars[t]
            chars[t] = chars[t + 1]
            chars[t + 1] = tmp
            accept(String(chars))
            chars[t + 1] = chars[t]
            chars[t] = tmp
        }
        // Single deletions
        val sb = StringBuilder(lower.length + 1)
        for (i in lower.indices) {
            sb.setLength(0)
            sb.append(lower, 0, i).append(lower, i + 1, lower.length)
            accept(sb.toString())
        }
        // Single substitutions
        for (i in chars.indices) {
            val orig = chars[i]
            for (ch in ALPHABET) {
                if (ch == orig) continue
                chars[i] = ch
                accept(String(chars))
            }
            chars[i] = orig
        }
        // Single insertions
        for (i in 0..lower.length) {
            for (ch in ALPHABET) {
                sb.setLength(0)
                sb.append(lower, 0, i).append(ch).append(lower, i, lower.length)
                accept(sb.toString())
            }
        }
        // Hunspell REP phonetic substitutions
        for ((from, to) in engineData.allRepRules) {
            var idx = lower.indexOf(from)
            while (idx >= 0) {
                val cand = lower.substring(0, idx) + to + lower.substring(idx + from.length)
                if (' ' !in cand) accept(cand)
                idx = lower.indexOf(from, idx + 1)
            }
        }
        return out
    }

    private fun suggestWords(engineData: EngineData, word: String, limit: Int, snap: UserSetsSnapshot): List<String> {
        val lower = spellingKey(word)
        if (lower.isEmpty() || lower.length > MAX_SUGGEST_LENGTH) return emptyList()
        val scratch = scratchLocal.get()!!

        val cands = LinkedHashMap<String, Pair<Int, Double>>() // display -> (dist, score)
        fun pushCand(raw: String, dist: Int, bonus: Double = 0.0) {
            val key = spellingKey(raw)
            if (key == lower) return
            val score = dist * 4.5 + candidateFreqCost(engineData, key) - bonus
            val prev = cands[raw]
            if (prev == null || score < prev.second) {
                cands[raw] = dist to score
            }
        }

        lookupAutofix(lower, snap)?.let { (mapped, _) ->
            pushCand(correctionStyle(word, mapped), dist = 1, bonus = 10.0)
        }

        val edit1 = editDistance1Words(engineData, lower, snap)
        for (e1 in edit1) {
            val kbBonus = if (e1.length == lower.length) {
                val kd = singleSubQwertyDist(lower, e1)
                if (kd in 0.01f..1.5f) 1.6 - 0.6 * kd else 0.0
            } else if (isAdjacentTransposition(lower, e1)) {
                1.4
            } else {
                0.0
            }
            pushCand(correctionStyle(word, e1), dist = 1, bonus = kbBonus)
        }

        val splits = splitCandidates(engineData, lower, snap)
        for (sp in splits.take(4)) {
            pushCand(correctionStyle(word, sp.text), dist = sp.dist, bonus = 0.5)
        }

        // Fast native OSA<=2 search across full Hunspell dictionaries when edit-1 wasn't rich
        if (edit1.size < 3 && isLowerAsciiWord(lower) && lower.length in 3..MAX_SUGGEST_LENGTH) {
            for (d in engineData.dicts) {
                d.collectOsaMax2(lower, scratch.r0, scratch.r1, scratch.r2) { w, dist ->
                    if (dist == 2) {
                        pushCand(correctionStyle(word, w), dist = 2, bonus = 0.0)
                    }
                }
            }
        }

        return cands.entries
            .sortedWith(compareBy<Map.Entry<String, Pair<Int, Double>>> { it.value.second }.thenBy { it.key })
            .take(limit)
            .map { it.key }
    }

    private fun pickCorrection(engineData: EngineData, word: String, snap: UserSetsSnapshot): Pair<String, McPheeFixSource>? {
        if (classify(engineData, word, snap) != "misspelled") return null
        val lower = spellingKey(word)
        lookupAutofix(lower, snap)?.let { (mapped, source) ->
            return correctionStyle(word, mapped) to source
        }
        val scratch = scratchLocal.get()!!
        val raw = suggestWords(engineData, word, limit = 32, snap = snap)
        val singleWords = raw.filter { s ->
            ' ' !in s && isValidSingleSuggestion(s) && dictHas(engineData, normalizePlain(s))
        }
        var bestSingle = 3
        for (s in singleWords) {
            val d = HunspellDictionary.osaDistanceMax2(lower, spellingKey(s), scratch.r0, scratch.r1, scratch.r2)
            if (d < bestSingle) bestSingle = d
        }
        val splits = splitCandidates(engineData, lower, snap).filter { it.dist == 1 }
        val commonSplitCost = ln(2001.0)
        val commonSplits = splits.filter { sp -> sp.parts.all { wordFreqCost(engineData, it) <= commonSplitCost } }

        val maxSingleDist = if (word.length >= 5) 2 else 1
        if (word.length >= 4 && bestSingle <= maxSingleDist) {
            val tied = singleWords.filter { s ->
                HunspellDictionary.osaDistanceMax2(lower, spellingKey(s), scratch.r0, scratch.r1, scratch.r2) == bestSingle
            }
            if (tied.size == 1) {
                if (bestSingle == 1 && commonSplits.isNotEmpty()) return null
                return correctionStyle(word, tied[0]) to McPheeFixSource.SINGLE_WORD
            }
            if (bestSingle == 1) return null
        }

        if (splits.isNotEmpty()) {
            val maxAutoWordCost = ln(15001.0)
            val good = splits.filter { sp -> sp.parts.all { wordFreqCost(engineData, it) <= maxAutoWordCost } }
            if (good.size == 1 && (bestSingle > 1 || word.length < 4)) {
                return polishPronounI(correctionStyle(word, good[0].text)) to McPheeFixSource.SINGLE_WORD
            }
            if (good.size >= 2 && bestSingle > 1 && (good[1].cost - good[0].cost) >= 4.0) {
                return polishPronounI(correctionStyle(word, good[0].text)) to McPheeFixSource.SINGLE_WORD
            }
        }
        return null
    }

    private fun buildWordSuggestions(
        engineData: EngineData,
        text: String,
        issue: RawIssue,
        snap: UserSetsSnapshot,
    ): Pair<McPheeFix?, List<McPheeFix>> {
        val list = ArrayList<McPheeFix>(5)
        val seen = HashSet<String>(8)

        fun push(
            start: Int,
            end: Int,
            to: String,
            automatic: Boolean,
            viterbi: Boolean,
            source: McPheeFixSource,
            fromText: String? = null,
        ) {
            if (to.isEmpty() || list.size >= 5) return
            val k = "$start:$end:${spellingKey(to)}"
            if (seen.add(k)) {
                val safeFrom = fromText ?: if (start >= 0 && end <= text.length && end >= start) {
                    text.substring(start, end)
                } else {
                    issue.value
                }
                list.add(
                    McPheeFix(
                        start = start,
                        end = end,
                        to = to,
                        automatic = automatic,
                        viterbi = viterbi,
                        source = source,
                        from = safeFrom,
                    ),
                )
            }
        }

        issue.regionFix?.let { rf -> push(rf.start, rf.end, rf.to, rf.automatic, rf.viterbi, rf.source, rf.from) }
        issue.contextFix?.let { cf -> push(cf.start, cf.end, cf.to, cf.automatic, cf.viterbi, cf.source, cf.from) }
        val ctxSugSource = issue.contextFix?.source ?: McPheeFixSource.CONTEXTUAL_BIGRAM
        issue.contextSuggestions?.forEach { cs ->
            push(issue.start, issue.end, cs, automatic = false, viterbi = false, source = ctxSugSource, fromText = issue.value)
        }

        val preferred = if (issue.classification == "misspelled") {
            pickCorrection(engineData, issue.value, snap)?.also { (p, src) ->
                push(issue.start, issue.end, p, automatic = true, viterbi = false, source = src, fromText = issue.value)
            }
        } else {
            null
        }

        // Surface a 1-tap (non-automatic) split fix when a TitleCase unknown token is a clear v/b/n-for-Space slip
        // (e.g. "Onlybslight" -> "Only slight") without letting Fix All alter genuine proper names.
        val unknownSplitFix = if (issue.classification == "unknown" && isTitleCase(issue.value)) {
            val lower = spellingKey(issue.value)
            val vbnSplit = splitCandidates(engineData, lower, snap)
                .firstOrNull { sp ->
                    sp.viaBottomKey &&
                        sp.dist == 1 &&
                        sp.parts.size == 2 &&
                        sp.parts.all { p ->
                            (p == "a" || p == "i" || (p.length >= 2 && p !in TINY_SPLIT_FILLERS)) &&
                                wordFreqCost(engineData, p) <= ln(15001.0)
                        }
                }
            if (vbnSplit != null && editDistance1Words(engineData, lower, snap).isEmpty()) {
                val styled = polishPronounI(correctionStyle(issue.value, vbnSplit.text))
                McPheeFix(
                    start = issue.start,
                    end = issue.end,
                    to = styled,
                    automatic = false,
                    viterbi = false,
                    source = McPheeFixSource.SINGLE_WORD,
                    from = issue.value,
                ).also { uf ->
                    push(uf.start, uf.end, uf.to, uf.automatic, uf.viterbi, uf.source, uf.from)
                }
            } else {
                null
            }
        } else {
            null
        }

        for (rawS in suggestWords(engineData, issue.value, limit = 5, snap = snap)) {
            push(issue.start, issue.end, rawS, automatic = false, viterbi = false, source = McPheeFixSource.SINGLE_WORD, fromText = issue.value)
        }

        if (list.isEmpty() && issue.value.length > 1 && issue.value == issue.value.uppercase(Locale.US)) {
            val title = issue.value[0] + issue.value.substring(1).lowercase(Locale.US)
            push(issue.start, issue.end, title, automatic = false, viterbi = false, source = McPheeFixSource.SINGLE_WORD, fromText = issue.value)
        }

        val bestFix = if (issue.classification == "misspelled") {
            when {
                issue.regionFix?.automatic == true -> issue.regionFix
                issue.contextFix?.automatic == true -> issue.contextFix
                preferred != null -> McPheeFix(
                    start = issue.start,
                    end = issue.end,
                    to = preferred.first,
                    automatic = true,
                    viterbi = false,
                    source = preferred.second,
                    from = issue.value,
                )
                else -> null
            }
        } else {
            unknownSplitFix
        }
        return bestFix?.let { inUserForm(engineData, text, it, snap) } to list.map { inUserForm(engineData, text, it, snap) }
    }

    /** [fix] with each of its words as the user writes it ([UserOverlay.formOf]). */
    private fun inUserForm(engineData: EngineData, text: String, fix: McPheeFix, snap: UserSetsSnapshot): McPheeFix {
        // The user's own replacement for a typo is written as it was given.
        if (fix.source == McPheeFixSource.PERSONAL_TYPO) return fix
        val phrase = fix.to.split(' ').joinToString(" ") { word ->
            val key = spellingKey(word)
            val form = snap.forms.formOf(key, key, PersonalTypingModel.EMPTY, { dictHas(engineData, it) }) ?: return@joinToString word
            if ('\u2019' in word) form.replace('\'', '\u2019') else form
        }
        val copiesCapital = text[fix.start].isUpperCase() && fix.to.first().isUpperCase()
        return fix.copy(to = if (copiesCapital) withFirstCapital(phrase) else phrase)
    }

    // ---- Region Splits/Merges & Contextual Bigram Disambiguation ----

    private fun pickRegionFix(engineData: EngineData, left: String, right: String, snap: UserSetsSnapshot): String? {
        val original = "$left $right"
        val concat = left + right
        if (concat.length > MAX_SUGGEST_LENGTH) return null
        val originalLower = spellingKey(original)
        val concatLower = spellingKey(concat)
        if (!isLowerAsciiWord(concatLower)) return null
        val scratch = scratchLocal.get()!!

        val found = ArrayList<String>(4)
        val seen = HashSet<String>(4)
        fun consider(cand: String) {
            val key = spellingKey(cand)
            if (key == originalLower || !seen.add(key)) return
            if (HunspellDictionary.osaDistanceMax2(originalLower, key, scratch.r0, scratch.r1, scratch.r2) > 1) return
            found.add(cand)
        }

        if (tokenOk(engineData, concatLower, snap)) consider(concatLower)
        for (i in 1 until concatLower.length) {
            val a = concatLower.substring(0, i)
            val b = concatLower.substring(i)
            if (tokenOk(engineData, a, snap) && tokenOk(engineData, b, snap)) consider("$a $b")
        }
        if (found.isEmpty()) return null
        val chosen = if (found.size == 1) {
            found[0]
        } else {
            val joined = found.filter { ' ' !in it }
            if (joined.size == 1 && found.size == 2) {
                val other = if (found[0] == joined[0]) found[1] else found[0]
                if (candidateFreqCost(engineData, joined[0]) + 1.0 < candidateFreqCost(engineData, other)) {
                    joined[0]
                } else {
                    null
                }
            } else {
                null
            }
        } ?: return null

        val styled = if (isTitleCase(left)) titleCase(chosen) else chosen
        return polishPronounI(styled)
    }

    private fun attachRegionFixes(
        engineData: EngineData,
        text: String,
        words: List<TokenWord>,
        issues: List<RawIssue>,
        typingSpan: Pair<Int, Int>?,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ) {
        val byStart = HashMap<Int, RawIssue>()
        for (iss in issues) {
            if (iss.kind == "word" && iss.classification == "misspelled") {
                if (typingSpan != null && iss.start >= typingSpan.first && iss.end <= typingSpan.second) continue
                byStart[iss.start] = iss
            }
        }
        if (byStart.isEmpty()) return

        fun maybeAttach(issue: RawIssue?, fix: McPheeFix) {
            if (issue == null) return
            val existing = issue.regionFix
            if (existing == null || (fix.automatic && !existing.automatic) ||
                (fix.automatic == existing.automatic &&
                    candidateFreqCost(engineData, spellingKey(fix.to)) < candidateFreqCost(engineData, spellingKey(existing.to)))
            ) {
                issue.regionFix = fix
            }
        }

        for (i in 0 until words.size - 1) {
            if ((i and 0x0F) == 0) checkCancelled()
            val left = words[i]
            val right = words[i + 1]
            if (right.start != left.end + 1 || text[left.end] != ' ') continue
            val leftKey = spellingKey(left.value)
            val rightKey = spellingKey(right.value)
            if (snap.ignored.contains(leftKey) || snap.ignored.contains(rightKey)) continue

            val leftMiss = left.cls == "misspelled" && byStart.containsKey(left.start)
            val rightMiss = right.cls == "misspelled" && byStart.containsKey(right.start)
            if (!leftMiss && !rightMiss) continue
            if (leftMiss && lookupAutofix(leftKey, snap) != null) continue
            if (rightMiss && lookupAutofix(rightKey, snap) != null) continue
            val pairFrom = text.substring(left.start, right.end)

            when {
                leftMiss && rightMiss -> {
                    val to = pickRegionFix(engineData, left.value, right.value, snap) ?: continue
                    val fix = McPheeFix(
                        start = left.start,
                        end = right.end,
                        to = to,
                        automatic = true,
                        viterbi = false,
                        source = McPheeFixSource.REGION_PAIR,
                        from = pairFrom,
                    )
                    maybeAttach(byStart[left.start], fix)
                    maybeAttach(byStart[right.start], fix)
                }
                !leftMiss && rightMiss && left.cls == "ok" -> {
                    val to = pickRegionFix(engineData, left.value, right.value, snap) ?: continue
                    val auto = spellingKey("${left.value} ${right.value}") == "i fi" || isStraySingleLetter(left.value)
                    maybeAttach(
                        byStart[right.start],
                        McPheeFix(
                            start = left.start,
                            end = right.end,
                            to = to,
                            automatic = auto,
                            viterbi = false,
                            source = McPheeFixSource.REGION_PAIR,
                            from = pairFrom,
                        ),
                    )
                }
                leftMiss && !rightMiss && right.cls == "ok" -> {
                    val to = pickRegionFix(engineData, left.value, right.value, snap) ?: continue
                    val auto = isStraySingleLetter(right.value)
                    maybeAttach(
                        byStart[left.start],
                        McPheeFix(
                            start = left.start,
                            end = right.end,
                            to = to,
                            automatic = auto,
                            viterbi = false,
                            source = McPheeFixSource.REGION_PAIR,
                            from = pairFrom,
                        ),
                    )
                }
            }
        }
    }

    // ---- Bigram LM, Noisy-Channel Model, & Character-Lattice Viterbi Phrase Decoder ----

    private data class ViterbiHyp(
        val text: String,
        val words: List<String>,
        val score: Double,
        val charEdits: Int,
        val spaceEdits: Int,
    )

    private fun isVowel(ch: Char): Boolean = ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u'

    private fun channelCost(spec: McPheeSpec, observed: String, candidate: String): Double {
        if (observed == candidate) return 0.0
        val v = spec.viterbi
        val cc = v.channelCosts
        val la = observed.length
        val lb = candidate.length
        if (abs(la - lb) > 2) return cc.fallback

        if (observed.replace("'", "") == candidate.replace("'", "")) return cc.apostrophe

        val scratch = scratchLocal.get()!!
        val d = HunspellDictionary.osaDistanceMax2(observed, candidate, scratch.r0, scratch.r1, scratch.r2)
        if (d == 1) {
            var p = 0
            while (p < la && p < lb && observed[p] == candidate[p]) p++
            if (la == lb) {
                if (p + 1 < la && observed[p] == candidate[p + 1] && observed[p + 1] == candidate[p]) {
                    return cc.transposition
                }
                val ca = observed[p]
                val cb = candidate[p]
                val kd = spec.qwertyDist(ca, cb)
                if (kd <= v.nearKeyDist) return cc.nearSub
                if (isVowel(ca) && isVowel(cb)) return cc.vowelSub
                if (kd <= v.medKeyDist) return cc.medSub
                return cc.farSub
            }
            val longer = if (la > lb) observed else candidate
            val extraCh = longer[p]
            val prevCh = if (p > 0) longer[p - 1] else '\u0000'
            val nextCh = if (p + 1 < longer.length) longer[p + 1] else '\u0000'
            if (extraCh == prevCh || extraCh == nextCh) return cc.doubledLetter
            if (extraCh == '\'') return cc.apostrophe
            if ((prevCh != '\u0000' && spec.qwertyDist(extraCh, prevCh) <= v.nearKeyDist) ||
                (nextCh != '\u0000' && spec.qwertyDist(extraCh, nextCh) <= v.nearKeyDist)
            ) {
                return cc.nearInsDel
            }
            return cc.otherInsDel
        }
        if (d == 2) return cc.edit2
        return cc.fallback
    }

    private fun freqId(engineData: EngineData, lower: String): Int {
        var r = engineData.freqRank[lower]
        if (r == null && '\'' in lower) {
            r = engineData.freqRank[lower.replace("'", "")]
        }
        return if (r != null && r in 1..30_000) r - 1 else -1
    }

    private fun unigramBits(engineData: EngineData, lower: String): Double {
        val v = engineData.spec.viterbi
        if (lower == "a" || lower == "i") return v.pronounABits
        var r = engineData.freqRank[lower]
        if ('\'' in lower) {
            val cr = CONTRACTION_FREQ_RANK[lower]
            if (cr != null && (r == null || cr < r)) r = cr
            if (r == null) {
                r = engineData.freqRank[lower.replace("'", "")]
            }
        }
        if (r != null && r > 0) {
            return ln((r + v.unigramOffset).toDouble()) / LN2 + v.unigramFloorBits
        }
        if (STOPWORDS.contains(lower)) return v.stopwordBits
        return v.oovBits
    }

    private fun lmCost(engineData: EngineData, prevLower: String?, lower: String): Double {
        if (!prevLower.isNullOrEmpty() && engineData.bigrams.size > 0) {
            val id1 = freqId(engineData, prevLower)
            val id2 = freqId(engineData, lower)
            if (id1 >= 0 && id2 >= 0) {
                val q = engineData.bigrams.lookupHalfBits(id1, id2)
                if (q > 0) return q * 0.5
            }
        }
        val backoff = if (!prevLower.isNullOrEmpty()) engineData.spec.viterbi.backoffPenaltyBits else 0.0
        return backoff + unigramBits(engineData, lower)
    }

    private fun hasBigram(engineData: EngineData, prevLower: String?, lower: String): Boolean {
        if (prevLower.isNullOrEmpty() || engineData.bigrams.size == 0) return false
        val id1 = freqId(engineData, prevLower)
        val id2 = freqId(engineData, lower)
        return id1 >= 0 && id2 >= 0 && engineData.bigrams.lookupHalfBits(id1, id2) > 0
    }

    private fun decodePhraseWindow(
        engineData: EngineData,
        rawPhrase: String,
        leftContext: String?,
        rightContext: String?,
        maxCharEdits: Int,
        snap: UserSetsSnapshot,
        beamWidth: Int = engineData.spec.viterbi.beamWidth,
    ): List<ViterbiHyp> {
        val trimmed = rawPhrase.trim()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = trimmed.split(' ')
        val charsSb = StringBuilder(trimmed.length)
        val spaceBeforeList = ArrayList<Boolean>(trimmed.length)
        for (t in tokens.indices) {
            val tok = spellingKey(tokens[t])
            if (tok.isEmpty() || !isLowerAsciiWord(tok)) return emptyList()
            for (c in tok.indices) {
                spaceBeforeList.add(t > 0 && c == 0)
                charsSb.append(tok[c])
            }
        }
        val chars = charsSb.toString()
        val len = chars.length
        if (len !in 2..44) return emptyList()
        val spaceBefore = BooleanArray(len) { spaceBeforeList[it] }
        val spacePrefix = IntArray(len + 1)
        for (k in 0 until len) {
            spacePrefix[k + 1] = spacePrefix[k] + if (spaceBefore[k]) 1 else 0
        }

        val leftCtx = leftContext?.let(::spellingKey)
        val rightCtx = rightContext?.let(::spellingKey)
        val v = engineData.spec.viterbi
        val spaceIns = v.spaceInsertBits
        val spaceDel = v.spaceDeleteBits
        val spaceShift = v.spaceShiftBits

        data class ChunkCand(val word: String, val editCost: Double, val charEdits: Int)
        val chunkCache = HashMap<String, List<ChunkCand>>(64)
        fun candidatesForChunk(chunk: String, allowCharEdit: Boolean): List<ChunkCand> {
            val cacheKey = chunk + if (allowCharEdit) "\u0001" else "\u0000"
            chunkCache[cacheKey]?.let { return it }
            val out = ArrayList<ChunkCand>(8)
            val seen = HashSet<String>(12)
            fun add(w: String, cost: Double, ce: Int) {
                if (w.isEmpty() || !seen.add(w)) return
                out.add(ChunkCand(w, cost, ce))
            }
            val chunkOk = tokenOk(engineData, chunk, snap)
            if (chunkOk) {
                add(chunk, 0.0, 0)
            }
            lookupAutofix(chunk, snap)?.let { (rawMapped, _) ->
                val mapped = spellingKey(rawMapped)
                if (mapped.isNotEmpty() && ' ' !in mapped && tokenOk(engineData, mapped, snap)) {
                    add(mapped, minOf(3.6, channelCost(engineData.spec, chunk, mapped)), 1)
                }
            }
            if (chunk.length in 2..10 && '\'' !in chunk) {
                for (ap in 1 until chunk.length) {
                    val withAp = chunk.substring(0, ap) + "'" + chunk.substring(ap)
                    if (tokenOk(engineData, withAp, snap)) add(withAp, 2.6, 1)
                }
            }
            if (allowCharEdit && chunk.length in 2..12 && !chunkOk) {
                val ed1 = editDistance1Words(engineData, chunk, snap)
                if (ed1.isNotEmpty()) {
                    data class RankedCand(val word: String, val editCost: Double, val rank: Double)
                    val ranked = ArrayList<RankedCand>(ed1.size)
                    for (si in ed1.indices) {
                        val s = spellingKey(ed1[si])
                        if (!tokenOk(engineData, s, snap)) continue
                        val ec = channelCost(engineData.spec, chunk, s)
                        ranked.add(RankedCand(s, ec, ec + unigramBits(engineData, s)))
                    }
                    ranked.sortWith(compareBy<RankedCand> { it.rank }.thenBy { it.word })
                    val cap = minOf(ranked.size, 8)
                    for (ri in 0 until cap) {
                        add(ranked[ri].word, ranked[ri].editCost, 1)
                    }
                }
            }
            chunkCache[cacheKey] = out
            return out
        }

        data class BeamState(
            val score: Double,
            val lastWord: String?,
            val words: List<String>,
            val charEdits: Int,
            val spaceEdits: Int,
        )

        val beams = Array(len + 1) { ArrayList<BeamState>() }
        beams[0].add(BeamState(0.0, leftCtx, emptyList(), 0, 0))

        for (pos in 0 until len) {
            var states: List<BeamState> = beams[pos]
            if (states.isEmpty()) continue
            if (states.size > 1) {
                val bestByKey = HashMap<String, BeamState>(states.size * 2)
                for (st in states) {
                    val rkey = (st.lastWord ?: "") + "\u0000" + st.charEdits
                    val prevBest = bestByKey[rkey]
                    if (prevBest == null || st.score < prevBest.score) {
                        bestByKey[rkey] = st
                    }
                }
                val pruned = bestByKey.values.sortedBy { it.score }
                states = if (pruned.size > beamWidth) pruned.subList(0, beamWidth) else pruned
            }

            val maxEnd = minOf(len, pos + 18)
            for (end in pos + 1..maxEnd) {
                val chunk = chars.substring(pos, end)
                val internalSpaces = spacePrefix[end] - spacePrefix[pos + 1]
                val missingBoundary = pos > 0 && !spaceBefore[pos]
                val shiftedAtStart = missingBoundary && (
                    (pos > 1 && spaceBefore[pos - 1]) || (pos + 1 < len && spaceBefore[pos + 1])
                )
                val boundaryCost = if (!missingBoundary) 0.0 else if (shiftedAtStart) (spaceShift - spaceDel) else spaceIns
                val stepSpaceCost = boundaryCost + internalSpaces * spaceDel
                val stepSpaceEdits = (if (missingBoundary) 1 else 0) + internalSpaces

                val candsNoEdit = candidatesForChunk(chunk, allowCharEdit = false)
                var candsWithEdit: List<ChunkCand>? = null

                for (cur in states) {
                    val allowCE = cur.charEdits < maxCharEdits && stepSpaceEdits <= 2
                    val list = if (allowCE) {
                        candsWithEdit ?: candidatesForChunk(chunk, allowCharEdit = true).also { candsWithEdit = it }
                    } else {
                        candsNoEdit
                    }
                    if (list.isEmpty()) continue

                    for (cand in list) {
                        if (cur.charEdits + cand.charEdits > maxCharEdits) continue
                        val lm = lmCost(engineData, cur.lastWord, cand.word)
                        val nextScore = cur.score + lm + cand.editCost + stepSpaceCost
                        val nextWords = ArrayList<String>(cur.words.size + 1)
                        nextWords.addAll(cur.words)
                        nextWords.add(cand.word)
                        beams[end].add(
                            BeamState(
                                score = nextScore,
                                lastWord = cand.word,
                                words = nextWords,
                                charEdits = cur.charEdits + cand.charEdits,
                                spaceEdits = cur.spaceEdits + stepSpaceEdits,
                            ),
                        )
                    }
                }
            }
        }

        val finals = beams[len]
        if (finals.isEmpty()) return emptyList()

        val byText = HashMap<String, ViterbiHyp>(finals.size)
        for (f in finals) {
            val total = f.score + if (!rightCtx.isNullOrEmpty()) lmCost(engineData, f.lastWord, rightCtx) else 0.0
            val phrase = f.words.joinToString(" ")
            val existing = byText[phrase]
            if (existing == null || total < existing.score) {
                byText[phrase] = ViterbiHyp(phrase, f.words, total, f.charEdits, f.spaceEdits)
            }
        }
        return byText.values
            .sortedWith(compareBy<ViterbiHyp> { it.score }.thenBy { it.text })
            .take(5)
    }

    private fun stylePhraseRewrite(originalText: String, phraseLower: String): String {
        var out = phraseLower
        if (originalText.isNotEmpty() && originalText[0] in 'A'..'Z' &&
            (originalText.length == 1 || originalText[1] in 'a'..'z' || originalText[1] == '\'' || originalText[1] == '\u2019' || originalText[1] == ' ')
        ) {
            out = withFirstCapital(out)
        }
        if ('\u2019' in originalText) {
            out = out.replace('\'', '\u2019')
        }
        return polishPronounI(out)
    }

    private fun attachViterbiFixes(
        engineData: EngineData,
        text: String,
        words: List<TokenWord>,
        issues: List<RawIssue>,
        typingSpan: Pair<Int, Int>?,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ) {
        val byStart = HashMap<Int, RawIssue>()
        for (iss in issues) {
            if (iss.kind == "word" && iss.classification == "misspelled") {
                if (typingSpan != null && iss.start >= typingSpan.first && iss.end <= typingSpan.second) continue
                byStart[iss.start] = iss
            }
        }
        if (byStart.isEmpty()) return

        val visited = HashSet<Int>()
        for (i in words.indices) {
            if (visited.contains(i) || words[i].cls != "misspelled" || !byStart.containsKey(words[i].start)) continue
            checkCancelled()
            if (snap.ignored.contains(spellingKey(words[i].value))) continue

            // Expand contiguous single-space cluster of misspellings (up to 4 tokens).
            val cStart = i
            var cEnd = i
            while (cEnd + 1 < words.size &&
                cEnd - cStart < 3 &&
                words[cEnd + 1].start == words[cEnd].end + 1 &&
                text[words[cEnd].end] == ' ' &&
                words[cEnd + 1].cls == "misspelled" &&
                byStart.containsKey(words[cEnd + 1].start) &&
                !snap.ignored.contains(spellingKey(words[cEnd + 1].value))
            ) {
                cEnd++
            }
            for (v in cStart..cEnd) visited.add(v)

            if (cStart == cEnd && lookupAutofix(spellingKey(words[cStart].value), snap) != null) continue

            val leftCtx = if (cStart > 0 && words[cStart - 1].cls == "ok" &&
                words[cStart].start == words[cStart - 1].end + 1 && text[words[cStart - 1].end] == ' '
            ) {
                words[cStart - 1].value
            } else {
                null
            }
            val rightCtx = if (cEnd + 1 < words.size && words[cEnd + 1].cls == "ok" &&
                words[cEnd + 1].start == words[cEnd].end + 1 && text[words[cEnd].end] == ' '
            ) {
                words[cEnd + 1].value
            } else {
                null
            }

            val spanStart = words[cStart].start
            val spanEnd = words[cEnd].end
            val rawSpan = text.substring(spanStart, spanEnd)
            val rawLower = spellingKey(rawSpan)

            // 1. Multi-token contiguous misspelling cluster (2..4 tokens): character-lattice Viterbi beam decode.
            if (cEnd > cStart) {
                var anyAutofix = false
                for (a in cStart..cEnd) {
                    if (lookupAutofix(spellingKey(words[a].value), snap) != null) {
                        anyAutofix = true
                        break
                    }
                }
                if (anyAutofix) continue

                var hyps = decodePhraseWindow(engineData, rawSpan, leftCtx, rightCtx, maxCharEdits = 0, snap = snap)
                if (hyps.isEmpty()) {
                    hyps = decodePhraseWindow(engineData, rawSpan, leftCtx, rightCtx, maxCharEdits = 1, snap = snap)
                }
                if (hyps.isNotEmpty() && hyps[0].text != rawLower) {
                    val best = hyps[0]
                    val margin = if (hyps.size > 1) hyps[1].score - best.score else 10.0
                    val autoOk = best.charEdits == 0 && margin >= 3.0
                    val styled = stylePhraseRewrite(rawSpan, best.text)
                    val clusterFix = McPheeFix(
                        start = spanStart,
                        end = spanEnd,
                        to = styled,
                        automatic = autoOk,
                        viterbi = true,
                        source = McPheeFixSource.VITERBI_PHRASE,
                        from = rawSpan,
                    )
                    for (ci in cStart..cEnd) {
                        val iss = byStart[words[ci].start] ?: continue
                        val existing = iss.regionFix
                        if (existing == null || (existing.end - existing.start) < (spanEnd - spanStart)) {
                            iss.regionFix = clusterFix
                        }
                    }
                }
                continue
            }

            val singleIssue = byStart[spanStart] ?: continue

            // 2. Split contraction ("do nt" -> "don't", "ca nt" -> "can't")
            if (singleIssue.regionFix == null && leftCtx != null && words[cStart - 1].value.length >= 2) {
                val pairSpan = text.substring(words[cStart - 1].start, spanEnd)
                val pairConcat = spellingKey(words[cStart - 1].value + words[cStart].value)
                if (pairConcat.endsWith("nt") && pairConcat.length in 4..10 && isLowerAsciiWord(pairConcat)) {
                    val contracted = pairConcat.dropLast(2) + "n't"
                    if (tokenOk(engineData, contracted, snap) && !snap.ignored.contains(spellingKey(words[cStart - 1].value))) {
                        singleIssue.regionFix = McPheeFix(
                            start = words[cStart - 1].start,
                            end = spanEnd,
                            to = stylePhraseRewrite(pairSpan, contracted),
                            automatic = true,
                            viterbi = false,
                            source = McPheeFixSource.REGION_PAIR,
                            from = pairSpan,
                        )
                        continue
                    }
                }
            }

            // 3. Single long run-on token ("thequick" -> "the quick", "inthemiddle" -> "in the middle")
            if (singleIssue.regionFix == null && rawLower.length >= 6 && isLowerAsciiWord(rawLower)) {
                val zeroHyps = decodePhraseWindow(engineData, rawSpan, leftCtx, rightCtx, maxCharEdits = 0, snap = snap)
                if (zeroHyps.isNotEmpty() && zeroHyps[0].words.size >= 2) {
                    val singleHyps = decodePhraseWindow(engineData, rawSpan, leftCtx, rightCtx, maxCharEdits = 1, snap = snap)
                    if (singleHyps.isNotEmpty() && singleHyps[0].words.size >= 2 && singleHyps[0].charEdits == 0) {
                        val sBest = singleHyps[0]
                        val sMargin = if (singleHyps.size > 1) singleHyps[1].score - sBest.score else 10.0
                        val allCommon = sBest.words.all { pw ->
                            pw == "a" || pw == "i" || (pw.length >= 2 && rankOf(engineData, pw) <= 20_000)
                        }
                        if (allCommon && sMargin >= 3.5) {
                            singleIssue.regionFix = McPheeFix(
                                start = spanStart,
                                end = spanEnd,
                                to = stylePhraseRewrite(rawSpan, sBest.text),
                                automatic = true,
                                viterbi = true,
                                source = McPheeFixSource.VITERBI_PHRASE,
                                from = rawSpan,
                            )
                            continue
                        }
                    }
                }
            }

            // 3b. Mobile thumb v/b/n-for-Space compound split ("oiecebof" -> "piece of")
            if (singleIssue.regionFix == null && rawLower.length >= 6 && isLowerAsciiWord(rawLower)) {
                val splits = splitCandidates(engineData, rawLower, snap)
                val bestSplit = splits.firstOrNull()
                if (bestSplit != null && bestSplit.viaBottomKey && bestSplit.parts.size >= 2) {
                    val allCommon = bestSplit.parts.all { pw ->
                        pw == "a" || pw == "i" || (pw.length >= 2 && rankOf(engineData, pw) <= 20_000)
                    }
                    val e1 = editDistance1Words(engineData, rawLower, snap)
                    val margin = if (splits.size > 1) splits[1].cost - bestSplit.cost else 10.0
                    if (allCommon && e1.isEmpty() && margin >= 2.0) {
                        val styled = polishPronounI(correctionStyle(singleIssue.value, bestSplit.text))
                        singleIssue.regionFix = McPheeFix(
                            start = spanStart,
                            end = spanEnd,
                            to = styled,
                            automatic = true,
                            viterbi = false,
                            source = McPheeFixSource.SINGLE_WORD,
                            from = rawSpan,
                        )
                        continue
                    }
                }
            }

            // 4. Context-aware bigram ranking for single misspellings ("going ot sleep" -> "to")
            if (singleIssue.regionFix == null && engineData.bigrams.size > 0 && (leftCtx != null || rightCtx != null)) {
                val ctxRank = contextualRank(engineData, singleIssue.value, leftCtx, rightCtx, snap)
                if (ctxRank != null) {
                    singleIssue.contextSuggestions = ctxRank.first
                    if (ctxRank.second) {
                        singleIssue.contextFix = McPheeFix(
                            start = spanStart,
                            end = spanEnd,
                            to = ctxRank.first.first(),
                            automatic = true,
                            viterbi = false,
                            source = McPheeFixSource.CONTEXTUAL_BIGRAM,
                            from = singleIssue.value,
                        )
                    }
                }
            }
        }
    }

    private fun contextualRank(
        engineData: EngineData,
        word: String,
        leftCtx: String?,
        rightCtx: String?,
        snap: UserSetsSnapshot,
    ): Pair<List<String>, Boolean>? {
        if (engineData.bigrams.size == 0) return null
        val prevLower = leftCtx?.let(::spellingKey)
        val nextLower = rightCtx?.let(::spellingKey)
        if (prevLower.isNullOrEmpty() && nextLower.isNullOrEmpty()) return null
        val lower = spellingKey(word)
        if (lookupAutofix(lower, snap) != null) return null
        val raw = editDistance1Words(engineData, lower, snap)
        if (raw.size < 2) return null

        data class Scored(
            val text: String,
            val norm: String,
            val score: Double,
            val hitL: Boolean,
            val hitR: Boolean,
        ) {
            val hit: Boolean get() = hitL || hitR
        }

        val cands = ArrayList<Scored>(raw.size)
        var anyBigramHit = false
        for (cand in raw) {
            val norm = spellingKey(cand)
            if (!tokenOk(engineData, norm, snap)) continue
            val hitL = hasBigram(engineData, prevLower, norm)
            val hitR = if (!nextLower.isNullOrEmpty()) hasBigram(engineData, norm, nextLower) else false
            if (hitL || hitR) anyBigramHit = true
            val ch = channelCost(engineData.spec, lower, norm)
            val lm = lmCost(engineData, prevLower, norm) +
                if (!nextLower.isNullOrEmpty()) lmCost(engineData, norm, nextLower) else 0.0
            cands.add(Scored(polishPronounI(correctionStyle(word, cand)), norm, ch + lm, hitL, hitR))
        }
        if (!anyBigramHit || cands.size < 2) return null
        cands.sortWith(compareBy<Scored> { it.score }.thenBy { it.norm })
        val best = cands[0]
        val second = cands[1]
        val margin = second.score - best.score
        val v = engineData.spec.viterbi
        val confident = (best.hitL && best.hitR && margin >= v.bothSidesMarginBits) ||
            (best.hit && margin >= v.oneSideMarginBits)
        return cands.take(3).map { it.text } to confident
    }

    // ---- Repetition Detectors (Phrase Echo, Single-Word Echo, Obscure Repeat) ----

    private fun addPhraseRepetitionIssues(
        text: String,
        words: List<TokenWord>,
        excluded: List<Pair<Int, Int>>,
        issues: MutableList<RawIssue>,
        echoWindowWords: Int,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ): Set<Int> {
        val covered = HashSet<Int>()
        if (words.size < 4) return covered

        val norms = Array(words.size) { spellingKey(words[it].value) }
        val valid = BooleanArray(words.size) { i ->
            words[i].cls == "ok" && !snap.custom.contains(norms[i])
        }
        val segments = IntArray(words.size)
        var seg = 0
        for (i in 1 until words.size) {
            if ((i and 0x1F) == 0) checkCancelled()
            val gs = words[i - 1].end
            val ge = words[i].start
            val crossesExcl = isRangeExcluded(excluded, gs, ge)
            val allSpace = !crossesExcl && (gs until ge).all { text[it].isWhitespace() }
            if (!allSpace) seg++
            segments[i] = seg
        }

        data class PhraseCand(val key: String, val wordCount: Int, val indexes: LinkedHashSet<Int>, var minDist: Int)
        val candidates = LinkedHashMap<String, PhraseCand>()

        for (i in words.indices) {
            if ((i and 0x0F) == 0) checkCancelled()
            if (!valid[i]) continue
            val jMax = (i + echoWindowWords).coerceAtMost(words.size - 1)
            for (j in i + 2..jMax) {
                if (!valid[j] || norms[i] != norms[j]) continue
                if (i > 0 && valid[i - 1] && valid[j - 1] &&
                    segments[i - 1] == segments[i] && segments[j - 1] == segments[j] &&
                    norms[i - 1] == norms[j - 1]
                ) continue

                var len = 0
                val maxLen = j - i
                while (len < maxLen && i + len < words.size && j + len < words.size &&
                    valid[i + len] && valid[j + len] &&
                    segments[i + len] == segments[i] && segments[j + len] == segments[j] &&
                    norms[i + len] == norms[j + len]
                ) {
                    len++
                }
                if (len < 2) continue
                val key = (0 until len).joinToString(" ") { norms[i + it] }
                val entry = candidates.getOrPut(key) { PhraseCand(key, len, LinkedHashSet(), j - i) }
                entry.indexes.add(i)
                entry.indexes.add(j)
                if (j - i < entry.minDist) entry.minDist = j - i
            }
        }
        if (candidates.isEmpty()) return covered

        val occupied = mergeRanges(issues.map { it.start to it.end })
        data class Group(val key: String, val wordCount: Int, val indexes: List<Int>, val coverage: Int, val minDist: Int)
        val groups = ArrayList<Group>()
        for (entry in candidates.values) {
            val sorted = entry.indexes.sorted()
            val usable = ArrayList<Int>()
            var lastEndIdx = -1
            for (idx in sorted) {
                if (idx < lastEndIdx) continue
                val s = words[idx].start
                val e = words[idx + entry.wordCount - 1].end
                if (isRangeExcluded(occupied, s, e)) continue
                usable.add(idx)
                lastEndIdx = idx + entry.wordCount
            }
            if (usable.size >= 2) {
                groups.add(Group(entry.key, entry.wordCount, usable, usable.size * entry.wordCount, entry.minDist))
            }
        }
        groups.sortWith(
            compareByDescending<Group> { it.coverage }
                .thenByDescending { it.indexes.size }
                .thenByDescending { it.wordCount }
                .thenBy { it.minDist }
                .thenBy { it.indexes.first() },
        )

        for (g in groups) {
            val avail = g.indexes.filter { idx -> (idx until idx + g.wordCount).none { covered.contains(it) } }
            if (avail.size < 2) continue
            var minDist = Int.MAX_VALUE
            for (a in 1 until avail.size) {
                minDist = minOf(minDist, avail[a] - avail[a - 1])
            }
            for (idx in avail) {
                for (k in idx until idx + g.wordCount) covered.add(k)
            }
            if (snap.ignoredRepeats.contains(g.key) || snap.repeatExempt.contains(g.key)) continue
            for (idx in avail) {
                val s = words[idx].start
                val e = words[idx + g.wordCount - 1].end
                issues.add(
                    RawIssue(
                        kind = "echo",
                        value = text.substring(s, e),
                        start = s,
                        end = e,
                        classification = "echo",
                        norm = g.key,
                        distance = minDist,
                        phraseWords = g.wordCount,
                    ),
                )
            }
        }
        return covered
    }

    private fun addRepetitionIssues(
        engineData: EngineData,
        words: List<TokenWord>,
        rules: Rules,
        issues: MutableList<RawIssue>,
        phraseCovered: Set<Int>,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ) {
        val norms = arrayOfNulls<String>(words.size)
        for (i in words.indices) {
            if ((i and 0x1F) == 0) checkCancelled()
            val w = words[i]
            if (w.cls != "ok" || phraseCovered.contains(i)) continue
            val n = normWord(w.value)
            val key = pluralKey(n)
            if (n.length < 4 || STOPWORDS.contains(n) || snap.custom.contains(n) ||
                snap.ignoredRepeats.contains(key) || snap.repeatExempt.contains(key)
            ) continue
            norms[i] = n
        }

        val echoFlagged = HashSet<Int>()
        if (rules.echo) {
            val lastSeen = HashMap<String, Int>()
            for (i in words.indices) {
                val n = norms[i] ?: continue
                val key = pluralKey(n)
                if (snap.notRare.contains(key) || rankOf(engineData, n) < ECHO_COMMON_RANK) continue
                val prev = lastSeen[key]
                if (prev != null && i - prev <= ECHO_WINDOW_WORDS) {
                    val dist = i - prev
                    if (echoFlagged.add(prev)) {
                        issues.add(RawIssue("echo", words[prev].value, words[prev].start, words[prev].end, "echo", norm = key, distance = dist))
                    }
                    echoFlagged.add(i)
                    issues.add(RawIssue("echo", words[i].value, words[i].start, words[i].end, "echo", norm = key, distance = dist))
                }
                lastSeen[key] = i
            }
        }
        if (rules.obscureRepeat) {
            val occ = LinkedHashMap<String, ArrayList<Int>>()
            for (i in words.indices) {
                val n = norms[i] ?: continue
                if (echoFlagged.contains(i)) continue
                val key = pluralKey(n)
                if (snap.notRare.contains(key) || rankOf(engineData, n) < OBSCURE_RANK) continue
                occ.getOrPut(key) { ArrayList() }.add(i)
            }
            for ((key, idxs) in occ) {
                if (idxs.size < 2) continue
                for (wi in idxs) {
                    issues.add(RawIssue("obscure", words[wi].value, words[wi].start, words[wi].end, "obscure", norm = key))
                }
            }
        }
    }

    // ---- Caps Observation, Report & Conversion ----

    private fun capsStartCase(engineData: EngineData, word: String, snap: UserSetsSnapshot): String {
        if (word.isEmpty() || hasInnerCapital(word)) return "neutral"
        val first = word[0]
        if (first == first.lowercaseChar()) return "lower"
        if (PRONOUN_I_CAP_RE.matches(word)) return "neutral"
        val lower = spellingKey(word)
        if (cultureExpected(lower) != null) return "neutral"
        if (classify(engineData, lower, snap) != "ok") return "neutral"
        return "upper"
    }

    private fun capsObservations(
        engineData: EngineData,
        text: String,
        excluded: List<Pair<Int, Int>>,
        snap: UserSetsSnapshot,
        checkCancelled: () -> Unit = {},
    ): CapsObs {
        val starts = ArrayList<CapsStart>()
        val gaps = ArrayList<CapsGap>()

        fun addStart(startPos: Int, lineEnd: Int, fromLineStart: Boolean) {
            var pos = startPos
            while (pos < lineEnd && text[pos] in CAPS_OPENERS) pos++
            if (pos >= lineEnd) return
            val slice = text.substring(pos, minOf(lineEnd, pos + 64))
            val m = CAPS_WORD_RE.find(slice) ?: return
            val end = pos + m.value.length
            if (isRangeExcluded(excluded, pos, end)) return
            starts.add(CapsStart(pos, end, m.value, capsStartCase(engineData, m.value, snap), fromLineStart))
        }

        var lineStart = 0
        var lineIter = 0
        while (lineStart <= text.length) {
            if ((++lineIter and 0x0F) == 0) checkCancelled()
            val nl = text.indexOf('\n', lineStart)
            val lineEnd = if (nl < 0) text.length else nl
            val line = text.substring(lineStart, lineEnd)
            if (line.isNotBlank() && !line.startsWith("\t") && !line.startsWith("    ")) {
                val prefixLen = CAPS_LINE_PREFIX_RE.find(line)?.value?.length ?: 0
                addStart(lineStart + prefixLen, lineEnd, fromLineStart = true)
                for (g in CAPS_GAP_RE.findAll(line, prefixLen)) {
                    val punct = g.groupValues[1]
                    val closers = g.groupValues[2]
                    val spaces = g.groupValues[3]
                    if (punct.length > 1 && '!' !in punct && '?' !in punct) continue
                    val gapStart = lineStart + g.range.first + punct.length + closers.length
                    val gapEnd = gapStart + spaces.length
                    if (gapEnd == lineEnd) continue
                    if (punct == "." && abbreviationBefore(line, g.range.first)) continue
                    if (isRangeExcluded(excluded, lineStart + g.range.first, gapEnd)) continue
                    gaps.add(CapsGap(gapStart, gapEnd, gapEnd - gapStart))
                    addStart(gapEnd, lineEnd, fromLineStart = false)
                }
            }
            if (nl < 0) break
            lineStart = nl + 1
        }
        return CapsObs(starts, gaps)
    }

    private fun strictSentenceStarts(text: String, obs: CapsObs, excluded: List<Pair<Int, Int>>): Set<Int> {
        val offsets = HashSet<Int>()
        for (s in obs.starts) {
            if (s.startCase != "lower" || s.value[0] !in 'a'..'z') continue
            if (!s.fromLineStart) {
                offsets.add(s.start)
                continue
            }
            val lineStart = text.lastIndexOf('\n', s.start - 1) + 1
            if (lineStart == 0) {
                offsets.add(s.start)
                continue
            }
            val prevLineEnd = lineStart - 1
            val prevLineStart = text.lastIndexOf('\n', prevLineEnd - 1) + 1
            val prevLine = text.substring(prevLineStart, prevLineEnd).trimEnd(' ', '\t', '\r')
            if (prevLine.isEmpty()) {
                offsets.add(s.start)
                continue
            }
            var k = prevLine.length - 1
            while (k >= 0 && prevLine[k] in TRAILING_CLOSERS) k--
            if (k >= 0 && prevLine[k] in SENTENCE_ENDS) {
                if (!(prevLine[k] == '.' && abbreviationBefore(prevLine, k)) &&
                    !isRangeExcluded(excluded, prevLineStart + k, prevLineStart + k + 1)
                ) {
                    offsets.add(s.start)
                }
            }
        }
        return offsets
    }

    private fun capsChangesFrom(text: String, obs: CapsObs, style: CapsStyleDef): List<Triple<Int, Int, String>> {
        val out = ArrayList<Triple<Int, Int, String>>()
        for (s in obs.starts) {
            if (s.startCase == "neutral" || s.startCase == style.startCase) continue
            val rep = if (style.startCase == "upper") titleCase(s.value) else s.value[0].lowercaseChar() + s.value.substring(1)
            if (rep != s.value) out.add(Triple(s.start, s.end, rep))
        }
        val targetGap = style.sentenceGap
        if (targetGap != null) {
            for (g in obs.gaps) {
                if (text.substring(g.start, g.end) != targetGap) {
                    out.add(Triple(g.start, g.end, targetGap))
                }
            }
        }
        out.sortBy { it.first }
        return out
    }

    private fun buildCapsReport(text: String, obs: CapsObs): McPheeCapsReport {
        var upper = 0
        var lower = 0
        var neutral = 0
        for (s in obs.starts) {
            when (s.startCase) {
                "upper" -> upper++
                "lower" -> lower++
                else -> neutral++
            }
        }
        var one = 0
        var two = 0
        var more = 0
        for (g in obs.gaps) {
            when (g.width) {
                1 -> one++
                2 -> two++
                else -> more++
            }
        }
        val startCase = when {
            upper > 0 && lower > 0 -> "mixed"
            upper > 0 -> "upper"
            lower > 0 -> "lower"
            else -> null
        }
        val gapKinds = listOfNotNull(
            if (one > 0) "one" else null,
            if (two > 0) "two" else null,
            if (more > 0) "more" else null,
        )
        val gapWidth = when {
            gapKinds.size > 1 -> "mixed"
            gapKinds.size == 1 -> gapKinds[0]
            else -> null
        }
        val styles = CAPS_STYLES.map { style ->
            val relevant = upper + lower + if (style.sentenceGap != null) obs.gaps.size else 0
            val changes = capsChangesFrom(text, obs, style).size
            McPheeCapsStyle(
                id = style.id,
                label = style.label,
                relevant = relevant,
                changes = changes,
                matchPercent = if (relevant > 0) (100 * (relevant - changes)) / relevant else null,
            )
        }
        return McPheeCapsReport(
            starts = McPheeCapsStarts(upper, lower, neutral),
            gaps = McPheeCapsGaps(one, two, more),
            startCase = startCase,
            gapWidth = gapWidth,
            consistent = startCase != "mixed" && gapWidth != "mixed",
            styles = styles,
        )
    }

    private fun capsDeparturesFrom(text: String, obs: CapsObs): List<RawIssue> {
        val issues = ArrayList<RawIssue>()
        var upper = 0
        var lower = 0
        for (s in obs.starts) {
            if (s.startCase == "upper") upper++ else if (s.startCase == "lower") lower++
        }
        if (upper > 0 && lower > 0 && upper != lower) {
            val majority = if (upper > lower) "upper" else "lower"
            for (s in obs.starts) {
                if (s.startCase == "neutral" || s.startCase == majority) continue
                val exp = if (majority == "upper") titleCase(s.value) else s.value[0].lowercaseChar() + s.value.substring(1)
                issues.add(RawIssue("caps", s.value, s.start, s.end, "caps", expected = exp, capsKind = "start"))
            }
        }
        var one = 0
        var two = 0
        for (g in obs.gaps) {
            if (g.width == 1) one++ else if (g.width == 2) two++
        }
        if (one > 0 && two > 0 && one != two) {
            val gap = if (one > two) " " else "  "
            for (g in obs.gaps) {
                if (g.width > 2 || g.width == gap.length) continue
                issues.add(RawIssue("caps", text.substring(g.start, g.end), g.start, g.end, "caps", expected = gap, capsKind = "gap"))
            }
        }
        issues.sortBy { it.start }
        return issues
    }

    // ---- Persistence (Compatible with Existing McPhee SharedPreferences JSON) ----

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

    // ---- Asset Parsers & Helpers ----

    private fun parseFreqAndIds(text: String): Pair<HashMap<String, Int>, HashMap<String, Int>> {
        val freq = HashMap<String, Int>(32_768)
        val ids = HashMap<String, Int>(32_768)
        var rank = 0
        var id = 0
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val sp = trimmed.indexOf(' ')
            val tab = trimmed.indexOf('\t')
            val cut = when {
                sp >= 0 && tab >= 0 -> minOf(sp, tab)
                sp >= 0 -> sp
                tab >= 0 -> tab
                else -> trimmed.length
            }
            val word = trimmed.substring(0, cut).lowercase(Locale.US)
            if (word.isNotEmpty()) {
                rank++
                if (!freq.containsKey(word)) {
                    freq[word] = rank
                }
                if (!ids.containsKey(word)) {
                    ids[word] = id
                }
                id++
            }
        }
        return freq to ids
    }

    private fun parseOrigins(text: String): OriginData {
        val wordToCode = HashMap<String, String>(65_536)
        val anglo = HashMap<String, List<String>>(4_096)
        var section = ""
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            if (line == "[origins]") {
                section = "origins"
                return@forEach
            }
            if (line == "[anglo]") {
                section = "anglo"
                return@forEach
            }
            if (section == "origins") {
                val firstSp = line.indexOf(' ')
                if (firstSp > 0) {
                    val code = line.substring(0, firstSp)
                    var pos = firstSp + 1
                    while (pos < line.length) {
                        while (pos < line.length && line[pos] == ' ') pos++
                        if (pos >= line.length) break
                        var end = pos
                        while (end < line.length && line[end] != ' ') end++
                        wordToCode[line.substring(pos, end)] = code
                        pos = end
                    }
                }
            } else if (section == "anglo") {
                val eq = line.indexOf('=')
                if (eq > 0 && eq < line.length - 1) {
                    val key = line.substring(0, eq)
                    val alts = line.substring(eq + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (alts.isNotEmpty()) anglo[key] = alts
                }
            }
        }
        return OriginData(wordToCode, anglo)
    }

    private fun wordOrigin(origins: OriginData, word: String): McPheeOriginInfo? {
        val lower = spellingKey(word)
        if (lower.isEmpty()) return null
        var code = origins.wordToCode[lower]
        if (code == null) {
            for (stem in originStemCandidates(McPheeSpec.get(), lower)) {
                code = origins.wordToCode[stem]
                if (code != null) break
            }
        }
        return code?.let { ORIGIN_META[it] }
    }

    companion object {
        const val DEFAULT_STORAGE_KEY = "mcphee_keyboard_mcphee"
        val ENGINE_VERSION: String
            get() = "${McPheeSpec.get().version}-kotlin"

        private const val MAX_ANALYZE_CACHE_ENTRIES = 12
        private const val MAX_IME_CACHE_ENTRIES = 6
        private const val MAX_SUGGEST_LENGTH = 24
        private const val ECHO_WINDOW_WORDS = 50
        private const val ECHO_COMMON_RANK = 2000
        private const val OBSCURE_RANK = 10000
        private val LN2 = ln(2.0)

        private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz'"
        private const val SENTENCE_ENDS = ".!?\u2026"
        private const val TRAILING_CLOSERS = "\"'\u2019\u201d)]"
        private const val CAPS_OPENERS = "\"'\u201c\u2018(["

        private val WORD_RE = Regex("[\\p{L}\\p{M}\\p{N}_]+(?:['\u2019][\\p{L}\\p{M}\\p{N}_]+)*")
        private val TOKEN_RE = Regex("([\\p{L}\\p{M}\\p{N}_]+(?:['\u2019][\\p{L}\\p{M}\\p{N}_]+)*)|( {2,})")
        private val TERMINAL_PUNCT_RE = Regex("[.!?\u2026:;\"'\u2019\u201d)\\]]$")
        private val CAPS_LINE_PREFIX_RE = Regex("^ *(?:(?:[-*+>]|\u2022|\\d+[.)]) +)*")
        private val CAPS_GAP_RE = Regex("([.!?]+)([\"'\u2019\u201d)\\]]*)( +)")
        private val CAPS_WORD_RE = Regex("^[\\p{L}\\p{M}\\p{N}_]+(?:['\u2019][\\p{L}\\p{M}\\p{N}_]+)*")
        private val PRONOUN_I_CAP_RE = Regex("^I(?:['\u2019](?:m|ve|d|ll))?$")
        private val PRONOUN_I_LOWER_RE = Regex("^i'(?:m|ve|ll|d)$")
        private val POLISH_I_RE = Regex("(^|\\s)i(?=(?:['\u2019](?:m|ve|ll|d))?(?:\\s|$))")
        private val URL_OR_EMAIL_RE: Regex
            get() = McPheeSpec.get().coreExclusionRegex

        private val CAPS_STYLES: List<CapsStyleDef>
            get() = McPheeSpec.get().capsStyles.map { CapsStyleDef(it.id, it.label, it.startCase, it.sentenceGap) }

        private val NON_TERMINAL_ABBREVS: Set<String>
            get() = McPheeSpec.get().nonTerminalAbbrevs

        private val ORIGIN_META: Map<String, McPheeOriginInfo>
            get() = McPheeSpec.get().originMeta

        private data class OriginGroupDef(val id: String, val label: String, val germanic: Boolean)
        private val ORIGIN_GROUPS: List<OriginGroupDef>
            get() = McPheeSpec.get().originGroups.map { OriginGroupDef(it.id, it.label, it.germanic) }

        private val CULTURE_ALLCAPS: Map<String, String>
            get() = McPheeSpec.get().cultureAllcaps

        private val CULTURE_WORDS: Set<String>
            get() = McPheeSpec.get().cultureWords

        private val STOPWORDS: Set<String>
            get() = McPheeSpec.get().stopwords

        private val CONTRACTION_FREQ_RANK: Map<String, Int>
            get() = McPheeSpec.get().contractionFreqRank

        private val COMMON_TYPOS: Map<String, String>
            get() = McPheeSpec.get().commonTypos

        /** The rarest pairs with `a` in the word-pair table have this cost. */
        private const val RAREST_PAIR_BITS = 14.5

        // 83% of the `a` between two words in the user's own texts cost less than this, 4 of their 98
        // other lone letters, and no lone `s` (2026-12-23).
        private const val LONE_LETTER_BITS = 5.0

        private val ID_CONTRACTION_NEXT_VERBS = setOf(
            "love", "like", "rather", "prefer", "be", "have", "say", "go", "do", "want",
            "need", "never", "hate", "give", "take", "think", "probably", "definitely",
            "get", "make", "try", "ask", "tell", "know", "guess", "assume", "expect",
            "agree", "recommend", "suggest", "bet", "hope", "appreciate", "enjoy",
        )

        private val ID_LITERAL_PREV_WORDS = setOf(
            "user", "photo", "student", "state", "valid", "fake", "your", "my", "his",
            "her", "their", "the", "a", "an", "government", "driver", "member", "account",
            "device", "session", "order", "ticket", "issue", "item", "field", "client",
        )

        private val HARPER_AUTO_RULES = setOf(
            "ItsPredicateContraction",
            "ItsContraction",
            "ModalOf",
            "AnA",
            "LetsConfusion",
            "TheMy",
            "CommaFixes",
            "PronounVerbAgreement",
            "SimplePastToPastParticiple",
            "Holidays",
            "ThereToTheir",
            "TheirToThere",
            "TheirToTheyre",
            "TheyreToTheir",
        )

        private val TINY_SPLIT_FILLERS = setOf("er", "eh", "oh", "ah", "um", "hm", "mm", "uh")

        private fun rulesForProfile(profile: String): Rules {
            val specProfiles = McPheeSpec.get().profiles
            val p = specProfiles[profile] ?: specProfiles["standard"]
                ?: error("McPheeSpec missing standard profile")
            return Rules(
                misspelled = p.misspelled,
                unknown = p.unknown,
                doublespace = p.doublespace,
                sentenceCapitalization = p.sentenceCapitalization,
                terminalPunctuation = p.terminalPunctuation,
                echo = p.echo,
                obscureRepeat = p.obscureRepeat,
                culture = p.culture,
                caps = p.caps,
                origin = p.origin,
            )
        }

        private fun sectionOrderFor(kind: String, classification: String): Int = when {
            kind == "word" && classification == "misspelled" -> 0
            kind == "grammar" -> 1
            kind == "style_preference" || kind == "style_consistency" -> 2
            kind == "word" && classification == "unknown" -> 3
            kind == "culture" -> 3
            kind == "echo" -> 4
            kind == "obscure" -> 5
            kind == "capitalization" -> 6
            kind == "punctuation" -> 7
            kind == "caps" -> 8
            kind == "doublespace" -> 9
            else -> 10
        }

        private fun normalizePlain(s: String): String {
            var res = if (!Normalizer.isNormalized(s, Normalizer.Form.NFC)) Normalizer.normalize(s, Normalizer.Form.NFC) else s
            if ('\u2019' in res) res = res.replace('\u2019', '\'')
            return res
        }

        private fun spellingKey(s: String): String = normalizePlain(s).lowercase(Locale.US)

        private fun normWord(word: String): String {
            val n = spellingKey(word)
            return if (n.endsWith("'s")) n.dropLast(2) else n
        }

        private fun pluralKey(norm: String): String =
            if (norm.length > 4 && norm.endsWith("s") && !norm.endsWith("ss")) norm.dropLast(1) else norm

        private fun repeatKey(value: String): String {
            val tokens = WORD_RE.findAll(value).map { spellingKey(it.value) }.toList()
            return if (tokens.size > 1) tokens.joinToString(" ") else pluralKey(normWord(value))
        }

        private fun titleCase(s: String): String =
            if (s.isEmpty()) s else s[0].uppercaseChar() + s.substring(1)

        private fun isTitleCase(s: String): Boolean {
            if (s.length < 2 || s[0] !in 'A'..'Z') return false
            for (i in 1 until s.length) {
                val c = s[i]
                if (c !in 'a'..'z' && c != '\'' && c != '\u2019') return false
            }
            return true
        }

        private fun isAsciiWord(s: String): Boolean {
            if (s.isEmpty()) return false
            var prevApos = true
            for (i in s.indices) {
                val c = s[i]
                if (c in 'a'..'z' || c in 'A'..'Z') {
                    prevApos = false
                } else if (c == '\'' || c == '\u2019') {
                    if (prevApos || i == s.lastIndex) return false
                    prevApos = true
                } else {
                    return false
                }
            }
            return true
        }

        private fun isLowerAsciiWord(s: String): Boolean {
            if (s.isEmpty()) return false
            for (i in s.indices) {
                val c = s[i]
                if (c !in 'a'..'z' && c != '\'') return false
            }
            return true
        }

        private fun isValidSingleSuggestion(s: String): Boolean {
            val plain = normalizePlain(s)
            if (plain.isEmpty()) return false
            if (plain.startsWith("I'") && plain.length >= 3) {
                return plain.substring(2).all { it in 'a'..'z' }
            }
            return isLowerAsciiWord(plain) && !plain.startsWith("'") && !plain.endsWith("'")
        }

        private fun correctionStyle(word: String, correction: String): String {
            var out = if (isTitleCase(word)) withFirstCapital(correction) else correction
            if ('\u2019' in word) out = out.replace('\'', '\u2019')
            return out
        }

        private fun pronounIForm(lower: String): String? =
            if (PRONOUN_I_LOWER_RE.matches(lower)) "I" + lower.substring(1) else null

        private fun polishPronounI(phrase: String): String =
            POLISH_I_RE.replace(phrase) { m -> m.groupValues[1] + "I" }

        private fun cultureExpected(lower: String): String? =
            CULTURE_ALLCAPS[lower]
                ?: McPheeSpec.get().vocabCasedByLower[lower]
                ?: if (CULTURE_WORDS.contains(lower)) titleCase(lower) else null

        private fun originStemCandidates(spec: McPheeSpec, lower: String): List<String> {
            val out = ArrayList<String>(8)
            if (lower.endsWith("'s") && lower.length > 2) out.add(lower.dropLast(2))
            val apos = lower.indexOf('\'')
            val base = if (apos >= 0) lower.substring(0, apos) else lower
            if (base != lower && base.isNotEmpty()) out.add(base)
            for ((suf, rep) in spec.originStemRules) {
                if (base.length > suf.length + 2 && base.endsWith(suf)) {
                    val stem = base.substring(0, base.length - suf.length) + rep
                    out.add(stem)
                    if (rep.isEmpty() && stem.length >= 3 && stem[stem.length - 1] == stem[stem.length - 2]) {
                        out.add(stem.substring(0, stem.length - 1))
                    }
                }
            }
            return out
        }

        private fun isStraySingleLetter(word: String): Boolean =
            word.length == 1 && word[0] !in "aAiI"

        private fun isAdjacentTransposition(a: String, b: String): Boolean {
            if (a.length != b.length || a == b) return false
            for (i in 0 until a.length - 1) {
                if (a[i] != b[i]) {
                    return a[i] == b[i + 1] && a[i + 1] == b[i] &&
                        a.regionMatches(i + 2, b, i + 2, a.length - i - 2)
                }
            }
            return false
        }

        private fun singleSubQwertyDist(a: String, b: String): Float {
            if (a.length != b.length) return 99f
            var diffPos = -1
            for (i in a.indices) {
                if (a[i] != b[i]) {
                    if (diffPos >= 0) return 99f
                    diffPos = i
                }
            }
            if (diffPos < 0) return 0f
            return McPheeSpec.get().qwertyDist(a[diffPos], b[diffPos]).toFloat()
        }

        private fun mergeRanges(raw: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
            if (raw.size <= 1) return raw
            val sorted = raw.sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
            val merged = ArrayList<Pair<Int, Int>>(sorted.size)
            for (r in sorted) {
                val last = merged.lastOrNull()
                if (last != null && r.first <= last.second) {
                    if (r.second > last.second) merged[merged.lastIndex] = last.first to r.second
                } else {
                    merged.add(r)
                }
            }
            return merged
        }

        private fun excludedRanges(text: String): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            for (m in URL_OR_EMAIL_RE.findAll(text)) {
                out.add(m.range.first to (m.range.last + 1))
            }
            return mergeRanges(out)
        }

        private fun isRangeExcluded(ranges: List<Pair<Int, Int>>, start: Int, end: Int): Boolean {
            var lo = 0
            var hi = ranges.lastIndex
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val r = ranges[mid]
                when {
                    r.second <= start -> lo = mid + 1
                    r.first >= end -> hi = mid - 1
                    else -> return true
                }
            }
            return false
        }

        private fun wordAtCaret(text: String, caret: Int): Pair<Int, Int>? {
            if (caret < 0) return null
            for (m in WORD_RE.findAll(text)) {
                val s = m.range.first
                val e = m.range.last + 1
                if (caret in s..e) return s to e
                if (s > caret) break
            }
            return null
        }

        private fun classifySpaceRun(text: String, start: Int, length: Int): String? {
            if (start == 0 || text[start - 1] == '\n') return null
            val after = start + length
            if (after >= text.length || text[after] == '\n' || text[after] == '\r') return null
            var i = start - 1
            while (i >= 0 && text[i] in TRAILING_CLOSERS) i--
            val afterSentence = i >= 0 && text[i] in SENTENCE_ENDS
            if (afterSentence && length == 2) return null
            return if (afterSentence) "  " else " "
        }

        /**
         * Matches Web `05-caps.js`: uppercase single initials excluding pronoun "I",
         * dotted acronyms like "U.S.", and canonical non-terminal abbreviations.
         */
        private fun abbreviationBefore(line: String, dotIndex: Int): Boolean {
            var s = dotIndex - 1
            while (s >= 0 && (line[s].isLetter() || line[s] == '.')) s--
            val token = line.substring(s + 1, dotIndex)
            if (token.isEmpty()) return false
            if (token.length == 1 && token[0] in 'A'..'Z' && token[0] != 'I') return true
            if ('.' in token) return true
            return NON_TERMINAL_ABBREVS.contains(token.lowercase(Locale.US))
        }
    }
}
