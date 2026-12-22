package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper

/**
 * The run of word characters before the caret that the keyboard keeps while typing forward
 * without reading the field, with the character just before the run.
 *
 * The run is an active word only as [TapWordSuggester.extractActiveWord] judges the same text,
 * so the keyboard never suggests for or auto-corrects a run that a field read would not call a
 * word: one attached to a digit or `_` (`1990s`, `x_y`), one over the word length limit, or one
 * without a letter.
 */
class ShadowWordRun {
    private val run = StringBuilder(32)

    /** The character before the run; null when the run starts the text. */
    private var before: Char? = null

    val isEmpty: Boolean get() = run.isEmpty()

    /** The run as typed, a word or not. */
    val text: String get() = run.toString()

    /** Adds [ch], a word character typed right after [lastChar] (null at the start of the text). */
    fun append(ch: Char, lastChar: Char?) {
        if (run.isEmpty()) before = lastChar
        run.append(ch)
    }

    fun removeLast() {
        check(run.isNotEmpty()) { "SHADOW_RUN_EMPTY" }
        run.setLength(run.length - 1)
    }

    fun clear() {
        run.setLength(0)
        before = null
    }

    /**
     * Takes the run that ends [textBefore], the field text before the caret, and returns the word
     * before that run, as [TapWordSuggester.extractActiveWord] gives it for a run that is a word.
     * It is the word before the run even when the run is no word yet, because Backspace can trim
     * the run into one (a run over the length limit) without another field read.
     */
    fun syncFrom(textBefore: String): String? {
        val start = TapWordSuggester.wordRunStart(textBefore)
        run.setLength(0)
        run.append(textBefore, start, textBefore.length)
        before = if (start > 0) textBefore[start - 1] else null
        return SwipeTextHelper.extractPreviousWord(textBefore.substring(0, start))
    }

    /** The active word the run is, or null when it is no word. */
    fun activeWord(): String? {
        if (run.isEmpty()) return null
        val textBefore = before?.let { "$it$run" } ?: run.toString()
        return TapWordSuggester.extractActiveWord(textBefore, "")?.word
    }

    companion object {
        /**
         * True when [word], the active word just before the caret, is still the word there in the
         * field: [liveBefore] ends with it under the same rule ([TapWordSuggester.extractActiveWord])
         * and [liveAfter] does not continue or join it.
         */
        fun matchesLiveText(word: String, liveBefore: String, liveAfter: String): Boolean {
            val live = TapWordSuggester.extractActiveWord(liveBefore, liveAfter) ?: return false
            return live.word == word && live.charsAfterCursor == 0
        }

        /**
         * The text a suggestion binding for [word], typed after [previousWord] with the caret at
         * [caret], expects before the word: the previous word and a space, nothing at the start of
         * the field, or null when neither is known.
         */
        fun bindingBeforeSuffix(previousWord: String?, word: String, caret: Int?): String? = when {
            !previousWord.isNullOrEmpty() -> "$previousWord ".takeLast(TextEditPlanner.ActiveSuggestionBinding.BEFORE_SUFFIX_MAX_CHARS)
            caret != null && caret == word.length -> ""
            else -> null
        }
    }
}
