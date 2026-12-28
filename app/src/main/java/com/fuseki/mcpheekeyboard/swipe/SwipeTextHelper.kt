package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

/** Thin Kotlin wrapper over canonical Rust `mcphee_typing::swipe` spacing, casing, and lookback helpers. */
object SwipeTextHelper {

    @Serializable
    data class FormattedInsertion(
        val committedWord: String,
        val fullText: String,
        val hadLeadingSpace: Boolean,
    )

    fun needsLeadingSpace(textBeforeCursor: String): Boolean {
        val res = McpheeNativeBridge.typingUtil(
            "swipeNeedsLeadingSpace",
            buildJsonObject { put("textBefore", JsonPrimitive(textBeforeCursor)) },
        ) ?: return false
        return res.jsonPrimitive.boolean
    }

    fun applyShiftMode(word: String, shiftMode: ShiftMode): String {
        val res = McpheeNativeBridge.typingUtil(
            "swipeApplyShiftMode",
            buildJsonObject {
                put("word", JsonPrimitive(word))
                put("shiftMode", JsonPrimitive(shiftMode.name))
            },
        ) ?: return word
        return res.jsonPrimitive.content
    }

    fun extractPreviousWord(textBeforeCursor: String): String? {
        val res = McpheeNativeBridge.typingUtil(
            "swipeExtractPreviousWord",
            buildJsonObject { put("textBefore", JsonPrimitive(textBeforeCursor)) },
        )
        return if (res == null || res is JsonNull) null else res.jsonPrimitive.content
    }

    fun formatSwipeInsertion(
        word: String,
        textBeforeCursor: String,
        shiftMode: ShiftMode,
    ): FormattedInsertion {
        val res = McpheeNativeBridge.typingUtil(
            "swipeFormatInsertion",
            buildJsonObject {
                put("word", JsonPrimitive(word))
                put("textBefore", JsonPrimitive(textBeforeCursor))
                put("shiftMode", JsonPrimitive(shiftMode.name))
            },
        ) ?: throw IllegalStateException("MCPHEE_SWIPE_FORMAT_NULL")
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    fun buildAlternatives(
        candidates: List<SwipeCandidate>,
        chosenWord: String,
        shiftMode: ShiftMode,
        maxAlternatives: Int = 4,
    ): List<String> {
        if (candidates.isEmpty() || maxAlternatives <= 0) return emptyList()
        val candsJson = JsonArray(
            candidates.map { c ->
                buildJsonObject {
                    put("word", JsonPrimitive(c.word))
                    put("score", JsonPrimitive(c.score))
                }
            },
        )
        val res = McpheeNativeBridge.typingUtil(
            "swipeBuildAlternatives",
            buildJsonObject {
                put("candidates", candsJson)
                put("chosenWord", JsonPrimitive(chosenWord))
                put("shiftMode", JsonPrimitive(shiftMode.name))
                put("maxAlternatives", JsonPrimitive(maxAlternatives))
            },
        ) ?: return emptyList()
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }
}
