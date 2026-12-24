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

    /** A field that shows [text] before the caret and nothing behind it, typed into on [board]. */
    private inner class Field(val engine: TapWordSuggester = eager, var board: KeyGeometry = qwerty, var rules: WordRules = ordinary) {
        val typing = FieldTyping { engine }
        var text = ""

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
            typing.question(checkNotNull(TapWordSuggester.extractActiveWord(text, "", rules.forms)), before, rules)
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
        assertNull("not loaded yet", FieldTyping { null }.atEnd(space, "form", "one ", ordinary, emptySet()))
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
        val field = Field().type("one form")
        val inside = field.typing.question(checkNotNull(TapWordSuggester.extractActiveWord("one form", "al", PersonalFormIndex.EMPTY)), "one ", ordinary)
        assertEquals("formal", inside.word)
        assertFalse("Space parts the word and changes neither half", inside.mayChange)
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
            assertEquals("Enter leaves it too", null, Field().run { putIn(word); ask(WordEnd.Enter.ACTION) })
        }
        // Typed letter by letter in the same field, and in the next one.
        field.text = "one "
        assertNotEquals("form", field.type("form").end())
        field.typing.startField("another field")
        field.text = "form"
        assertNotEquals("form", field.end())
    }

    /** A letter typed on goes with what was put in. */
    @Test
    fun lettersTypedBehindAWordPutInAreTyped() {
        val field = Field().putIn("form").read().type("al")
        assertEquals(listOf(true, true, true, true, false, false), field.question().presses.map { it.whole })
        field.backspace().backspace()
        assertEquals("form", field.end())
    }

    @Test
    fun theWordTappedInTheRowIsTheOneMeant() {
        for (tapped in listOf("house", "form")) {
            val field = Field().type("one form")
            field.row()
            field.typing.tapped(tapped)
            field.text = "one $tapped"
            assertEquals(tapped, field.end())
        }
        // The letters themselves: they stay wherever they are typed again in this field.
        val field = Field().type("one form")
        field.row()
        field.typing.tapped("form")
        field.text = "one form "
        assertEquals("form", field.type("form").end())
        assertNotEquals("house", field.type("house").end())
        // Another word than the letters says nothing about the letters.
        field.type("house")
        field.row()
        field.typing.tapped("horse")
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
        field.typing.tapped(typed)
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
        fun places(before: String, after: String): List<SwipePoint?> {
            val found = checkNotNull(TapWordSuggester.extractActiveWord(before, after, PersonalFormIndex.EMPTY))
            return field.typing.question(found, "", ordinary).presses.map { it.point }
        }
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
        field.typing.tookBack("form", atCaret = true)
        field.text = "one form"
        assertEquals("typing goes on from its presses", places, field.question().presses)
        assertEquals("form", field.end())
        assertEquals("wherever it stands", "Form", field.type("Form").end())
        field.typing.startField("another field")
        assertNotEquals("in another field", "form", field.type("form").end())
        // The Space behind them stays with a tap on them: the next letter begins a word.
        val kept = Field().type("one form")
        kept.end()
        kept.typing.tookBack("form", atCaret = false)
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
            return checkNotNull(TextEditPlanner.planReplacement(text, text.length, text.length, at, at + replaced.length, replaced, by)).wordsPutIn
        }
        assertEquals("zorbax,", wordsOf("one zorbux, two", "u", "a"))
        assertEquals("quill form", wordsOf("one house two", "house", "quill form"))
        assertEquals("(house)", wordsOf("one (horse)", "r", "u"))
        assertEquals("zorbax", wordsOf("zorbux", "zorbux", "zorbax"))
    }
}
