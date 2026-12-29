package com.fuseki.mcpheekeyboard.mcphee

import java.text.BreakIterator
import java.util.Locale

/**
 * What one press of a delete key takes away beside the caret, as UTF-16 lengths for `deleteSurroundingText`.
 * Editors implement that call more widely than its code-point form: Google Docs reports success from the
 * code-point form and keeps its text, and `BaseInputConnection` answers that form from its own buffer, an
 * empty stand-in for an editor that keeps its text elsewhere.
 */
internal object Deletion {
    /** How much text to read for one sign: several times the longest emoji there is, and whole flags. */
    const val SIGN_WINDOW = 64

    /**
     * Length of the sign that ends [textBefore], a read of [SIGN_WINDOW]: a composed emoji whole (a skin colour,
     * a flag, a keycap, the people of a family), of any other text the last code point, so that an accent goes
     * before its letter does.
     *
     * Null when the read failed, or when it shows only the second half of a surrogate pair: one unit could split
     * the pair, so nothing may be deleted. An empty read (nothing before the caret) is one unit.
     */
    fun lastSign(textBefore: CharSequence?): Int? {
        val text = textBefore?.toString() ?: return null
        if (text.isEmpty()) return 1
        if (text.length == 1 && text[0].isLowSurrogate()) return null
        val start = signs(text).preceding(text.length)
        return if (isEmoji(text.substring(start))) text.length - start else Character.charCount(text.codePointBefore(text.length))
    }

    /** Length of the sign that starts [textAfter]; see [lastSign]. */
    fun firstSign(textAfter: CharSequence?): Int? {
        val text = textAfter?.toString() ?: return null
        if (text.isEmpty()) return 1
        if (text.length == 1 && text[0].isHighSurrogate()) return null
        val end = signs(text).following(0)
        return if (isEmoji(text.substring(0, end))) end else Character.charCount(text.codePointAt(0))
    }

    /**
     * Length of what a word delete takes from the end of [before] where no word reaches the caret: the spaces, and
     * with them the word before them and its marks, or an emoji. A line break goes by itself, and so do the spaces
     * that begin a line. 0 when there is nothing.
     */
    fun lastWord(before: String): Int {
        val text = before.trimEnd { it.isWhitespace() && it !in LINE_ENDS }
        val spaces = before.length - text.length
        if (text.isEmpty()) return spaces
        if (text.last() in LINE_ENDS) return if (spaces > 0) spaces else if (text.endsWith("\r\n")) 2 else 1
        val marks = text.takeLastWhile(::isMark).length
        val word = TextEditPlanner.findCursorWord(text.dropLast(marks), "")?.charsBefore ?: 0
        return spaces + if (marks + word > 0) marks + word else lastSign(text) ?: 0
    }

    /**
     * Cumulative UTF-16 lengths before the caret for reversible Backspace scrubbing, starting at `0`
     * (cancel) and stepping backward one [lastWord] stop at a time to the start of [before].
     */
    fun wordStopsBefore(before: String): IntArray {
        if (before.isEmpty()) return intArrayOf(0)
        val stops = ArrayList<Int>(16)
        stops.add(0)
        var remaining = before
        var total = 0
        while (remaining.isNotEmpty()) {
            val step = lastWord(remaining)
            if (step <= 0 || step > remaining.length) break
            total += step
            stops.add(total)
            remaining = remaining.substring(0, remaining.length - step)
        }
        return stops.toIntArray()
    }

    private const val LINE_ENDS = "\r\n"

    private fun signs(text: String) = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }

    /** A symbol, alone or with what belongs to it. Other signs become an emoji by a variation selector or a keycap. */
    private fun isEmoji(sign: String) = Character.getType(sign.codePointAt(0)) == Character.OTHER_SYMBOL.toInt() ||
        sign.any { it == '\uFE0F' || it == '\u20E3' }

    private fun isMark(ch: Char) = when (ch.category) {
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION,
        CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
        CharCategory.OTHER_PUNCTUATION, CharCategory.MATH_SYMBOL, CharCategory.CURRENCY_SYMBOL, CharCategory.MODIFIER_SYMBOL,
        -> true
        else -> false
    }
}

/** Which part of the word at the caret a word delete takes. The names are recorded. */
internal enum class WordDeleteMode {
    WHOLE,
    BEFORE_CURSOR,
    AFTER_CURSOR,
    ;

    /** How much goes before and after the caret. Where no word reaches the caret, that is [Deletion.lastWord]. */
    fun lengths(before: String, after: String): Pair<Int, Int> {
        val word = TextEditPlanner.findCursorWord(before, after)
        return when {
            this == AFTER_CURSOR -> 0 to (word?.charsAfter ?: 0)
            this == WHOLE && word != null -> word.charsBefore to word.charsAfter
            word != null && word.charsBefore > 0 -> word.charsBefore to 0
            else -> Deletion.lastWord(before) to 0
        }
    }
}
