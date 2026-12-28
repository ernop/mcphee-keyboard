package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Process-wide coalesced loader for the canonical bundled Rust `SharedAssets` handle
 * (`en_US_2026` Hunspell + `en-30k.txt` frequency table + `en-bigrams.txt` bigram table +
 * `ListedWords` + `common-names-en.txt`).
 *
 * `McPheeEngine`, `SwipeDecoder`, `TapWordSuggester`, and `VoiceDictationController` all share
 * ONE parsed immutable native instance in `libmcphee_jni.so` with zero duplicate parsing or JVM
 * heap duplication.
 *
 * Uses a process-owned scope so cancelling one awaiting caller cannot cancel sibling startup work.
 */
internal object SharedHunspellCache {

    data class LoadedDict(
        val dict2026: HunspellDictionary,
        val sharedAssetsHandle: Long,
    )

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var inFlight: Deferred<LoadedDict>? = null

    /** The parsed shared assets once a load has finished, for callers that cannot wait for one. */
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

    suspend fun parseCanonical(assetLoader: McPheeAssetLoader): LoadedDict = coroutineScope {
        val affDef = async { assetLoader.readBytes("vendor/typo/en_US_2026.aff") }
        val dicDef = async { assetLoader.readBytes("vendor/typo/en_US_2026.dic") }
        val freqDef = async { assetLoader.readBytes("vendor/wordfreq/en-30k.txt") }
        val bigramsDef = async { assetLoader.readBytes("vendor/wordfreq/en-bigrams.txt") }
        val namesDef = async { assetLoader.readBytes("vendor/names/common-names-en.txt") }

        val dict2026 = HunspellDictionary.parseBytes(
            id = "en_US_2026",
            affBytes = affDef.await(),
            dicBytes = dicDef.await(),
        )
        val sharedHandle = try {
            McpheeNativeBridge.createSharedAssets(
                en30kBytes = freqDef.await(),
                bigramsBytes = bigramsDef.await(),
                namesBytes = namesDef.await(),
                hunspellHandle = dict2026.nativeHandle,
            )
        } catch (t: Throwable) {
            dict2026.close()
            throw t
        }
        LoadedDict(dict2026 = dict2026, sharedAssetsHandle = sharedHandle)
    }
}
