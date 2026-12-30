package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint

/** How a typed letter entered the field, driving both Rust `chosen` provenance and `key_events.event_type`. */
internal enum class LetterInputOrigin(val eventType: String) {
    TAP("tap"),
    POPUP("long_press"),
    FLICK("literal_flick"),
    SPELL("literal_qwerty");

    val isExplicitLetter: Boolean get() = this != TAP
}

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
    /** The setting "Letters while typing" for the board in use: the letters on the screen follow the word. */
    val lettersFollow: Boolean,
    /** Token-level literal intent (e.g., temporary Spell QWERTY or Caps Lock word-end lock). */
    val literalWord: Boolean = false,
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

    /** The row about it; null while there is none. */
    val row: WordRow? get() {
        val decision = shown ?: return null
        return WordRow.of(decision, checkNotNull(board) { "NO_BOARD" }, engine() ?: return null)
    }

    /**
     * The letters directly behind the caret when the field was last read, and whether they are a word of their own: then
     * what is typed in front of them is another word. Else it goes on with theirs, also after the letters before the caret
     * were deleted. The same letters at another place are others: [textBefore] is what stood in front of the word there, null
     * once the keyboard has changed that itself.
     */
    private data class Behind(val letters: String, val isWord: Boolean, val textBefore: TypingShadow.Snapshot?)

    private var behind = NOT_READ

    /** The letters typed one behind the other since the field was last read, as they stand; null once more than these came or went. */
    private var typedSinceRead: String? = ""

    // --- what happens ---

    /**
     * Typing goes on in [field]. What is known of the words typed and put in there before holds again once it shows the text
     * that was left there; [textLeft] is the one before the caret of the field left now, null when that is not known. The
     * words that stay in that field do so for the way back as well, where they stand; typed again, they are worked out again.
     */
    fun startField(field: String, textLeft: TypingShadow.Snapshot?) {
        presses.enterField(field, textLeft, right = kept.words)
        letters.clear()
        kept.clear()
        shown = null
        behind = NOT_READ
        typedSinceRead = ""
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

    /** Freezes the visible active [word] around [caret] as chosen literal letters before switching boards. */
    fun freezeActiveToken(word: String, caret: Int = word.length) {
        presses.freezeActiveToken(word, caret)
        shown = null
    }

    /** A key has put [text] into the field: by a tap at [place], a letter with its number [tap] in the recording, or an explicit letter [origin]. */
    fun typed(text: String, place: SwipePoint?, tap: Int? = null, origin: LetterInputOrigin = LetterInputOrigin.TAP) {
        val ch = text.singleOrNull()
        if (ch != null && TapWordSuggester.isWordChar(ch)) {
            typedSinceRead = typedSinceRead?.plus(ch)
            letters.typed(ch, tap)
            return presses.recordChar(
                ch,
                place,
                chosen = origin.isExplicitLetter && ch.isLetter(),
                isOnlyLetter = origin.isExplicitLetter || board?.isMergedChar(ch) == false,
            )
        }
        letters.typedEnd(text.length)
        if (text == " ") presses.recordSpace() else presses.clear()
        partFromBehind()
    }

    /** What stands before the caret has ended, so the letters behind it are a word of their own. */
    private fun partFromBehind() {
        behind = behind.copy(isWord = true, textBefore = null)
        typedSinceRead = ""
    }

    /**
     * The letters to show for [word], before the caret and behind [textBefore], whose last one is that of the key just touched
     * ([TapWordSuggester.read]); null where it stands as touched. [mayChangeEarlier] says whether the letters before it are
     * sure to stand in the field, so that others can be written for them.
     */
    fun read(word: String, textBefore: String, rules: WordRules, mayChangeEarlier: Boolean): String? {
        if (!readsLetters(rules)) return null
        return engine()?.read(question(word, textBefore, rules), kept, mayChangeEarlier)
    }

    /** Whether letters are read as they are typed. A drill measures the keys touched, and a terminal acts on every letter at once. */
    private fun readsLetters(rules: WordRules): Boolean {
        if (!rules.lettersFollow || rules.literalWord || rules.isDrill || !rules.policy.allowComposing || behind.letters.isNotEmpty()) return false
        // An address or a name typed on keys of its own is right as touched. Letters that only name keys are no address either.
        return board?.hasMergedKeys == true || !(rules.policy.isUriOrEmailField || rules.policy.appRequestedNoSuggestions)
    }

    /** The field took [word], as it was read, for the word before the caret. */
    fun shows(word: String) {
        presses.show(word)
        letters.shows(word)
        typedSinceRead = typedSinceRead?.let { word.takeLast(it.length) }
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
        if (last.isEmpty()) return partFromBehind()
        presses.resumeWord(last)
        behind = behind.copy(textBefore = null)
        typedSinceRead = null
    }

    /** As [putIn], for [words] anywhere in the field. */
    fun rewritten(words: String) {
        letters.moved()
        presses.putWhole(words)
        behind = behind.copy(textBefore = null)
    }

    /**
     * [chosen] was tapped in the row and takes the place of the word at the caret, with [end], the Space that goes in with it
     * or nothing. When it is the letters on the screen, they stay like letters that were taken back, unless they only name
     * keys: then the tap says which word they were. So do those touched where others were read, but for a word that the same
     * keys spell beside others. [lettersBehind] of the word stood behind the caret.
     */
    fun tapped(chosen: String, end: String, lettersBehind: Int) {
        val question = shown?.question
        val stays = when (chosen) {
            question?.word -> !namesKeys(question)
            question?.touched -> !namesKeys(question.asTouched()) || engine()?.isKnownWord(chosen) != true
            else -> false
        }
        if (stays) kept.add(chosen)
        letters.replaced(end.length, lettersBehind)
        putWhole(chosen + end)
    }

    /**
     * [written] was taken back, and [word] is at the caret again as it stood there, unless what ended it still stands behind
     * it. It stays now. Letters that only name keys and spell no word do not: another word was meant, or only the Space was
     * too much, so they are worked out again.
     */
    fun tookBack(word: String, written: String, rules: WordRules, atCaret: Boolean) {
        if (!namesKeys(word, written, rules) || engine()?.isKnownWord(word) == true) kept.add(word)
        letters.tookBack(word, atCaret)
        if (atCaret) presses.resumeWord(word)
        behind = behind.copy(textBefore = null)
    }

    /** [word] stays as it stands for the rest of the field. */
    fun keep(word: String) = kept.add(word)

    fun deletedBeforeCaret() {
        letters.deletedBefore(1)
        presses.popLast()
        typedSinceRead = typedSinceRead?.takeIf { it.isNotEmpty() }?.dropLast(1)
        if (typedSinceRead == null) behind = behind.copy(textBefore = null)
    }

    fun deletedAfterCaret() {
        letters.deletedAfter(1)
        presses.deleteAfterCaret()
        behind = behind.copy(letters = behind.letters.drop(1), isWord = false)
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
        presses.fieldShows(textBefore)
        letters.read(textBefore, textAfter)
        val found = TapWordSuggester.extractActiveWord(textBefore, textAfter, forms)
        standsBehind(textAfter.takeWhile(TapWordSuggester::isWordChar), found, textBefore)
        if (found == null) {
            presses.beginWord()
            return null
        }
        val parted = endedBy(SPACE, found, textBefore)
        return if (behind.isWord && parted != null) parted else found
    }

    /**
     * The field was read with [letters] directly behind the caret, [textBefore] in front of it and [found] as the word there.
     * Unless they stood there before, they are a word of their own where none, or only letters typed since, is in front of them.
     */
    private fun standsBehind(letters: String, found: ActiveWordSlice?, textBefore: String) {
        val before = TypingShadow.Snapshot(
            textBefore.substring(0, TapWordSuggester.wordRunStart(textBefore)), isAll = textBefore.length < TypingShadow.TAIL_CHARS,
        )
        if (letters != behind.letters || behind.textBefore?.isSamePlace(before) == false) {
            val isWord = found == null || found.word.take(found.charsBeforeCursor).equals(typedSinceRead, ignoreCase = true)
            behind = Behind(letters, isWord, before)
        } else {
            behind = behind.copy(textBefore = before)
        }
        typedSinceRead = ""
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
        isLetterHere = joinsLetter(textBefore),
        presses = presses,
        mayChange = rules.mayChange,
        lettersFollow = rules.lettersFollow,
        kept = word in kept,
        automaticCapitals = rules.autoCapitalizes && rules.policy.allowAutoCap && rules.policy.capitalizesWords,
        // Drills measure the layout, so personal shorthands do not rewrite their words.
        expandsShorthands = !rules.isDrill,
        literal = rules.literalWord,
        profile = rules.profile,
        forms = rules.forms,
    )

    /**
     * The letters of the keys touched for [word], with the caret after its first [caret] letters: what the recording and the
     * learned key centers call the word, whatever was read for them.
     */
    fun touched(word: String, caret: Int = word.length): String = touchedLetters(word, presses.pressesOf(word, caret))

    /** The word that [end] ends where the field was read with [found] at the caret, behind [textBefore] ([WordEnd.wordBefore]); null for none. */
    fun endedBy(end: WordEnd, found: ActiveWordSlice, textBefore: String): ActiveWordSlice? {
        // After a key pressed so fast that the row has not read the field, the next letters are typed in front of the same ones.
        val after = found.word.drop(found.charsBeforeCursor)
        standsBehind(after, found, textBefore)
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
        // Only its capital may be missing.
        if (end.boundary == "." && engine.isInitial(question) && !decision.written.equals(word, ignoreCase = true)) return null
        return decision.takeIf { end.mayChangeWord(rules) { engine.isUndecidedWord(decision) } }
    }

    /** What the row offers for [word] before the caret, behind [textBefore]; nothing where it has not caught up with the typing. */
    fun offered(word: String, textBefore: String, rules: WordRules): List<TapSuggestion> =
        shownFor(question(word, textBefore, rules))?.row.orEmpty()

    private fun shownFor(question: WordQuestion): WordDecision? = shown?.takeIf { it.question == question }

    /** Whether [letters], which stand on the screen for the word that the row is about or were touched for it, say no more than which keys were pressed. */
    private fun namesKeys(letters: WordQuestion): Boolean = shown?.let { engine()?.isUndecidedWord(it, letters) } == true

    /** Whether the letters of [word] before the caret say no more than that where [written] took their place. */
    fun namesKeys(word: String, written: String, rules: WordRules): Boolean =
        engine()?.isUndecidedWord(word, presses.pressesOf(word), rules.lettersFollow, listOf(written)) == true

    /** Whether [word], wherever it stands in the field, is no word to save, because its letters only name keys. */
    fun isUndecidedWord(word: String, rules: WordRules, seenWords: Set<String>): Boolean {
        val engine = engine() ?: return false
        val picked = presses.pickedPressesOf(word)
        if (picked.isEmpty()) return engine.isUndecidedWord(word, picked, rules.lettersFollow)
        return engine.isUndecidedWord(engine.decide(question(word, "", rules, picked), seenWords))
    }

    private companion object {
        val SPACE = WordEnd.Typed(" ")
        val NOT_READ = Behind("", isWord = false, textBefore = null)
    }
}
