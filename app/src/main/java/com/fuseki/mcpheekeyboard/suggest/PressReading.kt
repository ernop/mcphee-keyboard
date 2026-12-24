package com.fuseki.mcpheekeyboard.suggest

/**
 * The presses behind one typed word ([typed], in lowercase, one entry of [presses] for each character), and the
 * best way to read them as some word. An apostrophe is no press here: no slip on a letter types one.
 */
internal class PressReading(typed: String, presses: List<TapStreamBuffer.Entry>, touches: TouchChances) {
    /** How many letters were typed. */
    val size: Int = typed.count { it in 'a'..'z' }

    /** For each press and letter `a`..`z`, the log of the chance that a finger meaning the letter lands there. */
    val fit = FloatArray(size * 26)

    /** The best of these for each press, or 0 where that is more: no reading gains more from the press. */
    val best = FloatArray(size)

    /** The presses that may have been meant for the Space: low on the board, or not known and in the lowest row. */
    val aboveSpace = BooleanArray(size)

    /** Letters that were picked, or came with a whole word, are the ones meant. */
    private val certain = BooleanArray(size)

    init {
        check(presses.isEmpty() || presses.size == typed.length) { "PRESSES_DO_NOT_MATCH_WORD" }
        var i = 0
        for (at in typed.indices) {
            val letter = typed[at]
            if (letter !in 'a'..'z') continue
            val press = presses.getOrNull(at)
            val row = i * 26
            aboveSpace[i] = touches.isAboveSpace(press?.point?.y ?: touches.keyY(letter))
            if (press != null && (press.chosen || press.whole)) {
                certain[i] = true
                aboveSpace[i] = false
                fit.fill(IMPOSSIBLE, row, row + 26)
                fit[row + (letter - 'a')] = 0f
            } else if (press?.point != null) {
                touches.ofPoint(press.point, fit, row)
            } else {
                touches.ofKey(letter, fit, row)
            }
            for (k in row until row + 26) if (fit[k] > best[i]) best[i] = fit[k]
            i++
        }
    }

    // What the last call of [align] found.
    var touch = 0f
        private set
    var swapped = 0
        private set
    var extra = 0
        private set
    var missed = 0
        private set
    var onSpace = 0
        private set

    private var letters = IntArray(24)
    private var score = FloatArray(0)
    private var slips = IntArray(0)

    /**
     * Finds which press means which letter of [word], with the fewest slips the presses allow: a slip must
     * fit them better by [SLIP]. Between two words there is no press, or one meant for the Space ([aboveSpace]).
     * False when no reading keeps the certain letters, or when the word has a character that is not on the letter keys.
     */
    fun align(word: String): Boolean {
        var m = 0
        if (letters.size < word.length) letters = IntArray(word.length)
        for (ch in word) {
            if (ch in 'a'..'z') letters[m++] = ch - 'a' else if (ch == ' ') letters[m++] = SPACE else if (ch != '\'') return false
        }
        val width = m + 1
        val cells = (size + 1) * width
        if (score.size < cells) {
            score = FloatArray(cells)
            slips = IntArray(cells)
        }
        score[0] = 0f
        slips[0] = 0
        for (j in 1..m) {
            val isSpace = letters[j - 1] == SPACE
            score[j] = if (isSpace) score[j - 1] else score[j - 1] - SLIP
            slips[j] = if (isSpace) slips[j - 1] else slips[j - 1] + ONE_MISSED
        }
        for (i in 1..size) {
            val row = i * width
            val press = (i - 1) * 26
            // A certain letter is never an extra press.
            val drop = if (certain[i - 1]) IMPOSSIBLE else -SLIP
            score[row] = score[row - width] + drop
            slips[row] = slips[row - width] + ONE_EXTRA
            for (j in 1..m) {
                val cell = row + j
                val isSpace = letters[j - 1] == SPACE
                var top = score[cell - width - 1] + when {
                    !isSpace -> fit[press + letters[j - 1]]
                    aboveSpace[i - 1] -> -SLIP
                    else -> IMPOSSIBLE
                }
                var how = if (isSpace) slips[cell - width - 1] + ONE_ON_SPACE else slips[cell - width - 1]
                val dropped = score[cell - width] + drop
                if (dropped > top) {
                    top = dropped
                    how = slips[cell - width] + ONE_EXTRA
                }
                val skipped = if (isSpace) score[cell - 1] else score[cell - 1] - SLIP
                if (skipped > top) {
                    top = skipped
                    how = if (isSpace) slips[cell - 1] else slips[cell - 1] + ONE_MISSED
                }
                if (i > 1 && j > 1 && !isSpace && letters[j - 2] != SPACE) {
                    val crossed = score[cell - 2 * width - 2] + fit[press - 26 + letters[j - 1]] + fit[press + letters[j - 2]] - SLIP
                    if (crossed > top) {
                        top = crossed
                        how = slips[cell - 2 * width - 2] + ONE_SWAPPED
                    }
                }
                score[cell] = top
                slips[cell] = how
            }
        }
        val how = slips[cells - 1]
        swapped = how and 0xFF
        extra = (how shr 8) and 0xFF
        missed = (how shr 16) and 0xFF
        onSpace = how shr 24
        touch = score[cells - 1] + SLIP * (swapped + extra + missed + onSpace)
        return m > 0 && score[cells - 1] > IMPOSSIBLE / 2
    }

    companion object {
        /** What a slip must gain to be read into the presses: about its weight in the fitted rules, by that of the touch. */
        const val SLIP = 6f
        const val IMPOSSIBLE = -1e6f
        private const val ONE_SWAPPED = 1
        private const val ONE_EXTRA = 1 shl 8
        private const val ONE_MISSED = 1 shl 16
        private const val ONE_ON_SPACE = 1 shl 24

        /** Among the letters of a word, the end of the first of two. */
        private const val SPACE = 26
    }
}
