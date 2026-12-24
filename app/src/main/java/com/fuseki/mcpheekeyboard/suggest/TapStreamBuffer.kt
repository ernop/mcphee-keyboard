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
 * - Keeps how each word got into the field when the caret leaves it: which letters were typed here, which
 *   of them were picked from a popup, and which words were put in whole. That is known again when the caret,
 *   or the user, comes back to the field.
 */
class TapStreamBuffer(private val capacity: Int = 32) {

    data class Entry(
        val ch: Char,
        val point: SwipePoint?,
        val isSpace: Boolean,
        /** Picked from the key's long-press popup, so it is the letter meant, not only the key's tap letter. */
        val chosen: Boolean = false,
        /** Put into the text with its whole word, by a chip, a swipe, dictation or a saved text, so the word is the one meant. */
        val whole: Boolean = false,
        /** Typed here, by a tap or from a popup, also where the touch is not known or no longer kept. */
        val typed: Boolean = chosen || point != null,
    ) {
        /** False when only the letter is known, and not how it got there. */
        val isKnown: Boolean get() = typed || whole
    }

    private val entries = ArrayDeque<Entry>(capacity)

    /** The rest of the word the caret is in. */
    private var afterCaret: List<Entry> = emptyList()

    /** By lowercase word, how the words of the field that the caret has left got there. */
    private var keptWords = HashMap<String, List<Entry>>()

    /** The [keptWords] of each field typed in. */
    private val wordsByField = HashMap<String, HashMap<String, List<Entry>>>()

    val size: Int get() = entries.size

    fun recordChar(ch: Char, point: SwipePoint?, chosen: Boolean = false) {
        append(Entry(ch = ch, point = point, isSpace = false, chosen = chosen, typed = true))
    }

    fun recordSpace(point: SwipePoint? = null) {
        keep(lettersBeforeCaret())
        append(Entry(ch = ' ', point = point, isSpace = true))
    }

    fun popLast(): Entry? = if (entries.isEmpty()) null else entries.removeLast()

    /** The words of [text] were put in whole, by a chip, a swipe, dictation or a saved text, where the caret was. */
    fun putWhole(text: String) {
        clear()
        // Punctuation can be part of a saved word; in dictated text it stands around the words.
        val words = text.split(' ') + WORD.findAll(text).map { it.value }
        words.forEach { word -> keep(word.map { Entry(ch = it, point = null, isSpace = false, whole = true) }) }
    }

    /** The letter after the caret was deleted. */
    fun deleteAfterCaret() {
        afterCaret = afterCaret.drop(1)
    }

    /** The caret is no longer just after the last press. */
    fun clear() {
        keep(lettersBeforeCaret() + afterCaret)
        entries.clear()
        afterCaret = emptyList()
    }

    /** The caret is in [word], after its first [caret] letters: typing goes on from the presses known for it. */
    fun resumeWord(word: String, caret: Int = word.length) {
        // An undo has taken back the Space typed after the word.
        while (entries.lastOrNull()?.isSpace == true) entries.removeLast()
        val presses = pressesOf(word, caret)
        if (typedOf(word.take(caret)).size == caret) repeat(caret) { entries.removeLast() } else entries.clear()
        presses.take(caret).forEach(::append)
        afterCaret = presses.drop(caret)
    }

    /** The presses of [word], at the caret or wherever else it is in the field, if a letter of it was picked; else none. */
    fun pickedPressesOf(word: String): List<Entry> =
        (lettersBeforeCaret() + afterCaret).takeIf { here -> spells(here, word) && here.any { it.chosen } }
            ?: keptOf(word).takeIf { kept -> kept.any { it.chosen || it.whole } }.orEmpty()

    /** Typing goes on in [field], with what is known of the words typed and put in there before. */
    fun enterField(field: String) {
        clear()
        keptWords = wordsByField.getOrPut(field) { HashMap() }
    }

    /** The text of the field is private: nothing of it is kept for the way back. */
    fun forgetWords() {
        entries.clear()
        afterCaret = emptyList()
        keptWords.clear()
    }

    fun snapshot(): List<Entry> = ArrayList(entries)

    /**
     * The press behind each letter of [word], with the caret after its first [caret] letters: the one
     * just typed, else the one kept for the word, else one that is not known ([Entry.isKnown]).
     */
    fun pressesOf(word: String, caret: Int = word.length): List<Entry> {
        val typed = typedOf(word.take(caret))
        val after = afterCaret.takeIf { spells(it, word.drop(caret)) }.orEmpty()
        // Typed directly in front of a word, the letters were kept as one of their own.
        val kept = keptOf(word).ifEmpty { keptOf(word.take(caret)) }
        return word.mapIndexed { i, ch ->
            val press = if (i < caret) typed.getOrNull(i - caret + typed.size) else after.getOrNull(i - caret)
            press?.takeIf { it.isKnown }?.copy(ch = ch) ?: kept.getOrNull(i) ?: Entry(ch = ch, point = null, isSpace = false)
        }
    }

    /**
     * Returns the exact trailing touch trace for [word] when the buffer's tail matches
     * [word] character-for-character; returns `null` if cursor jumps or edits broke alignment.
     */
    fun traceForWord(word: String): List<SwipePoint>? = traceForWord(entries, word)

    private fun append(entry: Entry) {
        if (entries.size >= capacity) {
            entries.removeFirst()
        }
        entries.addLast(entry)
    }

    private fun lettersBeforeCaret(): List<Entry> = entries.takeLastWhile { !it.isSpace }

    /**
     * The presses that typed the end of [text], the letters of a word before the caret; none when the
     * letters typed are not the ones there, because the word was replaced.
     */
    private fun typedOf(text: String): List<Entry> =
        lettersBeforeCaret().let { typed -> if (typed.size <= text.length && spells(typed, text.takeLast(typed.size))) typed else emptyList() }

    /** By the letters: an app may turn what was typed into capitals. */
    private fun spells(presses: List<Entry>, text: String): Boolean =
        presses.size == text.length && text.indices.all { presses[it].ch.equals(text[it], ignoreCase = true) }

    /**
     * A letter that was tapped reads the same without its touch, so a word of only such letters is kept without
     * them, and does not take the place of the same word spelled out or put in whole.
     */
    private fun keep(word: List<Entry>) {
        val key = word.joinToString("") { it.ch.toString() }.lowercase(Locale.US)
        if (word.any { it.chosen || it.whole }) {
            keptWords[key] = word
        } else if (word.any { it.typed }) {
            keptWords.getOrPut(key) { word.map { it.copy(point = null) } }
        }
    }

    private fun keptOf(word: String): List<Entry> =
        keptWords[word.lowercase(Locale.US)]?.takeIf { it.size == word.length }.orEmpty().mapIndexed { i, press -> press.copy(ch = word[i]) }

    companion object {
        /** A word as [TapWordSuggester.extractActiveWord] finds it at the caret. */
        private val WORD = Regex("[A-Za-z'\u2019]+")

        fun traceForWord(stream: List<Entry>, word: String): List<SwipePoint>? {
            val len = word.length
            if (len == 0 || stream.size < len) return null
            val offset = stream.size - len
            return List(len) { i ->
                val e = stream[offset + i]
                if (e.isSpace || !e.ch.equals(word[i], ignoreCase = false)) return null
                e.point ?: return null
            }
        }
    }
}
