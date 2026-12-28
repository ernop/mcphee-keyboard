package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What speaks for or against a word being the one that was meant. The rule has a weight for each. */
@Serializable
enum class Evidence {
    @SerialName("touch") TOUCH,
    @SerialName("swapped letters") SWAPPED,
    @SerialName("extra presses") EXTRA,
    @SerialName("missed letters") MISSED,
    @SerialName("slips per letter") SLIPS_PER_LETTER,
    @SerialName("odds") ODDS,
    @SerialName("typed") TYPED,
    @SerialName("typed, unknown") TYPED_UNKNOWN,
    @SerialName("typed, unknown: letters") TYPED_UNKNOWN_LETTERS,
    @SerialName("typed, unknown: spelling") TYPED_UNKNOWN_SPELLING,
    @SerialName("two words") TWO_WORDS,
    @SerialName("Space on a letter") SPACE_ON_LETTER,
    @SerialName("person's name") PERSON,
    @SerialName("scored, behind the best") SCORED_BEHIND,
    @SerialName("scored first") SCORED_FIRST,
    @SerialName("scored second") SCORED_SECOND,
    @SerialName("scored later") SCORED_LATER,
}

/**
 * Configuration DTO for `meant-word-rule.json`. Validation, version hashing (`git hash-object`
 * SHA-1), and runtime word scoring execute inside canonical Rust `mcphee_typing::meant_word`.
 */
@Serializable
class MeantWordRule(
    val fitted: JsonObject,
    val spread: Spread,
    val strayPresses: Float,
    val odds: Mixture,
    val lead: Float,
    private val whileTyping: Map<Keys, WhileTyping>,
    private val weights: Map<Keys, Map<Evidence, Float>>,
) {
    @Serializable
    class Spread(
        @SerialName("share of the board's width") val x: Float,
        @SerialName("share of a row's height") val y: Float,
    )

    @Serializable
    class Mixture(
        @SerialName("own pair of words") val ownPair: Float,
        @SerialName("own word") val ownWord: Float,
        @SerialName("general pair of words") val generalPair: Float,
        @SerialName("general word") val generalWord: Float,
        @SerialName("known word") val knownWord: Float,
        @SerialName("word of the web list") val webWord: Float,
        val spelling: Float,
    )

    @Serializable
    class WhileTyping(
        @SerialName("complete word") val whole: Float,
        val lead: Float,
        val strayPresses: Float,
    )

    @Serializable
    enum class Keys {
        @SerialName("one letter on each key") ONE_LETTER,
        @SerialName("several letters on a key") SEVERAL_LETTERS;

        companion object {
            fun of(board: KeyGeometry): Keys = if (board.hasMergedKeys) SEVERAL_LETTERS else ONE_LETTER
        }
    }

    @Transient
    lateinit var version: String
        private set

    @Transient
    lateinit var rawText: String
        private set

    private val byKeys: Array<FloatArray> = Array(Keys.entries.size) { i ->
        val known = requireNotNull(weights[Keys.entries[i]]) { "MEANT_WORD_WEIGHTS_MISSING ${Keys.entries[i]}" }
        FloatArray(Evidence.entries.size) { requireNotNull(known[Evidence.entries[it]]) { "MEANT_WORD_WEIGHT_MISSING ${Evidence.entries[it]}" } }
    }

    init {
        for (keys in Keys.entries) requireNotNull(whileTyping[keys]) { "WHILE_TYPING_MISSING $keys" }
    }

    fun weights(keys: Keys): FloatArray = byKeys[keys.ordinal]

    fun whileTyping(keys: Keys): WhileTyping = whileTyping.getValue(keys)

    companion object {
        const val ASSET = "meant-word-rule.json"

        /** Validates through both Rust `MeantWordRule::parse` and Kotlin DTO; fails loudly on missing/unknown fields. */
        fun parse(text: String): MeantWordRule {
            val decoded = Json.decodeFromString<MeantWordRule>(text)
            val res = McpheeNativeBridge.typingUtil(
                "validateMeantWordRule",
                buildJsonObject { put("text", JsonPrimitive(text)) },
            ) ?: throw IllegalStateException("MCPHEE_RULE_VALIDATE_NULL")
            decoded.version = res.jsonObject["version"]!!.jsonPrimitive.content
            decoded.rawText = text
            return decoded
        }

        internal fun versionOf(text: String): String {
            // Only used in tests to compare git hash-object SHA-1; matches Rust's version_of.
            val bytes = text.toByteArray()
            val name = java.security.MessageDigest.getInstance("SHA-1").run {
                update("blob ${bytes.size}\u0000".toByteArray())
                digest(bytes)
            }
            return name.joinToString("") { "%02x".format(it) }.take(12)
        }
    }
}
