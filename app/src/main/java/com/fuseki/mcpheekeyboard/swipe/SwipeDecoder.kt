package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.NativeHandleReaper
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Thin Kotlin shell over the canonical Rust `mcphee_typing::swipe::SwipeDecoder` inside
 * `libmcphee_jni.so`. All template generation, SHARK2 scoring, monotonic key-hit alignment DP,
 * turn coverage, and bigram/personal reranking execute in Rust.
 */
class SwipeDecoder private constructor(
    private val nativeHandle: Long,
    initialGeometry: KeyGeometry,
    initialTag: Long,
) : AutoCloseable {

    @Serializable
    data class ScoringConfig(
        val stage1EndDistWeight: Float = 0.55f,
        val stage2EndDistWeight: Float = 0.55f,
        val stage1UniWeight: Float = 0.06f,
        val stage2UniWeight: Float = 0.075f,
        val uniRankOffset: Float = 2f,
        val rareTailRank: Int = 18_000,
        val rareTailWeight: Float = 0.14f,
        val properNounPenalty: Float = 0.28f,
        val bigramScale: Float = 0.105f,
        val personalUniWeight: Float = 0.03f,
        val personalBiWeight: Float = 0.18f,
        val contextBonus: Float = 0.15f,
    ) {
        companion object {
            val DEFAULT = ScoringConfig()
            val V34_BASELINE = ScoringConfig(
                stage1EndDistWeight = 0.55f,
                stage2EndDistWeight = 0.55f,
                stage1UniWeight = 0.06f,
                stage2UniWeight = 0.075f,
                uniRankOffset = 2f,
                rareTailRank = Int.MAX_VALUE,
                rareTailWeight = 0f,
                properNounPenalty = 0f,
                bigramScale = 0.085f,
                personalUniWeight = 0f,
                personalBiWeight = 0f,
                contextBonus = 0f,
            )
        }
    }

    @Serializable
    private data class CountsDto(
        val wordCount: Int = 0,
        val bigramCount: Int = 0,
        val customWordCount: Int = 0,
    )

    @Serializable
    private data class CandidateDto(
        val word: String,
        val score: Float,
    )

    @Serializable
    private data class TemplateDiagDto(
        val baseGeneration: Long = 0L,
        val overlayTag: Long = 0L,
    )

    private val cleanup = NativeHandleReaper.register(this, nativeHandle, McpheeNativeBridge::destroySwipeDecoder)
    private val geomTagSeq = AtomicLong(initialTag)
    private val geomByTag = ConcurrentHashMap<Long, KeyGeometry>().apply { put(initialTag, initialGeometry) }
    private val templateTokenByGen = ConcurrentHashMap<Long, FloatArray>()

    @Volatile
    private var activeGeometry: KeyGeometry = initialGeometry

    @Volatile
    private var currentPersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    private val initialCounts: CountsDto = fetchCounts()

    private fun fetchCounts(): CountsDto {
        val raw = McpheeNativeBridge.swipeCommand(nativeHandle, "counts")
            ?: return CountsDto()
        return McpheeNativeBridge.json.decodeFromJsonElement(raw)
    }

    val wordCount: Int get() = initialCounts.wordCount
    val bigramCount: Int get() = initialCounts.bigramCount
    val customWordCount: Int get() = fetchCounts().customWordCount

    fun updatePersonalFormIndex(index: PersonalFormIndex) {
        McpheeNativeBridge.swipeCommand(
            nativeHandle,
            "updatePersonalFormIndex",
            buildJsonObject {
                put("bundle", McpheeNativeBridge.json.encodeToJsonElement(index.toBundle()))
            },
        )
    }

    fun updateScoringConfig(config: ScoringConfig) {
        McpheeNativeBridge.swipeCommand(
            nativeHandle,
            "updateScoringConfig",
            buildJsonObject {
                put("config", McpheeNativeBridge.json.encodeToJsonElement(config))
            },
        )
    }

    fun updatePersonalModel(model: PersonalTypingModel) {
        currentPersonalModel = model
        McpheeNativeBridge.swipeCommand(
            nativeHandle,
            "updatePersonalModel",
            buildJsonObject {
                put("modelHandle", JsonPrimitive(model.nativeHandle))
            },
        )
    }

    fun updateLayoutGeometry(newGeometry: KeyGeometry) {
        val tag = geomTagSeq.incrementAndGet()
        geomByTag[tag] = newGeometry
        activeGeometry = newGeometry
        McpheeNativeBridge.swipeCommand(
            nativeHandle,
            "updateLayoutGeometry",
            buildJsonObject {
                put("geomSpec", newGeometry.toGeometrySpecJson())
                put("tag", JsonPrimitive(tag))
            },
        )
    }

    fun releaseTemplates() {
        McpheeNativeBridge.swipeCommand(nativeHandle, "releaseTemplates")
    }

    fun updateUserLists(
        customWords: Collection<String>,
        contactNames: Collection<String> = emptyList(),
        ignoredWords: Collection<String> = emptySet(),
    ) {
        McpheeNativeBridge.swipeCommand(
            nativeHandle,
            "updateUserLists",
            buildJsonObject {
                put("customWords", JsonArray(customWords.map(::JsonPrimitive)))
                put("contactNames", JsonArray(contactNames.map(::JsonPrimitive)))
                put("ignoredWords", JsonArray(ignoredWords.map(::JsonPrimitive)))
            },
        )
    }

    fun decode(
        points: List<SwipePoint>,
        previousWord: String? = null,
        maxResults: Int = 5,
        recentContextWords: Set<String> = emptySet(),
    ): List<SwipeCandidate> {
        if (points.size < 2 || maxResults <= 0) return emptyList()
        val flat = FloatArray(points.size * 2)
        for (i in points.indices) {
            flat[i * 2] = points[i].x
            flat[i * 2 + 1] = points[i].y
        }
        val ctxJson = if (recentContextWords.isEmpty()) {
            null
        } else {
            McpheeNativeBridge.json.encodeToString(recentContextWords.toList())
        }
        val raw = McpheeNativeBridge.swipeDecode(nativeHandle, flat, previousWord, maxResults, ctxJson)
        val dtos = McpheeNativeBridge.json.decodeFromString<List<CandidateDto>>(raw)
        return dtos.map { SwipeCandidate(it.word, it.score) }
    }

    internal fun activeGeometryForTest(): KeyGeometry = activeGeometry

    internal fun builtTemplatesForTest(): FloatArray? {
        val diag = templateDiag()
        if (diag.baseGeneration <= 0L) return null
        return templateTokenByGen.computeIfAbsent(diag.baseGeneration) { FloatArray(0) }
    }

    internal fun builtOverlayPositionsForTest(): KeyGeometry? {
        val diag = templateDiag()
        return if (diag.overlayTag <= 0L) null else geomByTag[diag.overlayTag]
    }

    private fun templateDiag(): TemplateDiagDto {
        val raw = McpheeNativeBridge.swipeCommand(nativeHandle, "templateDiagnostics")
            ?: return TemplateDiagDto()
        return McpheeNativeBridge.json.decodeFromJsonElement(raw)
    }

    override fun close() {
        cleanup.freeOnce()
    }

    companion object {
        internal fun fromShared(shared: SharedHunspellCache.LoadedDict): SwipeDecoder {
            val geom = SwipeGeometry.DEFAULT_GEOMETRY
            val tag = 1L
            val handle = McpheeNativeBridge.createSwipeDecoderFromShared(
                sharedHandle = shared.sharedAssetsHandle,
                geomSpecJson = geom.toGeometrySpecJson().toString(),
                geomTag = tag,
            )
            return SwipeDecoder(handle, geom, tag)
        }

        fun fromAssets(
            en30kText: String,
            bigramsText: String,
            lexiconFilter: LexiconFilter,
            commonNamesText: String = "",
        ): SwipeDecoder {
            val geom = SwipeGeometry.DEFAULT_GEOMETRY
            val tag = 1L
            val handle = McpheeNativeBridge.createSwipeDecoderFromAssets(
                en30kText = en30kText,
                bigramsText = bigramsText,
                hunspellHandle = lexiconFilter.hunspellHandle,
                commonNamesText = commonNamesText,
                geomSpecJson = geom.toGeometrySpecJson().toString(),
                geomTag = tag,
            )
            return SwipeDecoder(handle, geom, tag)
        }
    }
}
