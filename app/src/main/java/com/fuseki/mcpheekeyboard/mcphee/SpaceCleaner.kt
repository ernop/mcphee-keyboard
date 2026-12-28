package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Thin Kotlin shell over canonical Rust `mcphee_core::space_cleaner::clean_spaces` for McPhee
 * Mode's 1-tap `Fix spaces` button.
 */
object SpaceCleaner {

    @Serializable
    data class CleanResult(
        val text: String,
        val changeCount: Int,
    )

    fun clean(input: String): CleanResult {
        if (input.isEmpty()) return CleanResult(input, 0)
        val safe = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(input)
        val raw = McpheeNativeBridge.dispatch(
            0L,
            "spaceClean",
            buildJsonObject { put("text", JsonPrimitive(safe)) },
        ) ?: throw IllegalStateException("MCPHEE_SPACE_CLEAN_NULL")
        return McpheeNativeBridge.json.decodeFromJsonElement(raw)
    }
}
