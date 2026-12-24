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
        var builtEngine: E? = null
        try {
            val (candidate, info) = createAndInit(params)
            builtEngine = candidate
            val committed = synchronized(lock) {
                if (gen != initGeneration) {
                    false
                } else {
                    engine = candidate
                    _state.value = McPheeRuntimeHolder.RuntimeState(
                        status = McPheeRuntimeHolder.Status.READY,
                        info = info,
                        initDurationMs = initDurationOf(candidate),
                    )
                    true
                }
            }
            if (!committed) {
                runCatching { closeEngine(candidate) }
            }
        } catch (ce: CancellationException) {
            builtEngine?.let { runCatching { closeEngine(it) } }
            throw ce
        } catch (t: Throwable) {
            builtEngine?.let { runCatching { closeEngine(it) } }
            val published = synchronized(lock) {
                if (gen != initGeneration) {
                    false
                } else {
                    _state.value = McPheeRuntimeHolder.RuntimeState(
                        status = McPheeRuntimeHolder.Status.ERROR,
                        errorCode = "MCPHEE_INIT_FAILED",
                        errorMessage = t.message ?: t.javaClass.simpleName,
                    )
                    true
                }
            }
            if (published) {
                runCatching { onErrorLog(t) }
            }
        }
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
    private val knowledgeSubscribed = java.util.concurrent.atomic.AtomicBoolean(false)
    private val knowledgeListener: (PersonalKnowledgeSnapshot) -> Unit = { snap ->
        engineOrNull()?.applyPersonalKnowledge(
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
                val knowledge = PersonalKnowledgeStore.getInstance(appContext).snapshot()
                candidate.applyPersonalKnowledge(
                    custom = knowledge.customWords.values,
                    contacts = knowledge.contactNames.values,
                    ignored = knowledge.ignoredWords,
                    notRare = knowledge.notRareWords,
                    typos = knowledge.personalTypos,
                    repeatExempt = knowledge.repeatExemptWords,
                    formIndex = knowledge.formIndex,
                )
                candidate to info
            } catch (t: Throwable) {
                runCatching { candidate.close() }
                throw t
            }
        },
        initDurationOf = { it.initDurationMs },
        closeEngine = { it.close() },
        onErrorLog = { t ->
            AndroidMcPheeLogger().error("McPheeRuntimeHolder init failure: ${t.javaClass.simpleName}", t)
        },
    )

    val state: StateFlow<RuntimeState> = controller.state

    fun engineOrNull(): McPheeEngine? = controller.engineOrNull()

    fun ensureStarted(context: Context, defaultProfile: String = "standard") {
        val app = context.applicationContext
        if (knowledgeSubscribed.compareAndSet(false, true)) {
            PersonalKnowledgeStore.getInstance(app).addListener(knowledgeListener)
        }
        controller.ensureStarted(app to defaultProfile)
    }

    fun retry(context: Context, defaultProfile: String = "standard") {
        val app = context.applicationContext
        if (knowledgeSubscribed.compareAndSet(false, true)) {
            PersonalKnowledgeStore.getInstance(app).addListener(knowledgeListener)
        }
        controller.retry(app to defaultProfile)
    }

    private const val PREFS_MCPHEE_STORAGE = "mcphee_local_storage"
}
