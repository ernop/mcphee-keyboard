package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import kotlinx.serialization.Serializable
import java.util.Locale

/** [word] as the word lists have it: in lowercase, with straight apostrophes. */
internal fun lettersOf(word: String): String = word.replace('\u2019', '\'').lowercase(Locale.US)

/** One key types the apostrophe and the quote mark. */
internal fun isApostrophe(ch: Char): Boolean = ch == '\'' || ch == '\u2019'

/** The words that the user has said in this field are right as typed: by taking back what was written for them, or by a tap. */
class KeptWords {
    private val letters = HashSet<String>()

    val words: Set<String> get() = letters

    fun add(word: String) {
        letters.add(lettersOf(word))
    }

    /** Quote marks round a word are no part of it. */
    operator fun contains(word: String): Boolean = lettersOf(word).trim('\'').let { inside -> letters.any { it.trim('\'') == inside } }

    fun clear() = letters.clear()
}

/**
 * A word before the caret, with all that its end goes by besides what the keyboard has learned. The row of
 * suggestions asks it while the word is typed, and the key that ends the word asks it again: an equal question
 * is not worked out twice, so what the row marks is what is written.
 */
data class WordQuestion(
    /** As it stands in the field. */
    val word: String,
    /** The word before it in the sentence ([PersonalTypingModel.contextOf]). */
    val previous: String,
    /** One for each of its characters ([TapStreamBuffer.pressesOf]), or none when nothing is known of them. */
    val presses: List<TapStreamBuffer.Entry>,
    /** False where Space leaves every word as typed. */
    val mayChange: Boolean,
    /** One of the [KeptWords] of this field. */
    val kept: Boolean,
    /** Every word starts with a capital here, so one at the start says nothing about the word. */
    val automaticCapitals: Boolean,
    /** Whether the user's automatic shorthands are written out. */
    val expandsShorthands: Boolean,
    val profile: String,
    /** The saved forms and shorthands by which [word] was cut out of the text: `w/o` is one word only while it is saved. */
    val forms: PersonalFormIndex,
) {
    init {
        check(presses.isEmpty() || presses.size == word.length) { "PRESSES_DO_NOT_MATCH_WORD" }
    }

    /** The same about the letters from [from] until [until] alone. */
    internal fun part(from: Int, until: Int) =
        copy(word = word.substring(from, until), presses = if (presses.isEmpty()) presses else presses.subList(from, until))

    internal operator fun plus(other: WordQuestion) = copy(word = word + other.word, presses = presses + other.presses)
}

/** What the end of a word makes of it ([TapWordSuggester.decide]). */
class WordDecision(
    val question: WordQuestion,
    /** The words that could be meant, best first, without completions. What takes the place of the letters is marked. */
    val candidates: List<TapSuggestion>,
    /** Null when the rule was not asked: the letters stand whatever else fits, or something else is certain. */
    val verdict: RuleVerdict?,
    row: () -> List<TapSuggestion>,
) {
    /** What takes the place of the letters; null when they stay as typed. */
    val change: TapSuggestion? get() = candidates.firstOrNull()?.takeIf { it.autoCommit }

    /** What stands in the field once the word has ended. */
    val written: String get() = change?.word ?: question.word

    /**
     * The row of suggestions: [change], marked, then the letters it takes the place of; or, where they stay, the best
     * words with none marked. Words the letters could become are among them. Worked out when it is first asked for.
     */
    val row: List<TapSuggestion> by lazy(row)

    /** The same about [question], whose word has marks round the one that was decided: [around] puts them there. */
    internal fun within(question: WordQuestion, around: (String) -> String): WordDecision {
        fun marked(words: List<TapSuggestion>) = words.map { it.copy(word = around(it.word), label = around(it.label)) }
        return WordDecision(question, marked(candidates), verdict?.let { it.copy(letters = around(it.letters), other = it.other?.let(around)) }) { marked(row) }
    }
}

/** How the rule decided about a word, as it is recorded to compare it with a replay of the same typing. */
@Serializable
data class RuleVerdict(
    /** [MeantWordRule.version]. */
    val version: String,
    /** What stands if the letters are left. */
    val letters: String,
    /** The likeliest other word; null when no other fits. */
    val other: String?,
    /** How far [other] is ahead of the letters, less the lead it needs: above 0 it takes their place. */
    val margin: Float?,
    /** How likely the word chosen is the one that was meant, among all that fit. */
    val chance: Float,
)
