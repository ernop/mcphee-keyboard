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
        /** Typed here, by a tap or from a popup, also where the touch is not known or no longer kept. */
        val typed: Boolean = chosen || point != null,
    ) {
        /** False when only the letter is known, and not how it got there. */
        val isKnown: Boolean get() = typed || whole
    }

    /** How the words of one field that the caret has left got there, by lowercase word. */
    private class Words {
        /** Those with a letter typed here. */
        val typed = HashMap<String, List<Entry>>()

        /** Those put in whole, but for the ones spelled out since with a picked letter. */
        val whole = HashSet<String>()
    }

    private val entries = ArrayDeque<Entry>(capacity)

    /** The rest of the word the caret is in. */
    private var afterCaret: List<Entry> = emptyList()

    private var words = Words()

    /** The [words] of each field typed in. */
    private val wordsByField = HashMap<String, Words>()

    val size: Int get() = entries.size

    fun recordChar(ch: Char, point: SwipePoint?, chosen: Boolean = false) {
        append(Entry(ch = ch, point = point, isSpace = false, chosen = chosen, typed = true))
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
        (lettersBeforeCaret() + afterCaret).takeIf { here -> spells(here, word) && here.any { it.chosen } }
            ?: keptOf(word).takeIf { kept -> kept.any { it.chosen || it.whole } }.orEmpty()

    /** Typing goes on in [field], with what is known of the words typed and put in there before. */
    fun enterField(field: String) {
        clear()
        words = wordsByField.getOrPut(field) { Words() }
    }

    /** The text of the field is private: nothing of it is kept for the way back. */
    fun forgetWords() {
        entries.clear()
        afterCaret = emptyList()
        words.typed.clear()
        words.whole.clear()
    }

    /** The letters are typed on another board from now on, whose keys lie elsewhere. How they got there stays known. */
    fun forgetPlaces() {
        fun withoutPlace(press: Entry) = press.copy(point = null)
        entries.replaceAll(::withoutPlace)
        afterCaret = afterCaret.map(::withoutPlace)
        for (field in wordsByField.values + words) field.typed.replaceAll { _, word -> word.map(::withoutPlace) }
    }

    /**
     * The press behind each letter of [word], with the caret after its first [caret] letters: the one
     * just typed, else the one kept for the word, else one that is not known ([Entry.isKnown]).
     */
    fun pressesOf(word: String, caret: Int = word.length): List<Entry> {
        val typed = typedOf(word.take(caret))
        val after = afterCaret.takeIf { spells(it, word.drop(caret)) }.orEmpty()
        // Typed directly in front of a word, the letters were kept as one of their own. Typed on behind a word before
        // the field was read again, they are not yet part of it.
        val kept = keptOf(word).ifEmpty { keptOf(word.take(caret)) }.ifEmpty { keptOf(word.take(caret - typed.size)) }
        return word.mapIndexed { i, ch ->
            val press = if (i < caret) typed.getOrNull(i - caret + typed.size) else after.getOrNull(i - caret)
            press?.takeIf { it.isKnown }?.copy(ch = ch) ?: kept.getOrNull(i) ?: Entry(ch = ch, point = null, isSpace = false)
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

    /** By the letters: an app may turn what was typed into capitals. */
    private fun spells(presses: List<Entry>, text: String): Boolean =
        presses.size == text.length && text.indices.all { presses[it].ch.equals(text[it], ignoreCase = true) }

    /**
     * A letter that was tapped reads the same without its touch, so a word of only such letters is kept without
     * them, and does not take the place of the same word spelled out or put in whole.
     */
    private fun keep(word: List<Entry>) {
        val text = word.joinToString("") { it.ch.toString() }
        val key = text.lowercase(Locale.US)
        when {
            word.none { it.isKnown } -> Unit
            word.all { it.whole } -> keepWhole(text)
            word.any { it.chosen || it.whole } -> {
                words.typed[key] = word
                words.whole.remove(key)
            }
            key !in words.whole -> words.typed.getOrPut(key) { word.map { it.copy(point = null) } }
        }
    }

    private fun keepWhole(word: String) {
        if (word.isNotEmpty()) words.whole.add(word.lowercase(Locale.US))
    }

    private fun keptOf(word: String): List<Entry> = when (val key = word.lowercase(Locale.US)) {
        in words.whole -> word.map { Entry(ch = it, point = null, isSpace = false, whole = true) }
        else -> words.typed[key]?.takeIf { it.size == word.length }.orEmpty().mapIndexed { i, press -> press.copy(ch = word[i]) }
    }

    companion object {
        /** A word as [TapWordSuggester.extractActiveWord] finds it at the caret. */
        private val WORD = Regex("[A-Za-z'\u2019]+")
        private val BLANKS = Regex("\\s+")
    }
}
