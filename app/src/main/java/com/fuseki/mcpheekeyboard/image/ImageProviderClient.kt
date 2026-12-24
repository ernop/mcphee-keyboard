package com.fuseki.mcpheekeyboard.image

import com.fuseki.mcpheekeyboard.llm.LlmClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

sealed class ImageGenResult {
    data class Success(
        val pngBytes: ByteArray,
        val widthPx: Int,
        val heightPx: Int,
        val latencyMs: Long,
        val provider: ImageProvider,
        val model: String,
        val revisedPrompt: String? = null,
    ) : ImageGenResult()

    data class Error(
        val code: String,
        val userMessage: String,
        val httpStatus: Int? = null,
        val retryable: Boolean = true,
    ) : ImageGenResult()
}

/**
 * First-class Kotlin HTTP clients for all six API-keyed image providers from MultiImageClient:
 * - Google Gemini Native Image (`Nano Banana 3`, `2.1`, `Pro`) via `:generateContent` + `x-goog-api-key`
 * - OpenAI GPT Image (`gpt-image-2.6-sunburst`/`flare`, `2.5`, `2`) via `/v1/images/generations` + Bearer
 * - xAI Grok API (`grok-imagine-image-2.0`, `grok-imagine-image`) via `/v1/images/generations` + Bearer
 * - Ideogram (`ideogram-4-6`, `ideogram-4-5`, `ideogram-v3`) via multipart/form-data + `Api-Key`
 * - Recraft (`recraftv4_1_pro`, `recraftv4_1`, `recraftv4*`, `recraftv3`) via `/v1/images/generations` + Bearer
 * - Black Forest Labs FLUX (`flux-3-image`, `flux-3-image-klein`, `flux-2-*`) via submit + `polling_url` + `x-key`
 *
 * Security & fail-closed guarantees:
 * - Never logs prompts, user text, or API keys.
 * - Never follows HTTP 3xx redirects on authenticated API requests.
 * - Never sends provider API keys when downloading signed CDN image URLs.
 * - Reads raw response bytes safely before JSON decoding so proxy HTML pages produce structured errors.
 * - Enforces published provider prompt limits and parameter constraints without silent truncation.
 */
object ImageProviderClient {

    private val json = Json { ignoreUnknownKeys = true }

    /** 48 MiB ceiling accommodates high-resolution 4K base64 JSON responses safely. */
    private const val MAX_JSON_RESPONSE_BYTES = 48 * 1024 * 1024
    private const val MAX_IMAGE_DOWNLOAD_BYTES = 50 * 1024 * 1024
    private const val BFL_POLL_INTERVAL_MS = 2_000L

    private const val LEGACY_GROK_MAX_PROMPT_CHARS = 4_000

    internal val IDEOGRAM_V45_TEXT_SIZES: Set<String> = setOf(
        "2048x2048",
        "1792x2240", "2240x1792",
        "1728x2304", "2304x1728",
        "1664x2496", "2496x1664",
        "1440x2560", "2560x1440",
        "1600x2560", "2560x1600",
        "1440x2880", "2880x1440",
        "1280x3072", "3072x1280",
        "1248x3328", "3328x1248",
        "1152x2944", "2944x1152",
        "1296x3168", "3168x1296",
        "1024x3072", "3072x1024",
        "1024x1024",
        "896x1120", "1120x896",
        "864x1152", "1152x864",
        "832x1248", "1248x832",
        "800x1280", "1280x800",
        "720x1280", "1280x720",
        "720x1440", "1440x720",
    )

    internal data class WireRequest(
        val url: String,
        val headers: Map<String, String>,
        val contentType: String,
        val bodyBytes: ByteArray,
    )

    internal sealed class ParsedProviderOutput {
        data class InlineImage(val bytes: ByteArray, val revisedPrompt: String? = null) : ParsedProviderOutput()
        data class DownloadUrl(val url: String, val revisedPrompt: String? = null) : ParsedProviderOutput()
        data class BflSubmitted(val id: String, val pollingUrl: String) : ParsedProviderOutput()
        data class Error(val error: ImageGenResult.Error) : ParsedProviderOutput()
    }

    internal sealed class BflPollOutcome {
        data object InProgress : BflPollOutcome()
        data class Ready(val sampleUrl: String, val revisedPrompt: String? = null) : BflPollOutcome()
        data class Failed(val error: ImageGenResult.Error) : BflPollOutcome()
    }

    /** Validates an endpoint or image-download URL (HTTPS required for public hosts; private LAN HTTP allowed). */
    fun validateEndpointUrl(rawUrl: String): ImageGenResult.Error? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ImageGenResult.Error(
                code = "IMG_NOT_CONFIGURED",
                userMessage = "Image endpoint URL is empty. Configure an AI image provider in Settings.",
                retryable = false,
            )
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return ImageGenResult.Error(
                code = "IMG_INVALID_URL",
                userMessage = "Invalid image endpoint URL. Check Settings.",
                retryable = false,
            )
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (host.isEmpty() || (scheme != "https" && scheme != "http")) {
            return ImageGenResult.Error(
                code = "IMG_INVALID_URL",
                userMessage = "Image endpoint must be a valid https:// (or local LAN http://) URL.",
                retryable = false,
            )
        }
        if (scheme == "http" && !LlmClient.isPrivateLanHost(host)) {
            return ImageGenResult.Error(
                code = "IMG_INSECURE_HTTP",
                userMessage = "Plain http:// is only allowed for local LAN servers. Use https:// for $host.",
                retryable = false,
            )
        }
        return null
    }

    /** Counts Unicode code points after LF normalization (matching MultiImageClient's prompt limit counting). */
    fun countPromptCodePoints(prompt: String): Int {
        val lf = prompt.replace("\r\n", "\n").replace('\r', '\n')
        return lf.codePointCount(0, lf.length)
    }

    /** Validates prompt length against published per-provider/model limits; fails closed without truncation. */
    fun validatePromptLength(
        provider: ImageProvider,
        model: String,
        renderedPrompt: String,
    ): ImageGenResult.Error? {
        val trimmed = renderedPrompt.trim()
        if (trimmed.isEmpty()) {
            return ImageGenResult.Error(
                code = "IMG_EMPTY_PROMPT",
                userMessage = "Prompt is empty. Type some text before generating.",
                retryable = false,
            )
        }
        val maxChars = when {
            provider == ImageProvider.XAI_GROK && model.equals("grok-imagine-image", ignoreCase = true) ->
                LEGACY_GROK_MAX_PROMPT_CHARS
            provider == ImageProvider.IDEOGRAM &&
                (model.equals("ideogram-4-5", ignoreCase = true) || model.equals("ideogram-4-6", ignoreCase = true)) ->
                10_000
            else -> provider.maxPromptChars
        }
        if (maxChars != null) {
            val count = countPromptCodePoints(trimmed)
            if (count > maxChars) {
                return ImageGenResult.Error(
                    code = "IMG_PROMPT_TOO_LONG",
                    userMessage = "Prompt has $count characters, exceeding ${provider.displayName} ($model) limit of $maxChars. Shorten the text or outer prompt.",
                    retryable = false,
                )
            }
        }
        return null
    }

    /**
     * Generates a PNG image using the exact provider client contract selected by [providerOverride]
     * (or [config.activeProvider]).
     */
    suspend fun generateImage(
        config: ImageGenConfig,
        renderedPrompt: String,
        aspectRatioOverride: String? = null,
        providerOverride: ImageProvider? = null,
    ): ImageGenResult = withContext(Dispatchers.IO) {
        val provider = providerOverride ?: config.activeProvider
        val model = config.effectiveModel(provider)
        val baseUrl = config.effectiveEndpoint(provider)
        val apiKey = config.effectiveApiKey(provider)
        val aspectRatio = (aspectRatioOverride?.takeIf { it.isNotBlank() } ?: config.aspectRatio)
            .trim()
            .lowercase(Locale.US)

        validateEndpointUrl(baseUrl)?.let { return@withContext it }
        if (apiKey.isEmpty() && !baseUrl.startsWith("http://", ignoreCase = true)) {
            return@withContext ImageGenResult.Error(
                code = "IMG_MISSING_API_KEY",
                userMessage = "No API key saved for ${provider.displayName}. Add your ${provider.authHeaderHint} key in Settings.",
                retryable = false,
            )
        }
        // A header would refuse such a key with an exception that quotes it.
        if (apiKey.any { it.isISOControl() }) {
            return@withContext ImageGenResult.Error(
                code = "IMG_KEY_UNUSABLE",
                userMessage = "The ${provider.displayName} key in Settings contains a line break or another control character. Nothing was sent.",
                retryable = false,
            )
        }
        validatePromptLength(provider, model, renderedPrompt)?.let { return@withContext it }

        val wireReq = try {
            buildWireRequest(
                provider = provider,
                baseUrl = baseUrl,
                model = model,
                apiKey = apiKey,
                renderedPrompt = renderedPrompt,
                aspectRatio = aspectRatio,
                quality = config.quality,
                googleImageSize = config.googleImageSize,
                googleThinkingLevel = config.googleThinkingLevel,
            )
        } catch (err: IllegalArgumentException) {
            return@withContext ImageGenResult.Error(
                code = "IMG_INVALID_CONFIG",
                userMessage = err.message ?: "Invalid ${provider.displayName} request parameters.",
                retryable = false,
            )
        }

        validateEndpointUrl(wireReq.url)?.let { return@withContext it }

        val timeoutMs = config.effectiveTimeoutMs()
        val started = System.currentTimeMillis()

        val httpResp = executePost(wireReq, timeoutMs)
            ?: return@withContext ImageGenResult.Error(
                code = "IMG_NETWORK_ERROR",
                userMessage = "Could not reach ${provider.displayName}.",
                retryable = true,
            )
        if (httpResp.transportError != null) {
            return@withContext httpResp.transportError
        }

        val parsed = parseProviderResponse(
            provider = provider,
            model = model,
            httpStatus = httpResp.status,
            rawBody = httpResp.bodyText,
        )

        val rawImageBytes: ByteArray
        val revisedPrompt: String?

        when (parsed) {
            is ParsedProviderOutput.Error -> return@withContext parsed.error
            is ParsedProviderOutput.InlineImage -> {
                rawImageBytes = parsed.bytes
                revisedPrompt = parsed.revisedPrompt
            }
            is ParsedProviderOutput.DownloadUrl -> {
                val dl = downloadImageBytes(parsed.url, timeoutMs)
                if (dl.error != null) return@withContext dl.error
                rawImageBytes = dl.bytes!!
                revisedPrompt = parsed.revisedPrompt
            }
            is ParsedProviderOutput.BflSubmitted -> {
                val pollRes = pollBflUntilReady(
                    pollingUrl = parsed.pollingUrl,
                    submitOriginUrl = wireReq.url,
                    apiKey = apiKey,
                    timeoutMs = timeoutMs,
                    startedAtMs = started,
                )
                when (pollRes) {
                    is BflPollOutcome.Failed -> return@withContext pollRes.error
                    is BflPollOutcome.Ready -> {
                        val dl = downloadImageBytes(pollRes.sampleUrl, timeoutMs)
                        if (dl.error != null) return@withContext dl.error
                        rawImageBytes = dl.bytes!!
                        revisedPrompt = pollRes.revisedPrompt
                    }
                    BflPollOutcome.InProgress -> {
                        return@withContext ImageGenResult.Error(
                            code = "IMG_TIMEOUT",
                            userMessage = "BFL FLUX timed out waiting for image completion.",
                            retryable = true,
                        )
                    }
                }
            }
        }

        val normalized = try {
            PngStorageHelper.normalizeToPng(rawImageBytes)
        } catch (err: Throwable) {
            return@withContext ImageGenResult.Error(
                code = "IMG_INVALID_IMAGE_BYTES",
                userMessage = "${provider.displayName} returned unreadable image data: ${err.message ?: err.javaClass.simpleName}",
                retryable = true,
            )
        }

        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        ImageGenResult.Success(
            pngBytes = normalized.pngBytes,
            widthPx = normalized.widthPx,
            heightPx = normalized.heightPx,
            latencyMs = elapsed,
            provider = provider,
            model = model,
            revisedPrompt = revisedPrompt,
        )
    }

    // -------------------------------------------------------------------------
    // Per-Provider Request Builders (1:1 with MultiImageClient contracts)
    // -------------------------------------------------------------------------

    internal fun buildWireRequest(
        provider: ImageProvider,
        baseUrl: String,
        model: String,
        apiKey: String,
        renderedPrompt: String,
        aspectRatio: String,
        quality: String,
        googleImageSize: String,
        googleThinkingLevel: String,
    ): WireRequest = when (provider) {
        ImageProvider.GOOGLE_GEMINI -> buildGoogleGeminiRequest(
            baseUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
            imageSize = googleImageSize,
            thinkingLevel = googleThinkingLevel,
        )
        ImageProvider.OPENAI_GPT_IMAGE -> buildOpenAiRequest(
            endpointUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
            quality = quality,
        )
        ImageProvider.XAI_GROK -> buildXaiGrokRequest(
            endpointUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
            quality = quality,
        )
        ImageProvider.IDEOGRAM -> buildIdeogramRequest(
            baseUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
            quality = quality,
        )
        ImageProvider.RECRAFT -> buildRecraftRequest(
            endpointUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
        )
        ImageProvider.BFL_FLUX -> buildBflFluxRequest(
            baseUrl = baseUrl,
            model = model,
            apiKey = apiKey,
            prompt = renderedPrompt,
            aspectRatio = aspectRatio,
            quality = quality,
        )
    }

    /**
     * Google Gemini native image (`GoogleGenerator.cs`):
     * - `POST {base}/models/{model}:generateContent` with `x-goog-api-key`
     * - `generationConfig.responseModalities = ["IMAGE"]`
     * - `imageConfig`: `aspectRatio`, uppercase `imageSize` (`1K`/`2K`/`4K`, plus `8K` on `gemini-nano-banana-3` only)
     * - `thinkingConfig.thinkingLevel`: `MINIMAL`/`MEDIUM`/`HIGH` (never `thinkingBudget`, omitted on `gemini-3-pro-image`)
     */
    internal fun buildGoogleGeminiRequest(
        baseUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        imageSize: String,
        thinkingLevel: String,
    ): WireRequest {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val url = if (cleanBase.contains(":generateContent")) {
            cleanBase
        } else {
            "$cleanBase/models/${model.trim()}:generateContent"
        }

        val normalizedSize = imageSize.trim().uppercase(Locale.US)
        if (normalizedSize.isNotEmpty()) {
            require(normalizedSize in setOf("1K", "2K", "4K", "8K")) {
                "Unsupported Google imageSize '$imageSize'. Expected 1K, 2K, 4K, or 8K."
            }
            if (normalizedSize == "8K" && !model.equals("gemini-nano-banana-3", ignoreCase = true)) {
                throw IllegalArgumentException("Only gemini-nano-banana-3 supports 8K imageSize.")
            }
        }

        val isPro = model.equals("gemini-3-pro-image", ignoreCase = true)
        val normalizedThinking = if (isPro) "" else thinkingLevel.trim().uppercase(Locale.US)
        if (normalizedThinking.isNotEmpty()) {
            require(normalizedThinking in setOf("MINIMAL", "MEDIUM", "HIGH")) {
                "Unsupported Google thinkingLevel '$thinkingLevel'. Expected MINIMAL, MEDIUM, or HIGH."
            }
        }

        val ar = aspectRatio.trim().lowercase(Locale.US)
        val instruction =
            "Create an image that visually fulfills the following request. " +
                "Return image output, not a prose explanation: "

        val body = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", instruction + prompt) })
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("IMAGE")) })
                    val hasAr = ar.isNotEmpty() && ar != "auto"
                    if (hasAr || normalizedSize.isNotEmpty()) {
                        put(
                            "imageConfig",
                            buildJsonObject {
                                if (hasAr) put("aspectRatio", ar)
                                if (normalizedSize.isNotEmpty()) put("imageSize", normalizedSize)
                            },
                        )
                    }
                    if (normalizedThinking.isNotEmpty()) {
                        put(
                            "thinkingConfig",
                            buildJsonObject {
                                put("thinkingLevel", normalizedThinking)
                            },
                        )
                    }
                },
            )
        }

        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["x-goog-api-key"] = apiKey
        headers["Accept"] = "application/json"
        return WireRequest(
            url = url,
            headers = headers,
            contentType = "application/json; charset=utf-8",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * OpenAI GPT Image 2 / 2.5 / 2.6 (`GptImage2Generator.cs`):
     * - `POST /v1/images/generations` with `Authorization: Bearer <key>`
     * - NEVER sends `input_fidelity` (rejected by `/generations`)
     * - Enforces `xhigh`/`max` quality only on `gpt-image-2.5*`/`gpt-image-2.6*`
     * - Enforces OpenAI size constraints (multiples of 16, max side < 3840, pixels in [655360, 8294400], aspect <= 3:1)
     */
    internal fun buildOpenAiRequest(
        endpointUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String,
    ): WireRequest {
        val m = model.trim()
        val rawQ = quality.trim().lowercase(Locale.US).ifEmpty { "high" }
        val supportsExtendedQuality = m.startsWith("gpt-image-2.5", ignoreCase = true) ||
            m.startsWith("gpt-image-2.6", ignoreCase = true)
        val effectiveQ = when (rawQ) {
            "xhigh", "max" -> if (supportsExtendedQuality) rawQ else "high"
            "low", "medium", "high" -> rawQ
            else -> "high"
        }
        val size = mapOpenAiSize(aspectRatio)

        val body = buildJsonObject {
            put("model", m)
            put("prompt", prompt)
            put("n", 1)
            put("size", size)
            put("quality", effectiveQ)
            put("moderation", "low")
        }
        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["Authorization"] = "Bearer $apiKey"
        headers["Accept"] = "application/json"
        return WireRequest(
            url = endpointUrl.trim(),
            headers = headers,
            contentType = "application/json; charset=utf-8",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    internal fun mapOpenAiSize(aspectRatio: String): String = when (aspectRatio.trim().lowercase(Locale.US)) {
        "auto", "" -> "auto"
        "1:1" -> "1024x1024"
        "2:3" -> "1024x1536"
        "3:2" -> "1536x1024"
        "3:4" -> "1152x1536"
        "4:3" -> "1536x1152"
        "9:16" -> "1152x2048"
        "16:9" -> "2048x1152"
        else -> {
            if (isValidOpenAiExplicitSize(aspectRatio)) aspectRatio else "1152x1536"
        }
    }

    internal fun isValidOpenAiExplicitSize(size: String): Boolean {
        val parts = size.trim().lowercase(Locale.US).split('x')
        if (parts.size != 2) return false
        val w = parts[0].toIntOrNull() ?: return false
        val h = parts[1].toIntOrNull() ?: return false
        if (w <= 0 || h <= 0 || w % 16 != 0 || h % 16 != 0) return false
        if (maxOf(w, h) >= 3840) return false
        val pixels = w.toLong() * h.toLong()
        if (pixels !in 655_360L..8_294_400L) return false
        return maxOf(w, h) <= 3 * minOf(w, h)
    }

    /**
     * xAI Grok API (`XAIGrokClient.cs`):
     * - `POST https://api.x.ai/v1/images/generations` with `Authorization: Bearer <key>`
     * - NEVER sends `size` or `style` (explicitly rejected by xAI)
     * - Sends `quality` (`low`/`medium`/`auto`) ONLY on `grok-imagine-image-2.0`
     * - Sends lowercase `resolution` (`1k`/`2k`) and `response_format = "b64_json"`
     */
    internal fun buildXaiGrokRequest(
        endpointUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String,
    ): WireRequest {
        val m = model.trim()
        val ar = aspectRatio.trim().lowercase(Locale.US)
        val isGrok2 = m.contains("2.0", ignoreCase = true)
        val xaiQuality = when (quality.trim().lowercase(Locale.US)) {
            "low" -> "low"
            "medium" -> "medium"
            else -> "auto"
        }
        val resolution = if (quality.trim().lowercase(Locale.US) == "low") "1k" else "2k"

        val body = buildJsonObject {
            put("model", m)
            put("prompt", prompt)
            put("n", 1)
            if (ar.isNotEmpty()) put("aspect_ratio", ar)
            if (isGrok2) put("quality", xaiQuality)
            put("resolution", resolution)
            put("response_format", "b64_json")
        }
        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["Authorization"] = "Bearer $apiKey"
        headers["Accept"] = "application/json"
        return WireRequest(
            url = endpointUrl.trim(),
            headers = headers,
            contentType = "application/json; charset=utf-8",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * Ideogram (`IdeogramClient.cs`):
     * - `Api-Key` auth header + `multipart/form-data`
     * - `ideogram-4-6` -> `/v2/image/generate/ideogram-4-6` (`prompt`, `size`, `quality`, `num_images`)
     * - `ideogram-4-5` -> `/v2/image/generate/ideogram-4-5` (`prompt`, validated `size`, `quality`, `num_images`)
     * - `ideogram-v3`  -> `/v1/ideogram-v3/generate` (`prompt`, `aspect_ratio` `WxH`, `rendering_speed`, `magic_prompt=OFF`, `style_type=AUTO`, `num_images`)
     */
    internal fun buildIdeogramRequest(
        baseUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String,
        boundary: String = "McPheeBoundary${UUID.randomUUID().toString().replace("-", "")}",
    ): WireRequest {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val m = model.trim().lowercase(Locale.US)
        val path = when (m) {
            "ideogram-4-5" -> "/v2/image/generate/ideogram-4-5"
            "ideogram-v3" -> "/v1/ideogram-v3/generate"
            else -> "/v2/image/generate/ideogram-4-6"
        }
        val url = if (cleanBase.contains("/v1/") || cleanBase.contains("/v2/")) {
            cleanBase
        } else {
            cleanBase + path
        }

        val fields = LinkedHashMap<String, String>()
        fields["prompt"] = prompt
        fields["num_images"] = "1"

        if (m == "ideogram-v3") {
            val arV3 = when (aspectRatio.trim().lowercase(Locale.US)) {
                "1:1" -> "1x1"
                "2:3" -> "2x3"
                "3:2" -> "3x2"
                "3:4" -> "3x4"
                "4:3" -> "4x3"
                "9:16" -> "9x16"
                "16:9" -> "16x9"
                else -> "3x4"
            }
            fields["aspect_ratio"] = arV3
            fields["rendering_speed"] = when (quality.trim().lowercase(Locale.US)) {
                "low" -> "TURBO"
                "high", "xhigh", "max" -> "QUALITY"
                else -> "DEFAULT"
            }
            // Keep magic_prompt OFF so Ideogram renders the user's exact McPhee-checked text.
            fields["magic_prompt"] = "OFF"
            fields["style_type"] = "AUTO"
        } else {
            val size = mapIdeogramV45Size(aspectRatio, allowAuto = (m != "ideogram-4-5"))
            if (m == "ideogram-4-5" && size !in IDEOGRAM_V45_TEXT_SIZES) {
                throw IllegalArgumentException("Unsupported Ideogram 4.5 text size '$size'.")
            }
            fields["size"] = size
            fields["quality"] = when (quality.trim().lowercase(Locale.US)) {
                "low" -> "low"
                "medium" -> "medium"
                else -> "high"
            }
        }

        val multipartBytes = encodeMultipartFormData(fields, boundary)
        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["Api-Key"] = apiKey
        headers["Accept"] = "application/json"
        return WireRequest(
            url = url,
            headers = headers,
            contentType = "multipart/form-data; boundary=$boundary",
            bodyBytes = multipartBytes,
        )
    }

    internal fun mapIdeogramV45Size(aspectRatio: String, allowAuto: Boolean): String =
        when (aspectRatio.trim().lowercase(Locale.US)) {
            "auto", "" -> if (allowAuto) "auto_2k" else "1728x2304"
            "1:1" -> "2048x2048"
            "2:3" -> "1664x2496"
            "3:2" -> "2496x1664"
            "3:4" -> "1728x2304"
            "4:3" -> "2304x1728"
            "9:16" -> "1440x2560"
            "16:9" -> "2560x1440"
            else -> if (allowAuto) "auto_2k" else "1728x2304"
        }

    internal fun encodeMultipartFormData(
        fields: Map<String, String>,
        boundary: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, value) in fields) {
            out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(Charsets.UTF_8))
            out.write(value.toByteArray(Charsets.UTF_8))
            out.write("\r\n".toByteArray(Charsets.UTF_8))
        }
        out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    /**
     * Recraft (`RecraftClient.cs`):
     * - `POST https://external.api.recraft.ai/v1/images/generations` with `Authorization: Bearer <key>`
     * - NEVER sends `style`/`substyle`/`artistic_level` on V4/V4.1 models
     */
    internal fun buildRecraftRequest(
        endpointUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
    ): WireRequest {
        val m = model.trim()
        val ar = aspectRatio.trim().lowercase(Locale.US)
        val size = when (ar) {
            "auto", "" -> null
            "1:1" -> "1024x1024"
            "3:4" -> "1024x1365"
            "4:3" -> "1365x1024"
            "2:3" -> "1024x1536"
            "3:2" -> "1536x1024"
            "9:16" -> "1024x1820"
            "16:9" -> "1820x1024"
            else -> ar
        }
        val isLegacyStyleModel = m.equals("recraftv2", ignoreCase = true) ||
            m.equals("recraftv3", ignoreCase = true)

        val body = buildJsonObject {
            put("prompt", prompt)
            put("model", m)
            put("response_format", "b64_json")
            if (!size.isNullOrEmpty()) {
                // V4/V4.1 accept "w:h" aspect ratios cleanly while V3 takes WxH
                put("size", if (!isLegacyStyleModel && ":" in ar && ar != "auto") ar else size)
            }
            if (isLegacyStyleModel) {
                put("style", "any")
            }
        }
        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["Authorization"] = "Bearer $apiKey"
        headers["Accept"] = "application/json"
        return WireRequest(
            url = endpointUrl.trim(),
            headers = headers,
            contentType = "application/json; charset=utf-8",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    /**
     * Black Forest Labs FLUX (`BFLClient.cs`, `Flux3Request.cs`, `Flux2Request.cs`):
     * - `POST https://api.bfl.ai/v1/{model}` with `x-key: <key>`
     * - `flux-3-image` / `flux-3-image-klein` enforce `additionalProperties: false`
     *   (send ONLY `prompt`, `aspect_ratio`, `resolution`, `safety_tolerance`)
     * - `flux-2-*` sends `prompt`, `width`, `height`, `safety_tolerance`, `output_format = "png"`
     */
    internal fun buildBflFluxRequest(
        baseUrl: String,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String,
    ): WireRequest {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val m = model.trim()
        val url = if (cleanBase.contains("/v1/")) cleanBase else "$cleanBase/v1/$m"
        val ar = aspectRatio.trim().lowercase(Locale.US)
        val isFlux3 = m.startsWith("flux-3", ignoreCase = true)

        val body = if (isFlux3) {
            val res = when (quality.trim().lowercase(Locale.US)) {
                "low" -> "1K"
                "xhigh", "max" -> "4K"
                else -> "2K"
            }
            buildJsonObject {
                put("prompt", prompt)
                if (ar.isNotEmpty() && ar != "auto") put("aspect_ratio", ar)
                put("resolution", res)
                put("safety_tolerance", 2)
            }
        } else {
            val (w, h) = mapBflFlux2Dims(ar)
            buildJsonObject {
                put("prompt", prompt)
                put("width", w)
                put("height", h)
                put("safety_tolerance", 2)
                put("output_format", "png")
            }
        }

        val headers = LinkedHashMap<String, String>()
        if (apiKey.isNotEmpty()) headers["x-key"] = apiKey
        headers["Accept"] = "application/json"
        return WireRequest(
            url = url,
            headers = headers,
            contentType = "application/json; charset=utf-8",
            bodyBytes = body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    internal fun mapBflFlux2Dims(aspectRatio: String): Pair<Int, Int> = when (aspectRatio) {
        "1:1" -> 1024 to 1024
        "2:3" -> 1024 to 1536
        "3:2" -> 1536 to 1024
        "4:3" -> 1408 to 1056
        "9:16" -> 1024 to 1792
        "16:9" -> 1792 to 1024
        else -> 1056 to 1408 // 3:4 default, multiples of 16
    }

    // -------------------------------------------------------------------------
    // Per-Provider Response Parsers (Fail-Closed, HTML-Proxy Safe)
    // -------------------------------------------------------------------------

    internal fun parseProviderResponse(
        provider: ImageProvider,
        model: String,
        httpStatus: Int,
        rawBody: String,
    ): ParsedProviderOutput {
        val trimmed = rawBody.trim()
        val parsedObj = if (trimmed.startsWith("{")) {
            runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        } else {
            null
        }

        if (httpStatus in 300..399) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_REDIRECT_BLOCKED",
                    userMessage = "${provider.displayName} returned redirect HTTP $httpStatus, blocked for API-key safety.",
                    httpStatus = httpStatus,
                    retryable = false,
                ),
            )
        }

        if (httpStatus !in 200..299) {
            return ParsedProviderOutput.Error(
                buildHttpError(provider, httpStatus, trimmed, parsedObj),
            )
        }

        if (parsedObj == null) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_NON_JSON_RESPONSE",
                    userMessage = "${provider.displayName} returned HTTP $httpStatus with non-JSON body.",
                    httpStatus = httpStatus,
                    retryable = false,
                ),
            )
        }

        return when (provider) {
            ImageProvider.GOOGLE_GEMINI -> parseGoogleGeminiResponse(model, parsedObj)
            ImageProvider.OPENAI_GPT_IMAGE -> parseOpenAiStyleResponse(provider, model, parsedObj)
            ImageProvider.XAI_GROK -> parseXaiResponse(model, parsedObj)
            ImageProvider.IDEOGRAM -> parseIdeogramResponse(model, parsedObj)
            ImageProvider.RECRAFT -> parseOpenAiStyleResponse(provider, model, parsedObj)
            ImageProvider.BFL_FLUX -> parseBflSubmitResponse(parsedObj)
        }
    }

    internal fun parseGoogleGeminiResponse(
        model: String,
        root: JsonObject,
    ): ParsedProviderOutput {
        val candidates = root["candidates"] as? JsonArray
        val texts = ArrayList<String>()
        if (candidates != null) {
            for (candEl in candidates) {
                val cand = candEl as? JsonObject ?: continue
                val content = cand["content"] as? JsonObject ?: continue
                val parts = content["parts"] as? JsonArray ?: continue
                for (partEl in parts) {
                    val part = partEl as? JsonObject ?: continue
                    // Critical MultiImageClient invariant: skip internal thinking parts!
                    val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
                    if (isThought) continue

                    val inlineData = (part["inlineData"] as? JsonObject)
                        ?: (part["inline_data"] as? JsonObject)
                    val b64 = inlineData?.get("data")?.primitiveStringOrNull()
                    if (!b64.isNullOrBlank()) {
                        val decoded = decodeBase64Safely(b64)
                            ?: return ParsedProviderOutput.Error(
                                ImageGenResult.Error(
                                    code = "IMG_INVALID_BASE64",
                                    userMessage = "Google $model returned malformed base64 image data.",
                                    retryable = true,
                                ),
                            )
                        return ParsedProviderOutput.InlineImage(decoded)
                    }
                    val txt = part["text"]?.primitiveStringOrNull()
                    if (!txt.isNullOrBlank()) texts.add(txt.trim())
                }
            }
        }

        if (texts.isNotEmpty()) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_TEXT_INSTEAD_OF_IMAGE",
                    userMessage = "Google $model returned text instead of an image: ${texts.joinToString(" ").take(220)}",
                    retryable = true,
                ),
            )
        }

        val blockReason = (root["promptFeedback"] as? JsonObject)
            ?.get("blockReason")?.primitiveStringOrNull()
        val finishReason = candidates
            ?.mapNotNull { (it as? JsonObject)?.get("finishReason")?.primitiveStringOrNull() }
            ?.firstOrNull { it.isNotEmpty() && it != "STOP" }
        if (!blockReason.isNullOrBlank() || !finishReason.isNullOrBlank()) {
            val reason = if (!blockReason.isNullOrBlank()) "blockReason=$blockReason" else "finishReason=$finishReason"
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_SAFETY_REFUSED",
                    userMessage = "Google $model refused this request ($reason). Adjust the outer prompt or text and retry.",
                    retryable = false,
                ),
            )
        }

        return ParsedProviderOutput.Error(
            ImageGenResult.Error(
                code = "IMG_EMPTY_OUTPUT",
                userMessage = "Google $model returned no image data.",
                retryable = true,
            ),
        )
    }

    internal fun parseOpenAiStyleResponse(
        provider: ImageProvider,
        model: String,
        root: JsonObject,
    ): ParsedProviderOutput {
        val data = root["data"] as? JsonArray
            ?: return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_MISSING_DATA",
                    userMessage = "${provider.displayName} ($model) response did not include a data array.",
                    retryable = true,
                ),
            )
        val first = data.firstOrNull() as? JsonObject
            ?: return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_EMPTY_OUTPUT",
                    userMessage = "${provider.displayName} ($model) returned 0 images.",
                    retryable = true,
                ),
            )
        val revised = first["revised_prompt"]?.primitiveStringOrNull()
        val b64 = first["b64_json"]?.primitiveStringOrNull()
        if (!b64.isNullOrBlank()) {
            val decoded = decodeBase64Safely(b64)
                ?: return ParsedProviderOutput.Error(
                    ImageGenResult.Error(
                        code = "IMG_INVALID_BASE64",
                        userMessage = "${provider.displayName} returned malformed base64 image data.",
                        retryable = true,
                    ),
                )
            return ParsedProviderOutput.InlineImage(decoded, revised)
        }
        val url = first["url"]?.primitiveStringOrNull()
        if (!url.isNullOrBlank()) {
            return ParsedProviderOutput.DownloadUrl(url, revised)
        }
        return ParsedProviderOutput.Error(
            ImageGenResult.Error(
                code = "IMG_EMPTY_OUTPUT",
                userMessage = "${provider.displayName} ($model) returned neither b64_json nor url.",
                retryable = true,
            ),
        )
    }

    internal fun parseXaiResponse(model: String, root: JsonObject): ParsedProviderOutput {
        val blockReason = root["block_reason"]?.primitiveStringOrNull()
        if (!blockReason.isNullOrBlank()) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_SAFETY_REFUSED",
                    userMessage = "xAI $model blocked this request ($blockReason).",
                    retryable = false,
                ),
            )
        }
        return parseOpenAiStyleResponse(ImageProvider.XAI_GROK, model, root)
    }

    internal fun parseIdeogramResponse(model: String, root: JsonObject): ParsedProviderOutput {
        val data = root["data"] as? JsonArray
            ?: return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_MISSING_DATA",
                    userMessage = "Ideogram ($model) response did not contain a data array.",
                    retryable = true,
                ),
            )
        val first = data.firstOrNull() as? JsonObject
            ?: return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_EMPTY_OUTPUT",
                    userMessage = "Ideogram ($model) returned 0 images.",
                    retryable = true,
                ),
            )
        val isSafe = (first["is_image_safe"] as? JsonPrimitive)?.booleanOrNull
        val url = first["url"]?.primitiveStringOrNull()
        if (isSafe == false || url.isNullOrBlank()) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_SAFETY_REFUSED",
                    userMessage = "Ideogram ($model) refused or withheld the generated image (safety check).",
                    retryable = false,
                ),
            )
        }
        val revised = first["prompt"]?.primitiveStringOrNull()
        return ParsedProviderOutput.DownloadUrl(url, revised)
    }

    internal fun parseBflSubmitResponse(root: JsonObject): ParsedProviderOutput {
        val id = root["id"]?.primitiveStringOrNull().orEmpty()
        val pollingUrl = root["polling_url"]?.primitiveStringOrNull().orEmpty()
        if (id.isBlank() || pollingUrl.isBlank()) {
            return ParsedProviderOutput.Error(
                ImageGenResult.Error(
                    code = "IMG_BFL_MISSING_POLL_URL",
                    userMessage = "BFL FLUX submit response did not contain id and polling_url.",
                    retryable = true,
                ),
            )
        }
        return ParsedProviderOutput.BflSubmitted(id = id, pollingUrl = pollingUrl)
    }

    internal fun parseBflPollResponse(httpStatus: Int, rawBody: String): BflPollOutcome {
        val trimmed = rawBody.trim()
        val obj = if (trimmed.startsWith("{")) {
            runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        } else {
            null
        }
        if (httpStatus !in 200..299) {
            return BflPollOutcome.Failed(buildHttpError(ImageProvider.BFL_FLUX, httpStatus, trimmed, obj))
        }
        if (obj == null) {
            return BflPollOutcome.Failed(
                ImageGenResult.Error(
                    code = "IMG_NON_JSON_RESPONSE",
                    userMessage = "BFL polling returned non-JSON body (HTTP $httpStatus).",
                    httpStatus = httpStatus,
                    retryable = false,
                ),
            )
        }
        val status = obj["status"]?.primitiveStringOrNull().orEmpty()
        return when {
            status.equals("Pending", ignoreCase = true) ||
                status.equals("Reasoning", ignoreCase = true) ||
                status.equals("Generating", ignoreCase = true) -> BflPollOutcome.InProgress
            status.equals("Ready", ignoreCase = true) -> {
                val result = obj["result"] as? JsonObject
                val sample = result?.get("sample")?.primitiveStringOrNull()
                if (sample.isNullOrBlank()) {
                    BflPollOutcome.Failed(
                        ImageGenResult.Error(
                            code = "IMG_EMPTY_OUTPUT",
                            userMessage = "BFL FLUX finished with Ready status but no result.sample URL.",
                            retryable = true,
                        ),
                    )
                } else {
                    BflPollOutcome.Ready(sample, result["prompt"]?.primitiveStringOrNull())
                }
            }
            else -> {
                val detail = status.ifBlank { "unknown status" }
                BflPollOutcome.Failed(
                    ImageGenResult.Error(
                        code = "IMG_BFL_STATUS",
                        userMessage = "BFL FLUX did not complete: $detail",
                        retryable = !detail.contains("Moderated", ignoreCase = true),
                    ),
                )
            }
        }
    }

    /** Ensures BFL's `polling_url` stays on HTTPS `*.bfl.ai` (or exact submit host) before sending `x-key`. */
    internal fun isTrustedBflPollingUrl(pollingUrl: String, submitUrl: String): Boolean {
        val pollUri = runCatching { URI(pollingUrl.trim()) }.getOrNull() ?: return false
        val submitUri = runCatching { URI(submitUrl.trim()) }.getOrNull() ?: return false
        val pollHost = pollUri.host?.lowercase(Locale.US).orEmpty()
        val submitHost = submitUri.host?.lowercase(Locale.US).orEmpty()
        val pollScheme = pollUri.scheme?.lowercase(Locale.US).orEmpty()
        if (pollHost.isEmpty()) return false
        if (pollHost == submitHost && pollScheme == submitUri.scheme?.lowercase(Locale.US)) return true
        return pollScheme == "https" && (pollHost == "api.bfl.ai" || pollHost.endsWith(".bfl.ai"))
    }

    // -------------------------------------------------------------------------
    // HTTP Transport Helpers
    // -------------------------------------------------------------------------

    private data class RawHttpTextResponse(
        val status: Int = 0,
        val bodyText: String = "",
        val transportError: ImageGenResult.Error? = null,
    )

    private data class RawDownloadResponse(
        val bytes: ByteArray? = null,
        val error: ImageGenResult.Error? = null,
    )

    private suspend fun executePost(req: WireRequest, timeoutMs: Int): RawHttpTextResponse? {
        var conn: HttpURLConnection? = null
        return try {
            coroutineContext.ensureActive()
            conn = (URL(req.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                doInput = true
                doOutput = true
                connectTimeout = minOf(timeoutMs, 20_000)
                readTimeout = timeoutMs
                setRequestProperty("Content-Type", req.contentType)
                for ((k, v) in req.headers) {
                    setRequestProperty(k, v)
                }
            }
            conn.outputStream.use { os ->
                os.write(req.bodyBytes)
                os.flush()
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bodyBytes = stream?.use { readBoundedBytes(it, MAX_JSON_RESPONSE_BYTES) } ?: ByteArray(0)
            RawHttpTextResponse(status = status, bodyText = String(bodyBytes, Charsets.UTF_8))
        } catch (err: SocketTimeoutException) {
            RawHttpTextResponse(
                transportError = ImageGenResult.Error(
                    code = "IMG_TIMEOUT",
                    userMessage = "Timed out waiting for image generation (${timeoutMs / 1000}s). Tap Retry or increase timeout in Settings.",
                    retryable = true,
                ),
            )
        } catch (err: UnknownHostException) {
            RawHttpTextResponse(
                transportError = ImageGenResult.Error(
                    code = "IMG_UNREACHABLE",
                    userMessage = "Could not resolve image endpoint host. Check phone network connection.",
                    retryable = true,
                ),
            )
        } catch (err: IOException) {
            RawHttpTextResponse(
                transportError = ImageGenResult.Error(
                    code = "IMG_NETWORK_ERROR",
                    userMessage = "Network error contacting image API (${err.javaClass.simpleName}).",
                    retryable = true,
                ),
            )
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun pollBflUntilReady(
        pollingUrl: String,
        submitOriginUrl: String,
        apiKey: String,
        timeoutMs: Int,
        startedAtMs: Long,
    ): BflPollOutcome {
        if (!isTrustedBflPollingUrl(pollingUrl, submitOriginUrl)) {
            return BflPollOutcome.Failed(
                ImageGenResult.Error(
                    code = "IMG_UNTRUSTED_POLL_URL",
                    userMessage = "Refused untrusted BFL polling_url host.",
                    retryable = false,
                ),
            )
        }
        val deadline = startedAtMs + timeoutMs.toLong()
        while (System.currentTimeMillis() < deadline) {
            coroutineContext.ensureActive()
            var conn: HttpURLConnection? = null
            val resp = try {
                conn = (URL(pollingUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("Accept", "application/json")
                    if (apiKey.isNotEmpty()) setRequestProperty("x-key", apiKey)
                }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { readBoundedBytes(it, 2 * 1024 * 1024) } ?: ByteArray(0)
                RawHttpTextResponse(status = status, bodyText = String(bytes, Charsets.UTF_8))
            } catch (err: IOException) {
                return BflPollOutcome.Failed(
                    ImageGenResult.Error(
                        code = "IMG_NETWORK_ERROR",
                        userMessage = "Network error polling BFL FLUX (${err.javaClass.simpleName}).",
                        retryable = true,
                    ),
                )
            } finally {
                conn?.disconnect()
            }
            when (val outcome = parseBflPollResponse(resp.status, resp.bodyText)) {
                BflPollOutcome.InProgress -> delay(BFL_POLL_INTERVAL_MS)
                else -> return outcome
            }
        }
        return BflPollOutcome.InProgress
    }

    /** Downloads a provider-returned image URL WITHOUT sending any provider API key. */
    private suspend fun downloadImageBytes(imageUrl: String, timeoutMs: Int): RawDownloadResponse {
        validateEndpointUrl(imageUrl)?.let { return RawDownloadResponse(error = it) }
        var conn: HttpURLConnection? = null
        return try {
            coroutineContext.ensureActive()
            conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                // Signed CDN URLs carry no API key headers; allow standard HTTPS redirects only
                // if staying on HTTPS (verify post-connect below).
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = minOf(timeoutMs, 90_000)
            }
            val status = conn.responseCode
            if (status in 300..399) {
                val loc = conn.getHeaderField("Location").orEmpty()
                if (loc.startsWith("https://", ignoreCase = true)) {
                    conn.disconnect()
                    return downloadImageBytesSingleHop(loc, timeoutMs)
                }
                return RawDownloadResponse(
                    error = ImageGenResult.Error(
                        code = "IMG_DOWNLOAD_REDIRECT_BLOCKED",
                        userMessage = "Blocked non-HTTPS redirect while downloading generated image.",
                        httpStatus = status,
                        retryable = false,
                    ),
                )
            }
            if (status !in 200..299) {
                return RawDownloadResponse(
                    error = ImageGenResult.Error(
                        code = "IMG_DOWNLOAD_HTTP_$status",
                        userMessage = "Generated image download failed with HTTP $status.",
                        httpStatus = status,
                        retryable = status >= 500,
                    ),
                )
            }
            val bytes = conn.inputStream.use { readBoundedBytes(it, MAX_IMAGE_DOWNLOAD_BYTES) }
            if (bytes.isEmpty()) {
                RawDownloadResponse(
                    error = ImageGenResult.Error(
                        code = "IMG_DOWNLOAD_EMPTY",
                        userMessage = "Downloaded image file was empty.",
                        retryable = true,
                    ),
                )
            } else {
                RawDownloadResponse(bytes = bytes)
            }
        } catch (err: IOException) {
            RawDownloadResponse(
                error = ImageGenResult.Error(
                    code = "IMG_DOWNLOAD_ERROR",
                    userMessage = "Failed to download generated image (${err.javaClass.simpleName}).",
                    retryable = true,
                ),
            )
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun downloadImageBytesSingleHop(httpsUrl: String, timeoutMs: Int): RawDownloadResponse {
        var conn: HttpURLConnection? = null
        return try {
            coroutineContext.ensureActive()
            conn = (URL(httpsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = minOf(timeoutMs, 90_000)
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                return RawDownloadResponse(
                    error = ImageGenResult.Error(
                        code = "IMG_DOWNLOAD_HTTP_$status",
                        userMessage = "Generated image download failed with HTTP $status.",
                        httpStatus = status,
                        retryable = status >= 500,
                    ),
                )
            }
            val bytes = conn.inputStream.use { readBoundedBytes(it, MAX_IMAGE_DOWNLOAD_BYTES) }
            if (bytes.isEmpty()) {
                RawDownloadResponse(
                    error = ImageGenResult.Error(
                        code = "IMG_DOWNLOAD_EMPTY",
                        userMessage = "Downloaded image file was empty.",
                        retryable = true,
                    ),
                )
            } else {
                RawDownloadResponse(bytes = bytes)
            }
        } catch (err: IOException) {
            RawDownloadResponse(
                error = ImageGenResult.Error(
                    code = "IMG_DOWNLOAD_ERROR",
                    userMessage = "Failed to download generated image (${err.javaClass.simpleName}).",
                    retryable = true,
                ),
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("Response exceeded $maxBytes byte ceiling")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun buildHttpError(
        provider: ImageProvider,
        httpStatus: Int,
        trimmedBody: String,
        parsedObj: JsonObject?,
    ): ImageGenResult.Error {
        val apiMsg = extractErrorMessage(parsedObj)
        val detail = when {
            !apiMsg.isNullOrBlank() -> apiMsg.take(220)
            trimmedBody.startsWith("<") -> "Non-JSON HTML error page from server/proxy"
            trimmedBody.isNotEmpty() -> trimmedBody.take(180)
            else -> "Empty error body"
        }
        val hint = when (httpStatus) {
            401, 403 -> "Check ${provider.displayName} API key in Settings."
            404 -> "Check endpoint URL and model slug."
            413 -> "Prompt is too large for this endpoint."
            429 -> "Rate limit or quota reached; wait and retry."
            else -> ""
        }
        val message = buildString {
            append("${provider.displayName} HTTP $httpStatus: $detail")
            if (hint.isNotEmpty()) append(" ($hint)")
        }
        return ImageGenResult.Error(
            code = "IMG_HTTP_$httpStatus",
            userMessage = message,
            httpStatus = httpStatus,
            retryable = httpStatus !in setOf(400, 401, 403, 404, 413),
        )
    }

    private fun extractErrorMessage(obj: JsonObject?): String? {
        if (obj == null) return null
        val errEl = obj["error"]
        if (errEl is JsonObject) {
            val msg = errEl["message"]?.primitiveStringOrNull()
            if (!msg.isNullOrBlank()) return msg
        }
        if (errEl is JsonPrimitive && !errEl.contentOrNull.isNullOrBlank()) {
            return errEl.contentOrNull
        }
        return obj["message"]?.primitiveStringOrNull()
            ?: obj["detail"]?.primitiveStringOrNull()
    }

    private fun JsonElement?.primitiveStringOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull

    private fun decodeBase64Safely(raw: String): ByteArray? {
        val cleaned = raw.trim()
            .substringAfter("base64,", raw.trim())
            .replace("\n", "")
            .replace("\r", "")
        if (cleaned.isEmpty()) return null
        // java.util.Base64 is built into Android API 26+ (minSdk = 28) and standard JVM tests.
        return runCatching {
            java.util.Base64.getDecoder().decode(cleaned)
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
}
