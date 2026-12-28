package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
data class McPheeWordAncestry(
    val code: String = "",
    val label: String = "",
    val group: String = "",
    val germanic: Boolean = false,
    val deepCode: String = "",
    val deepLabel: String = "",
    val ancestry: String = "",
)

@Serializable
data class McPheeSynonymItem(
    val text: String,
    val lemma: String,
    val code: String,
    val label: String,
    val deepCode: String = "",
    val ancestry: String = "",
)

@Serializable
data class McPheeSynonymGroup(
    val id: String,
    val label: String,
    val items: List<McPheeSynonymItem>,
)

@Serializable
data class McPheeSynonymSense(
    val pos: String,
    val posLabel: String,
    val gloss: String,
    val slot: String,
    val groups: List<McPheeSynonymGroup>,
)

@Serializable
data class McPheeSynonymLookup(
    val word: String,
    val lemma: String,
    val slot: String,
    val slotLabel: String,
    val origin: McPheeWordAncestry? = null,
    val senses: List<McPheeSynonymSense> = emptyList(),
)

data class TargetWordSpan(
    val word: String,
    val start: Int,
    val end: Int,
    val prevWord: String,
    val sentence: String,
)

/**
 * UI-side cursor span extraction, casing helper, and LLM prompt builder for the etymology word
 * chooser. All thesaurus parsing, inflection, ancestry, and synonym lookup runs in canonical Rust
 * `mcphee-core` via [McPheeEngine].
 */
object McPheeThesaurus {

    private val ALPHA_WORD_RE = Regex("^[A-Za-z][A-Za-z'\u2019]*$")
    private val ALL_CAPS_RE = Regex("^[A-Z]{2,}$")
    private val TITLE_CASE_RE = Regex("^[A-Z][a-z].*")

    fun matchWordCase(original: String, replacement: String): String {
        var out = when {
            ALL_CAPS_RE.matches(original) -> replacement.uppercase(Locale.US)
            TITLE_CASE_RE.matches(original) && replacement.isNotEmpty() ->
                replacement.substring(0, 1).uppercase(Locale.US) + replacement.substring(1)
            else -> replacement
        }
        if (original.contains('\u2019')) out = out.replace('\'', '\u2019')
        return out
    }

    fun extractTargetWordSpan(text: String, selStart: Int, selEnd: Int): TargetWordSpan? {
        if (text.isEmpty() || selStart < 0 || selEnd < 0) return null
        val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
        val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
        val start: Int
        val end: Int
        if (lo != hi) {
            var s = lo
            var e = hi
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (s >= e) return null
            start = s
            end = e
        } else {
            var s = lo
            var e = lo
            while (s > 0 && isWordChar(text[s - 1])) s--
            while (e < text.length && isWordChar(text[e])) e++
            if (s >= e) return null
            start = s
            end = e
        }
        val word = text.substring(start, end)
        if (!ALPHA_WORD_RE.matches(word)) return null
        var prevEnd = start
        while (prevEnd > 0 && text[prevEnd - 1].isWhitespace()) prevEnd--
        var prevStart = prevEnd
        while (prevStart > 0 && isAsciiWordChar(text[prevStart - 1])) prevStart--
        val prevWord = if (prevStart < prevEnd) {
            text.substring(prevStart, prevEnd).lowercase(Locale.US)
        } else {
            ""
        }
        var sLo = start
        while (sLo > 0 && text[sLo - 1] !in ".!?\n") sLo--
        var sHi = end
        while (sHi < text.length && text[sHi] !in ".!?\n") sHi++
        if (sHi < text.length && text[sHi] in ".!?") sHi++
        val sentence = text.substring(sLo, sHi).trim()
        return TargetWordSpan(word, start, end, prevWord, sentence)
    }

    fun buildContextualSynonymsPrompt(word: String, sentence: String, slotLabel: String): String {
        return buildString {
            appendLine("""Return ONLY valid JSON with keys "germanic", "romance", "greek", and "other".""")
            appendLine("Each key maps to an array of up to 8 single-word English synonyms that fit the exact sense, tense, number, and part of speech of the target word in the given sentence.")
            appendLine("Do not include the target word itself. Do not add markdown or explanations.")
            appendLine("Target word: $word")
            if (slotLabel.isNotBlank()) appendLine("Grammatical form: $slotLabel")
            append("Sentence: $sentence")
        }
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetter() || ch == '\'' || ch == '\u2019'

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch == '\'' || ch == '\u2019'
}
