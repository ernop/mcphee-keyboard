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
    /** Non-word web-crawl token absent from Hunspell (dropped from tap and swipe). */
    REJECTED,
}

/**
 * Classifies `en-30k.txt` tokens against the bundled Hunspell dictionaries (`en_US` + `en_US_2026`)
 * so raw 2005 web-crawl noise is stripped while preserving base-36 `en-bigrams.txt` word IDs.
 */
fun interface LexiconFilter {
    fun classify(wordLower: String): LexiconWordTier

    /**
     * Enumerates clean lowercase standard English words from the underlying Hunspell dictionary
     * so tap/merged-key indexing covers the full dictionary rather than only the 2005 `en-30k` slice.
     */
    fun forEachStandardWord(minLen: Int, maxLen: Int, action: (String) -> Unit) {}

    companion object {
        /** Legacy unfiltered pass-through retained strictly for offline A/B baseline comparisons. */
        val UNFILTERED: LexiconFilter = LexiconFilter { LexiconWordTier.STANDARD }

        internal fun fromHunspell(
            primary: HunspellDictionary,
            dict2026: HunspellDictionary?,
        ): LexiconFilter {
            // Canonical base dictionary is en_US_2026 when loaded (matching Web McPhee and McPheeEngine),
            // falling back to primary only if en_US_2026 is absent.
            val active = dict2026 ?: primary
            return object : LexiconFilter {
                override fun classify(wordLower: String): LexiconWordTier {
                    val cleanLower = active.isSuggestable(wordLower)
                    return when {
                        cleanLower -> LexiconWordTier.STANDARD
                        active.isNoSuggestLower(wordLower) -> LexiconWordTier.NO_SUGGEST
                        wordLower in LexiconConstants.MODERN_WORDS || wordLower in LexiconConstants.ALLOW_LEN2 ->
                            LexiconWordTier.STANDARD
                        active.hasCapitalizedForm(wordLower) -> LexiconWordTier.PROPER_NOUN
                        else -> LexiconWordTier.REJECTED
                    }
                }

                override fun forEachStandardWord(minLen: Int, maxLen: Int, action: (String) -> Unit) {
                    active.forEachSuggestableWord(minLen = minLen, maxLen = maxLen, action = action)
                }
            }
        }
    }
}

/**
 * Shared lexicon filters, curated contraction tables, and QWERTY key metrics used by both
 * [SwipeDecoder] and [com.fuseki.mcpheekeyboard.suggest.TapWordSuggester].
 */
object LexiconConstants {

    val ALLOW_LEN2: Set<String> = hashSetOf(
        "of", "to", "in", "is", "on", "by", "it", "or", "be", "at",
        "as", "an", "we", "us", "if", "my", "do", "no", "he", "up",
        "so", "am", "me", "go", "oh", "ok", "hi", "ad", "ah", "eh",
        "ex", "ha", "id", "ox", "pi", "uh", "um", "ya", "yo", "tv",
        "pm", "mr", "ms", "dr", "vs",
    )

    val ALLOW_VOWELLESS: Set<String> = hashSetOf("mrs", "hmm", "nth", "shh", "psst")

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

    val SKIP_STRIPPED: Set<String> = hashSetOf(
        "dont", "im", "didnt", "youre", "ive", "doesnt", "isnt", "theres",
        "theyre", "wasnt", "couldnt", "wouldnt", "shouldnt", "havent", "arent",
        "whats", "weve", "youve", "youll", "theyve", "hasnt", "hadnt",
        "werent", "whos", "thats", "hes", "shes", "heres", "youd", "theyll",
        "theyd", "itll", "thatll", "couldve", "wouldve", "shouldve", "mightve",
        "mustve", "aint", "yall", "whod", "wholl", "thatd", "therell", "whove",
        "mustnt", "neednt", "mightnt", "oclock", "maam",
    )

    val CONTRACTION_BY_LETTERS: Map<String, ContractionSpec>
        get() = ensureContractionsCache().second

    // Non-word typos and concatenated run-ons present in raw web n-grams (en-30k.txt)
    // that must never masquerade as valid English words.
    val WEB_TYPO_TOKENS: Set<String> = hashSetOf(
        "ofthe", "inthe", "tothe", "onthe", "forthe", "andthe", "atthe", "bythe",
        "fromthe", "withthe", "alot", "thankyou", "infront", "aswell",
        "teh", "hte", "taht", "thsi", "tihs", "adn", "jsut", "waht", "wiht", "thier",
        "woudl", "coudl", "shoudl", "beleive", "untill", "wierd", "becuase",
        "tommorow", "tommorrow", "recieve", "recieved", "recieving", "speling",
        "writting", "canot", "definately", "goverment", "mispelled", "somthing",
        "pleae", "yuor", "hteir", "seperate", "occured", "accomodate",
        "tht", "nad", "yuo", "abotu", "ahve", "hvae", "cna", "wnat", "knwo",
        "lkie", "tme", "helpsearchmemberscalendar",
    )

    // High-frequency everyday & modern English words absent from the vendored 2005 en-30k.txt snapshot.
    val CORE_MISSING_WORDS: List<Pair<String, Int>> = listOf(
        "cannot" to 260,
        "backspace" to 3_800,
        "rearrange" to 4_200,
        "rearranged" to 4_800,
        "rearranging" to 5_200,
        "swipe" to 3_600,
        "swiped" to 4_500,
        "swiping" to 4_600,
        "autocorrect" to 4_400,
        "qwerty" to 4_800,
        "screenshot" to 3_400,
        "screenshots" to 3_900,
        "unplug" to 5_000,
        "dropdown" to 5_400,
        "tooltip" to 5_800,
        "trackpad" to 5_600,
        "chatbot" to 5_200,
        "roadmap" to 5_000,
        "workflow" to 4_200,
        "sidebar" to 4_600,
        "checkbox" to 5_400,
        "hotkey" to 5_800,
        "keycap" to 6_200,
        "keycaps" to 6_400,
        "superkey" to 6_600,
        "relayout" to 6_800,
    )

    /** Trimmed modern supplement derived directly from `spec/rules.json`. */
    val MODERN_WORDS: Set<String>
        get() = McPheeSpec.get().modernAllLowercase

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

    fun hasVowel(word: String): Boolean {
        for (c in word) {
            if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y') {
                return true
            }
        }
        return false
    }

    fun isFilteredLexiconWord(word: String): Boolean {
        if (word.length < 2) return false
        if (word.length == 2 && !ALLOW_LEN2.contains(word)) return false
        if (word.length >= 3 && !hasVowel(word) && !ALLOW_VOWELLESS.contains(word)) return false
        if (SKIP_STRIPPED.contains(word) || WEB_TYPO_TOKENS.contains(word)) return false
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
