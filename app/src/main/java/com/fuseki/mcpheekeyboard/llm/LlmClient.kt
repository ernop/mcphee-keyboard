package com.fuseki.mcpheekeyboard.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import kotlin.coroutines.coroutineContext

sealed class LlmResult {
    data class Success(
        val outputText: String,
        val latencyMs: Long,
        val model: String,
    ) : LlmResult()

    data class Error(
        val code: String,
        val userMessage: String,
        val httpStatus: Int? = null,
        val retryable: Boolean = true,
    ) : LlmResult()
}

/**
 * Pure-Kotlin OpenAI-compatible `/v1/chat/completions` client supporting local LAN Ollama / llamafile
 * and explicit HTTPS cloud endpoints (Gemini OpenAI-compat, OpenAI, OpenRouter, custom agents).
 *
 * Security & observability guarantees:
 * - Zero silent fallbacks: unconfigured or invalid endpoints fail loudly with structured error codes.
 * - Cleartext `http://` is permitted ONLY for loopback / RFC1918 LAN / `.local` hosts.
 * - Raw HTTP response text is read before JSON decoding so proxy HTML pages (400/413/502/504)
 *   produce clear structured errors instead of raw JSON parse crashes.
 * - Never logs user prose, prompts, outputs, or API keys.
 */
object LlmClient {

    private val json = Json { ignoreUnknownKeys = true }

    fun validateEndpointUrl(rawUrl: String): LlmResult.Error? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return LlmResult.Error(
                code = "LLM_NOT_CONFIGURED",
                userMessage = "AI endpoint is not configured. Open AI Settings to set a local Ollama or HTTPS endpoint.",
                retryable = false,
            )
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return LlmResult.Error(
                code = "LLM_INVALID_URL",
                userMessage = "Invalid AI endpoint URL. Check the URL in AI Settings.",
                retryable = false,
            )
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        if (host.isEmpty() || (scheme != "https" && scheme != "http")) {
            return LlmResult.Error(
                code = "LLM_INVALID_URL",
                userMessage = "AI endpoint must be a valid https:// (or local LAN http://) URL.",
                retryable = false,
            )
        }
        if (scheme == "http" && !isPrivateLanHost(host)) {
            return LlmResult.Error(
                code = "LLM_INSECURE_HTTP",
                userMessage = "Plain http:// is only allowed for local LAN / localhost servers. Use https:// for $host.",
                retryable = false,
            )
        }
        return null
    }

    /**
     * Fails closed when a non-empty API key is bound to a different server origin than [LlmConfig.endpointUrl],
     * preventing credentials from leaking across manual URL changes or stale config copies.
     */
    fun validateCredentials(config: LlmConfig): LlmResult.Error? {
        // A header would refuse such a key with an exception that quotes it.
        if (config.effectiveApiKeyForCurrentOrigin().any { it.isISOControl() }) {
            return LlmResult.Error(
                code = "LLM_KEY_UNUSABLE",
                userMessage = "The API key in AI Settings contains a line break or another control character. Nothing was sent.",
                retryable = false,
            )
        }
        val key = config.apiKey.trim()
        if (key.isEmpty()) return null
        val boundOrigin = config.apiKeyOrigin.trim()
        if (boundOrigin.isEmpty()) return null
        if (LlmConfig.hasCredentialOriginMismatch(config.endpointUrl, key, boundOrigin)) {
            return LlmResult.Error(
                code = "LLM_KEY_ORIGIN_MISMATCH",
                userMessage = "Saved API key belongs to a different server. Re-enter or clear your API key in AI Settings.",
                retryable = false,
            )
        }
        return null
    }

    internal fun authorizationHeaderFor(config: LlmConfig): String? {
        if (validateCredentials(config) != null) return null
        val key = config.effectiveApiKeyForCurrentOrigin()
        return if (key.isNotEmpty()) "Bearer $key" else null
    }

    internal fun isPrivateLanHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.US).trim('[', ']')
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2") return true
        if (host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".lan")) return true
        val octets = host.split('.')
        if (octets.size == 4) {
            val a = octets[0].toIntOrNull() ?: return false
            val b = octets[1].toIntOrNull() ?: return false
            val c = octets[2].toIntOrNull() ?: return false
            val d = octets[3].toIntOrNull() ?: return false
            if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
            if (a == 10 || a == 127) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
            if (a == 100 && b in 64..127) return true // Tailscale / CGNAT private mesh
        }
        return false
    }

    internal fun buildRequestPayload(
        model: String,
        renderedPrompt: String,
        wireFormat: LlmWireFormat = LlmWireFormat.OPENAI_CHAT,
    ): String {
        val obj = when (wireFormat) {
            LlmWireFormat.OPENAI_CHAT -> buildJsonObject {
                put("model", model.trim())
                put("temperature", 0.3)
                put(
                    "messages",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put("content", renderedPrompt)
                            },
                        )
                    },
                )
            }
            LlmWireFormat.OLLAMA_CHAT -> buildJsonObject {
                put("model", model.trim())
                put("stream", false)
                put(
                    "messages",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put("content", renderedPrompt)
                            },
                        )
                    },
                )
            }
            LlmWireFormat.OLLAMA_GENERATE -> buildJsonObject {
                put("model", model.trim())
                put("stream", false)
                put("prompt", renderedPrompt)
            }
        }
        return obj.toString()
    }

    /**
     * Parses raw HTTP status + body safely before JSON decoding so non-JSON proxy pages (e.g. nginx
     * HTML 400/413/502) never crash with a raw serializer exception.
     */
    fun parseChatCompletionResponse(
        httpStatus: Int,
        rawBody: String,
        requestedModel: String,
        latencyMs: Long,
        wireFormat: LlmWireFormat = LlmWireFormat.OPENAI_CHAT,
    ): LlmResult {
        val trimmed = rawBody.trim()
        val parsedObj = if (trimmed.startsWith("{")) {
            runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
        } else {
            null
        }

        if (httpStatus in 300..399) {
            return LlmResult.Error(
                code = "LLM_REDIRECT_BLOCKED",
                userMessage = "AI endpoint returned redirect HTTP $httpStatus, which is blocked for security. Enter the final endpoint URL directly.",
                httpStatus = httpStatus,
                retryable = false,
            )
        }

        if (httpStatus !in 200..299) {
            val apiMsg = extractErrorMessage(parsedObj)
            val detail = when {
                !apiMsg.isNullOrBlank() -> apiMsg.take(180)
                trimmed.startsWith("<") -> "Non-JSON HTML error page from server/proxy"
                trimmed.isNotEmpty() -> "Non-JSON error response (${trimmed.length} chars)"
                else -> "Empty error body"
            }
            val hint = when (httpStatus) {
                401, 403 -> "Check API key in AI Settings."
                404 -> "Check endpoint URL and model name."
                413 -> "Selection/text is too large for this endpoint."
                429 -> "Rate limit reached; wait and retry."
                else -> ""
            }
            val msg = buildString {
                append("HTTP $httpStatus: $detail")
                if (hint.isNotEmpty()) append(" ($hint)")
            }
            return LlmResult.Error(
                code = "LLM_HTTP_$httpStatus",
                userMessage = msg,
                httpStatus = httpStatus,
                retryable = httpStatus !in setOf(400, 401, 403, 404, 413),
            )
        }

        if (parsedObj == null) {
            return LlmResult.Error(
                code = "LLM_NON_JSON_RESPONSE",
                userMessage = "Server returned HTTP $httpStatus with non-JSON response. Verify the /v1/chat/completions endpoint URL.",
                httpStatus = httpStatus,
                retryable = false,
            )
        }

        val text = extractAssistantContent(parsedObj, wireFormat)?.trim()
        if (text.isNullOrEmpty()) {
            return LlmResult.Error(
                code = "LLM_EMPTY_OUTPUT",
                userMessage = "Model returned an empty response. Tap Retry or try another action.",
                httpStatus = httpStatus,
                retryable = true,
            )
        }
        val responseModel = parsedObj["model"].primitiveStringOrNull()?.takeIf { it.isNotBlank() }
            ?: requestedModel
        return LlmResult.Success(
            outputText = text,
            latencyMs = latencyMs,
            model = responseModel,
        )
    }

    private fun JsonElement?.primitiveStringOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull

    private fun extractErrorMessage(obj: JsonObject?): String? {
        if (obj == null) return null
        val errElem = obj["error"]
        if (errElem is JsonObject) {
            errElem["message"].primitiveStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            errElem["type"].primitiveStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        } else if (errElem is JsonPrimitive) {
            errElem.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        }
        obj["message"].primitiveStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        obj["detail"].primitiveStringOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun extractAssistantContent(obj: JsonObject, wireFormat: LlmWireFormat): String? = when (wireFormat) {
        LlmWireFormat.OPENAI_CHAT -> {
            val choices = obj["choices"] as? JsonArray
            val firstChoice = choices?.firstOrNull() as? JsonObject
            val message = firstChoice?.get("message") as? JsonObject
            val contentElem = message?.get("content")
            when (contentElem) {
                is JsonPrimitive -> contentElem.contentOrNull
                is JsonArray -> contentElem.mapNotNull { part ->
                    (part as? JsonObject)?.get("text").primitiveStringOrNull()
                }.joinToString("").takeIf { it.isNotBlank() }
                else -> null
            }
        }
        LlmWireFormat.OLLAMA_CHAT -> {
            val directMsg = obj["message"] as? JsonObject
            directMsg?.get("content").primitiveStringOrNull()
        }
        LlmWireFormat.OLLAMA_GENERATE -> obj["response"].primitiveStringOrNull()
    }

    suspend fun runAction(
        config: LlmConfig,
        action: LlmAction,
        inputText: String,
    ): LlmResult {
        validateEndpointUrl(config.endpointUrl)?.let { return it }
        validateCredentials(config)?.let { return it }
        val model = config.model.trim()
        if (model.isEmpty()) {
            return LlmResult.Error(
                code = "LLM_MISSING_MODEL",
                userMessage = "Model name is empty. Set a model in AI Settings.",
                retryable = false,
            )
        }
        if (inputText.isBlank()) {
            return LlmResult.Error(
                code = "LLM_EMPTY_INPUT",
                userMessage = "Type or select text first before running ${action.label}.",
                retryable = false,
            )
        }
        val renderedPrompt = LlmConfig.renderPrompt(action.promptTemplate, inputText)
        return executePrompt(config, model, renderedPrompt)
    }

    suspend fun runRawPrompt(
        config: LlmConfig,
        prompt: String,
    ): LlmResult {
        validateEndpointUrl(config.endpointUrl)?.let { return it }
        validateCredentials(config)?.let { return it }
        val model = config.model.trim()
        if (model.isEmpty()) {
            return LlmResult.Error(
                code = "LLM_MISSING_MODEL",
                userMessage = "Model name is empty. Set a model in AI Settings.",
                retryable = false,
            )
        }
        if (prompt.isBlank()) {
            return LlmResult.Error(
                code = "LLM_EMPTY_INPUT",
                userMessage = "Prompt is empty.",
                retryable = false,
            )
        }
        return executePrompt(config, model, prompt)
    }

    suspend fun testConnection(config: LlmConfig): LlmResult {
        validateEndpointUrl(config.endpointUrl)?.let { return it }
        validateCredentials(config)?.let { return it }
        val model = config.model.trim()
        if (model.isEmpty()) {
            return LlmResult.Error(
                code = "LLM_MISSING_MODEL",
                userMessage = "Model name is empty.",
                retryable = false,
            )
        }
        return executePrompt(config, model, "Reply with the single word: OK")
    }

    private suspend fun executePrompt(
        config: LlmConfig,
        model: String,
        renderedPrompt: String,
    ): LlmResult = withContext(Dispatchers.IO) {
        validateCredentials(config)?.let { return@withContext it }
        val payload = buildRequestPayload(model, renderedPrompt, config.wireFormat).toByteArray(Charsets.UTF_8)
        val conn = (URL(config.endpointUrl.trim()).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            // No time limit: a model may need minutes. Its answer, a lost connection or Cancel ends the request.
            connectTimeout = 0
            readTimeout = 0
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            authorizationHeaderFor(config)?.let { auth ->
                setRequestProperty("Authorization", auth)
            }
        }
        val answer = async {
            try {
                exchange(conn, payload, model, config.wireFormat)
            } finally {
                conn.disconnect()
            }
        }
        try {
            answer.await()
        } finally {
            // Only closing the connection ends a read that waits for the model, so Cancel does it from here.
            conn.disconnect()
        }
    }

    /** Sends [payload] and waits for the answer. Returns every failure as a result, never as an exception. */
    private suspend fun exchange(
        conn: HttpURLConnection,
        payload: ByteArray,
        model: String,
        wireFormat: LlmWireFormat,
    ): LlmResult {
        val server = conn.url.run { if (port < 0) host else "$host:$port" }
        val startNs = System.nanoTime()
        try {
            conn.connect()
        } catch (e: UnknownHostException) {
            return LlmResult.Error("LLM_DNS_ERROR", "No address found for $server. Nothing was sent.")
        } catch (e: IOException) {
            return LlmResult.Error(
                "LLM_NETWORK_ERROR",
                "No connection to $server (${e.javaClass.simpleName}). Nothing was sent.",
            )
        }
        // Cancelled while connecting: nothing is sent.
        coroutineContext.ensureActive()
        return try {
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            // Never read inputStream on non-2xx responses: bodyless 4xx/5xx throws IOException on HttpURLConnection.
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val rawBody = stream?.use { it.readBytes() }?.toString(Charsets.UTF_8).orEmpty()
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            parseChatCompletionResponse(status, rawBody, model, latencyMs, wireFormat)
        } catch (e: IOException) {
            val seconds = "%.1f".format(Locale.US, (System.nanoTime() - startNs) / 1e9)
            LlmResult.Error(
                "LLM_CONNECTION_LOST",
                "The connection to $server ended after $seconds s, before the answer was complete " +
                    "(${e.javaClass.simpleName}). Nothing was changed.",
            )
        }
    }
}
