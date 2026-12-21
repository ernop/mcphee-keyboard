package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import kotlin.math.hypot

/**
 * Canonical cross-platform McPhee rules specification deserialized verbatim from
 * `spec/rules.json` (synced via `scripts/sync-mcphee.sh` from sibling `../mcphee`).
 *
 * All shared linguistic tables (modern supplement, contractions, common typos, culture
 * lists, stopwords, morphological stem rules, Viterbi/contextual scoring parameters, and
 * non-prose exclusions) live here so Android Kotlin and Web JS cannot drift silently.
 */
@Serializable
data class McPheeSpecJson(
    val version: String,
    val baseDictionaryPolicy: String,
    val modernSupplement: ModernSupplementSpec,
    val profiles: Map<String, ProfileSpec>,
    val formalityLevels: List<FormalityLevelSpec>,
    val capsStyles: List<CapsStyleSpec>,
    val originMeta: Map<String, McPheeOriginInfo>,
    val originGroups: List<OriginGroupSpec>,
    val cultureAllcaps: Map<String, String>,
    val cultureWords: List<String>,
    val stopwords: List<String>,
    val contractions: List<SpecContraction>,
    val commonTypos: Map<String, String>,
    val nonTerminalAbbreviations: List<String>,
    val originStemRules: List<List<String>>,
    val nonProseExclusions: NonProseExclusionsSpec,
    val viterbiScoring: ViterbiScoringSpec,
    val telemetrySchema: TelemetrySchemaSpec = TelemetrySchemaSpec(),
)

@Serializable
data class ModernSupplementSpec(
    val lowercase: List<String>,
    val cased: Map<String, String>,
)

@Serializable
data class ProfileSpec(
    val misspelled: Boolean = true,
    val unknown: Boolean = true,
    val doublespace: Boolean = true,
    val sentenceCapitalization: Boolean = false,
    val terminalPunctuation: Boolean = false,
    val echo: Boolean = true,
    val obscureRepeat: Boolean = true,
    val culture: Boolean = true,
    val caps: Boolean = true,
    val origin: Boolean = false,
)

@Serializable
data class FormalityLevelSpec(
    val id: String,
    val label: String,
)

@Serializable
data class CapsStyleSpec(
    val id: String,
    val label: String,
    val startCase: String,
    val sentenceGap: String? = null,
)

@Serializable
data class OriginGroupSpec(
    val id: String,
    val label: String,
    val germanic: Boolean,
)

@Serializable
data class SpecContraction(
    val display: String,
    val letters: String,
    val rank: Int,
)

@Serializable
data class NonProseExclusionsSpec(
    val core: List<String>,
    val webSocial: List<String> = emptyList(),
)

@Serializable
data class QwertyRowSpec(
    val keys: String,
    val offset: Double,
)

@Serializable
data class ChannelCostsSpec(
    val apostrophe: Double,
    val transposition: Double,
    val nearSub: Double,
    val vowelSub: Double,
    val medSub: Double,
    val farSub: Double,
    val doubledLetter: Double,
    val nearInsDel: Double,
    val otherInsDel: Double,
    val edit2: Double,
    val fallback: Double,
)

@Serializable
data class ViterbiScoringSpec(
    val unigramOffset: Int,
    val unigramFloorBits: Double,
    val pronounABits: Double,
    val stopwordBits: Double,
    val oovBits: Double,
    val backoffPenaltyBits: Double,
    val bothSidesMarginBits: Double,
    val oneSideMarginBits: Double,
    val beamWidth: Int,
    val spaceInsertBits: Double,
    val spaceDeleteBits: Double,
    val spaceShiftBits: Double,
    val nearKeyDist: Double,
    val medKeyDist: Double,
    val channelCosts: ChannelCostsSpec,
    val qwertyRows: List<QwertyRowSpec>,
)

@Serializable
data class TelemetrySchemaSpec(
    val schemaVersion: Int = 2,
    val modalities: List<String> = emptyList(),
)

/** Keyboard-specific vocabulary is versioned separately from the synced cross-platform rules. */
@Serializable
class KeyboardVocabulary(
    val ranked: Map<String, Int>,
    val shortWords: Set<String>,
    val words: Map<String, List<String>>,
    val excluded: Set<String>,
    val editorial: Set<String>,
    val extraTypos: Set<String>,
) {
    @kotlinx.serialization.Transient
    val displayByLower = words.values.flatten().associateBy { it.lowercase(Locale.US) }

    init {
        require(displayByLower.size == words.values.sumOf { it.size })
        require(displayByLower.keys.all { key -> key.all { it in 'a'..'z' } && key !in excluded })
    }
}

class McPheeSpec private constructor(val raw: McPheeSpecJson, val keyboard: KeyboardVocabulary) {
    val version: String = raw.version
    val modernLowercase: Set<String> = raw.modernSupplement.lowercase.toHashSet()
    val modernCasedByLower: Map<String, String> = raw.modernSupplement.cased
    val modernCasedExact: Set<String> = raw.modernSupplement.cased.values.toHashSet()
    val modernAllLowercase: Set<String> = buildSet {
        addAll(modernLowercase)
        addAll(modernCasedByLower.keys)
    }

    val cultureAllcaps: Map<String, String> = raw.cultureAllcaps
    val cultureWords: Set<String> = raw.cultureWords.toHashSet()
    val stopwords: Set<String> = raw.stopwords.toHashSet()
    val commonTypos: Map<String, String> = raw.commonTypos
    val nonTerminalAbbrevs: Set<String> = raw.nonTerminalAbbreviations.toHashSet()
    val originMeta: Map<String, McPheeOriginInfo> = raw.originMeta
    val originGroups: List<OriginGroupSpec> = raw.originGroups
    val capsStyles: List<CapsStyleSpec> = raw.capsStyles
    val formalityLevels: List<FormalityLevelSpec> = raw.formalityLevels
    val profiles: Map<String, ProfileSpec> = raw.profiles
    val contractions: List<SpecContraction> = raw.contractions
    val contractionFreqRank: Map<String, Int> = raw.contractions.associate {
        it.display.lowercase(Locale.US) to it.rank
    }
    val originStemRules: List<Pair<String, String>> = raw.originStemRules.mapNotNull { pair ->
        if (pair.size >= 2) pair[0] to pair[1] else null
    }
    val coreExclusionRegex: Regex = Regex(
        raw.nonProseExclusions.core.joinToString("|") { "(?:$it)" },
        RegexOption.IGNORE_CASE,
    )
    val viterbi: ViterbiScoringSpec = raw.viterbiScoring

    private val qwertyRowByChar = DoubleArray(26) { -1.0 }
    private val qwertyColByChar = DoubleArray(26) { -1.0 }

    init {
        for ((rIdx, row) in viterbi.qwertyRows.withIndex()) {
            for (cIdx in row.keys.indices) {
                val ch = row.keys[cIdx]
                if (ch in 'a'..'z') {
                    qwertyRowByChar[ch - 'a'] = rIdx.toDouble()
                    qwertyColByChar[ch - 'a'] = cIdx.toDouble() + row.offset
                }
            }
        }
    }

    /** Canonical staggered QWERTY Euclidean distance matching Web `03b-viterbi.js`. */
    fun qwertyDist(a: Char, b: Char): Double {
        if (a == b) return 0.0
        if (a !in 'a'..'z' || b !in 'a'..'z') return 3.0
        val ia = a - 'a'
        val ib = b - 'a'
        val ra = qwertyRowByChar[ia]
        val rb = qwertyRowByChar[ib]
        if (ra < 0.0 || rb < 0.0) return 3.0
        return hypot(ra - rb, qwertyColByChar[ia] - qwertyColByChar[ib])
    }

    companion object {
        const val ASSET_PATH = "spec/rules.json"
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var cached: McPheeSpec? = null

        private const val KEYBOARD_PATH = "keyboard-vocabulary.json"

        private fun parse(read: (String) -> String): McPheeSpec {
            val parsed = McPheeSpec(json.decodeFromString(read(ASSET_PATH)), Json.decodeFromString(read(KEYBOARD_PATH)))
            cached = parsed
            return parsed
        }

        fun load(assetLoader: McPheeAssetLoader): McPheeSpec {
            cached?.let { return it }
            return synchronized(this) {
                cached?.let { return@synchronized it }
                parse(assetLoader::readText)
            }
        }

        /**
         * Returns the already-loaded spec (on Android populated at engine startup) or loads it
         * directly from the bundled JVM asset tree during unit tests. Fails loudly if unavailable.
         */
        fun get(): McPheeSpec {
            cached?.let { return it }
            return synchronized(this) {
                cached?.let { return@synchronized it }
                val candidates = listOf(
                    File("src/main/assets/mcphee"),
                    File("app/src/main/assets/mcphee"),
                )
                val root = candidates.singleOrNull { it.isDirectory }
                    ?: error("McPheeSpec not initialized: call McPheeSpec.load(assetLoader) first")
                parse { root.resolve(it).readText(Charsets.UTF_8) }
            }
        }
    }
}
