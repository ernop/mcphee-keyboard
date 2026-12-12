package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.SwipePoint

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
    )

    private val entries = ArrayDeque<Entry>(capacity)

    val size: Int get() = entries.size

    fun recordChar(ch: Char, point: SwipePoint?) {
        append(Entry(ch = ch, point = point, isSpace = false))
    }

    fun recordSpace(point: SwipePoint? = null) {
        append(Entry(ch = ' ', point = point, isSpace = true))
    }

    fun popLast(): Entry? = if (entries.isEmpty()) null else entries.removeLast()

    fun clear() {
        entries.clear()
    }

    fun snapshot(): List<Entry> = ArrayList(entries)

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
