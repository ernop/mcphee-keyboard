package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * Thin stateless accessors into canonical Rust `mcphee_core::spec::McPheeSpec` (embedded from
 * `spec/rules.json` and `spec/vocabulary.json` at native compile time).
 */
object McPheeSpec {

    const val ASSET_PATH = "spec/rules.json"
    const val VOCABULARY_PATH = "spec/vocabulary.json"

    @Serializable
    data class SpecContraction(
        val display: String,
        val lower: String,
        val letters: String,
        val rank: Int,
    )

    @Serializable
    data class SpecVocabSnapshot(
        val version: String,
        val displayByLower: Map<String, String>,
        val shortAcronymsByLower: Map<String, String>,
        val webTypoTokens: List<String>,
        val contractions: List<SpecContraction>,
    )

    val version: String by lazy {
        McpheeNativeBridge.dispatch(0L, "specVersion")?.jsonPrimitive?.content
            ?: throw IllegalStateException("MCPHEE_SPEC_VERSION_NULL")
    }

    val stopwords: Set<String> by lazy {
        val raw = McpheeNativeBridge.dispatch(0L, "specStopwords")
            ?: throw IllegalStateException("MCPHEE_SPEC_STOPWORDS_NULL")
        McpheeNativeBridge.json.decodeFromJsonElement<List<String>>(raw).toHashSet()
    }

    val vocab: SpecVocabSnapshot by lazy {
        val raw = McpheeNativeBridge.dispatch(0L, "specVocab")
            ?: throw IllegalStateException("MCPHEE_SPEC_VOCAB_NULL")
        McpheeNativeBridge.json.decodeFromJsonElement(raw)
    }

    val webTypoTokens: Set<String> by lazy { vocab.webTypoTokens.toHashSet() }

    /**
     * Returns merged non-prose UTF-16 exclusion spans (URLs, www., emails, inline backtick code)
     * computed by canonical Rust `McPheeSpec::core_exclusion_byte_ranges`.
     */
    fun coreExclusionSpans(text: String): List<Pair<Int, Int>> {
        if (text.isEmpty()) return emptyList()
        val safe = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val raw = McpheeNativeBridge.dispatch(
            0L,
            "coreExclusionSpans",
            buildJsonObject { put("text", JsonPrimitive(safe)) },
        ) ?: return emptyList()
        return McpheeNativeBridge.json.decodeFromJsonElement<List<List<Int>>>(raw)
            .map { (start, end) -> start to end }
    }
}
