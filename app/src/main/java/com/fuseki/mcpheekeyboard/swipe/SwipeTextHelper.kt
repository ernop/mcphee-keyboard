package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import java.util.Locale

/** Pure-Kotlin helpers for auto-spacing, shift casing, bigram lookback, and candidate formatting. */
object SwipeTextHelper {

    data class FormattedInsertion(
        val committedWord: String,
        val fullText: String,
        val hadLeadingSpace: Boolean,
    )

    private val NO_LEADING_SPACE_CHARS = hashSetOf(
        '(', '[', '{', '\u201c', '\u2018',
        '/', '-', '\u2014', '\u2013', '@', '#', '$',
    )

    /** The start of `o'clock`, `y'all` or `O'Brien`, which the next word completes. */
    private val LONE_LETTER_APOSTROPHE = Regex("""(?<!\p{L})\p{L}'$""")

    fun needsLeadingSpace(textBeforeCursor: String): Boolean {
        val last = textBeforeCursor.lastOrNull() ?: return false
        return when {
            last.isWhitespace() -> false
            last == '\'' && LONE_LETTER_APOSTROPHE.containsMatchIn(textBeforeCursor) -> false
            // A straight quote right after a word or its punctuation closes; anywhere else it opens.
            last == '"' || last == '\'' -> needsLeadingSpace(textBeforeCursor.dropLast(1))
            else -> last !in NO_LEADING_SPACE_CHARS
        }
    }

    fun applyShiftMode(word: String, shiftMode: ShiftMode): String = when (shiftMode) {
        ShiftMode.CAPS_LOCK -> word.uppercase(Locale.US)
        ShiftMode.SHIFTED -> word.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
        ShiftMode.OFF -> word
    }

    fun extractPreviousWord(textBeforeCursor: String): String? {
        if (textBeforeCursor.isEmpty()) return null
        if (textBeforeCursor[textBeforeCursor.length - 1] == '\n') return null
        var end = textBeforeCursor.length - 1
        while (end >= 0 && (textBeforeCursor[end] == ' ' || textBeforeCursor[end] == '\t')) {
            end--
        }
        if (end < 0) return null
        val tail = textBeforeCursor[end]
        if (tail !in 'a'..'z' && tail !in 'A'..'Z') return null
        var start = end
        while (start > 0) {
            val prev = textBeforeCursor[start - 1]
            if (prev in 'a'..'z' || prev in 'A'..'Z') {
                start--
            } else {
                break
            }
        }
        return textBeforeCursor.substring(start, end + 1).lowercase(Locale.US)
    }

    fun formatSwipeInsertion(
        word: String,
        textBeforeCursor: String,
        shiftMode: ShiftMode,
    ): FormattedInsertion {
        val cased = applyShiftMode(word, shiftMode)
        val addSpace = needsLeadingSpace(textBeforeCursor)
        val full = if (addSpace) " $cased" else cased
        return FormattedInsertion(
            committedWord = cased,
            fullText = full,
            hadLeadingSpace = addSpace,
        )
    }

    fun buildAlternatives(
        candidates: List<SwipeCandidate>,
        chosenWord: String,
        shiftMode: ShiftMode,
        maxAlternatives: Int = 4,
    ): List<String> {
        if (candidates.isEmpty() || maxAlternatives <= 0) return emptyList()
        val out = ArrayList<String>(maxAlternatives)
        val seen = HashSet<String>(maxAlternatives + 2)
        seen.add(chosenWord.lowercase(Locale.US))
        for (cand in candidates) {
            val cased = applyShiftMode(cand.word, shiftMode)
            if (seen.add(cased.lowercase(Locale.US))) {
                out.add(cased)
                if (out.size >= maxAlternatives) break
            }
        }
        return out
    }
}
