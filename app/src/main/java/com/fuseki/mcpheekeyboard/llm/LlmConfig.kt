package com.fuseki.mcpheekeyboard.llm

import android.content.Context
import android.util.Log
import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class LlmAction(
    val id: String,
    val label: String,
    val promptTemplate: String,
    val defaultMode: String = MODE_REPLACE,
) {
    val isInsertDefault: Boolean get() = defaultMode.equals(MODE_INSERT, ignoreCase = true)

    companion object {
        const val MODE_REPLACE = "replace"
        const val MODE_INSERT = "insert"
    }
}

@Serializable
enum class LlmWireFormat {
    OPENAI_CHAT,
    OLLAMA_CHAT,
    OLLAMA_GENERATE,
}

@Serializable
data class VoiceTranscribeConfig(
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val languageCodes: List<String> = DEFAULT_LANGUAGE_CODES,
) {
    fun effectiveModel(): String = model.trim().ifEmpty { DEFAULT_MODEL }

    fun effectiveLanguageCodes(): List<String> =
        languageCodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    companion object {
        const val DEFAULT_MODEL = "gemini-transcribe-live-1"
        val DEFAULT_LANGUAGE_CODES: List<String> = listOf("en-US")
    }
}

enum class VoiceApiKeySource {
    NONE,
    VOICE,
    AI_GEMINI,
    IMAGE_GEMINI,
}

@Serializable
data class LlmConfig(
    val endpointUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
    val apiKeyOrigin: String = "",
    val apiKeysByOrigin: Map<String, String> = emptyMap(),
    val wireFormat: LlmWireFormat = LlmWireFormat.OPENAI_CHAT,
    val actions: List<LlmAction>? = null,
    val imageGen: ImageGenConfig? = null,
    val voiceTranscribe: VoiceTranscribeConfig? = null,
    /** Says what is wrong when the stored settings could not be read. This config is then empty. */
    @Transient val unreadable: String? = null,
) {
    fun effectiveImageGen(): ImageGenConfig = imageGen ?: ImageGenConfig()
    fun effectiveVoiceTranscribe(): VoiceTranscribeConfig = voiceTranscribe ?: VoiceTranscribeConfig()

    /**
     * Resolves the Gemini API key for voice dictation and its source: dedicated `voiceTranscribe.apiKey`
     * first, else a Gemini API key already saved for AI writing or Gemini image generation.
     */
    fun effectiveVoiceApiKeyWithSource(): Pair<String, VoiceApiKeySource> {
        val dedicated = voiceTranscribe?.apiKey?.trim().orEmpty()
        if (dedicated.isNotEmpty()) return dedicated to VoiceApiKeySource.VOICE

        val geminiOrigin = checkNotNull(originOf(PRESET_GEMINI_URL))
        val aiByOrigin = apiKeysByOrigin[geminiOrigin]?.trim().orEmpty()
        if (aiByOrigin.isNotEmpty()) return aiByOrigin to VoiceApiKeySource.AI_GEMINI
        if (originOf(endpointUrl) == geminiOrigin) {
            val aiCurrent = effectiveApiKeyForCurrentOrigin()
            if (aiCurrent.isNotEmpty()) return aiCurrent to VoiceApiKeySource.AI_GEMINI
        }

        val image = effectiveImageGen()
        val provider = ImageProvider.GOOGLE_GEMINI
        if (originOf(image.effectiveEndpoint(provider)) == geminiOrigin) {
            val key = image.effectiveApiKey(provider).trim()
            if (key.isNotEmpty()) return key to VoiceApiKeySource.IMAGE_GEMINI
        }

        return "" to VoiceApiKeySource.NONE
    }

    fun effectiveVoiceApiKey(): String = effectiveVoiceApiKeyWithSource().first

    val isConfigured: Boolean
        get() = endpointUrl.trim().isNotEmpty() && model.trim().isNotEmpty()

    fun effectiveActions(): List<LlmAction> =
        actions.orEmpty().filter { it.label.isNotBlank() && it.promptTemplate.isNotBlank() }
            .ifEmpty { DEFAULT_ACTIONS }

    /** Resolves the API key bound to [endpointUrl]'s exact origin (never leaking across origins). */
    fun effectiveApiKeyForCurrentOrigin(): String {
        val targetOrigin = originOf(endpointUrl) ?: return ""
        val byOrigin = apiKeysByOrigin[targetOrigin]?.trim().orEmpty()
        if (byOrigin.isNotEmpty()) return byOrigin
        val legacyKey = apiKey.trim()
        if (legacyKey.isEmpty()) return ""
        val bound = apiKeyOrigin.trim()
        if (bound.isNotEmpty() && (originOf(bound) ?: bound) != targetOrigin) return ""
        return legacyKey
    }

    /** Returns a copy storing [newKey] strictly under [endpointUrl]'s origin (never over plain http://). */
    fun withApiKeyForCurrentOrigin(newKey: String): LlmConfig {
        val targetOrigin = originOf(endpointUrl)
        val trimmedKey = newKey.trim()
        val updatedMap = LinkedHashMap(apiKeysByOrigin)
        if (targetOrigin != null) {
            if (trimmedKey.isEmpty()) {
                updatedMap.remove(targetOrigin)
            } else {
                updatedMap[targetOrigin] = trimmedKey
            }
        }
        return copy(
            apiKey = trimmedKey,
            apiKeyOrigin = if (trimmedKey.isEmpty()) "" else (targetOrigin ?: UNBOUND_KEY_ORIGIN),
            apiKeysByOrigin = updatedMap,
        )
    }

    /** Origin that [apiKey] is bound to, or null when no API key is set. */
    fun effectiveApiKeyOrigin(): String? {
        if (apiKey.trim().isEmpty()) return null
        val explicit = apiKeyOrigin.trim()
        if (explicit.isNotEmpty()) return originOf(explicit) ?: explicit
        return originOf(endpointUrl) ?: UNBOUND_KEY_ORIGIN
    }

    /** Returns a normalized copy with [apiKeyOrigin] and [apiKeysByOrigin] bound to [endpointUrl]'s origin. */
    fun boundToCurrentOrigin(): LlmConfig {
        val key = apiKey.trim()
        val targetOrigin = originOf(endpointUrl)
        val updatedMap = LinkedHashMap(apiKeysByOrigin)
        if (key.isEmpty()) {
            if (targetOrigin != null) updatedMap.remove(targetOrigin)
            return copy(apiKey = "", apiKeyOrigin = "", apiKeysByOrigin = updatedMap)
        }
        if (targetOrigin != null) {
            updatedMap[targetOrigin] = key
        }
        return copy(
            apiKey = key,
            apiKeyOrigin = targetOrigin ?: UNBOUND_KEY_ORIGIN,
            apiKeysByOrigin = updatedMap,
        )
    }

    companion object {
        const val INPUT_PLACEHOLDER = "{{input}}"
        const val UNBOUND_KEY_ORIGIN = "__unbound__"

        const val PRESET_OLLAMA_URL = "http://192.168.1.50:11434/v1/chat/completions"
        const val PRESET_OLLAMA_MODEL = "qwen2.5:14b"
        const val PRESET_GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        const val PRESET_GEMINI_MODEL = "gemini-2.5-flash"
        const val PRESET_OPENAI_URL = "https://api.openai.com/v1/chat/completions"
        const val PRESET_OPENAI_MODEL = "gpt-4o-mini"

        val DEFAULT_ACTIONS: List<LlmAction> = listOf(
            LlmAction(
                id = "polish",
                label = "Fix & Polish",
                promptTemplate = "Fix grammar, spelling, and awkward phrasing while preserving the author's direct voice and meaning. Return only the revised text with no commentary or quotes.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
            LlmAction(
                id = "tighten",
                label = "Tighten",
                promptTemplate = "Make this text more concise and direct while keeping every concrete fact and nuance. Return only the revised text.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
            LlmAction(
                id = "clearer",
                label = "Clearer",
                promptTemplate = "Rewrite this text for clarity and smooth flow without adding fluff or corporate tone. Return only the revised text.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
            LlmAction(
                id = "casual",
                label = "Casual",
                promptTemplate = "Rewrite this in a natural, relaxed conversational tone suitable for a text message or chat. Return only the revised text.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
            LlmAction(
                id = "formal",
                label = "Formal",
                promptTemplate = "Rewrite this in a crisp, polite, professional tone suitable for email. Return only the revised text.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
            LlmAction(
                id = "agent_fill",
                label = "Agent Fill",
                promptTemplate = "Act as a direct personal writing agent. Follow any inline instruction or question in the text, or draft the requested continuation/reply cleanly. Return only the text to insert or replace, with no preamble.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_INSERT,
            ),
            LlmAction(
                id = "summarize",
                label = "Summarize",
                promptTemplate = "Summarize this text into concise bullet points. Return only the summary.\n\n$INPUT_PLACEHOLDER",
                defaultMode = LlmAction.MODE_REPLACE,
            ),
        )

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            prettyPrint = true
        }

        fun parseJson(raw: String): LlmConfig = json.decodeFromString(raw)

        fun toJson(config: LlmConfig): String = json.encodeToString(config)

        /** Renders an outer-prompt template, substituting `{{input}}` or appending the input if omitted. */
        fun renderPrompt(template: String, inputText: String): String {
            val trimmed = template.trim()
            return if (INPUT_PLACEHOLDER in trimmed) {
                trimmed.replace(INPUT_PLACEHOLDER, inputText)
            } else {
                "$trimmed\n\n$inputText"
            }
        }

        /** Normalized `scheme://host:port` origin for credential-binding comparisons, or null if invalid. */
        fun originOf(rawUrl: String): String? {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
            val host = uri.host?.lowercase(Locale.US) ?: return null
            if (host.isEmpty() || (scheme != "http" && scheme != "https")) return null
            val port = when {
                uri.port > 0 -> uri.port
                scheme == "https" -> 443
                else -> 80
            }
            return "$scheme://$host:$port"
        }

        /**
         * Returns true when [apiKey] was entered or loaded for [boundOrigin] and [endpointUrl] now
         * points at a different origin, so the retained Bearer token must be cleared before Test/Save.
         */
        fun hasCredentialOriginMismatch(
            endpointUrl: String,
            apiKey: String,
            boundOrigin: String?,
        ): Boolean {
            if (apiKey.trim().isEmpty()) return false
            val normalizedBound = boundOrigin?.trim().orEmpty()
            if (normalizedBound.isEmpty()) return false
            val targetOrigin = originOf(endpointUrl) ?: return true
            return normalizedBound != targetOrigin
        }

        /**
         * Returns true when switching from [previousUrl] to [newUrl] must clear any retained API key
         * so one provider's Bearer token is never sent to a different provider or LAN HTTP endpoint.
         */
        fun shouldClearApiKeyOnEndpointChange(previousUrl: String, newUrl: String): Boolean {
            val nextOrigin = originOf(newUrl) ?: return true
            if (nextOrigin.startsWith("http://")) return true
            val prevOrigin = originOf(previousUrl) ?: return true
            return prevOrigin != nextOrigin
        }
    }
}

/**
 * Loads and atomically saves `filesDir/settings.json` inside CE app-private storage (never DE storage,
 * never logged, never exposed to other apps).
 *
 * A file that cannot be read still holds the owner's keys and prompts. [save] leaves it alone; only
 * [replaceUnreadable], the owner's own choice, puts new settings in its place and keeps the old file.
 */
class LlmConfigStore internal constructor(private val file: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, SETTINGS_FILENAME))

    /** The stored settings, or an empty config with [LlmConfig.unreadable] set. */
    @Synchronized
    fun load(): LlmConfig {
        if (!file.isFile) return LlmConfig()
        val parsed = runCatching {
            LlmConfig.parseJson(file.readText(Charsets.UTF_8))
        }.getOrElse { err ->
            Log.e(TAG, "LLM_CONFIG_PARSE_FAILED err=${err.javaClass.simpleName}")
            return LlmConfig(unreadable = describe(err))
        }
        return if (parsed.apiKey.isNotBlank() && parsed.apiKeyOrigin.isBlank()) {
            parsed.boundToCurrentOrigin()
        } else {
            parsed
        }
    }

    /**
     * Stores [config] and returns true. Returns false, with the stored file untouched, when that file
     * cannot be read or when [config] was made from such a reading and so lacks what the file holds.
     */
    @Synchronized
    fun save(config: LlmConfig): Boolean {
        if (config.unreadable != null || load().unreadable != null) return false
        putInPlace(writeNext(config))
        return true
    }

    /** Stores [config] in place of a file that cannot be read, and returns that file under its new name. */
    @Synchronized
    fun replaceUnreadable(config: LlmConfig): File {
        val next = writeNext(config)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val kept = File(file.parentFile, "${file.nameWithoutExtension}.unreadable-$stamp.${file.extension}")
        Files.move(file.toPath(), kept.toPath())
        putInPlace(next)
        return kept
    }

    private fun writeNext(config: LlmConfig): File {
        val cleanedActions = if (config.actions == LlmConfig.DEFAULT_ACTIONS) null else config.actions
        val cleanedImg = config.imageGen?.let { ig ->
            val cleanedPrompts = if (ig.prompts == ImageGenConfig.DEFAULT_PROMPTS) null else ig.prompts
            ig.copy(prompts = cleanedPrompts)
        }
        val normalized = config.copy(actions = cleanedActions, imageGen = cleanedImg)
        val toPersist = normalized.boundToCurrentOrigin()
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(LlmConfig.toJson(toPersist).toByteArray(Charsets.UTF_8))
            // Renamed before its content is on disk, a power cut would leave an empty settings file.
            out.fd.sync()
        }
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        return tmp
    }

    private fun putInPlace(next: File) {
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** Names the place only. The rest of the parser's message quotes the file, keys included. */
    private fun describe(err: Throwable): String {
        val problem = if (err is IOException) "cannot be opened" else "cannot be read"
        val firstLine = err.message.orEmpty().substringBefore('\n')
        val place = PARSE_PLACE.find(firstLine)?.groupValues?.get(1)?.let { " at $it" }.orEmpty()
        return "${file.name} $problem$place. The file is kept unchanged; its endpoints, keys and prompts are not in use."
    }

    companion object {
        private const val TAG = "LlmConfigStore"
        private const val SETTINGS_FILENAME = "settings.json"

        /** `imageGen.activeProvider` out of "... at path $.imageGen.activeProvider"; stops before a map key. */
        private val PARSE_PLACE = Regex("""at path:? \$\.(\w+(?:\.\w+|\[\d+])*)""")
    }
}
