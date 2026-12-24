package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import java.util.Locale

/**
 * Rolling ring buffer of raw touch coordinates preserved ACROSS Space boundaries (Section 5 Stage 1).
 *
 * Unlike a per-word trace that clears on Space, this buffer:
 * - Retains exact `(x, y)` coordinates if the user backspaces back across a Space into the prior word.
 * - Tracks Space taps alongside letter taps so accidental mid-word Spaces (`"beauti ful"`) can be
 *   detected and offered as 1-tap merges (`"beautiful"`) live during typing.
 */
class TapStreamBuffer(private val capacity: Int = 32) {

    data class Entry(
        val ch: Char,
        val point: SwipePoint?,
        val isSpace: Boolean,
        /** Picked from the key's long-press popup, so it is the letter meant, not only the key's tap letter. */
        val chosen: Boolean = false,
    ) {
        /** False when only the letter is known, and not how it was typed. */
        val isKnown: Boolean get() = chosen || point != null
    }

    private val entries = ArrayDeque<Entry>(capacity)

    /** By lowercase word, the presses of words with a letter picked from a popup, for when the caret comes back to them. */
    private val keptWords = HashMap<String, List<Entry>>()

    val size: Int get() = entries.size

    fun recordChar(ch: Char, point: SwipePoint?, chosen: Boolean = false) {
        append(Entry(ch = ch, point = point, isSpace = false, chosen = chosen))
    }

    fun recordSpace(point: SwipePoint? = null) {
        append(Entry(ch = ' ', point = point, isSpace = true))
    }

    fun popLast(): Entry? = if (entries.isEmpty()) null else entries.removeLast()

    /** The caret is no longer just after the last press. */
    fun clear() {
        entries.clear()
    }

    /** Keeps the presses of [word] when the caret, after its first [caret] letters, leaves it or the word ends. */
    fun keepWord(word: String, caret: Int = word.length) {
        val earlier = keptPressesOf(word)
        val presses = pressesOf(entries, word, caret).mapIndexed { i, press -> if (press.isKnown) press else earlier.getOrElse(i) { press } }
        // A letter that was tapped reads the same without its press.
        if (presses.any { it.chosen }) keptWords[word.lowercase(Locale.US)] = presses
    }

    /** Takes up the presses [keepWord] kept: the caret is back in [word], after its first [caret] letters. */
    fun resumeWord(word: String, caret: Int = word.length) {
        if (entries.isEmpty()) keptPressesOf(word).take(caret).forEach(::append)
    }

    /** The presses [keepWord] kept for [word], wherever the caret is; empty when none were. */
    fun keptPressesOf(word: String): List<Entry> =
        keptWords[word.lowercase(Locale.US)].orEmpty().mapIndexed { i, press -> press.copy(ch = word[i]) }

    /** Another field begins: its words were not typed here. */
    fun forgetWords() {
        keptWords.clear()
    }

    fun snapshot(): List<Entry> = ArrayList(entries)

    /** The press behind each letter of [word], with the caret after its first [caret] letters. */
    fun pressesOf(word: String, caret: Int = word.length): List<Entry> = pressesOf(entries, word, caret)

    /**
     * Returns the exact trailing `SwipePoint?` trace for [word] when the buffer's tail matches
     * [word] character-for-character; returns `null` if cursor jumps or edits broke alignment.
     */
    fun traceForWord(word: String): List<SwipePoint?>? = traceForWord(entries, word)

    private fun append(entry: Entry) {
        if (entries.size >= capacity) {
            entries.removeFirst()
        }
        entries.addLast(entry)
    }

    companion object {
        /**
         * The press behind each letter of [word], with the caret after its first [caret] letters. The
         * last of [stream] are the presses before the caret as long as they match the word; the other
         * letters are not known ([Entry.isKnown]).
         */
        fun pressesOf(stream: List<Entry>, word: String, caret: Int = word.length): List<Entry> {
            val presses = MutableList(word.length) { Entry(ch = word[it], point = null, isSpace = false) }
            var i = caret - 1
            var press = stream.lastIndex
            while (i >= 0 && press >= 0 && !stream[press].isSpace && stream[press].ch == word[i]) {
                presses[i--] = stream[press--]
            }
            return presses
        }

        fun traceForWord(stream: List<Entry>, word: String): List<SwipePoint?>? {
            val len = word.length
            if (len == 0 || stream.size < len) return null
            val offset = stream.size - len
            for (i in 0 until len) {
                val e = stream[offset + i]
                if (e.isSpace || !e.ch.equals(word[i], ignoreCase = false)) {
                    return null
                }
            }
            return List(len) { i -> stream[offset + i].point }
        }
    }
}
