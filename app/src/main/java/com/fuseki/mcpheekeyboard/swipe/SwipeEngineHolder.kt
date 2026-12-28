package com.fuseki.mcpheekeyboard.swipe

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeStore
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.OneLetterWords
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Pure-Kotlin atomic publication coordinator for paired decoder/suggester engines.
 *
 * Ensures pending user lists and personalization snapshots are applied BEFORE publishing built
 * instances and serializes live updates against publication so startup or stale retries can never
 * overwrite newer personalization or dictionary state.
 */
internal class SwipeEngineCoordinator<D, S>(
    private val applyUserLists: (D, S, List<String>, List<String>, List<String>) -> Unit,
    private val applyPersonalization: (D, S, TouchCalibration.Profile, PersonalTypingModel) -> Unit,
    private val applyGeometry: (D, S, KeyGeometry) -> Unit = { _, _, _ -> },
    private val applyFormIndex: (D, PersonalFormIndex) -> Unit = { _, _ -> },
) {
    private val lock = Any()

    @Volatile
    private var decoder: D? = null

    @Volatile
    private var suggester: S? = null

    private var started = false
    private var initGeneration = 0L

    private var pendingKnowledge = PersonalKnowledgeSnapshot()
    private var pendingTouchProfile: TouchCalibration.Profile = TouchCalibration.EMPTY
    private var pendingTouchGeometry: KeyGeometry? = null
    private var pendingPersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY
    private var pendingGeometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY

    /** Presses measured on one geometry say nothing about another: its keys count as pressed in their painted middles. */
    private val activeTouchProfile: TouchCalibration.Profile
        get() = if (pendingTouchGeometry == pendingGeometry) pendingTouchProfile else TouchCalibration.EMPTY

    /**
     * [pendingPersonalModel] without the words the user removed, which text already sent teaches again. Made anew only when one of
     * the two changes: a new model makes the engines build anew what they have made of the last one.
     */
    private var activePersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    fun decoderOrNull(): D? = decoder

    fun suggesterOrNull(): S? = suggester

    fun beginStart(onStarted: () -> Unit): Long? = synchronized(lock) {
        if (started) return@synchronized null
        started = true
        val gen = ++initGeneration
        onStarted()
        gen
    }

    fun beginRetry(onRetryStarted: () -> Unit): Long = synchronized(lock) {
        decoder = null
        suggester = null
        started = true
        val gen = ++initGeneration
        onRetryStarted()
        gen
    }

    /**
     * Saved words, contacts' names and word forms come only this way, always as one state of the personal
     * store: a list passed alone would leave the others older, and a name out of its list loses its capitals.
     * The suggester gets the forms with each word it is asked about ([TapWordSuggester.decide]).
     */
    fun updateKnowledge(knowledge: PersonalKnowledgeSnapshot) {
        val formIndex = knowledge.formIndex // Built on first use, which is not to hold the lock.
        synchronized(lock) {
            val removesOthers = knowledge.removedWords != pendingKnowledge.removedWords
            pendingKnowledge = knowledge
            if (removesOthers) activePersonalModel = pendingPersonalModel.without(knowledge.removedWords)
            val d = decoder
            val s = suggester
            if (d != null && s != null) {
                applyWordLists(d, s)
                if (removesOthers) applyPersonalization(d, s, activeTouchProfile, activePersonalModel)
                applyFormIndex(d, formIndex)
            }
        }
    }

    private fun applyWordLists(d: D, s: S) = with(pendingKnowledge) {
        applyUserLists(d, s, customWords.values.toList(), ignoredWords.toList(), contactNames.values.toList())
    }

    /** [touchGeometry] is the geometry [touchProfile]'s presses were measured on. */
    fun updatePersonalization(
        touchProfile: TouchCalibration.Profile,
        touchGeometry: KeyGeometry,
        personalModel: PersonalTypingModel,
    ) {
        synchronized(lock) {
            pendingTouchProfile = touchProfile
            pendingTouchGeometry = touchGeometry
            if (personalModel !== pendingPersonalModel) {
                pendingPersonalModel = personalModel
                activePersonalModel = personalModel.without(pendingKnowledge.removedWords)
            }
            val d = decoder
            val s = suggester
            if (d != null && s != null) {
                applyPersonalization(d, s, activeTouchProfile, activePersonalModel)
            }
        }
    }

    fun updateTouchCalibration(touchProfile: TouchCalibration.Profile, touchGeometry: KeyGeometry) {
        synchronized(lock) {
            pendingTouchProfile = touchProfile
            pendingTouchGeometry = touchGeometry
            val d = decoder
            val s = suggester
            if (d != null && s != null) {
                applyPersonalization(d, s, activeTouchProfile, activePersonalModel)
            }
        }
    }

    /** Returning to the geometry the stored profile was measured on applies that profile again. */
    fun updateLayoutGeometry(geometry: KeyGeometry) {
        synchronized(lock) {
            val geomChanged = pendingGeometry != geometry
            pendingGeometry = geometry
            val d = decoder
            val s = suggester
            if (d != null && s != null) {
                applyGeometry(d, s, geometry)
                if (geomChanged) {
                    applyPersonalization(d, s, activeTouchProfile, activePersonalModel)
                }
            }
        }
    }

    fun publishIfCurrent(
        generation: Long,
        builtDecoder: D,
        builtSuggester: S,
        onPublished: () -> Unit,
    ): Boolean = synchronized(lock) {
        if (generation != initGeneration) return@synchronized false
        applyWordLists(builtDecoder, builtSuggester)
        applyFormIndex(builtDecoder, pendingKnowledge.formIndex)
        applyGeometry(builtDecoder, builtSuggester, pendingGeometry)
        applyPersonalization(builtDecoder, builtSuggester, activeTouchProfile, activePersonalModel)
        decoder = builtDecoder
        suggester = builtSuggester
        onPublished()
        true
    }

    fun reportFailureIfCurrent(generation: Long, onFailed: () -> Unit): Boolean = synchronized(lock) {
        if (generation != initGeneration) return@synchronized false
        onFailed()
        true
    }
}

/** Process-wide holder for the shared SwipeDecoder and TapWordSuggester instances. */
object SwipeEngineHolder {

    private const val TAG = "SwipeEngine"
    private const val ERROR_CODE = "SWIPE_INIT_FAILED"

    enum class Status {
        IDLE,
        LOADING,
        READY,
        ERROR,
    }

    data class RuntimeState(
        val status: Status = Status.IDLE,
        val wordCount: Int = 0,
        val bigramCount: Int = 0,
        val initDurationMs: Long = 0L,
        val errorCode: String? = null,
        val errorMessage: String? = null,
    )

    private data class LoadedLexiconAssets(
        val listedWords: ListedWords,
        val lexiconFilter: LexiconFilter,
        val commonNames: List<String>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val knowledgeSubscribed = java.util.concurrent.atomic.AtomicBoolean(false)
    private val knowledgeListener: (PersonalKnowledgeSnapshot) -> Unit = { coordinator.updateKnowledge(it) }
    private val _state = MutableStateFlow(RuntimeState())
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    private val coordinator = SwipeEngineCoordinator<SwipeDecoder, TapWordSuggester>(
        applyUserLists = { dec, sug, custom, ignored, contacts ->
            dec.updateUserLists(custom, contacts, ignored)
            sug.updateUserLists(custom, ignored, contacts)
        },
        applyPersonalization = { dec, sug, touch, personal ->
            dec.updatePersonalModel(personal)
            sug.updateTouchCalibration(touch)
            sug.updatePersonalModel(personal)
        },
        applyGeometry = { dec, sug, geom ->
            dec.updateLayoutGeometry(geom)
            sug.updateLayoutGeometry(geom)
        },
        applyFormIndex = { dec, idx -> dec.updatePersonalFormIndex(idx) },
    )

    fun decoderOrNull(): SwipeDecoder? = if (_state.value.status == Status.READY) coordinator.decoderOrNull() else null

    fun suggesterOrNull(): TapWordSuggester? = if (_state.value.status == Status.READY) coordinator.suggesterOrNull() else null

    fun ensureStarted(context: Context) {
        val appContext = context.applicationContext
        subscribePersonalKnowledgeIfUnlocked(appContext)
        val gen = coordinator.beginStart {
            _state.value = RuntimeState(status = Status.LOADING)
        } ?: return
        startInternal(appContext, gen)
    }

    fun retry(context: Context) {
        val appContext = context.applicationContext
        subscribePersonalKnowledgeIfUnlocked(appContext)
        val gen = coordinator.beginRetry {
            _state.value = RuntimeState(status = Status.LOADING)
        }
        startInternal(appContext, gen)
    }

    fun subscribePersonalKnowledgeIfUnlocked(context: Context) {
        val appContext = context.applicationContext
        val unlocked = appContext.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked ?: false
        if (!unlocked) return
        if (knowledgeSubscribed.compareAndSet(false, true)) {
            PersonalKnowledgeStore.getInstance(appContext).addListener(knowledgeListener)
        }
    }

    fun updatePersonalization(
        touchProfile: TouchCalibration.Profile,
        touchGeometry: KeyGeometry,
        personalModel: PersonalTypingModel,
    ) {
        coordinator.updatePersonalization(touchProfile, touchGeometry, personalModel)
    }

    fun updateTouchCalibration(touchProfile: TouchCalibration.Profile, touchGeometry: KeyGeometry) {
        coordinator.updateTouchCalibration(touchProfile, touchGeometry)
    }

    fun updateLayoutGeometry(geometry: KeyGeometry) {
        coordinator.updateLayoutGeometry(geometry)
    }

    /** Frees the swipe decoder's templates until the next swipe needs them. */
    fun releaseTemplates() {
        coordinator.decoderOrNull()?.releaseTemplates()
    }

    private fun startInternal(appContext: Context, generation: Long) {
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val loader = AndroidMcPheeAssetLoader(appContext)
                // Ensure spec/rules.json is loaded before LexiconFilter/SwipeDecoder/TapWordSuggester read it.
                com.fuseki.mcpheekeyboard.mcphee.McPheeSpec.load(loader)
                val (listedWords, lexiconFilter, commonNames) = coroutineScope {
                    val wordsDef = async { LexiconConstants.parseWordList(loader.readText("vendor/wordfreq/en-30k.txt")) }
                    val bigramsDef = async { SwipeBigramTable.parse(loader.readText("vendor/wordfreq/en-bigrams.txt")) }
                    val hunspellDef = async { SharedHunspellCache.loadShared(loader) }
                    val namesDef = async {
                        LexiconConstants.parseCommonNames(loader.readText("vendor/names/common-names-en.txt"))
                    }
                    val hunspell = hunspellDef.await()
                    val parsedListed = ListedWords(wordsDef.await(), bigramsDef.await())
                    val parsedNames = namesDef.await()
                    val filter = LexiconFilter.fromHunspell(hunspell.dict2026)
                    // Batch-classify all lexicon candidates in one JNI round-trip before building
                    // SwipeDecoder and TapWordSuggester concurrently (replaces ~154k per-word JNI calls).
                    filter.prepareForLexicon(parsedListed, parsedNames)
                    LoadedLexiconAssets(
                        listedWords = parsedListed,
                        lexiconFilter = filter,
                        commonNames = parsedNames,
                    )
                }
                fun ownAsset(name: String): String = appContext.assets.open(name).bufferedReader().use { it.readText() }
                val (builtDecoder, builtSuggester) = coroutineScope {
                    val decoderDef = async { SwipeDecoder.fromParsed(listedWords, lexiconFilter, commonNames) }
                    val suggesterDef = async {
                        val rule = MeantWordRule.parse(ownAsset(MeantWordRule.ASSET))
                        val webList = LexiconConstants.parseWordList(ownAsset(LexiconConstants.WEB_LIST))
                        val oneLetterWords = OneLetterWords.parse(ownAsset(OneLetterWords.ASSET))
                        TapWordSuggester.fromParsed(listedWords, lexiconFilter, rule, webList, oneLetterWords, commonNames)
                    }
                    decoderDef.await() to suggesterDef.await()
                }
                val elapsed = SystemClock.elapsedRealtime() - t0
                val published = coordinator.publishIfCurrent(generation, builtDecoder, builtSuggester) {
                    _state.value = RuntimeState(
                        status = Status.READY,
                        wordCount = builtDecoder.wordCount,
                        bigramCount = builtDecoder.bigramCount,
                        initDurationMs = elapsed,
                    )
                }
                if (published) {
                    Log.i(TAG, "SwipeDecoder initialized: words=${builtDecoder.wordCount} bigrams=${builtDecoder.bigramCount} initMs=$elapsed")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "SwipeDecoder init failed [$ERROR_CODE]: ${t.javaClass.simpleName}", t)
                coordinator.reportFailureIfCurrent(generation) {
                    _state.value = RuntimeState(
                        status = Status.ERROR,
                        errorCode = ERROR_CODE,
                        errorMessage = t.message ?: t.javaClass.simpleName,
                    )
                }
            }
        }
    }
}
