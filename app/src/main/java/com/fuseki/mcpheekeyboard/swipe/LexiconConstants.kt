package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import java.util.Locale
import kotlin.math.hypot

data class ContractionSpec(
    val display: String,
    val letters: String,
    val rank: Int,
) {
    val lower: String = display.lowercase(Locale.US)

    /** What it is short for; null where that is no two words (`o'clock`). */
    val longForm: LongForm? = if (lower in IRREGULAR) {
        IRREGULAR[lower]
    } else {
        ENDINGS.keys.firstOrNull { lower.endsWith(it) }?.let { LongForm(lower.removeSuffix(it), ENDINGS.getValue(it)) }
    }

    /** `we're` begins a clause as `we` does, and `let's` where it could begin; `don't` stands further in. */
    val beginsClause: Boolean = longForm != null && longForm.second != listOf("not")

    /** The verb in it that helps another: `are` in `we're`, `do` in `don't`. It can be either of two for some. */
    val helpingVerbs: List<String> = longForm?.run { if (beginsClause) second.filter { it in HELPING_VERBS } else listOf(first) }.orEmpty()

    /** A contraction as two words; the second can be either of two for some. */
    data class LongForm(val first: String, val second: List<String>)

    private companion object {
        val ENDINGS = mapOf(
            "n't" to listOf("not"), "'m" to listOf("am"), "'re" to listOf("are"), "'ve" to listOf("have"), "'ll" to listOf("will"),
            "'d" to listOf("would", "had"), "'s" to listOf("is", "has"),
        )
        val HELPING_VERBS = ENDINGS.values.flatten().toSet() - "not"

        /** Those whose words the letters do not show. `ain't` is short for five. */
        val IRREGULAR = mapOf(
            "can't" to LongForm("can", listOf("not")),
            "won't" to LongForm("will", listOf("not")),
            "let's" to LongForm("let", listOf("us")),
            "y'all" to LongForm("you", listOf("all")),
            "ain't" to null,
        )
    }
}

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
    fun prepare(words: Collection<String>) {}
    fun forEachExtension(maxLen: Int, includeLongLower: Boolean, emit: (String, String) -> Unit) {}

    companion object {
        private val ROMAN_NUMERAL = Regex("c?(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})")

        /** Offline A/B baseline. */
        val UNFILTERED: LexiconFilter = LexiconFilter { LexiconWordTier.STANDARD }

        internal fun fromHunspell(active: HunspellDictionary): LexiconFilter {
            val spec = McPheeSpec.get()
            val vocab = spec.vocabulary
            return object : LexiconFilter {
                private val cacheLock = Any()

                @Volatile
                private var preparedFlags: HashMap<String, Byte>? = null

                @Volatile
                private var preparedCaps: HashMap<String, String>? = null

                @Volatile
                private var cachedSuggestable: List<String>? = null

                @Volatile
                private var cachedCapitalized: List<Pair<String, String>>? = null

                private fun ensureExtensionsLoaded() {
                    if (cachedSuggestable != null && cachedCapitalized != null) return
                    synchronized(cacheLock) {
                        if (cachedSuggestable == null) {
                            val list = ArrayList<String>(32_768)
                            active.forEachSuggestableWord(4, HunspellDictionary.MAX_INDEX_LEN) { w ->
                                if (w.length == 4 && (w in vocab.editorial || ROMAN_NUMERAL.matches(w))) {
                                    return@forEachSuggestableWord
                                }
                                if (w.all { it in 'a'..'z' }) list.add(w)
                            }
                            cachedSuggestable = list
                        }
                        if (cachedCapitalized == null) {
                            val pairs = ArrayList<Pair<String, String>>(16_384)
                            active.forEachCapitalizedWord { key, display ->
                                if (key.length in 3..HunspellDictionary.MAX_INDEX_LEN && key.all { it in 'a'..'z' }) {
                                    pairs.add(key to display)
                                }
                            }
                            cachedCapitalized = pairs
                        }
                    }
                }

                override fun prepare(words: Collection<String>) {
                    synchronized(cacheLock) {
                        val existingFlags = preparedFlags
                        val missing = ArrayList<String>(words.size)
                        val seenMissing = HashSet<String>(words.size)
                        for (w in words) {
                            if ((existingFlags == null || !existingFlags.containsKey(w)) && seenMissing.add(w)) {
                                missing.add(w)
                            }
                        }
                        if (missing.isNotEmpty()) {
                            val batch = active.classifyBatch(missing)
                            val nextFlags = if (existingFlags != null) {
                                HashMap<String, Byte>(existingFlags.size + missing.size).apply { putAll(existingFlags) }
                            } else {
                                HashMap<String, Byte>(missing.size * 2)
                            }
                            val nextCaps = if (preparedCaps != null) {
                                HashMap<String, String>(preparedCaps!!.size + batch.capitalizedDisplays.size).apply {
                                    putAll(preparedCaps!!)
                                }
                            } else {
                                HashMap<String, String>(batch.capitalizedDisplays.size * 2)
                            }
                            for (i in missing.indices) {
                                nextFlags[missing[i]] = batch.flags[i]
                            }
                            for ((idx, disp) in batch.capitalizedDisplays) {
                                nextCaps[missing[idx]] = disp
                            }
                            preparedFlags = nextFlags
                            preparedCaps = nextCaps
                        }
                    }
                    ensureExtensionsLoaded()
                }

                override fun classify(wordLower: String): LexiconWordTier {
                    if (wordLower in LexiconConstants.WEB_TYPO_TOKENS) return LexiconWordTier.REJECTED
                    val cached = preparedFlags?.get(wordLower)
                    if (cached != null) {
                        val f = cached.toInt()
                        if ((f and HunspellDictionary.FLAG_NO_SUGGEST) != 0) return LexiconWordTier.NO_SUGGEST
                        if (wordLower in vocab.shortAcronymsByLower) return LexiconWordTier.PROPER_NOUN
                        if ((f and HunspellDictionary.FLAG_SUGGESTABLE) != 0 || wordLower in spec.vocabLowercase) {
                            return LexiconWordTier.STANDARD
                        }
                        if (spec.vocabCasedByLower.containsKey(wordLower) || (f and HunspellDictionary.FLAG_HAS_CAP) != 0) {
                            return LexiconWordTier.PROPER_NOUN
                        }
                        return LexiconWordTier.REJECTED
                    }
                    return when {
                        active.isNoSuggestLower(wordLower) -> LexiconWordTier.NO_SUGGEST
                        wordLower in vocab.shortAcronymsByLower -> LexiconWordTier.PROPER_NOUN
                        active.isSuggestable(wordLower) || wordLower in spec.vocabLowercase ->
                            LexiconWordTier.STANDARD
                        properDisplay(wordLower) != null -> LexiconWordTier.PROPER_NOUN
                        else -> LexiconWordTier.REJECTED
                    }
                }

                override fun isDictionaryWord(lower: String): Boolean {
                    val cached = preparedFlags?.get(lower)
                    if (cached != null) {
                        val f = cached.toInt()
                        return (f and (HunspellDictionary.FLAG_SUGGESTABLE or HunspellDictionary.FLAG_HAS_CAP)) != 0
                    }
                    return active.isSuggestable(lower) || active.hasCapitalizedForm(lower)
                }

                override fun isNoSuggest(lower: String): Boolean {
                    val cached = preparedFlags?.get(lower)
                    if (cached != null) {
                        return (cached.toInt() and HunspellDictionary.FLAG_NO_SUGGEST) != 0
                    }
                    return active.isNoSuggestLower(lower)
                }

                override fun properDisplay(lower: String): String? {
                    spec.vocabCasedByLower[lower]?.let { return it }
                    val flags = preparedFlags
                    if (flags != null && flags.containsKey(lower)) {
                        return preparedCaps?.get(lower)
                    }
                    return active.capitalizedDisplay(lower)
                }

                override fun forEachExtension(maxLen: Int, includeLongLower: Boolean, emit: (String, String) -> Unit) {
                    if (maxLen <= HunspellDictionary.MAX_INDEX_LEN) {
                        ensureExtensionsLoaded()
                        val suggestable = cachedSuggestable.orEmpty()
                        val upper = if (includeLongLower) maxLen else 4
                        for (w in suggestable) {
                            if (w.length <= upper) emit(w, w)
                        }
                        for ((key, display) in cachedCapitalized.orEmpty()) {
                            if (key.length <= maxLen) emit(key, display)
                        }
                        return
                    }
                    active.forEachSuggestableWord(4, if (includeLongLower) maxLen else 4) { w ->
                        if (w.length == 4 && (w in vocab.editorial || ROMAN_NUMERAL.matches(w))) {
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

internal fun LexiconFilter.prepareForLexicon(
    listedWords: ListedWords,
    commonNames: List<String>,
) {
    val spec = McPheeSpec.get()
    val vocab = spec.vocabulary
    val candidates = ArrayList<String>(
        vocab.ranked.size + listedWords.list.size + vocab.displayByLower.size + commonNames.size,
    )
    candidates.addAll(vocab.ranked.keys)
    candidates.addAll(listedWords.list)
    candidates.addAll(vocab.displayByLower.keys)
    for (name in commonNames) {
        candidates.add(LexiconConstants.nameLettersKey(name))
    }
    prepare(candidates)
}

internal fun LexiconFilter.forEachIndexedWord(
    listedWords: ListedWords,
    commonNames: List<String>,
    maxLen: Int,
    includeLongLower: Boolean,
    emit: (IndexedWord) -> Unit,
) {
    prepareForLexicon(listedWords, commonNames)
    val spec = McPheeSpec.get()
    val vocab = spec.vocabulary
    val names = LinkedHashMap<String, String>()
    for (name in commonNames) names.putIfAbsent(LexiconConstants.nameLettersKey(name), name)
    val seen = HashSet<String>()
    for ((w, rank) in vocab.ranked) {
        if (classify(w) != LexiconWordTier.NO_SUGGEST && seen.add(w)) {
            emit(IndexedWord(w, w, rank, listedWords.idOf(w), LexiconWordTier.STANDARD))
        }
    }

    fun add(w: String, rank: Int, id: Int, exactOnly: Boolean, ambiguous: Boolean = false) {
        if (!LexiconConstants.isFilteredLexiconWord(w)) return
        val tier = classify(w)
        if (tier == LexiconWordTier.REJECTED || !seen.add(w)) return
        val proper = tier == LexiconWordTier.PROPER_NOUN
        val name = if (proper) names[w] else null
        val display = name ?: if (proper) checkNotNull(properDisplay(w)) else w
        emit(IndexedWord(w, display, rank, id, tier, name != null, w in names, exactOnly = exactOnly, ambiguous = ambiguous))
    }

    for ((i, w) in listedWords.list.withIndex()) {
        // Two-letter acronyms and vowelless initialisms can be excellent literal matches without
        // reliable crawl frequencies (file types and state/country codes skew web counts).
        val shortAcronym = w.length == 2 && w in vocab.shortAcronymsByLower
        val initialism = shortAcronym ||
            (w.length >= 3 && w.none { it in "aeiouy" } && classify(w) == LexiconWordTier.PROPER_NOUN)
        val supplementOnly = w in vocab.displayByLower && !isDictionaryWord(w)
        add(w, if (initialism) EXTENDED_HUNSPELL_RANK else i + 1, i, supplementOnly || initialism, ambiguous = shortAcronym)
    }
    for (w in vocab.displayByLower.keys) {
        val shortAcronym = w in vocab.shortAcronymsByLower
        add(w, EXTENDED_HUNSPELL_RANK, listedWords.idOf(w), exactOnly = true, ambiguous = shortAcronym)
    }

    for ((index, item) in names.entries.withIndex()) {
        val (key, display) = item
        if (key.length !in 2..maxLen || key in seen || key in LexiconConstants.WEB_TYPO_TOKENS) continue
        val tier = classify(key)
        if (tier == LexiconWordTier.NO_SUGGEST || (tier == LexiconWordTier.STANDARD && this !== LexiconFilter.UNFILTERED)) continue
        seen.add(key)
        emit(IndexedWord(key, display, 35_000 + index, listedWords.idOf(key), LexiconWordTier.PROPER_NOUN, person = true))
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
        emit(IndexedWord(key, display, EXTENDED_HUNSPELL_RANK, listedWords.idOf(key),
            if (proper) LexiconWordTier.PROPER_NOUN else LexiconWordTier.STANDARD,
            exactOnly = proper || key.length == 4, ambiguous = ambiguous))
    }
}

/**
 * Shared lexicon filters, curated contraction tables, and QWERTY key metrics used by both
 * [SwipeDecoder] and [com.fuseki.mcpheekeyboard.suggest.TapWordSuggester].
 */
object LexiconConstants {

    /** The pronouns that are subjects by their form, as `me` and `it` are not. Where one can follow, a clause begins. */
    val SUBJECTS: List<String> = listOf("i", "he", "she", "we", "they")

    /** The ranks of the words of one letter, which the web texts behind the list also have as list marks and initials. */
    val LETTER_WORD_RANKS: Map<String, Int> = mapOf("a" to 4, "i" to 10)

    val ALLOW_LEN2: Set<String> get() = McPheeSpec.get().vocabulary.shortWords

    val SHORT_ACRONYMS_LOWER: Set<String> get() = McPheeSpec.get().vocabulary.shortAcronymsByLower.keys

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
        spec.commonTypos.keys + spec.vocabulary.extraTypos + spec.vocabulary.excluded
    }

    /** The strings of the web frequency list that no dictionary has. What they are for stands at its top. */
    const val WEB_LIST = "en-30k-unverified.txt"

    /** The shorter ones are mostly fragments. */
    const val WEB_LIST_LETTERS = 4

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
     * Parses `vendor/names/common-names-en.txt` preserving canonical display casing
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

    /** Matching key for user lists (saved, ignored, contacts) shared by tap and swipe. */
    fun userListKey(raw: String): String = raw.trim().replace('\u2019', '\'').lowercase(Locale.US)

    fun isFilteredLexiconWord(word: String): Boolean {
        if (word.length < 2) return false
        if (word.length == 2 && !ALLOW_LEN2.contains(word) && !SHORT_ACRONYMS_LOWER.contains(word)) return false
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
