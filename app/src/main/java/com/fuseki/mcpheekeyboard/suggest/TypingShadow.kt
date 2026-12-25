package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner

/**
 * The end of the field text before the caret, as the keyboard keeps it while typing forward
 * without reading the field: the last [TAIL_CHARS] characters, the same span a field read takes.
 *
 * Everything the keyboard derives from it uses the functions a field read uses on the same text:
 * the active word is [TapWordSuggester.extractActiveWord]'s (so a run attached to a digit, a `_` or an
 * accented letter, such as `1990s`, a run over the word length limit, or one without a letter is no
 * word; a punctuated personal form such as `w/o` or `/sig` is one word), and a
 * suggestion binding expects the literal text before the word
 * ([TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix]).
 */
class TypingShadow {
    private val tail = StringBuilder(TAIL_CHARS + 32)

    /** True when field text may come before [tail]: the read filled its span, or typing pushed text out. */
    private var mayHaveTextBefore = false

    /** The [end] of the text before the caret at one moment, or [isAll] of it. */
    data class Snapshot(val end: String, val isAll: Boolean) {
        /** Whether it is what stands before a caret, where [textBefore] was read. An app may turn its letters into capitals. */
        fun isIn(textBefore: String): Boolean =
            textBefore.endsWith(end, ignoreCase = true) && (!isAll || textBefore.length == end.length)

        /** Whether both can be the text before one place: more of it may have been known one time than the other. */
        fun isSamePlace(other: Snapshot): Boolean = if (end.length <= other.end.length) isIn(other.end) else other.isIn(end)
    }

    val snapshot: Snapshot get() = Snapshot(tail.toString(), isAll = !mayHaveTextBefore)

    /** The character just before the caret; null when nothing is known before it. */
    val lastChar: Char? get() = tail.lastOrNull()

    /** The run of word characters just before the caret, a word or not. */
    val run: String get() = tail.substring(TapWordSuggester.wordRunStart(tail))

    val hasRun: Boolean get() = tail.isNotEmpty() && TapWordSuggester.wordRunStart(tail) < tail.length

    /** Whether [textBefore], the field text before the caret, ends with the text kept here; an app may turn its letters into capitals. */
    fun endsText(textBefore: String): Boolean = textBefore.endsWith(tail, ignoreCase = true)

    /**
     * True when this text settles the active word and the text a binding expects before it, as a
     * field read would. Typing forward keeps it so; Backspace can trim a long run until the word
     * would need text from before the kept span, or until one of [formIndex]'s punctuated forms could
     * begin there, and then the field must be read again.
     */
    fun isSettled(formIndex: PersonalFormIndex): Boolean {
        if (!mayHaveTextBefore) return true
        val start = TapWordSuggester.wordRunStart(tail)
        val hasWord = start >= TextEditPlanner.ActiveSuggestionBinding.BEFORE_SUFFIX_MAX_CHARS ||
            tail.length - start > TapWordSuggester.MAX_ACTIVE_WORD_CHARS
        if (!hasWord) return false
        return tail.length >= TAIL_CHARS || formIndex.punctuatedProtectedForms().none { it.length >= tail.length }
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
    fun replaceWord(word: String, replacement: CharSequence, formIndex: PersonalFormIndex) {
        check(activeWord(formIndex) == word) { "TYPING_SHADOW_WORD_MISMATCH" }
        tail.setLength(tail.length - word.length)
        type(replacement)
    }

    fun clear() {
        tail.setLength(0)
        mayHaveTextBefore = false
    }

    /** Takes [textBefore], the field text before the caret. */
    fun syncFrom(textBefore: String) {
        clear()
        type(textBefore.takeLast(TAIL_CHARS))
        // A read shorter than its span reached the start of the field.
        mayHaveTextBefore = textBefore.length >= TAIL_CHARS
    }

    /**
     * The active word before the caret, or null when the run there is no word. A punctuated personal
     * form of [formIndex] ending at the caret is the word.
     */
    fun activeWord(formIndex: PersonalFormIndex): String? {
        check(isSettled(formIndex)) { "TYPING_SHADOW_UNSETTLED" }
        return TapWordSuggester.extractActiveWord(tail.toString(), "", formIndex)?.word
    }

    /** Text immediately before the active word in the kept tail. */
    fun textBeforeActiveWord(formIndex: PersonalFormIndex): String {
        val word = activeWord(formIndex)
        val start = if (word != null) tail.length - word.length else TapWordSuggester.wordRunStart(tail)
        return tail.substring(0, start)
    }

    /**
     * The text a suggestion binding for the active word expects before it: the same span a field
     * read captures, taken from this text. Null when there is no active word.
     */
    fun bindingBeforeSuffix(formIndex: PersonalFormIndex): String? {
        val word = activeWord(formIndex) ?: return null
        return TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(tail.toString(), word.length)
    }

    companion object {
        /** As many characters as a suggestion refresh reads before the caret to find the active word. */
        const val TAIL_CHARS = 64

        /**
         * True when [word], the active word just before the caret, is still the word there in the
         * field: [liveBefore] ends with its letters, which an app may turn into capitals, under the same
         * rule ([TapWordSuggester.extractActiveWord]) and [liveAfter] does not continue or join it.
         * With an [end], the Space or mark that ended the word still stands between it and the caret.
         */
        fun matchesLiveText(
            word: String,
            liveBefore: String,
            liveAfter: String,
            formIndex: PersonalFormIndex,
            end: String = "",
        ): Boolean {
            if (!liveBefore.endsWith(end)) return false
            val live = TapWordSuggester.extractActiveWord(liveBefore.removeSuffix(end), end + liveAfter, formIndex) ?: return false
            return live.word.equals(word, ignoreCase = true) && live.charsAfterCursor == 0
        }
    }
}
