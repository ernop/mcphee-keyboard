package com.fuseki.mcpheekeyboard.image

import kotlinx.serialization.Serializable
import java.net.URI
import java.util.Locale

/**
 * Supported first-class AI image generation providers modeled directly on MultiImageClient's
 * verified wire contracts, authentication headers, model slugs, and prompt-length limits.
 */
@Serializable
enum class ImageProvider(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val defaultEndpointUrl: String,
    val defaultModel: String,
    val knownModels: List<String>,
    val authHeaderHint: String,
    val maxPromptChars: Int?,
) {
    GOOGLE_GEMINI(
        id = "google_gemini",
        displayName = "Google Nano Banana",
        shortLabel = "Google",
        defaultEndpointUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-nano-banana-3",
        knownModels = listOf(
            "gemini-nano-banana-3",
            "gemini-nano-banana-2.1",
            "gemini-3-pro-image",
        ),
        authHeaderHint = "x-goog-api-key",
        maxPromptChars = null,
    ),
    OPENAI_GPT_IMAGE(
        id = "openai_gpt_image",
        displayName = "OpenAI GPT Image",
        shortLabel = "OpenAI",
        defaultEndpointUrl = "https://api.openai.com/v1/images/generations",
        defaultModel = "gpt-image-2.6-sunburst",
        knownModels = listOf(
            "gpt-image-2.6-sunburst",
            "gpt-image-2.6-flare",
            "gpt-image-2.5-sunburst",
            "gpt-image-2.5-flare",
            "gpt-image-2",
        ),
        authHeaderHint = "Bearer",
        maxPromptChars = 32_000,
    ),
    XAI_GROK(
        id = "xai_grok",
        displayName = "xAI Grok API",
        shortLabel = "xAI",
        defaultEndpointUrl = "https://api.x.ai/v1/images/generations",
        defaultModel = "grok-imagine-image-2.0",
        knownModels = listOf(
            "grok-imagine-image-2.0",
            "grok-imagine-image",
        ),
        authHeaderHint = "Bearer",
        maxPromptChars = null,
    ),
    IDEOGRAM(
        id = "ideogram",
        displayName = "Ideogram",
        shortLabel = "Ideogram",
        defaultEndpointUrl = "https://api.ideogram.ai",
        defaultModel = "ideogram-4-6",
        knownModels = listOf(
            "ideogram-4-6",
            "ideogram-4-5",
            "ideogram-v3",
        ),
        authHeaderHint = "Api-Key",
        maxPromptChars = 10_000,
    ),
    RECRAFT(
        id = "recraft",
        displayName = "Recraft",
        shortLabel = "Recraft",
        defaultEndpointUrl = "https://external.api.recraft.ai/v1/images/generations",
        defaultModel = "recraftv4_1_pro",
        knownModels = listOf(
            "recraftv4_1_pro",
            "recraftv4_1",
            "recraftv4_pro",
            "recraftv4",
            "recraftv3",
        ),
        authHeaderHint = "Bearer",
        maxPromptChars = null,
    ),
    BFL_FLUX(
        id = "bfl_flux",
        displayName = "BFL FLUX",
        shortLabel = "BFL",
        defaultEndpointUrl = "https://api.bfl.ai",
        defaultModel = "flux-3-image",
        knownModels = listOf(
            "flux-3-image",
            "flux-3-image-klein",
            "flux-2-max",
            "flux-2-pro",
            "flux-2-flex",
        ),
        authHeaderHint = "x-key",
        maxPromptChars = null,
    ),
    ;

    companion object {
        fun fromId(id: String?): ImageProvider =
            entries.firstOrNull { it.id == id } ?: GOOGLE_GEMINI
    }
}

/**
 * Editable outer-prompt template for AI image generation (`{{input}}` substitutes the user's
 * typed/proofread text verbatim).
 */
@Serializable
data class ImagePromptPreset(
    val id: String,
    val label: String,
    val promptTemplate: String,
    val aspectRatio: String = "3:4",
    val preferredProvider: ImageProvider? = null,
)

/**
 * Unified handwritten-PNG and AI-image configuration persisted inside the single app-private
 * `filesDir/settings.json` (excluded from Android backup, 0600 permissions, never logged).
 */
@Serializable
data class ImageGenConfig(
    val activeProvider: ImageProvider = ImageProvider.GOOGLE_GEMINI,
    val modelsByProvider: Map<String, String> = emptyMap(),
    val endpointsByProvider: Map<String, String> = emptyMap(),
    val apiKeysByProvider: Map<String, String> = emptyMap(),
    val apiKeyOriginsByProvider: Map<String, String> = emptyMap(),
    val aspectRatio: String = "3:4",
    val quality: String = "high",
    val googleImageSize: String = "2K",
    val googleThinkingLevel: String = "MEDIUM",
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    val localStyle: LocalHandwritingStyle = LocalHandwritingStyle(),
    val prompts: List<ImagePromptPreset>? = null,
) {
    fun effectiveModel(provider: ImageProvider = activeProvider): String =
        modelsByProvider[provider.id]?.trim().takeUnless { it.isNullOrEmpty() }
            ?: provider.defaultModel

    fun effectiveEndpoint(provider: ImageProvider = activeProvider): String =
        endpointsByProvider[provider.id]?.trim().takeUnless { it.isNullOrEmpty() }
            ?: provider.defaultEndpointUrl

    fun effectiveApiKey(provider: ImageProvider = activeProvider): String {
        val key = apiKeysByProvider[provider.id]?.trim().orEmpty()
        if (key.isEmpty()) return ""
        val boundOrigin = apiKeyOriginsByProvider[provider.id]?.trim().orEmpty()
        if (boundOrigin.isNotEmpty()) {
            val currentOrigin = endpointOrigin(effectiveEndpoint(provider))
            if (currentOrigin == null || currentOrigin != boundOrigin) return ""
        }
        return key
    }

    fun effectiveTimeoutMs(): Int = timeoutSeconds.coerceIn(15, 300) * 1000

    fun isProviderConfigured(provider: ImageProvider = activeProvider): Boolean {
        val url = effectiveEndpoint(provider)
        if (url.isBlank() || effectiveModel(provider).isBlank()) return false
        val key = effectiveApiKey(provider)
        if (key.isNotEmpty()) return true
        // Private LAN http:// servers may run unauthenticated; remote https:// providers require a key.
        return url.startsWith("http://", ignoreCase = true)
    }

    fun withProviderSettings(
        provider: ImageProvider,
        model: String,
        endpointUrl: String,
        apiKey: String,
    ): ImageGenConfig {
        val nextModels = LinkedHashMap(modelsByProvider)
        val trimmedModel = model.trim()
        if (trimmedModel.isEmpty() || trimmedModel == provider.defaultModel) {
            nextModels.remove(provider.id)
        } else {
            nextModels[provider.id] = trimmedModel
        }

        val prevOrigin = endpointOrigin(effectiveEndpoint(provider))
        val prevKey = effectiveApiKey(provider)

        val nextEndpoints = LinkedHashMap(endpointsByProvider)
        val trimmedUrl = endpointUrl.trim()
        val resolvedNextUrl = trimmedUrl.ifEmpty { provider.defaultEndpointUrl }
        if (trimmedUrl.isEmpty() || trimmedUrl == provider.defaultEndpointUrl) {
            nextEndpoints.remove(provider.id)
        } else {
            nextEndpoints[provider.id] = trimmedUrl
        }
        val nextOrigin = endpointOrigin(resolvedNextUrl)
        val originChanged = prevOrigin != null && nextOrigin != prevOrigin

        val nextKeys = LinkedHashMap(apiKeysByProvider)
        val nextKeyOrigins = LinkedHashMap(apiKeyOriginsByProvider)
        val trimmedKey = apiKey.trim()
        // Never carry a previously saved provider API key across an endpoint origin change (e.g. to LAN HTTP).
        val dropInheritedKey = originChanged && prevKey.isNotEmpty() && trimmedKey == prevKey
        if (trimmedKey.isEmpty() || dropInheritedKey) {
            nextKeys.remove(provider.id)
            nextKeyOrigins.remove(provider.id)
        } else {
            nextKeys[provider.id] = trimmedKey
            if (nextOrigin != null) {
                nextKeyOrigins[provider.id] = nextOrigin
            } else {
                nextKeyOrigins.remove(provider.id)
            }
        }

        return copy(
            activeProvider = provider,
            modelsByProvider = nextModels,
            endpointsByProvider = nextEndpoints,
            apiKeysByProvider = nextKeys,
            apiKeyOriginsByProvider = nextKeyOrigins,
        )
    }

    fun effectivePrompts(): List<ImagePromptPreset> =
        prompts.orEmpty()
            .filter { it.label.isNotBlank() && it.promptTemplate.isNotBlank() }
            .ifEmpty { DEFAULT_PROMPTS }

    companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 180
        const val INPUT_PLACEHOLDER = "{{input}}"

        fun endpointOrigin(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.US)?.takeIf { it == "http" || it == "https" } ?: return null
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
            val port = when {
                uri.port > 0 -> uri.port
                scheme == "https" -> 443
                else -> 80
            }
            return "$scheme://$host:$port"
        }

        val SUPPORTED_ASPECT_RATIOS: List<String> = listOf(
            "auto", "3:4", "4:3", "1:1", "2:3", "3:2", "9:16", "16:9",
        )

        val SUPPORTED_QUALITIES: List<String> = listOf(
            "low", "medium", "high", "xhigh", "max",
        )

        val SUPPORTED_GOOGLE_SIZES: List<String> = listOf("1K", "2K", "4K", "8K")

        val SUPPORTED_GOOGLE_THINKING: List<String> = listOf("", "MINIMAL", "MEDIUM", "HIGH")

        val DEFAULT_PROMPTS: List<ImagePromptPreset> = listOf(
            ImagePromptPreset(
                id = "fountain_letter",
                label = "Fountain Letter",
                aspectRatio = "3:4",
                promptTemplate = "Top-down flat-lay studio photograph of a clean sheet of warm ivory cotton stationery in bright, even natural daylight, with no clutter, no desk objects, and no shadows across the page. Written neatly across the sheet in super clear, highly legible, graceful midnight-blue fountain pen cursive handwriting with natural subtle ink shading and generous margins, transcribe the following exact text verbatim without changing, adding, or omitting a single character or punctuation mark:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "neat_index_card",
                label = "Index Card",
                aspectRatio = "4:3",
                promptTemplate = "Direct overhead flat photograph of a crisp cream unruled 4x6 cotton index card in clean, even daylight, filling the frame with narrow neutral borders. Written in super clear, tidy architectural hand-printed black gel-pen lettering with comfortable line spacing and effortless legibility. Transcribe this exact text verbatim without altering, adding, or omitting any letters or punctuation:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "notebook_page",
                label = "Dot-Grid Notebook",
                aspectRatio = "3:4",
                promptTemplate = "Direct top-down flat photograph of a single clean page of light cream Japanese fountain-pen notebook paper with a very faint subtle dot grid, evenly lit with no pens or props in frame. Written in super clear, natural, neat dark blue-black handwriting with crisp spacing. Transcribe the following exact text verbatim, preserving every word, spelling, and punctuation mark:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "sumi_calligraphy",
                label = "Sumi Brush",
                aspectRatio = "3:4",
                promptTemplate = "Direct top-down flat photograph of fine warm off-white handmade washi paper in soft even light with generous quiet margins. Written in super clear, clean, expressive dark charcoal sumi brush-pen calligraphy with balanced breathing room and crystal-clear readability. Transcribe this exact text verbatim without changing or omitting any characters:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "vintage_postcard",
                label = "Vintage Postcard",
                aspectRatio = "3:2",
                promptTemplate = "Direct overhead flat scan of the clean cream linen message side of a classic mid-century postcard with delicate cotton fiber grain and subtle warm borders, free of stamps or logos covering the text. Written in super clear, warm sepia fountain-pen handwriting with relaxed, tidy spacing. Transcribe the following exact text verbatim without changing any word or punctuation:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "architect_grid",
                label = "Architect Vellum",
                aspectRatio = "4:3",
                promptTemplate = "Direct overhead flat scan of a clean pale engineering vellum sheet with delicate light cyan millimeter grid lines. Written in ultra-clear, sharp architectural technical hand-lettering in dark indigo-graphite ink with crisp horizontal alignment and generous margins. Transcribe this exact text verbatim without altering any character:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "minimal_gallery_card",
                label = "Gallery Italic",
                aspectRatio = "3:4",
                promptTemplate = "Direct top-down flat studio photograph of heavy archival white cold-press watercolor paper with wide minimalist margins in bright even lighting. Centered on the page in super clear, refined fine-nib italic calligraphy using rich charcoal ink. Transcribe the following exact text verbatim without adding titles, extra words, or typos:\n\n$INPUT_PLACEHOLDER",
            ),
            ImagePromptPreset(
                id = "chalkboard_sign",
                label = "Chalkboard",
                aspectRatio = "4:3",
                promptTemplate = "Straight-on flat photograph of a clean matte dark-slate classroom chalkboard in even lighting with subtle natural chalk dust texture and generous borders. Written in super clear, crisp white hand-lettered chalk with tidy spacing and complete legibility. Transcribe this exact text verbatim without adding or altering any characters:\n\n$INPUT_PLACEHOLDER",
            ),
        )

        /** Substitutes `{{input}}` verbatim, or appends the user's text if the placeholder is omitted. */
        fun renderOuterPrompt(template: String, inputText: String): String {
            val trimmed = template.trim()
            return if (INPUT_PLACEHOLDER in trimmed) {
                trimmed.replace(INPUT_PLACEHOLDER, inputText)
            } else {
                "$trimmed\n\n$inputText"
            }
        }
    }
}
