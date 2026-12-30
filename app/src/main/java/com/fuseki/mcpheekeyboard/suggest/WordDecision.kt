package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import kotlinx.serialization.Serializable
import java.util.Locale

/** [word] as the word lists have it: in lowercase, with straight apostrophes. */
internal fun lettersOf(word: String): String = word.replace('\u2019', '\'').lowercase(Locale.US)

/** Straight or curly apostrophe. */
internal fun isApostrophe(ch: Char): Boolean = ch == '\'' || ch == '\u2019'

/** True when [word] has an uppercase letter after its first letter (e.g. `McPhee`, `iPhone`). */
internal fun hasInnerCapital(word: String): Boolean {
    var seenLetter = false
    for (ch in word) {
        if (ch.isLetter()) {
            if (seenLetter && ch.isUpperCase()) return true
            seenLetter = true
        }
    }
    return false
}

/**
 * A word that could be meant with its evidence, by [Evidence.ordinal]. Its number must be above
 * that of the letters on the screen by more than [lead] for it to be written in their place.
 * For letters that never stay it is endless (`Float.POSITIVE_INFINITY`).
 */
class WordReading(val word: String, val evidence: FloatArray, val lead: Float) {
    operator fun get(kind: Evidence): Float = evidence[kind.ordinal]
}

internal val ODDS_ESTIMATE_NAMES: List<String> = listOf(
    "own pair of words",
    "own word",
    "general pair of words",
    "general word",
    "known word",
    "word of the web list",
    "spelling",
)

/** Whether an app that was given [one] may show [other] for it: a capital, or a curved apostrophe. */
internal fun isSameLetter(one: Char, other: Char): Boolean = one.equals(other, ignoreCase = true) || (isApostrophe(one) && isApostrophe(other))

/** Whether a letter typed behind [text] belongs to what stands there: by a mark as in `x/y`, or the period of an initial as in `B.C`. */
internal fun joinsLetter(text: String): Boolean = when (text.lastOrNull()) {
    null -> false
    '.' -> TapWordSuggester.wordRunStart(text.dropLast(1)) == text.length - 2
    else -> text.last() in "/\\-_+=*&#@%^~<>|$"
}

/**
 * The words that the user has said in this field are right as typed: by taking back what was written for them, or by a tap.
 * Quote marks round a word are no part of it.
 */
class KeptWords {
    private val letters = HashSet<String>()

    /** With the marks that stood round them: so they stand in the field. */
    val words: Set<String> get() = letters

    fun add(word: String) {
        letters.add(lettersOf(word))
    }

    operator fun contains(word: String): Boolean = insideOf(word).let { inside -> letters.any { insideOf(it) == inside } }

    /** Whether [word] is the beginning of one. */
    fun anyBeginsWith(word: String): Boolean = insideOf(word).let { inside -> letters.any { insideOf(it).startsWith(inside) } }

    fun clear() = letters.clear()

    private fun insideOf(word: String): String = lettersOf(word).trim('\'')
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
    /** A letter alone would be one here, and no word: what stands before it joins it ([joinsLetter]), or it stands in quote marks. */
    val isLetterHere: Boolean,
    /** One for each of its characters ([TapStreamBuffer.pressesOf]), or none when nothing is known of them. */
    val presses: List<TapStreamBuffer.Entry>,
    /** False where Space leaves every word as typed; no letter is read otherwise there either. */
    val mayChange: Boolean,
    /** The letters on the screen follow the word while it is typed here ([WordRules.lettersFollow]). */
    val lettersFollow: Boolean,
    /** One of the [KeptWords] of this field. */
    val kept: Boolean,
    /** Every word starts with a capital here, so one at the start says nothing about the word. */
    val automaticCapitals: Boolean,
    /** Whether the user's automatic shorthands are written out. */
    val expandsShorthands: Boolean,
    /** Token-level literal intent (e.g., temporary Spell QWERTY or Caps Lock word boundary lock): no automatic rewrites, splits, or continuation cues. */
    val literal: Boolean = false,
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

    /** The letters of the keys touched, with the capitals and marks of [word]: what would stand in the field had none been read otherwise. */
    val touched: String = touchedLetters(word, presses)

    /** The same with these letters in the field. */
    internal fun asTouched() = copy(word = touched, presses = presses.mapIndexed { i, press -> press.copy(ch = touched[i], wasRead = false) })
}

/** The letters of the keys that the [presses] of [word] touched, or [word] itself when nothing is known of them. */
internal fun touchedLetters(word: String, presses: List<TapStreamBuffer.Entry>): String = if (presses.isEmpty()) word else String(CharArray(word.length) { i ->
    presses[i].key.let { key -> if (isSameLetter(key, word[i])) word[i] else withCaseOf(word[i], key) }
})

/** [ch] as a capital where [other] is one. */
internal fun withCaseOf(other: Char, ch: Char): Char = if (other.isUpperCase()) ch.uppercaseChar() else ch.lowercaseChar()

/**
 * Prefix-continuation summary emitted eagerly by Rust alongside the suggestion row.
 * Key bit positions match [com.fuseki.mcpheekeyboard.swipe.KeyGeometry.keyIndexOf].
 */
@Serializable
data class ContinuationAdvice(
    val exactLongerCount: Int,
    val exactKeys: Int,
    val possibleKeys: Int,
    val allLetterKeys: Int,
) {
    /** True when 1..5 exact longer words remain and narrow to a strict subset of letter keys. */
    val hasCue: Boolean
        get() = exactLongerCount in 1..5 && exactKeys != 0 && (exactKeys and allLetterKeys) != allLetterKeys

    /** True when at least one letter key is also unreachable within 1 edit and safe to fade or donate margin. */
    val hasDeadFade: Boolean
        get() = exactLongerCount in 1..5 && (possibleKeys and allLetterKeys) != allLetterKeys

    fun isExact(keyIndex: Int): Boolean = keyIndex in 0..25 && (exactKeys and (1 shl keyIndex)) != 0

    fun isPossible(keyIndex: Int): Boolean = keyIndex in 0..25 && (possibleKeys and (1 shl keyIndex)) != 0

    fun isUnprotectedDead(keyIndex: Int): Boolean =
        hasDeadFade && keyIndex in 0..25 && ((allLetterKeys and (1 shl keyIndex)) != 0) && !isPossible(keyIndex)
}

/** What the end of a word makes of it ([TapWordSuggester.decide]). */
class WordDecision(
    val question: WordQuestion,
    /** The words that could be meant, best first, without completions. What takes the place of the letters is marked. */
    val candidates: List<TapSuggestion>,
    /** Null when the rule was not asked: the letters stand whatever else fits, or something else is certain. */
    val verdict: RuleVerdict?,
    /** Eager prefix-continuation advice when requested with the suggestion row, or null when ineligible/omitted. */
    val continuation: ContinuationAdvice? = null,
    row: () -> List<TapSuggestion>,
) {
    /** What takes the place of the letters; null when they stay as typed. */
    val change: TapSuggestion? get() = candidates.firstOrNull()?.takeIf { it.autoCommit }

    /** What stands in the field once the word has ended. */
    val written: String get() = change?.word ?: question.word

    /**
     * The row of suggestions: [change], marked, or none marked where the letters stay. Then the letters touched, where others
     * stand on the screen and they say more than which keys were pressed, the letters that [change] takes the place of, and
     * the best other words, also longer ones. Worked out when it is first asked for.
     */
    val row: List<TapSuggestion> by lazy(row)

    /** The same about [question], whose word has marks round the one that was decided: [around] puts them there. */
    internal fun within(question: WordQuestion, around: (String) -> String): WordDecision {
        fun marked(words: List<TapSuggestion>) = words.map { it.copy(word = around(it.word), label = around(it.label)) }
        val verdict = verdict?.let { it.copy(letters = around(it.letters), other = it.other?.let(around)) }
        return WordDecision(question, marked(candidates), verdict, continuation) { marked(row) }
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
    /** How far [other] is ahead of the letters, less the lead it needs: above 0 it takes their place, and always that of a letter that never stays. */
    val margin: Float?,
    /** How likely the word chosen is the one that was meant, among all that fit. */
    val chance: Float,
)
