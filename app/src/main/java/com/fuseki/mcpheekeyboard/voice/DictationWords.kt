package com.fuseki.mcpheekeyboard.voice

import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.mcphee.forEachMatch
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.hasInnerCapital
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import java.util.Locale

/** How many words of a list for the recognizer came from where. A word with several sources counts for the first. */
data class WordSources(
    /** The dictation so far and the text in the field. */
    val text: Int = 0,
    /** Put in by the user for words that the recognizer missed. */
    val mended: Int = 0,
    val saved: Int = 0,
    /** Learned from the user's typing. */
    val learned: Int = 0,
)

/** The user's words for the recognizer, each once and as the user writes it. */
data class DictationWords(val list: List<String> = emptyList(), val sources: WordSources = WordSources())

/**
 * Picks unusual words from non-withheld surrounding text, mended dictation corrections, saved
 * personal dictionary words, and learned words for Gemini Transcribe Live's `customVocabulary`.
 * Ordinary words stay out so they do not crowd out personal terms within the 1,000-term cap;
 * synced address-book contact names stay excluded from cloud vocabulary.
 */
internal class DictationWordPicker(
    /** Whether a word in lowercase is a common one. */
    private val isCommon: (String) -> Boolean,
    /** How the dictionary writes a word given in lowercase, null when it lacks the word. */
    private val dictionaryForm: (String) -> String?,
    private val knowledge: PersonalKnowledgeSnapshot,
    model: PersonalTypingModel,
) {
    private val model = model.without(knowledge.removedWords)

    /**
     * The list in priority order: words of the dictation so far ([spoken]) and of the non-withheld
     * field text (nearest to the cursor first), then words typed over misheard dictations (newest
     * first), then saved personal dictionary words, then learned words (most used first).
     */
    fun pick(spoken: String, textBefore: String, textAfter: String): DictationWords {
        val keys = HashSet<String>()
        val list = ArrayList<String>()
        fun add(words: List<String>): Int {
            val before = list.size
            for (raw in words) {
                if (list.size == GeminiTranscribeProtocol.MAX_CUSTOM_VOCABULARY) break
                val word = raw.trim()
                val key = word.lowercase(Locale.US)
                if (key in knowledge.removedWords || key in knowledge.ignoredWords || key in keys) continue
                if (isUnusual(word)) {
                    keys.add(key)
                    list.add(word)
                }
            }
            return list.size - before
        }
        val textCount = add(wordsOf(spoken).asReversed() + wordsOf(textBefore).asReversed() + wordsOf(textAfter))
        val mendedCount = add(model.mendedWords.map { formOf(bare(it), capitalMayBeAutomatic = true) }.filterNot(::isTypo))
        val savedCustomCount = add(knowledge.customWords.values.toList())
        val learnedCount = add(
            model.wordsOfSeveralTexts.filterNot { it in knowledge.ignoredWords }
                .map { formOf(it, capitalMayBeAutomatic = false) },
        )
        val sources = WordSources(
            text = textCount,
            mended = mendedCount,
            saved = savedCustomCount,
            learned = learnedCount,
        )
        return DictationWords(list, sources)
    }

    /** The words of [text] outside links, addresses and code. */
    private fun wordsOf(text: String): List<String> {
        val blanked = StringBuilder(text)
        for ((start, end) in McPheeSpec.coreExclusionSpans(text)) {
            for (i in start until end) blanked[i] = ' '
        }
        val prose = blanked.toString()
        val words = ArrayList<String>()
        WORD.forEachMatch(prose) { start, end ->
            words += formOf(bare(prose.substring(start, end)), capitalMayBeAutomatic = PersonalTypingModel.startsSentence(prose, start))
        }
        return words.filterNot(::isTypo)
    }

    /** [word] without the ending of `Anna's` or `Anna'll`. */
    private fun bare(word: String): String = word.replace('\u2019', '\'').trim('\'', '-').replace(ENDING, "")

    /**
     * How the user writes [word]: as saved in the personal dictionary or learned, else as it stands
     * here with a capital of the user's own, else as the dictionary has it. All capitals, or a
     * first one where a sentence starts, say nothing about the word.
     */
    private fun formOf(word: String, capitalMayBeAutomatic: Boolean): String {
        val lower = word.lowercase(Locale.US)
        (knowledge.customWords[lower] ?: model.displayForLearnedWord(lower))?.let { return it }
        val ownCapital = word.any { it.isLowerCase() } && (hasInnerCapital(word) || (word[0].isUpperCase() && !capitalMayBeAutomatic))
        return if (ownCapital) word else dictionaryForm(lower) ?: word
    }

    /**
     * Not a common word, or one with a digit or a capital inside. What begins with a digit is a number (`2nd`, `10am`), and
     * a word with a hyphen is as unusual as its parts, without syllables like `re-` and `co-`.
     */
    private fun isUnusual(word: String): Boolean {
        if (word.length < 2 || !word[0].isLetter()) return false
        val parts = word.split('-')
        return word.any { it.isDigit() } || parts.any { hasInnerCapital(it) && it.any(Char::isLowerCase) } ||
            parts.any { (parts.size == 1 || it.length > 2) && !isCommon(it.lowercase(Locale.US)) }
    }

    private fun isTypo(word: String): Boolean =
        word.lowercase(Locale.US).let { it in LexiconConstants.WEB_TYPO_TOKENS || TRIPLED.containsMatchIn(it) }

    private companion object {
        val WORD = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}'\u2019-]*""")
        val ENDING = Regex("""'(s|d|m|ll|re|ve)$""", RegexOption.IGNORE_CASE)
        val TRIPLED = Regex("""(.)\1\1""")
    }
}
