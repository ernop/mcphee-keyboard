package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint

/** What the settings and the field say about every word typed now, each as the service finds it. */
internal data class WordRules(
    /** Auto-correct is switched on. */
    val autoCorrects: Boolean,
    /** Automatic capitals are switched on. */
    val autoCapitalizes: Boolean,
    val policy: FieldPolicy,
    /** The text here is private, because of the field or of what was put into it. */
    val contentWithheld: Boolean,
    val isDrill: Boolean,
    val profile: String,
    val forms: PersonalFormIndex,
) {
    /** False where every word stays as typed. */
    val mayChange: Boolean get() = autoCorrects && policy.allowAutoCorrect
}

/**
 * What the keyboard knows of the typing in a field beside the text itself: the press behind each letter, the words
 * that were put in whole, the words that stay as they were typed, and what the row of suggestions shows about the word
 * at the caret.
 *
 * The service reports what happens and hands over the text it reads. The row and the key that ends a word then ask one
 * question, and that key takes the answer that the row shows. All of it runs on the main thread; only the row's answer
 * may be worked out elsewhere ([TapWordSuggester.decide]).
 */
internal class FieldTyping(
    /** Hears which letter each tap was meant for ([MeantLetters]). */
    tellMeant: (Map<Int, Char?>) -> Unit,
    private val engine: () -> TapWordSuggester?,
) {
    private val presses = TapStreamBuffer()
    private val letters = MeantLetters(tellMeant)
    private val kept = KeptWords()
    private var board: KeyGeometry? = null

    /** About the word at the caret, as the row shows it; the key that ends the word writes what is marked there. */
    var shown: WordDecision? = null

    /**
     * The letters directly behind the caret when the field was last read, and whether they are a word of their own: then
     * what is typed in front of them is another word. Else it goes on with theirs, also after the letters before the caret
     * were deleted.
     */
    private data class Behind(val letters: String, val isWord: Boolean)

    private var behind = NOT_READ

    // --- what happens ---

    /**
     * Typing goes on in [field], with what is known of the words typed and put in there before. The words that stay in the
     * field that is left do so for the way back as well, where they stand; typed again, they are worked out again.
     */
    fun startField(field: String) {
        presses.enterField(field, right = kept.words)
        letters.clear()
        kept.clear()
        shown = null
        behind = NOT_READ
    }

    /** The text of the field that is left is private: how it was typed is not kept for the way back. */
    fun forgetField() {
        presses.forgetWords()
        kept.clear()
        letters.clear()
    }

    /** A session of the recording has opened, and counts its taps from the first again. */
    fun startSession() = letters.clear()

    /** The letters are typed on [board] from now on. */
    fun useBoard(board: KeyGeometry) {
        if (board === this.board) return
        this.board = board
        presses.forgetPlaces()
        shown = null
    }

    /** A key has put [text] into the field: by a tap at [place], a letter with its number [tap] in the recording, or with a choice from its popup. */
    fun typed(text: String, place: SwipePoint?, tap: Int? = null, fromPopup: Boolean = false) {
        val ch = text.singleOrNull()
        if (ch != null && TapWordSuggester.isWordChar(ch)) {
            letters.typed(ch, tap)
            return presses.recordChar(ch, place, chosen = fromPopup && ch.isLetter())
        }
        letters.typedEnd(text.length)
        if (text == " ") presses.recordSpace() else presses.clear()
        behind = behind.copy(isWord = true)
    }

    /** The word that the last key ended stays as it was typed. */
    fun stays() = letters.stays()

    /** The field shows [written] in the place of [word]. */
    fun becomes(word: String, written: String) = letters.becomes(word, written)

    /**
     * [text], with the Space that goes in with it, was put in before the caret in one piece, so its words are the ones that
     * were meant. Typing goes on from the last one, also where the field is not read before the next letter.
     */
    fun putIn(text: String) {
        letters.moved()
        putWhole(text)
    }

    private fun putWhole(text: String) {
        presses.putWhole(text)
        val last = text.takeLastWhile(TapWordSuggester::isWordChar)
        if (last.isEmpty()) behind = behind.copy(isWord = true) else presses.resumeWord(last)
    }

    /** As [putIn], for [words] anywhere in the field. */
    fun rewritten(words: String) {
        letters.moved()
        presses.putWhole(words)
    }

    /**
     * [chosen] was tapped in the row and takes the place of the word at the caret, with [end], the Space that goes in with it
     * or nothing. When it is the letters as typed, they stay like letters that were taken back, unless they only name
     * keys: then the tap says which word they were.
     */
    fun tapped(chosen: String, end: String) {
        if (chosen == shown?.question?.word && !shownNamesKeys) kept.add(chosen)
        letters.replaced(end.length)
        putWhole(chosen + end)
    }

    /**
     * [written] was taken back, and [word] is at the caret again as it was typed, unless what ended it still stands behind
     * it. It stays now. Letters that only name keys and spell no word do not: another word was meant, or only the Space was
     * too much, so they are worked out again.
     */
    fun tookBack(word: String, written: String, atCaret: Boolean) {
        if (!namesKeys(word, written) || engine()?.isKnownWord(word) == true) kept.add(word)
        letters.tookBack(word, atCaret)
        if (atCaret) presses.resumeWord(word)
    }

    /** [word] stays as it stands for the rest of the field. */
    fun keep(word: String) = kept.add(word)

    fun deletedBeforeCaret() {
        letters.deletedBefore(1)
        presses.popLast()
    }

    fun deletedAfterCaret() {
        letters.deletedAfter(1)
        presses.deleteAfterCaret()
        behind = Behind(behind.letters.drop(1), isWord = false)
    }

    /** A word at the caret, or what is left of it, was deleted at once: [before] characters in front of the caret and [after] behind it. */
    fun deletedAround(before: Int, after: Int) {
        letters.deletedBefore(before)
        letters.deletedAfter(after)
        presses.clear()
    }

    /** The caret is no longer known to be just behind the last press, until the field is read. */
    fun caretMoved() {
        letters.moved()
        presses.loseCaret()
    }

    // --- the word at the caret ---

    /**
     * The word that the row is about and that a tap in it replaces, where the field was read with [textBefore] and
     * [textAfter] around the caret; null for none. Typing goes on from what is known of it.
     *
     * With the caret inside a word that is the whole of it. Letters typed directly in front of another word are one of
     * their own, for Space parts them from the other and works them out alone.
     */
    fun wordAt(textBefore: String, textAfter: String, forms: PersonalFormIndex): ActiveWordSlice? {
        letters.read(textBefore, textAfter)
        val found = TapWordSuggester.extractActiveWord(textBefore, textAfter, forms)
        standsBehind(textAfter.takeWhile(TapWordSuggester::isWordChar), isWord = found == null)
        if (found == null) {
            presses.beginWord()
            return null
        }
        val parted = endedBy(SPACE, found)
        return if (behind.isWord && parted != null) parted else found
    }

    /** The field was read with [letters] directly behind the caret. [isWord] is how they look when they were not there before. */
    private fun standsBehind(letters: String, isWord: Boolean) {
        if (letters != behind.letters) behind = Behind(letters, isWord)
    }

    /** What the row asks about [word], typed just before the caret and behind [textBefore]. */
    fun question(word: String, textBefore: String, rules: WordRules): WordQuestion =
        question(word, textBefore, rules, presses.pressesOf(word))

    /** As [question], for the word [at] the caret ([wordAt]). */
    fun question(at: ActiveWordSlice, textBefore: String, rules: WordRules): WordQuestion {
        val question = question(at.word, textBefore, rules, presses.pressesOf(at.word, at.charsBeforeCursor))
        // No key ends a word that goes on behind the caret, so nothing the row says of it is what will be written.
        return if (at.isMidWord) question.copy(mayChange = false) else question
    }

    private fun question(word: String, textBefore: String, rules: WordRules, presses: List<TapStreamBuffer.Entry>) = WordQuestion(
        word = word,
        previous = PersonalTypingModel.contextOf(textBefore),
        presses = presses,
        mayChange = rules.mayChange,
        kept = word in kept,
        automaticCapitals = rules.autoCapitalizes && rules.policy.allowAutoCap && rules.policy.capitalizesWords,
        // Drills measure the layout, so personal shorthands do not rewrite their words.
        expandsShorthands = !rules.isDrill,
        profile = rules.profile,
        forms = rules.forms,
    )

    /** The word that [end] ends where the field was read with [found] at the caret ([WordEnd.wordBefore]); null for none. */
    fun endedBy(end: WordEnd, found: ActiveWordSlice): ActiveWordSlice? {
        // After a key pressed so fast that the row has not read the field, the next letters are typed in front of the same ones.
        val after = found.word.drop(found.charsBeforeCursor)
        standsBehind(after, isWord = false)
        letters.found(found.word.take(found.charsBeforeCursor).takeLastWhile(TapWordSuggester::isWordChar), after)
        presses.resumeWord(found.word, found.charsBeforeCursor)
        return end.wordBefore(found, presses.pressesOf(found.word, found.charsBeforeCursor).take(found.charsBeforeCursor))
    }

    /**
     * What [end] makes of [word] before the caret, behind [textBefore]: as the row shows it, or worked out now where the
     * row has not caught up with the typing. Null when this key leaves the word as it is.
     */
    fun atEnd(end: WordEnd, word: String, textBefore: String, rules: WordRules, seenWords: Set<String>): WordDecision? {
        val engine = engine() ?: return null
        if (!rules.mayChange) return null
        val question = question(word, textBefore, rules)
        val decision = shownFor(question) ?: engine.decide(question, seenWords)
        return decision.takeIf { end.mayChangeWord(rules) { engine.isUndecidedWord(decision) } }
    }

    /** What the row offers for [word] before the caret, behind [textBefore]; nothing where it has not caught up with the typing. */
    fun offered(word: String, textBefore: String, rules: WordRules): List<TapSuggestion> =
        shownFor(question(word, textBefore, rules))?.row.orEmpty()

    private fun shownFor(question: WordQuestion): WordDecision? = shown?.takeIf { it.question == question }

    /** Whether the letters of the word that the row is about say no more than which keys were pressed. */
    val shownNamesKeys: Boolean
        get() = shown?.let { engine()?.isUndecidedWord(it) } == true

    /** Whether the letters of [word] before the caret say no more than that where [written] took their place. */
    fun namesKeys(word: String, written: String): Boolean =
        engine()?.isUndecidedWord(word, presses.pressesOf(word), listOf(written)) == true

    /** Whether [word], wherever it stands in the field, is no word to save, because its letters only name keys. */
    fun isUndecidedWord(word: String, rules: WordRules, seenWords: Set<String>): Boolean {
        val engine = engine() ?: return false
        val picked = presses.pickedPressesOf(word)
        if (picked.isEmpty()) return engine.isUndecidedWord(word, picked)
        return engine.isUndecidedWord(engine.decide(question(word, "", rules, picked), seenWords))
    }

    /** As [TapWordSuggester.isUndecidedWord], for the word that [decision] is about, beside the words of its row. */
    private fun TapWordSuggester.isUndecidedWord(decision: WordDecision): Boolean =
        isUndecidedWord(decision.question.word, decision.question.presses, decision.row.map(TapSuggestion::word))

    private companion object {
        val SPACE = WordEnd.Typed(" ")
        val NOT_READ = Behind("", isWord = false)
    }
}
