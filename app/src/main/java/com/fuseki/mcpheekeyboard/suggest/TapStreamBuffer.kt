package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.SwipePoint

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
        /** The letter that stands in the text for it. */
        val ch: Char,
        val point: SwipePoint?,
        val isSpace: Boolean,
        /** The letter of the key touched: another one where the keyboard read it otherwise ([TapWordSuggester.read]). */
        val key: Char = ch,
        /** The letter that stands there was found with the whole word, also where it is that of the key ([show]). */
        val wasRead: Boolean = false,
        /**
         * Picked from the key's long-press popup, so it is the letter meant, not only the key's tap letter. So is a letter that
         * another board had for itself, or that was read there ([forgetPlaces]).
         */
        val chosen: Boolean = false,
        /** Put into the text with its whole word ([putWhole]), so the word is the one meant. */
        val whole: Boolean = false,
        /** The key was touched again after the letter that the keyboard had shown for it was deleted: its own letter is meant. */
        val again: Boolean = false,
        /** The key carried no other letter. */
        val isOnlyLetter: Boolean = false,
        /** Typed here, by a tap or from a popup, also where the touch is not known or no longer kept. */
        val typed: Boolean = chosen || point != null,
    ) {
        /** False when only the letter is known, and not how it got there. */
        val isKnown: Boolean get() = typed || whole

        /** The letter is the one meant, whatever else the press could be. */
        val isCertain: Boolean get() = chosen || whole || again

        /** Enough is known to read it with the whole word: the place of the touch, or that the letter is certain. */
        val isReadable: Boolean get() = point != null || isCertain

        /** Another letter stands in the text than that of the key. */
        val isChanged: Boolean get() = !isSameLetter(ch, key)
    }

    /** A press that was taken away, and the letters [behind] which it stood in its word. */
    private class Deleted(val press: Entry, val behind: String)

    /** How the words of one field that the caret has left got there, by their letters ([lettersOf]). */
    private class Words {
        /** Those with a letter typed here. */
        val typed = HashMap<String, List<Entry>>()

        /** Those put in whole, but for the ones spelled out since with a picked letter. */
        val whole = HashSet<String>()

        val isEmpty: Boolean get() = typed.isEmpty() && whole.isEmpty()

        /** What is known from [before] goes on, but for the words that were typed or put in again since. */
        fun add(before: Words) {
            val since = typed.keys + whole
            before.typed.filterKeys { it !in since }.let(typed::putAll)
            before.whole.filterTo(whole) { it !in since }
        }
    }

    /** A field that was left, and the text before its caret then: other fields of an app can have the same [name]. */
    private data class Left(val name: String, val text: TypingShadow.Snapshot)

    private val entries = ArrayDeque<Entry>(capacity)

    /**
     * The letters typed before each report of the caret since a word was begun or taken up again. Such a report may only
     * follow the typing, in an app that sends it late, or tell of another place: the text shows which ([typedOf]).
     */
    private val unread = ArrayList<List<Entry>>()

    /** Taken away just now, until the next press. */
    private var deleted: Deleted? = null

    /** The rest of the word the caret is in. */
    private var afterCaret: List<Entry> = emptyList()

    private var field = ""

    /** Of the words in [field]. */
    private var words = Words()

    private val wordsLeft = HashMap<Left, Words>()

    val size: Int get() = entries.size

    /** [isOnlyLetter] says that the key carries no other letter than [ch]. */
    fun recordChar(ch: Char, point: SwipePoint?, chosen: Boolean = false, isOnlyLetter: Boolean = false) {
        val again = isOnlyLetter && deleted?.let { (it.press.isChanged || it.press.again) && isSameLetter(it.press.key, ch) && it.behind == typedText() } == true
        deleted = null
        append(Entry(ch = ch, point = point, isSpace = false, chosen = chosen, again = again, isOnlyLetter = isOnlyLetter, typed = true))
    }

    /**
     * The word before the caret stands there as [word] now, which was read for the same presses. Those typed before the last
     * report of the caret stay on their own until the field is read ([unread]), and their letters stand as they did till then.
     */
    fun show(word: String) {
        val typed = lettersBeforeCaret().size
        for (i in maxOf(0, word.length - typed) until word.length) {
            val at = entries.size - word.length + i
            entries[at] = entries[at].copy(ch = word[i], wasRead = true)
        }
    }

    fun recordSpace() {
        keep(typedLetters())
        unread.clear()
        deleted = null
        append(Entry(ch = ' ', point = null, isSpace = true))
    }

    fun popLast(): Entry? {
        val press = entries.removeLastOrNull() ?: unread.removeLastOrNull()?.let { letters ->
            if (letters.size > 1) unread.add(letters.dropLast(1))
            letters.last()
        }
        deleted = press?.let { Deleted(it, behind = typedText()) }
        return press
    }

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
        keep(typedLetters() + afterCaret)
        entries.clear()
        unread.clear()
        afterCaret = emptyList()
        deleted = null
    }

    /** The app has reported the caret, and only the text can tell whether it is still just after the last press. */
    fun loseCaret() {
        val typed = unread + listOf(lettersBeforeCaret())
        val last = deleted
        clear()
        typed.filterTo(unread) { it.isNotEmpty() }
        deleted = last
    }

    /** The caret is in [word], after its first [caret] letters: typing goes on from the presses known for it. */
    fun resumeWord(word: String, caret: Int = word.length) {
        // An undo has taken back the Space typed after the word.
        while (entries.lastOrNull()?.isSpace == true) entries.removeLast()
        val presses = pressesOf(word, caret)
        if (typedOf(word.take(caret)).size == caret) repeat(lettersBeforeCaret().size) { entries.removeLast() } else entries.clear()
        unread.clear()
        presses.take(caret).forEach(::append)
        afterCaret = presses.drop(caret)
    }

    /** The field was read, and the caret is behind no word: the next letter begins one. */
    fun beginWord() = unread.clear()

    /** The presses of [word], at the caret or wherever else it is in the field, if a letter of it was picked; else none. */
    fun pickedPressesOf(word: String): List<Entry> =
        (lettersBeforeCaret() + afterCaret).takeIf { here -> spells(here, word) && here.any { it.chosen } }
            ?: keptOf(word).takeIf { kept -> kept.any { it.chosen || it.whole } }.orEmpty()

    /**
     * Typing goes on in another [field]. In the one that is left, [textLeft] stands before the caret, if that is known: what
     * is known of its words holds again where it is seen again ([fieldShows]). Those that are [right] as they stand count
     * then as put in whole.
     */
    fun enterField(field: String, textLeft: TypingShadow.Snapshot?, right: Iterable<String> = emptyList()) {
        clear()
        right.forEach(::keepWhole)
        // An empty field has no words to know, and of a private one nothing is known by now.
        if (textLeft != null && textLeft.end.isNotBlank() && !words.isEmpty) wordsLeft[Left(this.field, textLeft)] = words
        this.field = field
        words = Words()
    }

    /** The field was read, with [textBefore] before the caret. */
    fun fieldShows(textBefore: String) {
        val left = wordsLeft.keys.find { it.name == field && it.text.isIn(textBefore) } ?: return
        words.add(wordsLeft.getValue(left))
        wordsLeft.remove(left)
    }

    /** The text of the field is private: nothing of it is kept for the way back. */
    fun forgetWords() {
        entries.clear()
        unread.clear()
        afterCaret = emptyList()
        deleted = null
        words.typed.clear()
        words.whole.clear()
    }

    /**
     * Freezes the visible active [word] around [caret] before switching to temporary literal QWERTY
     * (`Spell`): preserves every visible character and its case as explicitly chosen with no
     * old-board coordinates so switching geometries never re-decodes or substitutes earlier letters.
     */
    fun freezeActiveToken(word: String, caret: Int = word.length) {
        if (word.isEmpty()) return
        val c = caret.coerceIn(0, word.length)
        while (entries.lastOrNull()?.isSpace == true) entries.removeLast()
        if (typedOf(word.take(c)).size == c) {
            repeat(lettersBeforeCaret().size) { entries.removeLast() }
        } else {
            entries.clear()
        }
        unread.clear()
        deleted = null
        val frozen = word.map { ch ->
            Entry(
                ch = ch,
                point = null,
                isSpace = false,
                key = ch,
                wasRead = false,
                chosen = ch.isLetter(),
                whole = false,
                again = false,
                isOnlyLetter = true,
                typed = true,
            )
        }
        frozen.take(c).forEach(::append)
        afterCaret = frozen.drop(c)
    }

    /**
     * The letters are typed on another board from now on, whose keys lie elsewhere. How they got there stays known, and those
     * that stand there are the ones typed: the keys touched for them say nothing here, and could not tell a slip. Only the
     * first letters of keys with several may still stand for the others.
     */
    fun forgetPlaces() {
        fun withoutKey(press: Entry) =
            press.copy(point = null, key = press.ch, chosen = press.chosen || press.typed && (press.isOnlyLetter || press.wasRead))
        entries.replaceAll(::withoutKey)
        unread.replaceAll { it.map(::withoutKey) }
        afterCaret = afterCaret.map(::withoutKey)
        deleted = null
        for (known in wordsLeft.values + words) known.typed.replaceAll { _, word -> word.map(::withoutKey) }
    }

    /**
     * The press behind each letter of [word], with the caret after its first [caret] letters: the one
     * just typed, else the one kept for the word, else one that is not known ([Entry.isKnown]).
     */
    fun pressesOf(word: String, caret: Int = word.length): List<Entry> {
        val typed = typedOf(word.take(caret))
        val after = afterCaret.takeIf { spells(it, word.drop(caret)) }.orEmpty()
        // Typed directly in front of a word, the letters were kept as one of their own. Put in whole since, they are the
        // ones meant, though they had been typed there with those behind them. Typed on behind a word before the field was
        // read again, they are not yet part of it.
        val before = word.take(caret)
        val whole = if (lettersOf(before) in words.whole) keptOf(before) + keptOf(word).drop(caret) else emptyList()
        val kept = whole.ifEmpty { keptOf(word) }.ifEmpty { keptOf(before) }.ifEmpty { keptOf(word.take(caret - typed.size)) }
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

    /** The letters of the word before the caret, as far as they are known without its text. */
    private fun typedLetters(): List<Entry> = unread.flatten() + lettersBeforeCaret()

    private fun typedText(): String = lettersOf(textOf(typedLetters()))

    /**
     * The presses that typed the end of [text], the letters of a word before the caret, with as many of the [unread] ones as
     * the text goes on from; none when the letters typed are not the ones there, because the word was replaced.
     */
    private fun typedOf(text: String): List<Entry> {
        val last = lettersBeforeCaret()
        for (from in 0..unread.size) {
            val typed = unread.drop(from).flatten() + last
            // With no letter typed since the last report the caret may be behind any word that ends in the same letters.
            val fits = if (last.isEmpty()) typed.size == text.length else typed.size <= text.length
            if (fits && spells(typed, text.takeLast(typed.size))) return typed
        }
        return emptyList()
    }

    /** By the letters. That of a key which was read otherwise is there again when a change was taken back. */
    private fun spells(presses: List<Entry>, text: String): Boolean =
        presses.size == text.length && text.indices.all { isSameLetter(presses[it].ch, text[it]) || isSameLetter(presses[it].key, text[it]) }

    /**
     * A letter that was tapped reads the same without its touch, so a word of only such letters is kept without
     * them, and does not take the place of the same word spelled out or put in whole. It adds what was not known of
     * a letter before, and else the key touched last counts.
     */
    private fun keep(word: List<Entry>) {
        val text = textOf(word)
        val key = lettersOf(text)
        when {
            word.none { it.isKnown } -> Unit
            word.all { it.whole } -> keepWhole(text)
            word.any { it.chosen || it.whole } -> {
                words.typed[key] = word
                words.whole.remove(key)
            }
            key !in words.whole -> words.typed.merge(key, word.map(::withoutPlace)) { before, now ->
                before.zip(now) { then, press -> if (press.isKnown && !then.isCertain) press else then }
            }
        }
    }

    private fun keepWhole(word: String) {
        if (word.isNotEmpty()) words.whole.add(lettersOf(word))
    }

    private fun keptOf(word: String): List<Entry> = when (val key = lettersOf(word)) {
        in words.whole -> word.map { Entry(ch = it, point = null, isSpace = false, whole = true) }
        else -> words.typed[key]?.takeIf { it.size == word.length }.orEmpty().mapIndexed { i, press -> press.copy(ch = word[i]) }
    }

    private fun withoutPlace(press: Entry) = press.copy(point = null)

    private fun textOf(presses: List<Entry>): String = presses.joinToString("") { it.ch.toString() }

    companion object {
        /** A word as [TapWordSuggester.extractActiveWord] finds it at the caret. */
        private val WORD = Regex("[A-Za-z'\u2019]+")
        private val BLANKS = Regex("\\s+")
    }
}
