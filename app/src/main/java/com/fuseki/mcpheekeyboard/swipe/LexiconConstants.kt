package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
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

    companion object {
        /** Legacy unfiltered pass-through retained strictly for offline A/B baseline comparisons. */
        val UNFILTERED: LexiconFilter = LexiconFilter { LexiconWordTier.STANDARD }

        internal fun fromHunspell(
            primary: HunspellDictionary,
            dict2026: HunspellDictionary?,
        ): LexiconFilter = LexiconFilter { wordLower ->
            val cleanLower = primary.isSuggestable(wordLower) || (dict2026?.isSuggestable(wordLower) == true)
            when {
                cleanLower -> LexiconWordTier.STANDARD
                primary.isNoSuggestLower(wordLower) || (dict2026?.isNoSuggestLower(wordLower) == true) ->
                    LexiconWordTier.NO_SUGGEST
                wordLower in LexiconConstants.MODERN_WORDS || wordLower in LexiconConstants.ALLOW_LEN2 ->
                    LexiconWordTier.STANDARD
                primary.hasCapitalizedForm(wordLower) || (dict2026?.hasCapitalizedForm(wordLower) == true) ->
                    LexiconWordTier.PROPER_NOUN
                else -> LexiconWordTier.REJECTED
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

    val CONTRACTIONS: List<ContractionSpec> = listOf(
        ContractionSpec("don't", "dont", 90),
        ContractionSpec("I'm", "im", 110),
        ContractionSpec("it's", "its", 140),
        ContractionSpec("can't", "cant", 180),
        ContractionSpec("that's", "thats", 210),
        ContractionSpec("didn't", "didnt", 230),
        ContractionSpec("you're", "youre", 250),
        ContractionSpec("won't", "wont", 320),
        ContractionSpec("I've", "ive", 330),
        ContractionSpec("doesn't", "doesnt", 350),
        ContractionSpec("isn't", "isnt", 370),
        ContractionSpec("there's", "theres", 390),
        ContractionSpec("they're", "theyre", 420),
        ContractionSpec("we're", "were", 450),
        ContractionSpec("wasn't", "wasnt", 460),
        ContractionSpec("couldn't", "couldnt", 470),
        ContractionSpec("wouldn't", "wouldnt", 480),
        ContractionSpec("let's", "lets", 500),
        ContractionSpec("I'll", "ill", 520),
        ContractionSpec("what's", "whats", 540),
        ContractionSpec("shouldn't", "shouldnt", 560),
        ContractionSpec("haven't", "havent", 580),
        ContractionSpec("aren't", "arent", 600),
        ContractionSpec("I'd", "id", 620),
        ContractionSpec("he's", "hes", 640),
        ContractionSpec("she's", "shes", 660),
        ContractionSpec("we've", "weve", 700),
        ContractionSpec("you've", "youve", 720),
        ContractionSpec("we'll", "well", 750),
        ContractionSpec("you'll", "youll", 760),
        ContractionSpec("they've", "theyve", 780),
        ContractionSpec("where's", "wheres", 790),
        ContractionSpec("hasn't", "hasnt", 800),
        ContractionSpec("here's", "heres", 810),
        ContractionSpec("hadn't", "hadnt", 820),
        ContractionSpec("weren't", "werent", 840),
        ContractionSpec("who's", "whos", 860),
        ContractionSpec("you'd", "youd", 880),
        ContractionSpec("they'll", "theyll", 900),
        ContractionSpec("they'd", "theyd", 920),
        ContractionSpec("it'll", "itll", 940),
        ContractionSpec("that'll", "thatll", 960),
        ContractionSpec("could've", "couldve", 980),
        ContractionSpec("would've", "wouldve", 985),
        ContractionSpec("should've", "shouldve", 990),
        ContractionSpec("might've", "mightve", 1020),
        ContractionSpec("must've", "mustve", 1040),
        ContractionSpec("ain't", "aint", 1060),
        ContractionSpec("y'all", "yall", 1100),
        ContractionSpec("who'd", "whod", 1120),
        ContractionSpec("who'll", "wholl", 1140),
        ContractionSpec("that'd", "thatd", 1160),
        ContractionSpec("there'll", "therell", 1180),
        ContractionSpec("who've", "whove", 1200),
        ContractionSpec("mustn't", "mustnt", 1220),
        ContractionSpec("needn't", "neednt", 1240),
        ContractionSpec("mightn't", "mightnt", 1260),
        ContractionSpec("o'clock", "oclock", 1280),
        ContractionSpec("ma'am", "maam", 1300),
    )

    val SKIP_STRIPPED: Set<String> = hashSetOf(
        "dont", "im", "didnt", "youre", "ive", "doesnt", "isnt", "theres",
        "theyre", "wasnt", "couldnt", "wouldnt", "shouldnt", "havent", "arent",
        "whats", "weve", "youve", "youll", "theyve", "hasnt", "hadnt",
        "werent", "whos", "thats", "hes", "shes", "heres", "youd", "theyll",
        "theyd", "itll", "thatll", "couldve", "wouldve", "shouldve", "mightve",
        "mustve", "aint", "yall", "whod", "wholl", "thatd", "therell", "whove",
        "mustnt", "neednt", "mightnt", "oclock", "maam",
    )

    val CONTRACTION_BY_LETTERS: Map<String, ContractionSpec> =
        CONTRACTIONS.associateBy { it.letters }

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

    // High-frequency everyday English words absent from the vendored en-30k.txt snapshot.
    val CORE_MISSING_WORDS: List<Pair<String, Int>> = listOf(
        "cannot" to 260,
    )

    // Common modern everyday words absent from the bundled 2016 Hunspell / en-30k snapshots (Issue 12).
    val MODERN_WORDS: Set<String> = linkedSetOf(
        "pickleball", "podcast", "podcasts", "podcasting", "screenshot", "screenshots",
        "emoji", "emojis", "onboarding", "vibe", "vibes", "selfie", "selfies",
        "hashtag", "hashtags", "playlist", "playlists", "livestream", "livestreaming",
        "chatbot", "chatbots", "telehealth", "wifi", "bluetooth", "airpods",
        "subagent", "subagents", "unfollow", "meme", "memes", "vlog", "vlogs",
        "clickbait", "cryptocurrency", "cryptocurrencies", "microplastics",
        "contactless", "rideshare", "fintech", "coworking",
        "android", "iphone", "github", "youtube", "reddit", "openai", "chatgpt",
        "spotify", "whatsapp", "gmail", "https", "dns", "sms", "json", "llm", "gpu",
        "config", "wishlist", "haha", "omg", "tbh", "rollback", "throttling",
        "overheating", "bottleneck", "bottlenecks", "whitelist", "gigabytes",
        "megabyte", "terabyte", "reloading", "smoothness", "slowest",
        "barista", "tacos", "ramen", "latte", "quinoa",
    )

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
