package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import java.util.Locale

/**
 * Thin handle identifying whether a Rust `SwipeDecoder` / `TapWordSuggester` should filter its
 * lexicon through a native `HunspellDict` handle (`hunspellHandle > 0`) or run unfiltered (`0L`).
 */
class LexiconFilter private constructor(
    internal val hunspellHandle: Long,
) {
    companion object {
        val UNFILTERED = LexiconFilter(0L)

        internal fun fromHunspell(dict: HunspellDictionary): LexiconFilter =
            LexiconFilter(dict.nativeHandle)
    }
}

/** Shared asset path constants and minimal pure-data helpers for lexicon assets. */
object LexiconConstants {
    const val WEB_LIST = "en-30k-unverified.txt"

    val WEB_TYPO_TOKENS: Set<String>
        get() = McPheeSpec.webTypoTokens

    fun parseWordList(text: String): List<String> {
        val out = ArrayList<String>(32_000)
        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            out.add(trimmed.lowercase(Locale.US))
        }
        return out
    }

    fun parseCommonNames(text: String): List<String> {
        val out = ArrayList<String>(10_000)
        val seen = HashSet<String>(12_000)
        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val low = trimmed.lowercase(Locale.US)
            if (seen.add(low)) out.add(trimmed)
        }
        return out
    }

    fun nameLettersKey(display: String): String =
        display.lowercase(Locale.US).filter { it in 'a'..'z' }
}
