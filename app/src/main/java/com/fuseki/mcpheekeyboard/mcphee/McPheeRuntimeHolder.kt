package com.fuseki.mcpheekeyboard.mcphee

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
    private val lock = Any()
    private val _state = MutableStateFlow(RuntimeState())
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    @Volatile
    private var engine: McPheeEngine? = null

    @Volatile
    private var started = false

    fun engineOrNull(): McPheeEngine? = if (_state.value.status == Status.READY) engine else null

    fun ensureStarted(context: Context, defaultProfile: String = "standard") {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (started) return
            started = true
        }
        startInternal(appContext, defaultProfile)
    }

    fun retry(context: Context, defaultProfile: String = "standard") {
        val appContext = context.applicationContext
        synchronized(lock) {
            runCatching { engine?.close() }
            engine = null
            started = true
        }
        startInternal(appContext, defaultProfile)
    }

    private fun startInternal(appContext: Context, defaultProfile: String) {
        _state.value = RuntimeState(status = Status.LOADING)
        scope.launch {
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
                synchronized(lock) {
                    engine = candidate
                }
                _state.value = RuntimeState(
                    status = Status.READY,
                    info = info,
                    initDurationMs = candidate.initDurationMs,
                )
            } catch (t: Throwable) {
                runCatching { candidate.close() }
                logger.error("McPheeRuntimeHolder init failure: ${t.javaClass.simpleName}", t)
                _state.value = RuntimeState(
                    status = Status.ERROR,
                    errorCode = "MCPHEE_INIT_FAILED",
                    errorMessage = t.message ?: t.javaClass.simpleName,
                )
            }
        }
    }

    private const val PREFS_MCPHEE_STORAGE = "mcphee_local_storage"
}
