package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import java.util.Locale
import kotlin.math.hypot

data class ContractionSpec(
    val display: String,
    val letters: String,
    val rank: Int,
)

enum class LexiconWordTier {
    /** Standard lowercase English word verified by Hunspell or curated modern vocabulary. */
    STANDARD,
    /** Capitalized-only proper noun or acronym in Hunspell (recognized, demoted prior). */
    PROPER_NOUN,
    /** Hunspell NOSUGGEST word (recognized if typed literally, never suggested or swiped). */
    NO_SUGGEST,
    /** No independent evidence for a raw crawl token. */
    REJECTED,
}

/** Shared source for tap and swipe. Word IDs always refer to the original frequency file. */
fun interface LexiconFilter {
    fun classify(wordLower: String): LexiconWordTier
    fun properDisplay(lower: String): String? = null
    fun isDictionaryWord(lower: String): Boolean = false
    fun isNoSuggest(lower: String): Boolean = false
    fun forEachExtension(maxLen: Int, includeLongLower: Boolean, emit: (String, String) -> Unit) {}

    companion object {
        private val ROMAN_NUMERAL = Regex("c?(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})")

        /** Offline A/B baseline. */
        val UNFILTERED: LexiconFilter = LexiconFilter { LexiconWordTier.STANDARD }

        internal fun fromHunspell(active: HunspellDictionary): LexiconFilter {
            val spec = McPheeSpec.get()
            val reviewed = spec.keyboard.displayByLower
            return object : LexiconFilter {
                override fun classify(wordLower: String): LexiconWordTier = when {
                    wordLower in LexiconConstants.WEB_TYPO_TOKENS -> LexiconWordTier.REJECTED
                    active.isNoSuggestLower(wordLower) -> LexiconWordTier.NO_SUGGEST
                    active.isSuggestable(wordLower) || wordLower in LexiconConstants.ALLOW_LEN2 ||
                        wordLower in spec.modernLowercase || wordLower in spec.keyboard.ranked || reviewed[wordLower] == wordLower ->
                        LexiconWordTier.STANDARD
                    properDisplay(wordLower) != null -> LexiconWordTier.PROPER_NOUN
                    else -> LexiconWordTier.REJECTED
                }

                override fun isDictionaryWord(lower: String) =
                    active.isSuggestable(lower) || active.hasCapitalizedForm(lower)

                override fun isNoSuggest(lower: String) = active.isNoSuggestLower(lower)

                override fun properDisplay(lower: String): String? =
                    spec.modernCasedByLower[lower] ?: reviewed[lower] ?: active.capitalizedDisplay(lower)

                override fun forEachExtension(maxLen: Int, includeLongLower: Boolean, emit: (String, String) -> Unit) {
                    active.forEachSuggestableWord(4, if (includeLongLower) maxLen else 4) { w ->
                        if (w.length == 4 && (w in spec.keyboard.editorial || ROMAN_NUMERAL.matches(w))) {
                            return@forEachSuggestableWord
                        }
                        if (w.all { it in 'a'..'z' }) emit(w, w)
                    }
                    active.forEachCapitalizedWord { key, display ->
                        if (key.length in 3..maxLen && key.all { it in 'a'..'z' }) emit(key, display)
                    }
                }
            }
        }
    }
}

internal const val EXTENDED_HUNSPELL_RANK = 32_000

/** New short words and proper spellings can match exactly without becoming fuzzy repair targets. */
internal data class IndexedWord(
    val lower: String,
    val display: String,
    val rank: Int,
    val wordId: Int,
    val tier: LexiconWordTier,
    val person: Boolean = false,
    val alsoName: Boolean = false,
    val exactOnly: Boolean = false,
    val ambiguous: Boolean = false,
)

internal fun LexiconFilter.forEachIndexedWord(
    rawWords: List<String>,
    wordToId: Map<String, Int>,
    commonNames: List<String>,
    maxLen: Int,
    includeLongLower: Boolean,
    emit: (IndexedWord) -> Unit,
) {
    val spec = McPheeSpec.get()
    val names = LinkedHashMap<String, String>()
    for (name in commonNames) names.putIfAbsent(LexiconConstants.nameLettersKey(name), name)
    val seen = HashSet<String>()
    for ((w, rank) in spec.keyboard.ranked) {
        if (classify(w) != LexiconWordTier.NO_SUGGEST && seen.add(w)) {
            emit(IndexedWord(w, w, rank, wordToId[w] ?: -1, LexiconWordTier.STANDARD))
        }
    }

    fun add(w: String, rank: Int, id: Int, exactOnly: Boolean) {
        if (!LexiconConstants.isFilteredLexiconWord(w)) return
        val tier = classify(w)
        if (tier == LexiconWordTier.REJECTED || !seen.add(w)) return
        val proper = tier == LexiconWordTier.PROPER_NOUN
        val name = if (proper) names[w] else null
        val display = name ?: if (proper) checkNotNull(properDisplay(w)) else w
        emit(IndexedWord(w, display, rank, id, tier, name != null, w in names, exactOnly = exactOnly))
    }

    for ((i, w) in rawWords.withIndex()) {
        // An initialism can be an excellent literal match without a reliable crawl frequency
        // (file types and markup appear on nearly every page in some parts of the crawl).
        val initialism = w.length >= 3 && w.none { it in "aeiouy" } && classify(w) == LexiconWordTier.PROPER_NOUN
        val supplementOnly = w in spec.keyboard.displayByLower && !isDictionaryWord(w)
        add(w, if (initialism) EXTENDED_HUNSPELL_RANK else i + 1, i, supplementOnly || initialism)
    }
    var modernRank = 6_000
    for (w in spec.modernAllLowercase) add(w, modernRank++, wordToId[w] ?: -1, false)
    for (w in spec.keyboard.displayByLower.keys) add(w, EXTENDED_HUNSPELL_RANK, wordToId[w] ?: -1, true)

    for ((index, item) in names.entries.withIndex()) {
        val (key, display) = item
        if (key.length !in 2..maxLen || key in seen || key in LexiconConstants.WEB_TYPO_TOKENS) continue
        val tier = classify(key)
        if (tier == LexiconWordTier.NO_SUGGEST || (tier == LexiconWordTier.STANDARD && this !== LexiconFilter.UNFILTERED)) continue
        seen.add(key)
        emit(IndexedWord(key, display, 35_000 + index, wordToId[key] ?: -1, LexiconWordTier.PROPER_NOUN, person = true))
    }

    // Short unranked forms one substitution or transposition from a function word or stripped contraction
    // remain visual choices. A literal match alone must not short-circuit typo recovery.
    val frequent = (spec.stopwords + LexiconConstants.SKIP_STRIPPED).groupBy { it.length }
    val rows = Array(3) { IntArray(maxLen + 4) }
    forEachExtension(maxLen, includeLongLower) { key, display ->
        if (key in seen || key in LexiconConstants.WEB_TYPO_TOKENS) return@forEachExtension
        val proper = key != display
        val ambiguous = key.length <= 4 && !display.all { it in 'A'..'Z' } && frequent[key.length].orEmpty().any { common ->
            HunspellDictionary.osaDistanceMax2(key, common, rows[0], rows[1], rows[2]) == 1
        }
        emit(IndexedWord(key, display, EXTENDED_HUNSPELL_RANK, wordToId[key] ?: -1,
            if (proper) LexiconWordTier.PROPER_NOUN else LexiconWordTier.STANDARD,
            exactOnly = proper || key.length == 4, ambiguous = ambiguous))
    }
}

/**
 * Shared lexicon filters, curated contraction tables, and QWERTY key metrics used by both
 * [SwipeDecoder] and [com.fuseki.mcpheekeyboard.suggest.TapWordSuggester].
 */
object LexiconConstants {

    val ALLOW_LEN2: Set<String> get() = McPheeSpec.get().keyboard.shortWords

    @Volatile
    private var cachedSpecForContractions: McPheeSpec? = null
    @Volatile
    private var cachedContractions: List<ContractionSpec> = emptyList()
    @Volatile
    private var cachedContractionByLetters: Map<String, ContractionSpec> = emptyMap()

    private fun ensureContractionsCache(): Pair<List<ContractionSpec>, Map<String, ContractionSpec>> {
        val spec = McPheeSpec.get()
        if (cachedSpecForContractions === spec) {
            return cachedContractions to cachedContractionByLetters
        }
        val list = spec.contractions.map { ContractionSpec(it.display, it.letters, it.rank) }
        val byLetters = list.associateBy { it.letters }
        cachedContractions = list
        cachedContractionByLetters = byLetters
        cachedSpecForContractions = spec
        return list to byLetters
    }

    /** Canonical contraction table derived once per loaded `spec/rules.json` (zero per-call allocation). */
    val CONTRACTIONS: List<ContractionSpec>
        get() = ensureContractionsCache().first

    val SKIP_STRIPPED: Set<String> by lazy {
        McPheeSpec.get().commonTypos.filterValues { '\'' in it }.keys
    }

    val CONTRACTION_BY_LETTERS: Map<String, ContractionSpec>
        get() = ensureContractionsCache().second

    val WEB_TYPO_TOKENS: Set<String> by lazy {
        val spec = McPheeSpec.get()
        spec.commonTypos.keys + spec.keyboard.extraTypos + spec.keyboard.excluded
    }

    fun parseWordList(en30kText: String): List<String> {
        val rawWords = ArrayList<String>(30_000)
        val len = en30kText.length
        var pos = 0
        while (pos < len) {
            var lineEnd = en30kText.indexOf('\n', pos)
            if (lineEnd < 0) lineEnd = len
            var start = pos
            var end = lineEnd
            while (start < end && en30kText[start] <= ' ') start++
            while (end > start && en30kText[end - 1] <= ' ') end--
            if (end > start && en30kText[start] != '#') {
                var hasUpper = false
                for (i in start until end) {
                    val c = en30kText[i]
                    if (c in 'A'..'Z' || c.code > 127) {
                        hasUpper = true
                        break
                    }
                }
                val slice = en30kText.substring(start, end)
                rawWords.add(if (hasUpper) slice.lowercase(Locale.US) else slice)
            }
            pos = lineEnd + 1
        }
        return rawWords
    }

    /**
     * Parses `assets/names/common-names-en.txt` preserving canonical display casing
     * (e.g. `"Ernest"`, `"McDonald"`, `"O'Brien"`).
     */
    fun parseCommonNames(namesText: String): List<String> {
        val out = ArrayList<String>(2_000)
        val len = namesText.length
        var pos = 0
        while (pos < len) {
            var lineEnd = namesText.indexOf('\n', pos)
            if (lineEnd < 0) lineEnd = len
            var start = pos
            var end = lineEnd
            while (start < end && namesText[start] <= ' ') start++
            while (end > start && namesText[end - 1] <= ' ') end--
            if (end > start && namesText[start] != '#') {
                out.add(namesText.substring(start, end))
            }
            pos = lineEnd + 1
        }
        return out
    }

    /** Strips non-ASCII-letter characters from a common name display string (e.g. `"O'Brien"` -> `"obrien"`). */
    fun nameLettersKey(display: String): String {
        val sb = StringBuilder(display.length)
        for (i in 0 until display.length) {
            val c = display[i]
            if (c in 'a'..'z') sb.append(c)
            else if (c in 'A'..'Z') sb.append((c.code + 32).toChar())
        }
        return sb.toString()
    }

    fun isFilteredLexiconWord(word: String): Boolean {
        if (word.length < 2) return false
        if (word.length == 2 && !ALLOW_LEN2.contains(word)) return false
        if (word in WEB_TYPO_TOKENS || word.any { it !in 'a'..'z' }) return false
        return true
    }

    fun qwertyDistance(a: Char, b: Char): Float {
        if (a == b) return 0f
        if (a !in 'a'..'z' || b !in 'a'..'z') return 3.0f
        val ia = a - 'a'
        val ib = b - 'a'
        return hypot(
            SwipeGeometry.keyX(ia) - SwipeGeometry.keyX(ib),
            SwipeGeometry.keyY(ia) - SwipeGeometry.keyY(ib),
        )
    }
}
