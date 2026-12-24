package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageProvider
import kotlinx.serialization.Serializable

/** The texts in the three fields of an AI provider in Settings. */
@Serializable
data class ProviderEntries(
    val endpointUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
) {
    /** Names of the fields that differ from [other]. */
    fun changedFrom(other: ProviderEntries): List<String> = listOfNotNull(
        "endpoint".takeIf { endpointUrl != other.endpointUrl },
        "model".takeIf { model != other.model },
        "API key".takeIf { apiKey != other.apiKey },
    )
}

/**
 * Entries typed for image providers and not saved yet. Each stays until it is saved or discarded: another
 * provider in the same fields, a visit to another app or a rotation does not end it.
 */
@Serializable
data class UnsavedProviderEntries(val byProvider: Map<ImageProvider, ProviderEntries> = emptyMap()) {

    /** What the fields show for [provider]. */
    fun shown(provider: ImageProvider, stored: ImageGenConfig): ProviderEntries =
        byProvider[provider] ?: stored.entries(provider)

    /** The fields of [provider] now hold [entries]. */
    fun typed(provider: ImageProvider, entries: ProviderEntries, stored: ImageGenConfig): UnsavedProviderEntries =
        if (entries == stored.entries(provider)) without(provider) else copy(byProvider = byProvider + (provider to entries))

    fun without(provider: ImageProvider): UnsavedProviderEntries = copy(byProvider = byProvider - provider)

    private fun ImageGenConfig.entries(provider: ImageProvider) =
        ProviderEntries(effectiveEndpoint(provider), effectiveModel(provider), effectiveApiKey(provider))
}
