package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Process-wide coalesced loader for the canonical bundled `en_US_2026` Rust Hunspell handle so
 * `SwipeEngineHolder`, `McPheeEngine`, and `VoiceDictationController` share one immutable
 * `Arc<HunspellDict>` in native memory without parsing the inactive legacy `en_US` dictionary or
 * duplicating tables on JVM heap.
 *
 * Uses a process-owned scope so cancelling one awaiting caller cannot cancel sibling startup work.
 */
internal object SharedHunspellCache {

    data class LoadedDict(
        val dict2026: HunspellDictionary,
    )

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var inFlight: Deferred<LoadedDict>? = null

    /** The parsed dictionary once a load has finished, for callers that cannot wait for one. */
    @Volatile
    var loaded: LoadedDict? = null
        private set

    suspend fun loadShared(assetLoader: AndroidMcPheeAssetLoader): LoadedDict {
        loaded?.let { return it }
        val deferred = synchronized(lock) {
            loaded?.let { return it }
            val existing = inFlight
            if (existing != null && !existing.isCancelled) {
                existing
            } else {
                lateinit var created: Deferred<LoadedDict>
                created = loaderScope.async {
                    try {
                        val parsed = parseCanonical(assetLoader)
                        loaded = parsed
                        parsed
                    } catch (t: Throwable) {
                        synchronized(lock) {
                            if (inFlight === created) {
                                inFlight = null
                            }
                        }
                        throw t
                    }
                }
                inFlight = created
                created
            }
        }
        return deferred.await()
    }

    fun parseCanonical(assetLoader: McPheeAssetLoader): LoadedDict = LoadedDict(
        dict2026 = HunspellDictionary.parseBytes(
            id = "en_US_2026",
            affBytes = assetLoader.readBytes("vendor/typo/en_US_2026.aff"),
            dicBytes = assetLoader.readBytes("vendor/typo/en_US_2026.dic"),
        ),
    )
}
