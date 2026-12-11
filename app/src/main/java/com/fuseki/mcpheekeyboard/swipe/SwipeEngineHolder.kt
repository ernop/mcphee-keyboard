package com.fuseki.mcpheekeyboard.swipe

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeAssetLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Process-wide holder for the single on-device SwipeDecoder instance shared across IME & Settings. */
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
    private var started = false

    private var pendingCustomWords: List<String> = emptyList()

    fun decoderOrNull(): SwipeDecoder? = if (_state.value.status == Status.READY) decoder else null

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
            started = true
        }
        startInternal(appContext)
    }

    fun updateCustomWords(words: Collection<String>) {
        val snapshot = words.toList()
        val activeDecoder: SwipeDecoder?
        synchronized(lock) {
            pendingCustomWords = snapshot
            activeDecoder = decoder
        }
        activeDecoder?.updateCustomWords(snapshot)
    }

    private fun startInternal(appContext: Context) {
        _state.value = RuntimeState(status = Status.LOADING)
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val loader = AndroidMcPheeAssetLoader(appContext)
                val en30k = loader.readText("vendor/wordfreq/en-30k.txt")
                val bigrams = loader.readText("vendor/wordfreq/en-bigrams.txt")
                val built = SwipeDecoder.fromAssets(en30k, bigrams)
                val customSnapshot: List<String>
                synchronized(lock) {
                    customSnapshot = pendingCustomWords
                    decoder = built
                }
                if (customSnapshot.isNotEmpty()) {
                    built.updateCustomWords(customSnapshot)
                }
                val elapsed = SystemClock.elapsedRealtime() - t0
                Log.i(TAG, "SwipeDecoder initialized: words=${built.wordCount} bigrams=${built.bigramCount} initMs=$elapsed")
                _state.value = RuntimeState(
                    status = Status.READY,
                    wordCount = built.wordCount,
                    bigramCount = built.bigramCount,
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
