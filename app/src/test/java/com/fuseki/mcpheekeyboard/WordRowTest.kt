package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.LetterInputOrigin
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordChip
import com.fuseki.mcpheekeyboard.suggest.WordRow
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Where the letters touched stand in the row of suggestions when others stand on the screen, and which letters can be
 * saved and written with a capital there. The words of the row and their order are those of [TapWordSuggester.decide].
 */
class WordRowTest {
    private val qwerty = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private val tap by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText, TestLexiconAssets.webListText,
        )
    }

    /** A word typed on [board] behind some text, with the letters on the screen following it or not. */
    private inner class Typed(private val board: KeyGeometry, follow: Boolean = true) {
        private val rules = WordRules(
            autoCorrects = true, autoCapitalizes = true, FieldPolicy.DEFAULT, contentWithheld = false, isDrill = false,
            lettersFollow = follow, profile = "standard", forms = PersonalFormIndex.EMPTY,
        )
        val typing = FieldTyping({}) { tap }
        var screen = ""

        init {
            tap.updateLayoutGeometry(board)
            typing.useBoard(board)
            typing.startField("a field", textLeft = null)
        }

        /** Each letter of [word] is touched where it lies, or [beside] it for one of them. */
        fun type(word: String, beside: Map<Int, Char> = emptyMap()) = apply {
            word.forEachIndexed { i, ch ->
                val touched = beside[i] ?: ch
                val key = "${board.tapLetterOf(touched)}"
                // Between the two keys, a little nearer to the wrong one.
                fun between(at: (Int) -> Float) = at(touched - 'a') * 0.55f + at(ch - 'a') * 0.45f
                typing.typed(key, SwipePoint(between(board::keyX), between(board::keyY)))
                took(key)
            }
        }

        fun pick(letters: String) = apply {
            for (ch in letters) {
                typing.typed("$ch", SwipePoint(board.keyX(ch - 'a'), board.keyY(ch - 'a')), origin = LetterInputOrigin.POPUP)
                took("$ch")
            }
        }

        private fun took(letter: String) {
            screen += letter
            typing.read(screen, BEFORE, rules, mayChangeEarlier = true)?.let {
                typing.shows(it)
                screen = it
            }
        }

        val touched get() = typing.touched(screen)

        fun row(): WordRow {
            typing.shown = tap.decide(typing.question(screen, BEFORE, rules), emptySet())
            return typing.row!!
        }

        /** The words that the decision gives, without the letters touched. */
        val words get() = typing.shown!!.row.map { it.word }.filter { it != touched }
    }

    private fun WordRow.shown() = chips.map {
        when (it) {
            is WordChip.Word -> it.suggestion.word
            is WordChip.Save -> "+ ${it.letters}"
            is WordChip.Capital -> "${it.label} ${it.letters}"
        }
    }

    private fun capital(letters: String) = "\u2191${letters.first().uppercaseChar()} $letters"

    @Test
    fun onKeysOfTheirOwnTheRowStandsAsItWasDecided() {
        for (follow in listOf(false, true)) {
            val typed = Typed(qwerty, follow).type("brindlor")
            val row = typed.row()
            assertEquals("brindlor", typed.screen)
            assertEquals(typed.words.take(2) + capital("brindlor") + typed.words.drop(2) + "+ brindlor", row.shown())
            assertNull(row.touched)
            // What is in a list needs neither.
            val listed = Typed(qwerty, follow).type("weather")
            assertEquals(listed.row().shown(), listed.typing.shown!!.row.map { it.word })
        }
    }

    /** There they are what was typed: first, or beside the word that Space writes. */
    @Test
    fun onKeysOfTheirOwnTheLettersTouchedKeepThePlaceTheyWereGiven() {
        val typed = Typed(qwerty).type("weather", beside = mapOf(1 to 'r'))
        val row = typed.row()
        assertEquals("weather", typed.screen)
        assertEquals("wrather", typed.touched)
        assertFalse("nothing is written in place of the word", typed.typing.shown!!.row.any { it.autoCommit })
        assertEquals("wrather", (row.chips.first() as WordChip.Word).suggestion.word)
        assertNull(row.touched)
        assertEquals(typed.typing.shown!!.row.map { it.word }, row.words)
    }

    /** On keys with several letters they cost no word its place. */
    @Test
    fun theLettersOfSeveralKeysStandBehindTheWordsThatFitThem() {
        for (word in listOf("year", "weather", "kitchen")) {
            val typed = Typed(astra).type(word)
            val row = typed.row()
            assertEquals(word, typed.screen)
            assertEquals("no control takes a place either", typed.words, row.shown())
            assertEquals(TapSuggestion(typed.touched, autoCommit = false, kind = TapSuggestion.Kind.LITERAL), row.touched)
            assertEquals("a tap may write them", typed.words + typed.touched, row.words)
        }
        // Also while the words that fit go on.
        val begun = Typed(astra).type("kitche")
        val row = begun.row()
        assertEquals(begun.touched, row.touched?.word)
        assertEquals("the letters read for it can be saved, behind all words", begun.words + capital("kitche") + "+ kitche", row.shown())
        // Where the finger was on the key beside, the word on the screen fits all the same.
        val slipped = Typed(astra).type("weather", beside = mapOf(3 to 'g'))
        assertEquals("weather", slipped.screen)
        assertEquals(slipped.touched, slipped.row().touched?.word)
    }

    @Test
    fun lettersThatStandOnTheScreenAreNotOfferedAgain() {
        for (typed in listOf(Typed(astra).type("the"), Typed(astra, follow = false).type("weather"), Typed(astra).pick("weather"))) {
            val row = typed.row()
            assertEquals(typed.touched, typed.screen)
            assertNull(row.touched)
            assertEquals(typed.typing.shown!!.row.map { it.word }, row.words)
        }
        // A word that they spell too stands among the others already.
        val home = Typed(astra).type("home")
        assertEquals("hole", home.touched)
        assertTrue("hole" in home.row().words)
        assertNull(home.row().touched)
    }

    /** A name is spelled out on the keys, and then nothing else fits them. */
    @Test
    fun whereNoWordFitsTheLettersTouchedStandBesideTheMarkedWord() {
        val typed = Typed(astra).type("brindlor")
        val row = typed.row()
        val touched = typed.touched
        assertTrue("other letters are on the screen", typed.screen != touched)
        val marked = typed.typing.shown!!.row.filter { it.autoCommit }.map { it.word }
        assertEquals(1, marked.size)
        assertEquals(
            marked + touched + capital(touched) + "+ $touched" + (typed.words - marked.toSet()) + capital(typed.screen) + "+ ${typed.screen}",
            row.shown(),
        )
        assertNull(row.touched)
        // The letters on the screen are no word that fits either.
        assertTrue(typed.screen in typed.words)

        // With the letters left as touched, they stand there already, but can be saved and capitalized all the same.
        val left = Typed(astra, follow = false).type("brindlor")
        val rest = left.row().shown() - marked.toSet()
        assertEquals(touched, left.screen)
        assertEquals(listOf(capital(touched), "+ $touched"), rest.take(2))
        assertFalse(touched in left.row().words)
        assertEquals("once", 1, rest.count { it == "+ $touched" })
    }

    /** What keys alone spell is nothing to save while a word fits them. */
    @Test
    fun keyLettersAreNotOfferedForTheDictionary() {
        for (follow in listOf(false, true)) {
            for (word in listOf("year", "weather", "kitch")) {
                val typed = Typed(astra, follow).type(word)
                assertFalse("$word: ${typed.row().shown()}", "+ ${typed.touched}" in typed.row().shown())
            }
        }
        // Spelled out from the popups, a word is one to save.
        val spelled = Typed(astra).pick("brindlor").row()
        assertTrue("${spelled.shown()}", "+ brindlor" in spelled.shown() && capital("brindlor") in spelled.shown())
    }

    /** Pixels: as many chips stand before the letters touched as leave them in view. */
    @Test
    fun theLettersTouchedStandAtTheLeftEndOfWhatIsSeen() {
        fun before(touched: Int, vararg others: Int, free: Int) = UnifiedToolAreaPlanner.chipsBefore(touched, others.toList(), gap = 5, free)
        assertEquals(2, before(60, 100, 100, 100, free = 290))
        assertEquals("the gaps count", 1, before(60, 100, 100, 100, free = 269))
        assertEquals(2, before(60, 100, 100, 100, free = 270))
        assertEquals("all of them", 3, before(60, 100, 100, 100, free = 1000))
        assertEquals("never in the place of the first", 1, before(200, 300, 100, free = 290))
        assertEquals("nothing to stand behind", 0, before(60, free = 290))
        val random = Random(5)
        repeat(5_000) {
            val others = List(random.nextInt(7)) { 30 + random.nextInt(200) }
            val touched = 30 + random.nextInt(200)
            val free = random.nextInt(900)
            fun taken(n: Int) = touched + others.take(n).sumOf { it + 5 }
            val n = UnifiedToolAreaPlanner.chipsBefore(touched, others, gap = 5, free)
            assertTrue("$others $touched $free: $n", n <= 1 || taken(n) <= free)
            assertTrue("one more would hide them", n == others.size || taken(n + 1) > free)
        }
    }

    private companion object {
        const val BEFORE = "we saw the "
    }
}
