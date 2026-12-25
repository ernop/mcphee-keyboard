package com.fuseki.mcpheekeyboard.suggest

/**
 * The places of [words] in the order of their letters. An apostrophe counts for nothing here: the presses on the letters do not
 * show it. Words of the same letters stay in the order of the list, and those with other characters (`gpt-6`) are left out.
 */
internal fun letterOrderOf(words: List<String>): IntArray {
    // The keyboard waits for this at its start, and numbers are sorted many times faster than strings. So a word is one number here:
    // as many of its first letters as there is room for, 0 where it ends, and then its place.
    val placeBits = Int.SIZE_BITS - words.size.countLeadingZeroBits()
    val most = (Long.SIZE_BITS - 1 - placeBits) / LETTER_BITS
    val numbers = LongArray(words.size)
    var size = 0
    for ((place, word) in words.withIndex()) {
        if (word.any { it !in 'a'..'z' && it != '\'' }) continue
        var number = 0L
        var letters = 0
        for (ch in word) if (ch != '\'' && letters < most) {
            number = number shl LETTER_BITS or (ch - 'a' + 1).toLong()
            letters++
        }
        numbers[size++] = number shl ((most - letters) * LETTER_BITS + placeBits) or place.toLong()
    }
    numbers.sort(0, size)
    val order = IntArray(size) { (numbers[it] and ((1L shl placeBits) - 1)).toInt() }
    // What is left is to compare the few that have the same first letters.
    var from = 0
    while (from < size) {
        var until = from + 1
        while (until < size && numbers[until] shr placeBits == numbers[from] shr placeBits) until++
        if (until - from > 1) {
            order.copyOfRange(from, until).sortedBy { lettersOnly(words[it]) }.forEachIndexed { i, place -> order[from + i] = place }
        }
        from = until
    }
    return order
}

/** One key types the apostrophe and the quote mark. */
internal fun isApostrophe(ch: Char): Boolean = ch == '\'' || ch == '\u2019'

/** The place of an apostrophe among the letters, 0 for `a`. */
internal const val APOSTROPHE = 26

internal fun letterIndex(ch: Char): Int = if (ch == '\'') APOSTROPHE else ch - 'a'

/** [word] without its apostrophes. */
internal fun lettersOnly(word: String): String = if ('\'' in word) word.replace("'", "") else word

private const val LETTER_BITS = 5
