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
 * - Keeps the presses of each word with a letter picked from a popup when the caret leaves it, so the
 *   letter is still a picked one when the caret comes back, and the words put in whole.
 *
 * All places are in the coordinates of one board ([forgetPlaces]).
 */
class TapStreamBuffer(private val capacity: Int = 32) {

    data class Entry(
        val ch: Char,
        val point: SwipePoint?,
        val isSpace: Boolean,
        /** Picked from the key's long-press popup, so it is the letter meant, not only the key's tap letter. */
        val chosen: Boolean = false,
        /** Put into the text with its whole word ([putWhole]), so the word is the one meant. */
        val whole: Boolean = false,
    ) {
        /** False when only the letter is known, and not how it got there. */
        val isKnown: Boolean get() = chosen || whole || point != null
    }

    private val entries = ArrayDeque<Entry>(capacity)

    /** The rest of the word the caret is in. */
    private var afterCaret: List<Entry> = emptyList()

    /** By lowercase word, the presses of the words with a picked letter that the caret has left. */
    private val pickedWords = HashMap<String, List<Entry>>()

    /** The words put in whole, in lowercase, but for those spelled out since with a picked letter. */
    private val wholeWords = HashSet<String>()

    val size: Int get() = entries.size

    fun recordChar(ch: Char, point: SwipePoint?, chosen: Boolean = false) {
        append(Entry(ch = ch, point = point, isSpace = false, chosen = chosen))
    }

    fun recordSpace() {
        keep(lettersBeforeCaret())
        append(Entry(ch = ' ', point = null, isSpace = true))
    }

    fun popLast(): Entry? = if (entries.isEmpty()) null else entries.removeLast()

    /** The words of [text] were put in whole where the caret was, not letter by letter: by a chip, a swipe or a paste, say. */
    fun putWhole(text: String) {
        clear()
        // Punctuation can be part of a saved word; in a longer text it stands around the words.
        for (part in text.split(BLANKS)) {
            keepWhole(part)
            WORD.findAll(part).forEach { keepWhole(it.value) }
        }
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
        (lettersBeforeCaret() + afterCaret).takeIf { here -> spells(here, word) && here.any { it.chosen } } ?: keptOf(word)

    /** Another field begins: its words were not typed here. */
    fun forgetWords() {
        pickedWords.clear()
        wholeWords.clear()
    }

    /** The letters are typed on another board from now on, whose keys lie elsewhere. What was picked or put in whole stays so. */
    fun forgetPlaces() {
        fun withoutPlace(press: Entry) = press.copy(point = null)
        entries.replaceAll(::withoutPlace)
        afterCaret = afterCaret.map(::withoutPlace)
        pickedWords.replaceAll { _, word -> word.map(::withoutPlace) }
    }

    /**
     * The press behind each letter of [word], with the caret after its first [caret] letters: the one
     * just typed, else the one kept for the word, else one that is not known ([Entry.isKnown]).
     */
    fun pressesOf(word: String, caret: Int = word.length): List<Entry> {
        val typed = typedOf(word.take(caret))
        val after = afterCaret.takeIf { spells(it, word.drop(caret)) }.orEmpty()
        val kept = keptOf(word)
        return word.mapIndexed { i, ch ->
            val press = if (i < caret) typed.getOrNull(i - caret + typed.size) else after.getOrNull(i - caret)
            press?.takeIf { it.isKnown } ?: kept.getOrNull(i) ?: Entry(ch = ch, point = null, isSpace = false)
        }
    }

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

    private fun spells(presses: List<Entry>, text: String): Boolean =
        presses.size == text.length && text.indices.all { presses[it].ch == text[it] }

    /** A letter that was tapped reads the same without its press, so a word of only such letters is not kept. */
    private fun keep(word: List<Entry>) {
        val text = word.joinToString("") { it.ch.toString() }
        when {
            word.none { it.chosen || it.whole } -> Unit
            word.all { it.whole } -> keepWhole(text)
            else -> {
                pickedWords[text.lowercase(Locale.US)] = word
                wholeWords.remove(text.lowercase(Locale.US))
            }
        }
    }

    private fun keepWhole(word: String) {
        if (word.isNotEmpty()) wholeWords.add(word.lowercase(Locale.US))
    }

    private fun keptOf(word: String): List<Entry> = when (val key = word.lowercase(Locale.US)) {
        in wholeWords -> word.map { Entry(ch = it, point = null, isSpace = false, whole = true) }
        else -> pickedWords[key].orEmpty().mapIndexed { i, press -> press.copy(ch = word[i]) }
    }

    companion object {
        /** A word as [TapWordSuggester.extractActiveWord] finds it at the caret. */
        private val WORD = Regex("[A-Za-z'\u2019]+")
        private val BLANKS = Regex("\\s+")
    }
}
