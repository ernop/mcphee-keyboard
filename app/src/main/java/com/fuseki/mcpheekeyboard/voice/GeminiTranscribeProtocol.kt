package com.fuseki.mcpheekeyboard.voice

import com.fuseki.mcpheekeyboard.llm.VoiceTranscribeConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

/** Events parsed from one JSON frame sent by Gemini Transcribe Live (`BidiGenerateContent`). */
internal sealed interface GeminiServerEvent {
    data object SetupComplete : GeminiServerEvent
    data object ActivityStart : GeminiServerEvent
    data object ActivityEnd : GeminiServerEvent
    data class InterimTranscript(val text: String) : GeminiServerEvent
    data class FinalTranscript(val text: String) : GeminiServerEvent
    data object TurnComplete : GeminiServerEvent
    data class GoAway(val timeLeft: String?) : GeminiServerEvent
    data class ProtocolError(val code: Int?, val status: String?, val message: String?) : GeminiServerEvent
}

/**
 * Pure-Kotlin wire protocol for Google Gemini Transcribe Live (`models/gemini-transcribe-live-1`)
 * over the `BidiGenerateContent` WebSocket API.
 *
 * Authentication uses the `x-goog-api-key` HTTP upgrade header (never URL query parameters).
 */
internal object GeminiTranscribeProtocol {

    const val ENGINE_NAME = "gemini_transcribe_live"
    const val WEBSOCKET_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val API_KEY_HEADER = "x-goog-api-key"

    /** External contract audio format for Gemini Live PCM input: 16 kHz, 16-bit signed LE, mono. */
    const val SAMPLE_RATE_HZ = 16_000
    const val BYTES_PER_SAMPLE = 2
    const val CHUNK_DURATION_MS = 100
    const val CHUNK_BYTES = SAMPLE_RATE_HZ * BYTES_PER_SAMPLE * CHUNK_DURATION_MS / 1000
    const val AUDIO_MIME_TYPE = "audio/pcm;rate=16000"

    /** External API contract cap on `inputAudioTranscription.customVocabulary` for `gemini-transcribe-live-1`. */
    const val MAX_CUSTOM_VOCABULARY = 1_000

    const val AUDIO_STREAM_END_JSON = """{"realtimeInput":{"audioStreamEnd":true}}"""

    private val json = Json { ignoreUnknownKeys = true }

    /** Ensures the model identifier carries the `models/` resource prefix expected by Gemini Live. */
    fun normalizeModel(rawModel: String): String {
        val trimmed = rawModel.trim().trimStart('/')
        val base = trimmed.ifEmpty { VoiceTranscribeConfig.DEFAULT_MODEL }
        return if (base.startsWith("models/")) base else "models/$base"
    }

    /**
     * Cleans, deduplicates (case-insensitively, preserving priority order), and applies the external
     * [MAX_CUSTOM_VOCABULARY] contract limit.
     */
    fun sanitizeVocabulary(words: List<String>): List<String> {
        val maxCount = MAX_CUSTOM_VOCABULARY
        if (words.isEmpty() || maxCount <= 0) return emptyList()
        val seen = HashSet<String>(minOf(words.size, maxCount))
        val out = ArrayList<String>(minOf(words.size, maxCount))
        for (raw in words) {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) continue
            if (seen.add(cleaned.lowercase(Locale.US))) {
                out.add(cleaned)
                if (out.size >= maxCount) break
            }
        }
        return out
    }

    fun validHeader(value: String): Boolean = value.isNotEmpty() && value.all { it.code in 33..126 }

    /** Builds the opening `setup` frame sent right after the WebSocket connects. */
    fun buildSetupJson(
        model: String,
        languageCodes: List<String> = VoiceTranscribeConfig.DEFAULT_LANGUAGE_CODES,
        customVocabulary: List<String> = emptyList(),
    ): String {
        val normalizedModel = normalizeModel(model)
        val cleanLanguages = languageCodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanVocab = sanitizeVocabulary(customVocabulary)

        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", normalizedModel)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") {
                        add(JsonPrimitive("TEXT"))
                    }
                }
                putJsonObject("inputAudioTranscription") {
                    put("mode", "VERBATIM")
                    if (cleanLanguages.isNotEmpty()) {
                        putJsonArray("languageCodes") {
                            for (lang in cleanLanguages) add(JsonPrimitive(lang))
                        }
                    }
                    if (cleanVocab.isNotEmpty()) {
                        putJsonArray("customVocabulary") {
                            for (term in cleanVocab) add(JsonPrimitive(term))
                        }
                    }
                }
            }
        }
        return payload.toString()
    }

    /** Builds one `realtimeInput.audio` frame carrying Base64-encoded 16 kHz mono PCM16 bytes. */
    fun buildAudioChunkJson(base64Pcm: String): String =
        """{"realtimeInput":{"audio":{"mimeType":"$AUDIO_MIME_TYPE","data":"$base64Pcm"}}}"""

    /**
     * Parses one server JSON frame (arriving as either a text or UTF-8 binary WebSocket message)
     * into ordered domain events. A malformed frame ends the pass without quoting the payload.
     */
    fun parseServerEvents(rawJson: String): List<GeminiServerEvent> {
        val malformed = listOf(GeminiServerEvent.ProtocolError(null, "MALFORMED_FRAME", null))
        val parsed = runCatching { json.parseToJsonElement(rawJson) }
        val root = parsed.getOrNull() as? JsonObject ?: return malformed
        fun JsonObject.badObject(vararg fields: String) = fields.any { it in this && this[it] !is JsonObject }
        if (root.badObject("error", "setupComplete", "voiceActivity", "serverContent", "goAway")) return malformed
        val content = root["serverContent"] as? JsonObject
        if (content != null) {
            for (name in listOf("inputTranscription", "interimInputTranscription")) {
                if (content.badObject(name)) return malformed
                val segment = content[name] as? JsonObject ?: continue
                if ("text" in segment && (segment["text"] as? JsonPrimitive)?.isString != true) return malformed
            }
            for (name in listOf("generationComplete", "turnComplete")) {
                if (name in content && (content[name] as? JsonPrimitive)?.booleanOrNull == null) return malformed
            }
        }
        val events = ArrayList<GeminiServerEvent>(3)
        (root["error"] as? JsonObject)?.let { err ->
            events.add(
                GeminiServerEvent.ProtocolError(
                    code = (err["code"] as? JsonPrimitive)?.intOrNull,
                    status = (err["status"] as? JsonPrimitive)?.contentOrNull,
                    message = (err["message"] as? JsonPrimitive)?.contentOrNull,
                ),
            )
        }

        if ("setupComplete" in root) {
            events.add(GeminiServerEvent.SetupComplete)
        }

        val voiceActivityType = (root["voiceActivity"] as? JsonObject)
            ?.get("type")?.let { it as? JsonPrimitive }?.contentOrNull
        if (voiceActivityType == "ACTIVITY_START") {
            events.add(GeminiServerEvent.ActivityStart)
        }

        content?.let {
            val interim = (content["interimInputTranscription"] as? JsonObject)
                ?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull?.trim().orEmpty()
            if (interim.isNotEmpty()) {
                events.add(GeminiServerEvent.InterimTranscript(interim))
            }

            val finalText = (content["inputTranscription"] as? JsonObject)
                ?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull?.trim().orEmpty()
            if (finalText.isNotEmpty()) {
                events.add(GeminiServerEvent.FinalTranscript(finalText))
            }

            val genComplete = (content["generationComplete"] as? JsonPrimitive)?.booleanOrNull == true
            val turnComplete = (content["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true
            if (genComplete || turnComplete) {
                events.add(GeminiServerEvent.TurnComplete)
            }
        }

        if (voiceActivityType == "ACTIVITY_END") {
            events.add(GeminiServerEvent.ActivityEnd)
        }

        (root["goAway"] as? JsonObject)?.let { goAway ->
            events.add(GeminiServerEvent.GoAway((goAway["timeLeft"] as? JsonPrimitive)?.contentOrNull))
        }

        return events
    }

    fun mapHttpFailure(httpCode: Int): Pair<VoiceError, String> = when (httpCode) {
        401, 403 -> VoiceError.AUTH_FAILED to "Gemini API key rejected (HTTP $httpCode)"
        429 -> VoiceError.RATE_LIMITED to "Voice service rate limited (HTTP 429)"
        400, 404 -> VoiceError.SERVER to "Voice model or request rejected (HTTP $httpCode)"
        in 500..599 -> VoiceError.SERVER to "Voice service error (HTTP $httpCode)"
        else -> VoiceError.NETWORK to "Voice connection failed (HTTP $httpCode)"
    }

    fun mapCloseCode(closeCode: Int, reason: String?): Pair<VoiceError, String> {
        val lower = reason.orEmpty().lowercase(Locale.US)
        return when {
            "api key" in lower || "unauthenticated" in lower || "permission" in lower || "unauthorized" in lower ->
                VoiceError.AUTH_FAILED to "Gemini API key rejected"
            "quota" in lower || "rate" in lower || "resource_exhausted" in lower ->
                VoiceError.RATE_LIMITED to "Voice service rate limited"
            closeCode == 1007 || closeCode == 1008 ->
                VoiceError.SERVER to "Voice model or request rejected ($closeCode)"
            closeCode in 1011..1014 ->
                VoiceError.SERVER to "Voice service error ($closeCode)"
            else ->
                VoiceError.NETWORK to "Voice connection closed ($closeCode)"
        }
    }

    fun mapProtocolError(err: GeminiServerEvent.ProtocolError): Pair<VoiceError, String> {
        val status = err.status.orEmpty().uppercase(Locale.US)
        val msgLower = err.message.orEmpty().lowercase(Locale.US)
        return when {
            status == "UNAUTHENTICATED" || status == "PERMISSION_DENIED" || err.code == 401 || err.code == 403 || "api key" in msgLower ->
                VoiceError.AUTH_FAILED to "Gemini API key rejected"
            status == "RESOURCE_EXHAUSTED" || err.code == 429 ->
                VoiceError.RATE_LIMITED to "Voice service rate limited"
            status == "INVALID_ARGUMENT" || status == "NOT_FOUND" || err.code == 400 || err.code == 404 ->
                VoiceError.SERVER to "Voice model or request rejected"
            else ->
                VoiceError.SERVER to "Voice transcription service error"
        }
    }

    fun mapTransportException(err: Throwable): Pair<VoiceError, String> = when (err) {
        is SocketTimeoutException -> VoiceError.NETWORK_TIMEOUT to VoiceError.NETWORK_TIMEOUT.userMessage
        is IOException -> VoiceError.NETWORK to VoiceError.NETWORK.userMessage
        else -> VoiceError.NETWORK to VoiceError.NETWORK.userMessage
    }
}
