package com.fuseki.mcpheekeyboard.mcphee

import android.content.Context
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Generation-guarded async runtime initializer shared by [McPheeRuntimeHolder] and JVM unit tests.
 * Ensures setup exceptions publish [McPheeRuntimeHolder.Status.ERROR] (never escaping uncaught)
 * and overlapping [retry] calls cancel/discard obsolete completions instead of publishing stale state.
 */
internal class RuntimeInitController<P, E>(
    private val scope: CoroutineScope,
    private val createAndInit: suspend (P) -> Pair<E, McPheeInitInfo>,
    /** Completes the engine, which is [builtEngineOrNull] from here on, before it is READY. */
    private val onBuilt: (P) -> Unit,
    private val initDurationOf: (E) -> Long,
    private val closeEngine: (E) -> Unit,
    private val onErrorLog: (Throwable) -> Unit,
) {
    private val lock = Any()
    private val _state = MutableStateFlow(McPheeRuntimeHolder.RuntimeState())
    val state: StateFlow<McPheeRuntimeHolder.RuntimeState> = _state.asStateFlow()

    @Volatile
    private var engine: E? = null

    @Volatile
    private var started: Boolean = false

    private var initJob: Job? = null
    private var initGeneration: Long = 0L

    fun engineOrNull(): E? = synchronized(lock) {
        if (_state.value.status == McPheeRuntimeHolder.Status.READY) engine else null
    }

    /** The current engine also before it is READY, for changes that it must not miss. */
    fun builtEngineOrNull(): E? = engine

    fun ensureStarted(params: P) {
        synchronized(lock) {
            if (started) return
            started = true
            val gen = ++initGeneration
            _state.value = McPheeRuntimeHolder.RuntimeState(status = McPheeRuntimeHolder.Status.LOADING)
            initJob = launchInit(gen, params)
        }
    }

    fun retry(params: P) {
        val prevEngine: E?
        val prevJob: Job?
        synchronized(lock) {
            prevEngine = engine
            engine = null
            prevJob = initJob
            started = true
            val gen = ++initGeneration
            _state.value = McPheeRuntimeHolder.RuntimeState(status = McPheeRuntimeHolder.Status.LOADING)
            initJob = launchInit(gen, params)
        }
        prevJob?.cancel()
        if (prevEngine != null) {
            runCatching { closeEngine(prevEngine) }
        }
    }

    private fun launchInit(gen: Long, params: P): Job = scope.launch {
        try {
            val (candidate, info) = createAndInit(params)
            // Taken over, the engine is closed by the retry that replaces it.
            if (!ifCurrent(gen) { engine = candidate }) {
                runCatching { closeEngine(candidate) }
                return@launch
            }
            onBuilt(params)
            ifCurrent(gen) {
                _state.value = McPheeRuntimeHolder.RuntimeState(
                    status = McPheeRuntimeHolder.Status.READY,
                    info = info,
                    initDurationMs = initDurationOf(candidate),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            var incomplete: E? = null
            val published = ifCurrent(gen) {
                incomplete = engine
                engine = null
                _state.value = McPheeRuntimeHolder.RuntimeState(
                    status = McPheeRuntimeHolder.Status.ERROR,
                    errorCode = "MCPHEE_INIT_FAILED",
                    errorMessage = t.message ?: t.javaClass.simpleName,
                )
            }
            incomplete?.let { runCatching { closeEngine(it) } }
            if (published) {
                runCatching { onErrorLog(t) }
            }
        }
    }

    private fun ifCurrent(gen: Long, change: () -> Unit): Boolean = synchronized(lock) {
        (gen == initGeneration).also { if (it) change() }
    }
}

/** Process-wide holder for the single native Kotlin McPhee runtime shared by KeyboardService and SettingsActivity. */
object McPheeRuntimeHolder {

    enum class Status {
        IDLE,
        LOADING,
        READY,
        ERROR,
    }

    data class RuntimeState(
        val status: Status = Status.IDLE,
        val info: McPheeInitInfo? = null,
        val errorCode: String? = null,
        val errorMessage: String? = null,
        val initDurationMs: Long = 0L,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val knowledgeListener: (PersonalKnowledgeSnapshot) -> Unit = { snap ->
        controller.builtEngineOrNull()?.applyPersonalKnowledge(
            custom = snap.customWords.values,
            contacts = snap.contactNames.values,
            ignored = snap.ignoredWords,
            notRare = snap.notRareWords,
            typos = snap.personalTypos,
            repeatExempt = snap.repeatExemptWords,
            formIndex = snap.formIndex,
        )
    }

    private val controller = RuntimeInitController<Pair<Context, String>, McPheeEngine>(
        scope = scope,
        createAndInit = { (appContext, defaultProfile) ->
            val prefs = appContext.getSharedPreferences(PREFS_MCPHEE_STORAGE, Context.MODE_PRIVATE)
            val logger = AndroidMcPheeLogger()
            val candidate = McPheeEngine(
                assetLoader = AndroidMcPheeAssetLoader(appContext),
                storage = SharedPreferencesMcPheeStorage(prefs),
                logger = logger,
            )
            try {
                val info = candidate.initialize(
                    customDictStorageKey = McPheeEngine.DEFAULT_STORAGE_KEY,
                    defaultProfile = defaultProfile,
                )
                candidate to info
            } catch (t: Throwable) {
                runCatching { candidate.close() }
                throw t
            }
        },
        // Gives the engine the saved words of now, and from now on each change of them.
        onBuilt = { (appContext, _) -> PersonalKnowledgeStore.getInstance(appContext).addListener(knowledgeListener) },
        initDurationOf = { it.initDurationMs },
        closeEngine = { it.close() },
        onErrorLog = { t ->
            val code = t.message?.substringBefore(':')?.takeIf { it.matches(Regex("[A-Z0-9_]{4,48}")) }
                ?: "MCPHEE_INIT_FAILED"
            AndroidMcPheeLogger().error("McPheeRuntimeHolder init failure: ${t.javaClass.simpleName} ($code)")
        },
    )

    val state: StateFlow<RuntimeState> = controller.state

    fun engineOrNull(): McPheeEngine? = controller.engineOrNull()

    fun ensureStarted(context: Context, defaultProfile: String = "standard") {
        controller.ensureStarted(context.applicationContext to defaultProfile)
    }

    fun retry(context: Context, defaultProfile: String = "standard") {
        controller.retry(context.applicationContext to defaultProfile)
    }

    private const val PREFS_MCPHEE_STORAGE = "mcphee_local_storage"
}
