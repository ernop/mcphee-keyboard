package com.fuseki.mcpheekeyboard.swipe

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val _state = MutableStateFlow(RuntimeState())
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    @Volatile
    private var decoder: SwipeDecoder? = null

    @Volatile
    private var suggester: TapWordSuggester? = null

    @Volatile
    private var started = false

    private var pendingCustomWords: List<String> = emptyList()
    private var pendingIgnoredWords: List<String> = emptyList()
    private var pendingTouchProfile: TouchCalibration.Profile = TouchCalibration.EMPTY
    private var pendingPersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    fun decoderOrNull(): SwipeDecoder? = if (_state.value.status == Status.READY) decoder else null

    fun suggesterOrNull(): TapWordSuggester? = if (_state.value.status == Status.READY) suggester else null

    fun ensureStarted(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (started) return
            started = true
        }
        startInternal(appContext)
    }

    fun retry(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            decoder = null
            suggester = null
            started = true
        }
        startInternal(appContext)
    }

    fun updateCustomWords(words: Collection<String>) {
        updateUserLists(words, pendingIgnoredWords)
    }

    fun updateUserLists(customWords: Collection<String>, ignoredWords: Collection<String>) {
        val customSnap = customWords.toList()
        val ignoredSnap = ignoredWords.toList()
        val activeDecoder: SwipeDecoder?
        val activeSuggester: TapWordSuggester?
        synchronized(lock) {
            pendingCustomWords = customSnap
            pendingIgnoredWords = ignoredSnap
            activeDecoder = decoder
            activeSuggester = suggester
        }
        activeDecoder?.updateCustomWords(customSnap)
        activeSuggester?.updateUserLists(customSnap, ignoredSnap)
    }

    fun updatePersonalization(
        touchProfile: TouchCalibration.Profile,
        personalModel: PersonalTypingModel,
    ) {
        val activeDecoder: SwipeDecoder?
        val activeSuggester: TapWordSuggester?
        synchronized(lock) {
            pendingTouchProfile = touchProfile
            pendingPersonalModel = personalModel
            activeDecoder = decoder
            activeSuggester = suggester
        }
        activeDecoder?.updatePersonalModel(personalModel)
        activeSuggester?.updateTouchCalibration(touchProfile)
        activeSuggester?.updatePersonalModel(personalModel)
    }

    private fun startInternal(appContext: Context) {
        _state.value = RuntimeState(status = Status.LOADING)
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val loader = AndroidMcPheeAssetLoader(appContext)
                val (rawWords, bigrams, lexiconFilter) = coroutineScope {
                    val wordsDef = async { LexiconConstants.parseWordList(loader.readText("vendor/wordfreq/en-30k.txt")) }
                    val bigramsDef = async { SwipeBigramTable.parse(loader.readText("vendor/wordfreq/en-bigrams.txt")) }
                    val hunspellDef = async { SharedHunspellCache.loadShared(loader) }
                    val hunspell = hunspellDef.await()
                    Triple(
                        wordsDef.await(),
                        bigramsDef.await(),
                        LexiconFilter.fromHunspell(hunspell.primary, hunspell.dict2026),
                    )
                }
                val builtDecoder = SwipeDecoder.fromParsed(rawWords, bigrams, lexiconFilter)
                val builtSuggester = TapWordSuggester.fromParsed(rawWords, bigrams, lexiconFilter)
                val customSnap: List<String>
                val ignoredSnap: List<String>
                val touchSnap: TouchCalibration.Profile
                val personalSnap: PersonalTypingModel
                synchronized(lock) {
                    customSnap = pendingCustomWords
                    ignoredSnap = pendingIgnoredWords
                    touchSnap = pendingTouchProfile
                    personalSnap = pendingPersonalModel
                    decoder = builtDecoder
                    suggester = builtSuggester
                }
                if (customSnap.isNotEmpty()) {
                    builtDecoder.updateCustomWords(customSnap)
                }
                if (customSnap.isNotEmpty() || ignoredSnap.isNotEmpty()) {
                    builtSuggester.updateUserLists(customSnap, ignoredSnap)
                }
                if (touchSnap.isReady) {
                    builtSuggester.updateTouchCalibration(touchSnap)
                }
                if (personalSnap.isReady) {
                    builtDecoder.updatePersonalModel(personalSnap)
                    builtSuggester.updatePersonalModel(personalSnap)
                }
                val elapsed = SystemClock.elapsedRealtime() - t0
                Log.i(TAG, "SwipeDecoder initialized: words=${builtDecoder.wordCount} bigrams=${builtDecoder.bigramCount} initMs=$elapsed")
                _state.value = RuntimeState(
                    status = Status.READY,
                    wordCount = builtDecoder.wordCount,
                    bigramCount = builtDecoder.bigramCount,
                    initDurationMs = elapsed,
                )
            } catch (t: Throwable) {
                Log.e(TAG, "SwipeDecoder init failed [$ERROR_CODE]: ${t.javaClass.simpleName}", t)
                _state.value = RuntimeState(
                    status = Status.ERROR,
                    errorCode = ERROR_CODE,
                    errorMessage = t.message ?: t.javaClass.simpleName,
                )
            }
        }
    }
}
