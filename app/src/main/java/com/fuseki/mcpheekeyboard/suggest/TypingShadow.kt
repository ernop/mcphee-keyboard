package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper

/**
 * The end of the field text before the caret, as the keyboard keeps it while typing forward
 * without reading the field: the last [TAIL_CHARS] characters, the same span a field read takes.
 *
 * Everything the keyboard derives from it uses the functions a field read uses on the same text:
 * the active word is [TapWordSuggester.extractActiveWord]'s (so a run attached to a digit or `_`
 * such as `1990s`, a run over the word length limit, or one without a letter is no word), and a
 * suggestion binding expects the literal text before the word
 * ([TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix]).
 */
class TypingShadow {
    private val tail = StringBuilder(TAIL_CHARS + 32)

    /** True when field text may come before [tail]: the read filled its span, or typing pushed text out. */
    private var mayHaveTextBefore = false

    /** The character just before the caret; null when nothing is known before it. */
    val lastChar: Char? get() = tail.lastOrNull()

    /** The run of word characters just before the caret, a word or not. */
    val run: String get() = tail.substring(TapWordSuggester.wordRunStart(tail))

    val hasRun: Boolean get() = tail.isNotEmpty() && TapWordSuggester.wordRunStart(tail) < tail.length

    /**
     * True when this text settles the active word and the text a binding expects before it, as a
     * field read would. Typing forward keeps it so; Backspace can trim a long run until the word
     * would need text from before the kept span, and then the field must be read again.
     */
    val isSettled: Boolean get() {
        if (!mayHaveTextBefore) return true
        val start = TapWordSuggester.wordRunStart(tail)
        return start >= TextEditPlanner.ActiveSuggestionBinding.BEFORE_SUFFIX_MAX_CHARS ||
            tail.length - start > TapWordSuggester.MAX_ACTIVE_WORD_CHARS
    }

    /** Adds [text], inserted at the caret. */
    fun type(text: CharSequence) {
        tail.append(text)
        if (tail.length > TAIL_CHARS) {
            tail.delete(0, tail.length - TAIL_CHARS)
            mayHaveTextBefore = true
        }
    }

    fun deleteLast() {
        check(tail.isNotEmpty()) { "TYPING_SHADOW_EMPTY" }
        tail.setLength(tail.length - 1)
    }

    /** Replaces [word], the active word before the caret, with [replacement], as an auto-correction does. */
    fun replaceWord(word: String, replacement: CharSequence) {
        check(activeWord() == word) { "TYPING_SHADOW_WORD_MISMATCH" }
        tail.setLength(tail.length - word.length)
        type(replacement)
    }

    fun clear() {
        tail.setLength(0)
        mayHaveTextBefore = false
    }

    /**
     * Takes [textBefore], the field text before the caret, and returns the word before the run
     * that ends it, as [TapWordSuggester.extractActiveWord] gives it for a run that is a word. It is
     * the word before the run even when the run is no word yet, because Backspace can trim the run
     * into one (a run over the length limit) without another field read.
     */
    fun syncFrom(textBefore: String): String? {
        clear()
        type(textBefore.takeLast(TAIL_CHARS))
        // A read shorter than its span reached the start of the field.
        mayHaveTextBefore = textBefore.length >= TAIL_CHARS
        return SwipeTextHelper.extractPreviousWord(textBefore.substring(0, TapWordSuggester.wordRunStart(textBefore)))
    }

    /** The active word before the caret, or null when the run there is no word. */
    fun activeWord(): String? {
        check(isSettled) { "TYPING_SHADOW_UNSETTLED" }
        return if (hasRun) TapWordSuggester.extractActiveWord(tail.toString(), "")?.word else null
    }

    /** Text immediately before the active word in the kept tail, for local clause grammar scoring. */
    fun textBeforeActiveWord(): String {
        val start = TapWordSuggester.wordRunStart(tail)
        return if (start > 0) tail.substring(0, start) else ""
    }

    /**
     * The text a suggestion binding for the active word expects before it: the same span a field
     * read captures, taken from this text. Null when there is no active word.
     */
    fun bindingBeforeSuffix(): String? {
        val word = activeWord() ?: return null
        return TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(tail.toString(), word.length)
    }

    companion object {
        /** As many characters as a suggestion refresh reads before the caret to find the active word. */
        const val TAIL_CHARS = 64

        /**
         * True when [word], the active word just before the caret, is still the word there in the
         * field: [liveBefore] ends with it under the same rule ([TapWordSuggester.extractActiveWord])
         * and [liveAfter] does not continue or join it.
         */
        fun matchesLiveText(word: String, liveBefore: String, liveAfter: String): Boolean {
            val live = TapWordSuggester.extractActiveWord(liveBefore, liveAfter) ?: return false
            return live.word == word && live.charsAfterCursor == 0
        }
    }
}
