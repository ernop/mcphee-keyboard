package com.fuseki.mcpheekeyboard.suggest

/**
 * Which tap typed which letter of the words of a field, and so which letter each tap was meant for.
 *
 * That is known when the word has ended: it is the letter that then stands in the place of the tap. Where another word was
 * written for the one typed, their letters are taken one by one if there are as many, and else nothing is known of the taps.
 * When the word is changed later, the taps that are left in it get the letters of the new word, and a tap whose letter was
 * deleted is unknown again.
 *
 * A tap goes by its number in the open session of the recording. [tell] is given the letter of each tap for which it is new,
 * and null for a tap that is unknown again.
 */
internal class MeantLetters(private val tell: (Map<Int, Char?>) -> Unit) {

    /** A tap, and the letter last told for it. */
    private class Tap(val number: Int) {
        var meant: Char? = null
    }

    /** A letter of the text, in lowercase, and the tap that typed it; null for none, and where that is not known. */
    private class Letter(val ch: Char, val tap: Tap?)

    /** A word that the caret has left. */
    private class Word(
        /** As it stands in the field. */
        val letters: List<Letter>,
        /** As it was before the last change that can be taken back. */
        val typed: List<Letter>,
        /** The characters typed between it and what follows, the next of [words] or the caret; 0 where that is not known. */
        var gap: Int,
    )

    private val words = ArrayList<Word>()

    /** What is known of the letters directly before the caret, and of those directly behind it. */
    private val before = ArrayList<Letter>()
    private var after: List<Letter> = emptyList()

    /** Whether something stands behind the word at the caret, so that the word is finished as soon as the caret leaves it. */
    private var followed = false

    /** The word that the last key or the last tap in the row has ended. */
    private var ended: Word? = null

    // --- what happens ---

    /** Another field, or another session of the recording, in which the taps are counted anew. */
    fun clear() {
        words.clear()
        before.clear()
        after = emptyList()
        followed = false
        ended = null
    }

    /** [ch] was put in at the caret, by the tap with this number or, for null, in another way. */
    fun typed(ch: Char, tap: Int?) {
        ended = null
        before += Letter(ch.lowercaseChar(), tap?.let(::Tap))
    }

    /** The word before the caret stands there as [word] now: the keyboard has read its last taps so, whichever keys they hit. */
    fun shows(word: String) {
        for (back in 1..minOf(before.size, word.length)) {
            val at = before.size - back
            before[at] = Letter(word[word.length - back].lowercaseChar(), before[at].tap)
        }
    }

    /** [length] characters that belong to no word were typed at the caret. */
    fun typedEnd(length: Int) {
        val hadLetters = before.isNotEmpty()
        partFromBehind()
        ended = if (hadLetters) leave(length) else null
        if (!hadLetters) words.lastOrNull()?.let { if (it.gap > 0) it.gap += length }
    }

    /**
     * Another word is written for the one at the caret, with [length] characters behind it ([becomes]). [lettersBehind] of its
     * letters stood behind the caret; with none, those that stand there are another word.
     */
    fun replaced(length: Int, lettersBehind: Int) {
        if (lettersBehind == 0) partFromBehind()
        ended = leave(length)
    }

    /** The word that ended last stays as it was typed. */
    fun stays() {
        ended?.let { tellAsItStands(it.letters) }
    }

    /** [written] stands in the place of [word] now. */
    fun becomes(word: String, written: String) {
        val text = word.trim { !isWordChar(it) }
        val there = ended?.takeIf { it.letters.spell(text) } ?: only(text) ?: return
        ended = null
        val typed = there.letters.filter { it.ch in 'a'..'z' }
        val now = written.trim { !isWordChar(it) }.lowercase()
        val meant = now.filter { it in 'a'..'z' }
        val oneByOne = now.none(Char::isWhitespace) && meant.length == typed.size
        tellAll(typed.mapIndexed { i, letter -> letter to if (oneByOne) meant[i] else null })
        var next = 0
        val letters = now.map { ch -> Letter(ch, if (oneByOne && ch in 'a'..'z') typed[next++].tap else null) }
        // Of several words the last is the one the caret can come back to.
        words[words.indexOf(there)] = Word(letters.takeLastWhile { isWordChar(it.ch) }, there.letters, there.gap)
    }

    /** What was written for [word] was taken back. It is at the caret again, unless what ended it still stands behind it. */
    fun tookBack(word: String, atCaret: Boolean) {
        val there = words.lastOrNull { it.typed.spell(word) } ?: return
        tellAsItStands(there.typed)
        if (atCaret) {
            resume(there)
            before += there.typed
        } else {
            words[words.indexOf(there)] = Word(there.typed, there.typed, there.gap)
        }
    }

    /** [count] characters before the caret were deleted. */
    fun deletedBefore(count: Int) {
        ended = null
        repeat(count) {
            if (before.isNotEmpty()) {
                forget(before.removeAt(before.lastIndex))
            } else {
                val last = words.lastOrNull()
                if (last != null && last.gap > 0 && --last.gap == 0) {
                    resume(last)
                    before += last.letters
                }
            }
        }
    }

    /** [count] characters behind the caret were deleted. */
    fun deletedAfter(count: Int) {
        ended = null
        repeat(count) {
            if (after.isEmpty()) {
                followed = false
            } else {
                forget(after.first())
                after = after.drop(1)
            }
        }
    }

    /** The caret is no longer where the last key left it. */
    fun moved() {
        if (followed) tellAsItStands(before + after)
        leave(gap = 0)
        followed = false
        ended = null
    }

    /** The field was read with this text around the caret. */
    fun read(textBefore: String, textAfter: String) {
        val tail = textAfter.takeWhile(::isWordChar)
        found(textBefore.takeLastWhile(::isWordChar), tail)
        followed = textAfter.length > tail.length
    }

    /**
     * These letters stand directly around the caret. What was typed since the caret came here is the end of [head]; the rest
     * of the word was there before, and its taps are known if only one word that the caret has left reads so.
     */
    fun found(head: String, tail: String) {
        // An app that does not show what was typed tells nothing about it.
        if (head.isEmpty() && tail.isEmpty()) return
        if (before.spell(head) && after.spell(tail)) return
        ended = null
        val typed = if (before.size <= head.length && before.spell(head.takeLast(before.size))) before.toList() else emptyList()
        val rest = head.dropLast(typed.size) + tail
        val there = only(rest)
        // Letters that were there before stand where the caret came to, and so not where the last word was left.
        if (typed.size < head.length && there !== words.lastOrNull()) words.lastOrNull()?.gap = 0
        if (there != null) words.remove(there)
        val letters = there?.letters ?: rest.lowercase().map { Letter(it, tap = null) }
        before.clear()
        before += letters.take(head.length - typed.size) + typed
        after = letters.drop(head.length - typed.size)
    }

    // --- the words ---

    /** The letters behind the caret are a word of their own. */
    private fun partFromBehind() {
        // Before the others, for it does not stand between them and the caret.
        if (after.any { it.tap != null }) words.add(0, Word(after, after, gap = 0))
        after = emptyList()
    }

    /** The caret leaves the word it is at, with [gap] characters between them. */
    private fun leave(gap: Int): Word? {
        val letters = before + after
        before.clear()
        after = emptyList()
        if (letters.none { it.tap != null }) {
            words.lastOrNull()?.gap = 0
            return null
        }
        return Word(letters, letters, gap).also(words::add)
    }

    /** The caret is at the end of or inside [word] again, which is taken out of [words]. */
    private fun resume(word: Word) {
        val follows = word === words.last()
        words.remove(word)
        if (!follows) words.lastOrNull()?.gap = 0
        before.clear()
        after = emptyList()
    }

    /** The one of [words] that reads [text]; null for none, and for several, of which it is not known which is meant. */
    private fun only(text: String): Word? =
        if (text.isEmpty()) null else words.filter { it.letters.spell(text) }.singleOrNull()

    private fun List<Letter>.spell(text: String): Boolean =
        size == text.length && indices.all { this[it].ch == text[it].lowercaseChar() }

    // --- what is told ---

    private fun tellAsItStands(letters: List<Letter>) = tellAll(letters.map { letter -> letter to letter.ch.takeIf { it in 'a'..'z' } })

    private fun forget(letter: Letter) = tellAll(listOf(letter to null))

    private fun tellAll(meant: List<Pair<Letter, Char?>>) {
        val new = LinkedHashMap<Int, Char?>()
        for ((letter, ch) in meant) {
            val tap = letter.tap ?: continue
            if (tap.meant == ch) continue
            tap.meant = ch
            new[tap.number] = ch
        }
        if (new.isNotEmpty()) tell(new)
    }

    private fun isWordChar(ch: Char): Boolean = TapWordSuggester.isWordChar(ch)
}
