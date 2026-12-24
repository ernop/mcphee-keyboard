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

/**
 * Canonical cross-platform curated vocabulary deserialized verbatim from
 * `spec/vocabulary.json` (synced via `scripts/sync-mcphee.sh` from sibling `../mcphee`).
 */
@Serializable
class McPheeVocabulary(
    val ranked: Map<String, Int>,
    val shortWords: Set<String>,
    val shortAcronyms: Set<String> = emptySet(),
    val words: Map<String, List<String>>,
    val excluded: Set<String>,
    val editorial: Set<String>,
    val extraTypos: Set<String>,
) {
    @kotlinx.serialization.Transient
    val shortAcronymsByLower: Map<String, String> = shortAcronyms.associateBy { it.lowercase(Locale.US) }

    @kotlinx.serialization.Transient
    val displayByLower: Map<String, String> = buildMap {
        for (w in shortAcronyms) put(w.lowercase(Locale.US), w)
        for (group in words.values) {
            for (w in group) {
                val low = w.lowercase(Locale.US)
                require(put(low, w) == null) { "Duplicate vocabulary entry: $w" }
            }
        }
    }

    @kotlinx.serialization.Transient
    val lowercaseWords: Set<String> = buildSet {
        addAll(ranked.keys)
        addAll(shortWords)
        for ((low, display) in displayByLower) {
            if (low == display) add(low)
        }
    }

    @kotlinx.serialization.Transient
    val casedByLower: Map<String, String> = buildMap {
        for ((low, display) in displayByLower) {
            if (low != display) put(low, display)
        }
    }

    @kotlinx.serialization.Transient
    val casedExact: Set<String> = casedByLower.values.toHashSet()

    init {
        require(shortWords.all { it.length == 2 && it.all { c -> c in 'a'..'z' } })
        require(shortAcronyms.all { it.length == 2 && it.all { c -> c in 'A'..'Z' } })
        require(shortWords.none { it in shortAcronymsByLower })
        require(displayByLower.keys.all { key -> key.all { it in 'a'..'z' } && key !in excluded })
    }
}

class McPheeSpec private constructor(val raw: McPheeSpecJson, val vocabulary: McPheeVocabulary) {
    val version: String = raw.version
    val vocabLowercase: Set<String> = vocabulary.lowercaseWords
    val vocabCasedByLower: Map<String, String> = vocabulary.casedByLower
    val vocabCasedExact: Set<String> = vocabulary.casedExact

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
    val coreExclusionRegex: Regex = Regex(raw.nonProseExclusions.core.joinToString("|") { "(?:${jsPattern(it)})" })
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
        /**
         * JavaScript's `\s`: its white space and line terminators. McPhee compiles the spec's patterns
         * as JavaScript, `new RegExp(pattern, "gi")`, and engines differ on `\s` and on which letters
         * ignoring case folds together, so the phone and `scripts/backfill-personal-dict.py` spell both
         * out ([jsPattern]) and ignore no case.
         */
        const val JS_WHITESPACE = "\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"

        /**
         * A spec pattern as JavaScript matches it with the "gi" flags, spelled out for any engine: `\s`
         * as [JS_WHITESPACE], and an ASCII letter as its two cases and nothing else, as JavaScript's "i"
         * without "u" folds no other letter to one. A construct whose meaning would need more than this
         * (`\w`, `\d`, `\b`, `\p` and other letter escapes, a range from a letter to another character,
         * a letter beyond ASCII, a named or flagged group) fails, so it is spelled out when the
         * spec first uses it.
         */
        internal fun jsPattern(pattern: String): String {
            fun fail(what: String): Nothing = error("SPEC_PATTERN_NEEDS_SPELLING_OUT $what in $pattern")
            fun letter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
            fun other(c: Char) = if (c.isUpperCase()) c.lowercaseChar() else c.uppercaseChar()
            val out = StringBuilder(pattern.length + 64)
            var inClass = false
            var i = 0
            val n = pattern.length
            while (i < n) {
                val c = pattern[i]
                if (c == '\\') {
                    if (i + 1 == n) fail("a trailing backslash")
                    val e = pattern[i + 1]
                    when {
                        e == 's' -> out.append(if (inClass) JS_WHITESPACE else "[$JS_WHITESPACE]")
                        // One character in JavaScript, a class on the JVM.
                        e == 'v' -> out.append("\\u000b")
                        e in "tnrf" -> out.append(c).append(e)
                        e.code < 128 && e.isLetterOrDigit() -> fail("\\$e")
                        else -> out.append(c).append(e)
                    }
                    i += 2
                    continue
                }
                if (c.code >= 128 && c.isLetter()) fail("'$c'")
                if (inClass) {
                    val ranged = i + 2 < n && pattern[i + 1] == '-' && pattern[i + 2] != ']'
                    when {
                        c == ']' -> {
                            inClass = false
                            out.append(c)
                        }
                        ranged && (letter(c) || letter(pattern[i + 2])) -> {
                            val hi = pattern[i + 2]
                            if (!(letter(c) && letter(hi) && c.isLowerCase() == hi.isLowerCase() && c <= hi)) fail("the range $c-$hi")
                            out.append(c).append('-').append(hi).append(other(c)).append('-').append(other(hi))
                            i += 3
                            continue
                        }
                        letter(c) -> out.append(c).append(other(c))
                        else -> out.append(c)
                    }
                } else when {
                    c == '[' -> {
                        inClass = true
                        out.append(c)
                    }
                    c == '(' && pattern.startsWith("(?", i) && listOf("(?:", "(?=", "(?!").none { pattern.startsWith(it, i) } ->
                        fail("a named or flagged group")
                    letter(c) -> out.append('[').append(c).append(other(c)).append(']')
                    else -> out.append(c)
                }
                i++
            }
            return out.toString()
        }

        const val ASSET_PATH = "spec/rules.json"
        const val VOCABULARY_PATH = "spec/vocabulary.json"
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var cached: McPheeSpec? = null

        private fun parse(read: (String) -> String): McPheeSpec {
            val parsed = McPheeSpec(
                json.decodeFromString(read(ASSET_PATH)),
                json.decodeFromString(read(VOCABULARY_PATH)),
            )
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
