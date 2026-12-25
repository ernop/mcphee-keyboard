package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import java.util.Locale

/** One thing that the row of suggestions offers about the word at the caret. */
sealed interface WordChip {
    /** Writes a word in its place. */
    data class Word(val suggestion: TapSuggestion) : WordChip

    /** Saves [letters] as a word of the user's own. */
    data class Save(val letters: String) : WordChip

    /** Writes [letters] with a capital in its place; [label] is what the chip shows. */
    data class Capital(val letters: String, val label: String) : WordChip
}

/**
 * The row of suggestions about the word at the caret: the words that [TapWordSuggester.decide] gives, in their order, and
 * where the letters touched and the ways to save and to capitalize a word that is in no list stand among them.
 */
data class WordRow(
    /** From the right end on, which is where the word stands that Space writes in place of the letters. */
    val chips: List<WordChip>,
    /** The letters touched, where they stand behind as many of the [chips] as can be seen together with them. */
    val touched: TapSuggestion? = null,
) {
    /** What a tap can write. */
    val words: List<String> get() = chips.mapNotNull { (it as? WordChip.Word)?.suggestion?.word } + listOfNotNull(touched?.word)

    companion object {
        /**
         * The row for [decision], about a word typed on [board].
         *
         * With one letter on each key, the letters touched are what was typed, and they stay where [decision] has them, beside
         * the marked word. Where keys carry several, they mostly spell nothing: they cost no word its place, unless none fits
         * the keys pressed. Then it is likely a name, spelled out on them, and all that makes one of them stands there too.
         */
        fun of(decision: WordDecision, board: KeyGeometry, engine: TapWordSuggester): WordRow {
            val question = decision.question
            val forms = question.forms
            val words = decision.row.map(WordChip::Word)

            fun isListed(letters: String) = engine.isVerifiedWord(letters) || forms.exactProtectedDisplay(letters) != null
            fun toSave(letters: String) = WordChip.Save(letters).takeUnless { isListed(letters) }
            fun toCapitalize(letters: String) = TextEditPlanner.capitalizeChipLabel(letters)
                ?.takeUnless { isListed(letters) || words.take(2).any { it.suggestion.word == letters.replaceFirstChar { ch -> ch.titlecase(Locale.US) } } }
                ?.let { WordChip.Capital(letters, it) }

            val shown = question.word
            if (!board.hasMergedKeys) {
                return WordRow(words.take(2) + listOfNotNull(toCapitalize(shown)) + words.drop(2) + listOfNotNull(toSave(shown)))
            }
            val touched = question.touched
            fun isWord(letters: String) = engine.isKnownWord(letters) || forms.exactProtectedDisplay(letters) != null
            // A word that they spell has its own place among the others, and so have they where Space writes them.
            val hasPlace = words.any { it.suggestion.word == touched && (it.suggestion.autoCommit || isWord(touched)) }
            val chip = TapSuggestion(touched, autoCommit = false, kind = TapSuggestion.Kind.LITERAL).takeUnless { touched == shown || hasPlace }
            val others = if (chip == null) words else words.filterNot { it.suggestion.word == touched }
            val fits = isWord(touched) || isWord(shown) ||
                others.any { it.suggestion.word != shown && it.suggestion.word != touched && goesOnFrom(it.suggestion.word, question, board) }
            val ofShown = if (engine.isUndecidedWord(decision)) emptyList() else listOfNotNull(toCapitalize(shown), toSave(shown))
            if (fits) return WordRow(others + ofShown, touched = chip)

            val marked = others.takeWhile { it.suggestion.autoCommit }
            val ofTouched = listOfNotNull(chip?.let(WordChip::Word), toCapitalize(touched), toSave(touched))
            return WordRow(marked + ofTouched + others.drop(marked.size) + (if (touched == shown) emptyList() else ofShown))
        }

        /** Whether [word] begins with a letter of every key pressed, or with the letters that were read for them. */
        private fun goesOnFrom(word: String, question: WordQuestion, board: KeyGeometry): Boolean {
            val touched = lettersOf(question.touched)
            // Nobody has to type the marks of a word.
            val letters = lettersOf(word).let { if (touched.all(Char::isLetter)) it.filter(Char::isLetter) else it }
            if (letters.length < touched.length) return false
            val asTouched = question.asTouched()
            return letters.startsWith(lettersOf(question.word)) ||
                TypedLetters.of(touched, asTouched.presses, board, question.lettersFollow).reads(letters, touched)
        }
    }
}

/** Whether the [letters] that stand for the word of [decision] on the screen, or were touched for it, say no more than which keys were pressed. */
internal fun TapWordSuggester.isUndecidedWord(decision: WordDecision, letters: WordQuestion = decision.question): Boolean =
    isUndecidedWord(letters.word, letters.presses, letters.lettersFollow, decision.row.map(TapSuggestion::word))
