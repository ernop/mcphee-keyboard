package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/** What speaks for or against a word being the one that was meant. The rule has a weight for each. */
@Serializable
enum class Evidence {
    /** The log of the chance that fingers meaning its letters land where the presses are. */
    @SerialName("touch") TOUCH,

    /** Neighbouring letters pressed in the wrong order. */
    @SerialName("swapped letters") SWAPPED,

    /** Presses that belong to none of its letters. */
    @SerialName("extra presses") EXTRA,

    /** Its letters without a press. */
    @SerialName("missed letters") MISSED,

    /** All of these slips for each letter typed: two in a short word say more than two in a long one. */
    @SerialName("slips per letter") SLIPS_PER_LETTER,

    /** The log of how likely it is after the word before it ([WordOdds]). */
    @SerialName("odds") ODDS,

    /** It is what the letters typed already spell. */
    @SerialName("typed") TYPED,

    /** ... and no known word. */
    @SerialName("typed, unknown") TYPED_UNKNOWN,

    /** ... its number of letters then. */
    @SerialName("typed, unknown: letters") TYPED_UNKNOWN_LETTERS,

    /** ... and how word-like the spelling is then: the log of its odds for each letter. */
    @SerialName("typed, unknown: spelling") TYPED_UNKNOWN_SPELLING,

    @SerialName("two words") TWO_WORDS,

    /** A press low on the board, on a letter, that was meant for the Space between them. */
    @SerialName("Space on a letter") SPACE_ON_LETTER,

    @SerialName("person's name") PERSON,

    /** How far its score is behind the best one, among the words [TapWordSuggester] scores. */
    @SerialName("scored, behind the best") SCORED_BEHIND,

    /** Its place among them. */
    @SerialName("scored first") SCORED_FIRST,
    @SerialName("scored second") SCORED_SECOND,
    @SerialName("scored later") SCORED_LATER,
}

/**
 * The numbers by which the keyboard chooses the word that was meant ([MeantWord]). They are fitted to the
 * user's recorded typing: `scripts/fit-meant-word.py` writes the file, and nothing else holds them.
 */
@Serializable
class MeantWordRule(
    /** The days whose words the numbers come from, for whoever reads the file. */
    val fitted: JsonObject,
    val spread: Spread,
    /** The share of presses that land anywhere on the letters. */
    val strayPresses: Float,
    val odds: Mixture,
    /**
     * How far another word must lead the letters that stand there to take their place, unless the same keys type it just as well.
     * Letters that no list has must lead two words that miss only their Space by as much to stay.
     */
    val lead: Float,
    private val whileTyping: Map<Keys, WhileTyping>,
    private val weights: Map<Keys, Map<Evidence, Float>>,
) {
    /** How far presses land from the middle of the key they mean (one standard deviation), on every layout. */
    @Serializable
    class Spread(
        @SerialName("share of the board's width") val x: Float,
        @SerialName("share of a row's height") val y: Float,
    )

    /** What each estimate of a word's odds counts for ([WordOdds]). */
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

    /** How letters are read before their word is finished ([LiveReading]). These were chosen by trying, not fitted. */
    @Serializable
    class WhileTyping(
        /** How many times more a word counts that is complete with the letters than one that goes on. */
        @SerialName("complete word") val whole: Float,
        /** How far other letters must lead those on the screen to take their place. */
        val lead: Float,
        /**
         * As [MeantWordRule.strayPresses]. Where each key has one letter the screen shows none that is far from the finger;
         * larger slips are left to the end of the word.
         */
        val strayPresses: Float,
    )

    /** Tapping spells words on a board with one letter on each key. On the others it only names keys. */
    @Serializable
    enum class Keys {
        @SerialName("one letter on each key") ONE_LETTER,
        @SerialName("several letters on a key") SEVERAL_LETTERS;

        companion object {
            fun of(board: KeyGeometry): Keys = if (board.hasMergedKeys) SEVERAL_LETTERS else ONE_LETTER
        }
    }

    /** Says which file the numbers are from: the start of the name that git has for its contents (`git hash-object`). */
    @Transient
    lateinit var version: String
        private set

    private val byKeys: Array<FloatArray> = Array(Keys.entries.size) { i ->
        val known = requireNotNull(weights[Keys.entries[i]]) { "MEANT_WORD_WEIGHTS_MISSING ${Keys.entries[i]}" }
        FloatArray(Evidence.entries.size) { requireNotNull(known[Evidence.entries[it]]) { "MEANT_WORD_WEIGHT_MISSING ${Evidence.entries[it]}" } }
    }

    init {
        for (keys in Keys.entries) requireNotNull(whileTyping[keys]) { "WHILE_TYPING_MISSING $keys" }
    }

    /** By [Evidence.ordinal]. */
    fun weights(keys: Keys): FloatArray = byKeys[keys.ordinal]

    fun whileTyping(keys: Keys): WhileTyping = whileTyping.getValue(keys)

    companion object {
        const val ASSET = "meant-word-rule.json"

        /** Fails on a file with a number missing or one that is not known. */
        fun parse(text: String): MeantWordRule = Json.decodeFromString<MeantWordRule>(text).also { it.version = versionOf(text) }

        internal fun versionOf(text: String): String {
            val bytes = text.toByteArray()
            val name = MessageDigest.getInstance("SHA-1").run {
                update("blob ${bytes.size}\u0000".toByteArray())
                digest(bytes)
            }
            return name.joinToString("") { "%02x".format(it) }.take(VERSION_DIGITS)
        }

        private const val VERSION_DIGITS = 12
    }
}
