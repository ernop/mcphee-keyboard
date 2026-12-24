package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Process-wide coalesced loader for the bundled `en_US` + `en_US_2026` Hunspell dictionaries
 * so `SwipeEngineHolder` and `McPheeEngine` share the same immutable parsed instances on Android
 * instead of parsing 1.2 MB of affix/dictionary assets twice on startup.
 */
internal object SharedHunspellCache {

    data class PairResult(
        val primary: HunspellDictionary,
        val dict2026: HunspellDictionary,
    )

    private val lock = Any()
    private var inFlight: CompletableDeferred<PairResult>? = null

    /** The parsed pair once a load has finished, for callers that cannot wait for one. */
    @Volatile
    var loaded: PairResult? = null
        private set

    suspend fun loadShared(assetLoader: AndroidMcPheeAssetLoader): PairResult {
        val existing: CompletableDeferred<PairResult>?
        val mine: CompletableDeferred<PairResult>?
        synchronized(lock) {
            val cur = inFlight
            if (cur != null && !cur.isCancelled) {
                existing = cur
                mine = null
            } else {
                val created = CompletableDeferred<PairResult>()
                inFlight = created
                existing = null
                mine = created
            }
        }
        if (existing != null) {
            return existing.await()
        }
        val created = mine!!
        return try {
            val parsed = parsePair(assetLoader)
            loaded = parsed
            created.complete(parsed)
            parsed
        } catch (t: Throwable) {
            synchronized(lock) {
                if (inFlight === created) {
                    inFlight = null
                }
            }
            created.completeExceptionally(t)
            throw t
        }
    }

    suspend fun parsePair(assetLoader: McPheeAssetLoader): PairResult = withContext(Dispatchers.Default) {
        coroutineScope {
            val primaryDef = async {
                val (aff, dic) = McPheeAssetLoader.readHunspellPair(
                    assetLoader,
                    "vendor/typo/en_US.aff",
                    "vendor/typo/en_US.dic",
                )
                HunspellDictionary.parse(aff, dic)
            }
            val dict2026Def = async {
                val (aff, dic) = McPheeAssetLoader.readHunspellPair(
                    assetLoader,
                    "vendor/typo/en_US_2026.aff",
                    "vendor/typo/en_US_2026.dic",
                )
                HunspellDictionary.parse(aff, dic)
            }
            PairResult(primaryDef.await(), dict2026Def.await())
        }
    }
}
