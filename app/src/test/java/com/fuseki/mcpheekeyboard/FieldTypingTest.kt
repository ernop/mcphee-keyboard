package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.suggest.WordQuestion
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a run of keys, taps, pastes and caret moves makes of the words of a field. Most of these ask an [eager] rule, which
 * writes another word whenever it may: then a word stays only because of what happened to it.
 */
class FieldTypingTest {
    private val qwerty = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private fun engine(lead: Float) = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, ruleWith(lead = lead), TestLexiconAssets.commonNamesText,
    )

    private val eager by lazy { engine(-1_000f) }
    private val tap by lazy { engine(TestLexiconAssets.meantWordRule.lead) }

    private val ordinary = WordRules(
        autoCorrects = true,
        autoCapitalizes = true,
        policy = FieldPolicy.DEFAULT,
        contentWithheld = false,
        isDrill = false,
        profile = "standard",
        forms = PersonalFormIndex.EMPTY,
    )

    private val space = WordEnd.Typed(" ")

    /** A field that shows [text] before the caret and [after] behind it, typed into on [board]. */
    private inner class Field(val engine: TapWordSuggester = eager, var board: KeyGeometry = qwerty, var rules: WordRules = ordinary) {
        val typing = FieldTyping({}) { engine }
        var text = ""
        var after = ""

        init {
            typing.startField("a field")
            use(board)
        }

        fun use(board: KeyGeometry) {
            this.board = board
            engine.updateLayoutGeometry(board)
            typing.useBoard(board)
        }

        /** The middle of the key of a letter. */
        fun placeOf(ch: Char) = if (ch.isLetter()) SwipePoint(board.keyX(ch.lowercaseChar() - 'a'), board.keyY(ch.lowercaseChar() - 'a')) else null

        fun tap(ch: Char, place: SwipePoint? = placeOf(ch)) = apply {
            typing.typed("$ch", place)
            text += ch
        }

        fun type(letters: String) = apply { letters.forEach { tap(it) } }

        fun pick(ch: Char) = apply {
            typing.typed("$ch", placeOf(ch), fromPopup = true)
            text += ch
        }

        /** The keyboard puts [added] in, as a swipe or a paste does. */
        fun putIn(added: String) = apply {
            typing.putIn(added)
            text += added
        }

        fun backspace() = apply {
            text = text.dropLast(1)
            typing.deletedBeforeCaret()
        }

        /** The caret is behind the text now, and the keyboard has read the field again. */
        fun read() = apply {
            typing.caretMoved()
            typing.wordAt(text, after, rules.forms)
        }

        /** The row where the caret is directly in front of letters: the keyboard does not follow it there, and reads the field at every key. */
        fun rowAsRead(): WordDecision? {
            typing.caretMoved()
            val at = typing.wordAt(text, after, rules.forms)
            typing.shown = at?.let { engine.decide(typing.question(it, text.dropLast(it.charsBeforeCursor), rules), emptySet()) }
            return typing.shown
        }

        /** What Space makes of the letters before the caret there. */
        fun askAsRead(): WordDecision? {
            val found = TapWordSuggester.extractActiveWord(text, after, rules.forms) ?: return null
            val ended = typing.endedBy(space, found) ?: return null
            return typing.atEnd(space, ended.word, text.dropLast(ended.charsBeforeCursor), rules, emptySet())
        }

        val word get() = checkNotNull(TapWordSuggester.extractActiveWord(text, "", rules.forms)).word
        val before get() = text.dropLast(word.length)

        fun question(): WordQuestion = typing.question(word, before, rules)

        /** The row has caught up with the typing. */
        fun row(): WordDecision = engine.decide(question(), emptySet()).also { typing.shown = it }

        fun ask(end: WordEnd = space): WordDecision? = typing.atEnd(end, word, before, rules, emptySet())

        /** What stands in place of the word after [end]. */
        fun end(end: WordEnd = space): String {
            val written = ask(end)?.written ?: word
            text = before + end.written(written)
            typing.typed(end.boundary, null)
            return written
        }
    }

    @Test
    fun theEagerRuleWritesAnotherWord() {
        for (word in listOf("form", "house", "zorbax")) assertNotEquals(word, Field().type("one $word").end())
    }

    /** Backspace takes the last press along, and the next letter brings its own. */
    @Test
    fun theRowAndSpaceKnowWhereEachLetterWasPressed() {
        val field = Field(tap).type("one ha")
        val besideR = field.placeOf('t')!!.let { SwipePoint(it.x - 0.45f, it.y) }
        field.type("x").backspace().tap('t', besideR)
        val places = listOf(field.placeOf('h'), field.placeOf('a'), besideR)
        assertEquals(places, field.question().presses.map { it.point })
        assertEquals(places, field.ask()!!.question.presses.map { it.point })
        // The end of the word leaves them, for a Backspace that comes back to it.
        field.typing.typed(" ", null)
        field.typing.deletedBeforeCaret()
        assertEquals(places, field.question().presses.map { it.point })
        assertTrue("a mark ends what came before it", Field().type("so/it").question().presses.all { it.point != null })
        // The same letters, once the caret has been elsewhere.
        field.typing.caretMoved()
        assertEquals(List(3) { null }, field.question().presses.map { it.point })
    }

    /** What the row marks is what is written: the answer it shows is taken, unless the word has changed since. */
    @Test
    fun spaceTakesTheAnswerOfTheRowWhileItIsAboutTheWord() {
        val field = Field().type("one form")
        val shown = field.row()
        assertSame(shown, field.ask())
        assertEquals(shown.row, field.typing.offered(field.word, field.before, field.rules))
        field.type("e")
        val asked = field.ask()!!
        assertEquals("forme", asked.question.word)
        assertEquals(emptyList<Any>(), field.typing.offered(field.word, field.before, field.rules))
        // Without a row, or with a slow one, Space works it out by itself.
        field.typing.shown = null
        assertEquals(asked.written, field.ask()!!.written)
        assertNull("not loaded yet", FieldTyping({}) { null }.atEnd(space, "form", "one ", ordinary, emptySet()))
    }

    @Test
    fun nothingIsChangedWhereTheSettingsOrTheFieldForbidIt() {
        val forbidden = listOf(
            "corrections are switched off" to ordinary.copy(autoCorrects = false),
            "the field takes no corrections" to ordinary.copy(policy = FieldPolicy(allowAutoCorrect = false)),
        )
        for ((why, rules) in forbidden) {
            val field = Field(rules = rules).type("one form")
            assertNull(why, field.ask())
            assertFalse("$why: the row marks nothing", field.row().row.any { it.autoCommit })
            assertEquals("$why: what the row offered is known", field.typing.shown!!.row, field.typing.offered(field.word, field.before, rules))
        }
    }

    /** With the caret inside a word the row is about the whole of it, for a tap to replace. No key writes that, so it marks nothing. */
    @Test
    fun insideAWordTheRowIsAboutTheWholeWord() {
        val typed = Field().type("one formal")
        typed.text = "one form"
        typed.after = "al, two"
        val there = Field()
        there.text = "one form"
        there.after = "al"
        val putIn = Field().putIn("one formal")
        putIn.text = "one form"
        putIn.after = "al"
        for ((how, field) in listOf("typed here" to typed, "there before" to there, "put in" to putIn)) {
            val row = field.rowAsRead()!!
            assertEquals(how, "formal", row.question.word)
            assertFalse(how, row.question.mayChange || row.row.any { it.autoCommit })
        }
        assertNull("no word behind the caret", Field().apply { text = "one "; after = "form" }.rowAsRead())
    }

    /** Space parts them from the word behind and works them out by themselves, so that is what the row marks. */
    @Test
    fun lettersTypedInFrontOfAnotherWordAreAWordOfTheirOwn() {
        fun Field.assertAlone(letters: String) {
            val row = rowAsRead()!!
            assertEquals(letters, row.question.word)
            assertEquals("the row marks what Space writes", askAsRead()!!.written, row.row.firstOrNull { it.autoCommit }?.word ?: letters)
            assertSame(row, askAsRead())
        }
        val field = Field().apply { text = "one "; after = "house (two)" }
        assertNull(field.rowAsRead())
        for (letters in listOf("f", "fo", "for", "form")) field.tap(letters.last()).assertAlone(letters)
        assertNotEquals("form", field.askAsRead()!!.written)
        // A letter of theirs taken back, and all of them.
        field.backspace().assertAlone("for")
        repeat(3) { field.backspace().rowAsRead() }
        field.tap('t').assertAlone("t")
        // The Space between two words was deleted: they are still two.
        val joined = Field().type("one form ").apply { after = "house" }
        joined.rowAsRead()
        joined.backspace().assertAlone("form")
        // The letters before were there already. What is typed in their place is a word of its own.
        val replaced = Field().apply { text = "one so "; after = "house" }
        replaced.rowAsRead()
        assertEquals("nobody typed them here", "sohouse", replaced.backspace().rowAsRead()!!.question.word)
        repeat(2) { replaced.backspace().rowAsRead() }
        replaced.type("form").assertAlone("form")
        // A Space typed inside a word leaves another one behind it, and so does one that is put in with a text.
        for (part in listOf<Field.() -> Unit>({ type(" ") }, { putIn("two ") })) {
            val parted = Field().apply { text = "one ho"; after = "use" }
            parted.rowAsRead()
            parted.part()
            assertNull(parted.rowAsRead())
            parted.type("form").assertAlone("form")
        }
        // A word was swiped there, and Backspace took it back.
        val swiped = Field().apply { text = "one "; after = "house" }
        swiped.rowAsRead()
        assertEquals("twohouse", swiped.putIn("two").rowAsRead()!!.question.word)
        swiped.text = "one "
        assertNull(swiped.rowAsRead())
        swiped.type("form").assertAlone("form")
        // A word of the row was tapped and went in with a Space, which the row has not read when typing goes on.
        fun tapped() = Field().apply { text = "one "; after = "house" }.also { it.rowAsRead() }.type("form").apply {
            rowAsRead()
            typing.tapped("horse", " ")
            text = "one horse "
        }
        tapped().type("orm").assertAlone("orm")
        // Backspace gives the letters back.
        tapped().apply { typing.tookBack("form", "horse", atCaret = true); text = "one form" }.assertAlone("form")
        // Space was pressed there before the row had read the field: what is typed next has the same word behind it.
        val fast = Field().type("form").apply { after = "house" }
        fast.askAsRead()
        fast.type(" ")
        fast.type("orm").assertAlone("orm")
    }

    @Test
    fun aCorrectionElsewhereLeavesTheCaretInsideItsWord() {
        val field = Field().apply { text = "so teh. " }.type("house").apply { text = "so teh. ho"; after = "use" }
        field.typing.caretMoved()
        assertEquals("house", field.rowAsRead()!!.question.word)
        field.typing.rewritten("the.")
        field.text = "so the. ho"
        assertEquals("house", field.rowAsRead()!!.question.word)
    }

    /** The word behind the caret lost its first letters, and gets others. */
    @Test
    fun lettersTypedForDeletedOnesGoOnWithTheWordBehind() {
        fun Field.assertWhole(word: String) = assertEquals(word, rowAsRead()!!.question.word)
        val backspace = Field().apply { text = "one x"; after = "orbax" }
        backspace.assertWhole("xorbax")
        assertNull(backspace.backspace().rowAsRead())
        backspace.tap('z').assertWhole("zorbax")
        val quickly = Field().apply { text = "one xy"; after = "orbax" }
        quickly.assertWhole("xyorbax")
        quickly.backspace().backspace().tap('z').assertWhole("zorbax")
        val delete = Field().apply { text = "one "; after = "xorbax" }
        delete.rowAsRead()
        delete.typing.deletedAfterCaret()
        delete.after = "orbax"
        assertNull(delete.rowAsRead())
        delete.tap('z').assertWhole("zorbax")
        // Put in there in one piece, so Space parts it as it stands.
        val putIn = Field().apply { text = "one "; after = "bax" }
        putIn.rowAsRead()
        putIn.putIn("zor").assertWhole("zorbax")
        // The same letters behind the caret of another field.
        val field = Field().apply { text = "one x"; after = "house" }
        field.assertWhole("xhouse")
        field.typing.startField("another field")
        field.text = ""
        assertNull(field.rowAsRead())
        assertEquals("form", field.type("form").rowAsRead()!!.question.word)
    }

    /** What the settings and the field say reaches the rule. */
    @Test
    fun theQuestionSaysWhereTheWordStands() {
        val asked = Field().type("so then form").question()
        assertEquals("then", asked.previous)
        assertTrue(asked.mayChange && asked.expandsShorthands && !asked.kept && !asked.automaticCapitals)
        assertEquals("standard", asked.profile)
        val capitals = ordinary.copy(policy = FieldPolicy(capitalizesWords = true))
        assertTrue(Field(rules = capitals).type("one").question().automaticCapitals)
        for (rules in listOf(ordinary, capitals.copy(autoCapitalizes = false), ordinary.copy(policy = FieldPolicy(capitalizesWords = true, allowAutoCap = false)))) {
            assertFalse("$rules", Field(rules = rules).type("one").question().automaticCapitals)
        }
        assertFalse(Field(rules = ordinary.copy(isDrill = true)).type("one").question().expandsShorthands)
        assertEquals("casual", Field(rules = ordinary.copy(profile = "casual")).type("one").question().profile)
    }

    /** A form that ends in a mark is one word only while it is saved, for the row as for Space. */
    @Test
    fun aShorthandThatEndsInAMarkIsShownBeforeItIsWritten() {
        val shorthand = PersonalShorthandRule("z", "zq/", "zorbax quill", activation = PersonalShorthandRule.ACTIVATION_AUTO)
        val forms = PersonalKnowledgeSnapshot(shorthands = listOf(shorthand)).formIndex
        val field = Field(rules = ordinary.copy(forms = forms)).type("one zq/")
        assertEquals("zq/", field.word)
        assertEquals("zorbax quill", field.row().row.single { it.autoCommit }.word)
        assertEquals("zorbax quill", field.end())
        assertEquals("one zorbax quill ", field.text)
    }

    /** A swipe, a paste, a saved phrase, a fix: the words are the ones that were meant, also when the caret comes back to them. */
    @Test
    fun wordsThatWerePutInWholeStay() {
        val field = Field()
        for (word in listOf("form", "House", "zorbax")) {
            field.text = "one "
            assertEquals(word, field.putIn(word).end())
        }
        val pasted = "Zorbax form,\nhouse (quill)\tteh"
        field.text = ""
        field.putIn(pasted)
        for (word in listOf("Zorbax", "form", "house", "quill", "teh")) {
            field.text = pasted.substringBefore(word) + word
            field.typing.caretMoved()
            assertEquals(word, field.end())
            assertEquals("Enter leaves it too", word, Field().putIn(word).end(WordEnd.Enter.ACTION))
        }
        // Typed letter by letter in the same field, and in the next one.
        field.text = "one "
        assertNotEquals("form", field.type("form").end())
        field.typing.startField("another field")
        field.text = ""
        assertNotEquals("form", field.type("form").end())
    }

    /** Nobody slipped in a word that was there before or that the app filled in: no key changes it, and the row marks nothing. */
    @Test
    fun aWordThatStoodThereBeforeStays() {
        for (board in listOf(qwerty, astra)) for (word in listOf("form", "house", "zorbax", "i")) {
            for (end in listOf(space, WordEnd.Typed(".")) + WordEnd.Enter.entries) {
                val field = Field(board = board).apply { text = "one $word" }.read()
                assertTrue("$word: nothing is marked", field.row().row.none { it.autoCommit })
                assertEquals("$word at $end", word, field.end(end))
                val changed = Field(board = board).apply { text = "one ${word.dropLast(1)}" }.read().tap(word.last())
                assertNotEquals("$word, its last letter typed here, at $end", word, changed.end(end))
            }
        }
        val field = Field().apply { text = "one house" }.read()
        assertTrue("the other words are offered all the same", field.row().row.any { it.word != "house" })
    }

    /** A letter typed on goes with what was put in. */
    @Test
    fun lettersTypedBehindAWordPutInAreTyped() {
        val field = Field().putIn("form").read().type("al")
        assertEquals(listOf(true, true, true, true, false, false), field.question().presses.map { it.whole })
        field.backspace().backspace()
        assertEquals("form", field.end())
    }

    /**
     * The app reports the caret and the field is read again only some letters later, or not at all where a tapped word is
     * as long as the one typed. Space must not take the word and its ending for letters that nobody typed here.
     */
    @Test
    fun lettersTypedBehindAWordPutInAreKnownBeforeTheFieldIsRead() {
        val tapped: Field.(String) -> Unit = { end ->
            text = "one "
            type("fomr").row()
            typing.tapped("form", end)
            text = "one form$end"
        }
        val swiped: Field.(String) -> Unit = { end ->
            text = "one"
            putIn(" form$end")
        }
        for ((how, goesIn) in mapOf("tapped" to tapped, "swiped, pasted or spoken" to swiped)) {
            for (reported in 0..4) for (read in reported..4) {
                val letters = "ally"
                val case = "$how, reported before letter $reported and read before letter $read"
                fun Field.typeOn() = apply {
                    for (i in 0..letters.length) {
                        if (i == reported) typing.caretMoved()
                        if (i == read) typing.wordAt(text, after, rules.forms)
                        letters.getOrNull(i)?.let(::tap)
                    }
                }
                for (field in listOf(Field().apply { goesIn("") }.typeOn(), Field().apply { goesIn("") }.type(letters))) {
                    assertEquals(case, "formally", field.word)
                    assertEquals(case, "wwwwtttt", field.question().presses.joinToString("") { if (it.whole) "w" else if (it.typed) "t" else "?" })
                }
                val another = Field().apply { goesIn(" ") }.typeOn()
                assertEquals("ally", another.word)
                assertTrue("$case: behind its Space they are a word of their own", another.question().presses.all { it.typed && !it.whole })
            }
        }
    }

    @Test
    fun theWordTappedInTheRowIsTheOneMeant() {
        for (tapped in listOf("house", "form")) {
            val field = Field().type("one form")
            field.row()
            field.typing.tapped(tapped, "")
            field.text = "one $tapped"
            assertEquals(tapped, field.end())
        }
        // The letters themselves: they stay wherever they are typed again in this field.
        val field = Field().type("one form")
        field.row()
        field.typing.tapped("form", " ")
        field.text = "one form "
        assertEquals("form", field.type("form").end())
        assertNotEquals("house", field.type("house").end())
        // Another word than the letters says nothing about the letters.
        field.type("house")
        field.row()
        field.typing.tapped("horse", " ")
        field.text = "one form horse "
        assertNotEquals("house", field.type("house").end())
    }

    /** On keys with several letters the string typed names keys, so a tap on it decides the word once and not the string for good. */
    @Test
    fun lettersThatOnlyNameKeysAreNotKept() {
        val field = Field(board = astra)
        val typed = field.typedFor("year")
        field.type(typed)
        assertFalse("no row yet", field.typing.shownNamesKeys)
        field.row()
        assertTrue(field.typing.shownNamesKeys)
        assertTrue("nothing to offer beside what is written for them", field.typing.namesKeys(typed, "year"))
        assertTrue("no word to save", field.typing.isUndecidedWord(typed, field.rules, emptySet()))
        field.typing.tapped(typed, " ")
        field.text = "$typed "
        assertFalse("the tap says that it is one", field.typing.isUndecidedWord(typed, field.rules, emptySet()))
        assertFalse(field.type(typed).question().kept)
        val onQwerty = Field().type("form")
        onQwerty.row()
        assertFalse(onQwerty.typing.shownNamesKeys || onQwerty.typing.namesKeys("form", "from"))
        assertFalse(onQwerty.typing.isUndecidedWord("form", onQwerty.rules, emptySet()))
    }

    /** The letters a tap types for [word] on the board of this field. */
    private fun Field.typedFor(word: String) = word.map(board::tapLetterOf).joinToString("")

    @Test
    fun aPickedLetterStaysThatLetter() {
        val field = Field(tap, astra)
        val typed = field.typedFor("quill")
        val picked = "quill".first { it !in typed }
        field.type(typed.substringBefore(field.board.tapLetterOf(picked))).pick(picked)
        assertEquals(listOf(true), field.question().presses.filter { it.chosen }.map { it.ch == picked })
        field.typing.caretMoved()
        assertTrue("also when the caret comes back", field.question().presses.last().chosen)
        assertFalse("a mark picked from a popup is no letter", Field().type("don").run { pick('\''); question() }.presses.last().chosen)
    }

    /** Delete takes the letter behind the caret with its press, and the others keep theirs. */
    @Test
    fun aLetterDeletedBehindTheCaretTakesItsPressAlong() {
        val field = Field().type("fo").pick('r').type("m")
        fun places(before: String, after: String): List<SwipePoint?> =
            field.typing.question(field.typing.wordAt(before, after, PersonalFormIndex.EMPTY)!!, "", ordinary).presses.map { it.point }
        field.typing.caretMoved()
        assertEquals("form".map(field::placeOf), places("fo", "rm"))
        field.typing.deletedAfterCaret()
        assertEquals("fom".map(field::placeOf), places("fo", "m"))
    }

    @Test
    fun anotherFieldBeginsWithNothing() {
        val field = Field().type("one fo")
        field.row()
        field.typing.startField("another field")
        field.text = ""
        assertNull("the row is not about this field", field.typing.shown)
        assertTrue("letters of another field are none of this word", field.type("it").question().presses.all { it.point != null })
    }

    /** Backspace, Undo or a tap on the typed letters: they are at the caret again, and Space does not change them a second time. */
    @Test
    fun lettersThatWereTakenBackStayInThisField() {
        val field = Field().type("one form")
        val places = field.question().presses
        assertNotEquals("form", field.end())
        field.typing.tookBack("form", "from", atCaret = true)
        field.text = "one form"
        assertEquals("typing goes on from its presses", places, field.question().presses)
        assertEquals("form", field.end())
        assertEquals("wherever it stands", "Form", field.type("Form").end())
        field.typing.startField("another field")
        assertNotEquals("in another field", "form", field.type("form").end())
        // The Space behind them stays with a tap on them: the next letter begins a word.
        val kept = Field().type("one form")
        kept.end()
        kept.typing.tookBack("form", "from", atCaret = false)
        kept.text = "one form "
        assertEquals(listOf(true, true), kept.type("al").question().presses.map { it.isKnown })
        // After an edit that the editor garbled, the word the field shows stays.
        val garbled = Field().type("form")
        garbled.typing.keep("form")
        assertEquals("form", garbled.end())
    }

    /** The places of the letters are those of the old keys, and say nothing on the new ones. */
    @Test
    fun aWordTypedOnAnotherBoardIsNotReadAsPressesOnThisOne() {
        val words = TestLexiconAssets.en30kText.lineSequence().filter { word -> word.length in 4..9 && word.all { it in 'a'..'z' } }.take(3_000).toList()
            .let { all -> all.filterIndexed { i, _ -> i % 50 == 0 } }
        for (other in listOf(astra, KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_INVERTED))) {
            val changed = words.filter { word ->
                val field = Field(tap).type("one $word")
                field.row()
                field.use(other)
                assertNull("the row is worked out again", field.typing.shown)
                assertEquals(List(word.length) { null }, field.question().presses.map { it.point })
                field.end() != word
            }
            assertTrue("${changed.size} of ${words.size} right words are changed: $changed", changed.size <= 1)
        }
        val field = Field(tap).type("one form")
        val shown = field.row()
        field.use(qwerty)
        assertSame("the same board", shown, field.typing.shown)
        assertTrue(field.question().presses.all { it.point != null })
        // Letters picked from a popup and words put in whole are what they are on every board.
        field.pick('s')
        field.use(astra)
        assertTrue(field.question().presses.last().chosen)
        field.text = "one "
        assertEquals("form", field.putIn("form").apply { use(qwerty) }.end())
    }

    /** What it changes would be sent before anyone sees it: nothing in private text, also where a paste made it private. */
    @Test
    fun enterLeavesPrivateTextAndAddresses() {
        val withheld = ordinary.copy(contentWithheld = true)
        val address = ordinary.copy(policy = FieldPolicy(isUriOrEmailField = true))
        for (enter in WordEnd.Enter.entries) {
            assertNotEquals("form", Field().type("one form").end(enter))
            for (rules in listOf(withheld, address)) assertEquals("form", Field(rules = rules).type("one form").end(enter))
            assertEquals("no letter of it was typed here", "form", Field().run { text = "one form"; end(enter) })
        }
        for (rules in listOf(withheld, address)) assertNotEquals("Space shows it first", "form", Field(rules = rules).type("one form").end())
    }

    /** Words that the replacement begins or ends in are put in as they then stand; a deletion writes none. */
    @Test
    fun aReplacementPutsInTheWordsItTouches() {
        fun wordsOf(text: String, replaced: String, by: String): String {
            val at = text.indexOf(replaced)
            return checkNotNull(TextEditPlanner.planReplacement(text, text.length, text.length, at, at + replaced.length, replaced, by)).undoRecord.wordsPutIn
        }
        assertEquals("zorbax,", wordsOf("one zorbux, two", "u", "a"))
        assertEquals("quill form", wordsOf("one house two", "house", "quill form"))
        assertEquals("(house)", wordsOf("one (horse)", "r", "u"))
        assertEquals("zorbax", wordsOf("zorbux", "zorbux", "zorbax"))
    }

    /**
     * Backspace gives the key letters back, for a comma in place of the Space or for another word from the row. They name
     * keys as before, so they are worked out again, there and the next time they are typed, as after a tap on them
     * ([lettersThatOnlyNameKeysAreNotKept]).
     */
    @Test
    fun keyLettersThatWereTakenBackAreWorkedOutAgain() {
        val field = Field(tap, astra)
        val typed = field.typedFor("you")
        assertNotEquals("you", typed)
        fun takeBack() {
            field.typing.tookBack(typed, "you", atCaret = true)
            field.text = field.text.removeSuffix("you ") + typed
        }
        assertEquals("you", field.type(typed).end())
        takeBack()
        assertEquals("the row says so", "you", field.row().row.single { it.autoCommit }.word)
        assertEquals("you", field.end(WordEnd.Typed(",")))
        assertEquals("you", field.type(" $typed").end())
        takeBack()
        field.row()
        field.typing.tapped("your", " ")
        field.text = "you, your "
        assertEquals("you", field.type(typed).end())
        assertEquals("nor do they stay in the field once it is left", "you", field.run {
            takeBack()
            typing.startField("another field")
            typing.startField("a field")
            read().end()
        })
    }

    /** Letters that spell a word can be the word that was meant, also where they could stand for others of their keys. */
    @Test
    fun aWordOfKeyLettersThatWasTakenBackStays() {
        val field = Field(board = astra)
        assertEquals("tap types each of its letters", "dad", field.typedFor("dad"))
        val written = field.type("dad").end()
        assertNotEquals("dad", written)
        field.typing.tookBack("dad", written, atCaret = true)
        field.text = "dad"
        assertEquals("dad", field.end())
        // With one letter picked it is a word that is being spelled.
        val spelled = Field(board = astra).run { pick('z').type("or").pick('b').type("ax") }
        val instead = spelled.end()
        spelled.typing.tookBack("zorbax", instead, atCaret = true)
        spelled.text = "zorbax"
        assertEquals("zorbax", spelled.end())
    }

    /** One letter was picked from its popup and the others were tapped: Enter writes the word that the row marks, in every field. */
    @Test
    fun enterWorksOutTappedLettersBesideAPickedOne() {
        val address = ordinary.copy(policy = FieldPolicy(isUriOrEmailField = true))
        for ((where, rules) in listOf("ordinary" to ordinary, "address" to address, "private" to ordinary.copy(contentWithheld = true))) {
            for (enter in WordEnd.Enter.entries) {
                val field = Field(tap, astra, rules).pick('w')
                field.type(field.typedFor("ork"))
                assertEquals("$where, $enter: marked", "work", field.row().row.singleOrNull { it.autoCommit }?.word)
                assertEquals("$where, $enter: written", "work", field.end(enter))
            }
        }
    }

    /** A correction was taken back, then another app was looked at: Enter does not make it again. */
    @Test
    fun enterLeavesAWordTakenBackBeforeTheFieldWasLeft() {
        val field = Field(tap)
        assertEquals("the", field.type("teh").end())
        field.typing.tookBack("teh", "the", atCaret = true)
        field.text = "teh"
        assertEquals("at once", "teh", Field(tap).run { type("teh").end(); typing.tookBack("teh", "the", atCaret = true); text = "teh"; end(WordEnd.Enter.ACTION) })
        field.typing.startField("another field")
        assertEquals("not there", "the", field.run { text = ""; type("teh").end() })
        field.typing.startField("a field")
        field.text = "teh"
        assertEquals("teh", field.read().end(WordEnd.Enter.ACTION))
        field.text = "one "
        assertEquals("typed anew it is worked out", "the", field.type("teh").end())
    }

    /** Nothing of a private text is kept for the way back to its field, neither how it was typed nor what was taken back. */
    @Test
    fun aPrivateFieldThatWasLeftIsForgotten() {
        val field = Field().type("form")
        field.typing.tookBack("form", "from", atCaret = false)
        field.typing.typed(" ", null)
        field.putIn("house")
        field.typing.forgetField()
        for (name in listOf("another field", "a field")) {
            field.typing.startField(name)
            for (word in listOf("form", "house")) {
                field.text = word
                assertTrue("$word in $name", field.question().run { !kept && presses.none { it.isKnown } })
            }
        }
    }

    /** A shorthand that ends in a mark: the row marks what it stands for, and Enter writes that as Space does. */
    @Test
    fun enterWritesAShorthandThatEndsInAMark() {
        val shorthand = PersonalShorthandRule("z", "zq/", "zorbax quill", activation = PersonalShorthandRule.ACTIVATION_AUTO)
        val forms = PersonalKnowledgeSnapshot(shorthands = listOf(shorthand)).formIndex
        for (enter in WordEnd.Enter.entries) {
            val field = Field(tap, rules = ordinary.copy(forms = forms)).type("one zq/")
            assertEquals("zorbax quill", field.row().row.single { it.autoCommit }.word)
            assertEquals("$enter", "zorbax quill", field.end(enter))
        }
    }

    /** Typed over a selection or behind a word just given back, faster than the field is read: the app reports the caret after each letter. */
    @Test
    fun lettersTypedBeforeTheFieldIsReadAreKnownAsTyped() {
        val field = Field(tap, astra)
        for (letter in field.typedFor("you")) {
            field.tap(letter)
            field.typing.caretMoved()
        }
        field.read()
        assertEquals("you", field.row().row.singleOrNull { it.autoCommit }?.word)
        assertEquals("you", field.end(WordEnd.Enter.ACTION))
    }

    /** Only until the field is read with the caret behind no word: then the next letters begin another one. */
    @Test
    fun lettersTypedBeforeTheCaretStoodBehindNoWordDoNotGoOn() {
        for (read in listOf(false, true)) {
            val field = Field()
            for (letter in "shot") {
                field.tap(letter)
                field.typing.caretMoved()
            }
            field.text = "one "
            if (read) assertNull(field.rowAsRead())
            field.text = "a shot"
            assertEquals("read $read", List(4) { !read } + true, field.tap('s').question().presses.map { it.typed })
        }
    }

    /** Such letters typed directly in front of another word, in an app that reports the caret late, at any pace. */
    @Test
    fun lettersTypedInFrontOfAnotherWordAreKnownHoweverLateTheFieldIsRead() {
        val letters = Field(tap, astra).typedFor("you")
        for (reported in 1..letters.length) for (read in reported..letters.length) {
            val field = Field(tap, astra).apply { text = "one "; after = "house" }
            assertNull(field.rowAsRead())
            letters.forEachIndexed { i, letter ->
                field.tap(letter)
                if (i + 1 == reported) field.typing.caretMoved()
                if (i + 1 == read) field.typing.wordAt(field.text, field.after, field.rules.forms)
            }
            val case = "reported after $reported letters and read after $read"
            assertEquals(case, "you", field.rowAsRead()!!.row.firstOrNull { it.autoCommit }?.word)
            assertEquals(case, "you", field.askAsRead()!!.written)
        }
    }
}
