package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Thin Kotlin shell over canonical Rust `mcphee_typing::lexicon::OneLetterWords`.
 */
class OneLetterWords private constructor(
    val words: Map<Char, String>,
    val never: Set<Char>,
) {
    @Serializable
    private data class OneLetterDto(
        val words: Map<String, String> = emptyMap(),
        val never: List<String> = emptyList(),
    )

    companion object {
        const val ASSET = "one-letter-words.txt"

        fun parse(text: String): OneLetterWords {
            val res = McpheeNativeBridge.typingUtil(
                "validateOneLetterWords",
                buildJsonObject { put("text", JsonPrimitive(text)) },
            ) ?: throw IllegalStateException("MCPHEE_ONE_LETTER_NULL")
            val dto = McpheeNativeBridge.json.decodeFromJsonElement<OneLetterDto>(res)
            return OneLetterWords(
                words = dto.words.entries.associate { (k, v) -> k[0] to v },
                never = dto.never.mapTo(HashSet()) { it[0] },
            )
        }
    }
}
