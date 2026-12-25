package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.OneLetterWords
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The apostrophe has no key among the letters, so `its` is typed for "it's" as much as for "its". The word before tells which
 * of the two is written, or else which is the commoner one, and the row has the other.
 */
class ContractionsTest {
    private val boards = listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC, PrefsStore.QwertyDesign.COMPACT_16_ASTRA, PrefsStore.QwertyDesign.MERGE_10)
        .map(KeyboardLayout::computeKeyGeometry)

    private fun engine() = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
        TestLexiconAssets.commonNamesText, TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
    )

    private val tap by lazy { engine() }

    private fun TapWordSuggester.typed(board: KeyGeometry, letters: String, before: String): WordDecision {
        updateLayoutGeometry(board)
        val presses = typedOn(board, letters)
        return decide(presses.joinToString("") { it.ch.toString() }, before, presses = presses)
    }

    private fun WordDecision.words() = row.map { it.word }

    private fun lettersOf(word: String) = word.replace("'", "")

    /** Each of these strings is typed for two words. */
    @Test
    fun theWordBeforeTellsWhichOfTheTwoIsMeant() {
        for (board in boards) {
            for ((before, meant) in listOf(
                "in" to "its", "the lamp lost" to "its", "because of" to "its", "because" to "it's", "I hope" to "it's", "they thought" to "it's",
                "the owls" to "were", "they" to "were", "and there" to "were", "because" to "we're", "if" to "we're", "that is why" to "we're",
                "as" to "well", "very" to "well", "it went" to "well", "because" to "we'll", "then" to "we'll", "if" to "we'll",
                "the" to "ill", "then" to "I'll", "maybe" to "I'll", "and" to "I'll",
                "the" to "shed", "a" to "shed", "because" to "she'd", "if" to "she'd",
                "a" to "shell", "the" to "hell", "because" to "he'll", "if" to "he'll",
                "now" to "let's", "so" to "let's",
            )) {
                val decision = tap.typed(board, lettersOf(meant), before)
                assertEquals("$before $meant", meant, decision.written)
            }
        }
    }

    /** Behind a comma one does begin, whatever stands in front of it. */
    @Test
    fun behindACommaAClauseBegins() {
        for (board in boards) {
            for ((before, meant) in listOf(
                "if I can" to "I'll", "yes I am" to "I'll", "as it is" to "it's", "I paid for it" to "it's", "that was it" to "let's",
            )) {
                for (mark in listOf(",", " -")) assertEquals("$before$mark $meant", meant, tap.typed(board, lettersOf(meant).lowercase(), before + mark).written)
            }
        }
    }

    /** Behind a helping verb and between a subject and its verb no other clause begins, so there it is the word without the apostrophe. */
    @Test
    fun behindAHelpingVerbNoClauseBegins() {
        for (board in boards) {
            for ((before, meant) in listOf(
                "the owl does" to "its", "it did" to "its", "each can have" to "its", "the lamp has" to "its", "the lantern is" to "its",
                "I am" to "ill", "she was" to "ill", "I'm" to "ill", "you do" to "well", "he can" to "well", "you're" to "well",
                "that is" to "hell", "it was" to "hell", "she" to "lets", "he" to "lets", "they" to "were",
            )) {
                val decision = tap.typed(board, meant, before)
                assertEquals("$before $meant", meant, decision.written)
                assertTrue("the other one is offered: ${decision.words()}", decision.words().any { '\'' in it && lettersOf(it.lowercase()) == meant })
            }
            // Letters that are no word are the contraction there too.
            for ((before, meant) in listOf("the trouble is" to "I'm", "the trouble is" to "they're", "she" to "wouldn't", "it" to "isn't")) {
                assertEquals("$before $meant", meant, tap.typed(board, lettersOf(meant).lowercase(), before).written)
            }
        }
    }

    /** `id` and "if" are the same keys on a board with fewer of them. */
    @Test
    fun aRareWordStaysWhereASubjectCannotStand() {
        for ((before, meant) in listOf("your" to "id", "an" to "id", "my" to "id", "if" to "I'd", "because" to "I'd", "I wish" to "I'd")) {
            assertEquals("$before $meant", meant, tap.typed(boards[0], lettersOf(meant), before).written)
        }
    }

    /** Hardly anyone means the noun `cant` or the adjective `wont`. */
    @Test
    fun lettersThatAreHardlyAWordBecomeTheContraction() {
        for (board in boards) {
            for ((before, meant) in listOf(
                "we" to "can't", "it" to "won't", "they" to "don't", "" to "I'm", "and" to "I'm", "because" to "they're", "that" to "isn't", "the lamps" to "aren't", "it" to "wasn't",
                "" to "That's", "so" to "there's", "" to "Didn't", "the owl" to "couldn't", "but" to "you're", "" to "He's",
            )) assertEquals("$before $meant", meant, tap.typed(board, lettersOf(meant), before).written)
        }
    }

    /** Whichever of the two will stand there, the other is one tap away, and takes the place of the least likely word. */
    @Test
    fun theRowHasTheContractionAndTheWordOfItsLetters() {
        val contractions = LexiconConstants.CONTRACTIONS.map { it.lower }
        val plain = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toSet()
        for (board in boards) {
            var both = 0
            for (contraction in contractions) for (before in listOf("", "the", "because", "we")) {
                val letters = lettersOf(contraction)
                val decision = tap.typed(board, letters, before)
                val row = decision.words().map { it.lowercase() }
                // Only the letters that a change takes the place of come on top of the number of words.
                assertTrue("$before $letters: $row", decision.row.size <= TapWordSuggester.ROW_WORDS + if (decision.change == null) 0 else 1)
                assertEquals("each once: $row", row.size, row.toSet().size)
                // Where another word of the same keys is written instead, it is about that one.
                if (lettersOf(decision.written.lowercase()) != letters) continue
                assertTrue("$before $letters: $row", contraction in row)
                if (letters !in plain || !tap.isKnownWord(letters)) continue
                both++
                assertTrue("$before $letters: $row", letters in row)
                assertEquals("they stand side by side: $row", 1, abs(row.indexOf(contraction) - row.indexOf(letters)))
            }
            assertTrue("$both", both > 30)
        }
    }

    @Test
    fun theOtherOneIsAnOrdinaryChip() {
        for ((before, letters, other) in listOf(Triple("in", "its", "it's"), Triple("because", "its", "its"), Triple("they", "were", "we're"))) {
            val decision = tap.typed(boards[0], letters, before)
            val chip = decision.row.single { it.word == other }
            assertFalse(chip.autoCommit)
            assertEquals(if ('\'' in other) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.LITERAL, chip.kind)
        }
        assertEquals("in the capitals of the word", "It's", tap.typed(boards[0], "Its", "").words().first { '\'' in it })
    }

    /** On other keys than those of its letters it is offered for the word that will stand there, not for the string. */
    @Test
    fun aSlipDoesNotHideIt() {
        for ((typed, before, written, other) in listOf(listOf("ots", "in", "its", "it's"), listOf("wrre", "they", "were", "we're"), listOf("qell", "because", "we'll", "well"))) {
            val decision = tap.typed(boards[0], typed, before)
            assertEquals(written, decision.written)
            assertTrue("${decision.words()}", other in decision.words())
        }
    }

    /** One that was typed says which is meant. */
    @Test
    fun aTypedApostropheIsKept() {
        for (board in boards) for (word in listOf("it's", "we're", "I'll", "she'd")) for (before in listOf("in", "the", "because")) {
            val decision = tap.typed(board, word, before)
            assertEquals("$before $word", word, decision.written)
            assertFalse("${decision.words()}", decision.words().any { it.lowercase() == lettersOf(word).lowercase() })
        }
    }

    /** `dog's` is no contraction, and any noun can have such a form: it does not come because of the letters alone. */
    @Test
    fun aPossessiveIsNotOfferedForThePlural() {
        for (word in listOf("dogs", "teachers", "lamps", "neighbors", "sisters")) for (before in listOf("the", "my", "two")) {
            val decision = tap.typed(boards[0], word, before)
            assertEquals(word, decision.written)
            assertTrue("${decision.words()}", decision.words().none { '\'' in it })
        }
    }

    /** Where the keyboard changes nothing it still offers. */
    @Test
    fun whereTheLettersStayTheContractionIsOffered() {
        tap.updateLayoutGeometry(boards[0])
        for (letters in listOf("its", "were", "dont", "im")) {
            val presses = typedOn(boards[0], letters)
            for (decision in listOf(tap.decide(letters, "because", presses = presses, mayChange = false), tap.decide(letters, "because", presses = presses, kept = true))) {
                assertEquals(letters, decision.written)
                assertTrue("${decision.words()}", decision.row.none { it.autoCommit } && decision.words().any { it.lowercase() != letters && lettersOf(it.lowercase()) == letters })
            }
        }
    }

    /** What the user writes with the apostrophe says that he means that word, and the bare letters say nothing of the kind. */
    @Test
    fun theUsersOwnTextsAreDividedBetweenTheTwo() {
        fun learned(vararg messages: String) = engine().apply {
            updatePersonalModel(PersonalTypingModel.Builder(::isVerifiedWord).apply {
                addOrdinaryText()
                messages.forEachIndexed { i, message -> repeat(5) { addTypedText(message, sessionId = 90_000L + 10 * i + it) } }
            }.build())
        }
        // General English has "it's" after "because", and texts full of the bare letters do not turn that round.
        assertEquals("it's", learned("because its late", "because its cold").typed(boards[0], "its", "because").written)
        assertEquals("nor do they make a contraction of the word after \"in\"", "its", learned("in its box", "in its place").typed(boards[0], "its", "in").written)
        // The contraction in his texts is one that he meant.
        val before = "the lantern"
        assertEquals("were", tap.typed(boards[0], "were", before).written)
        assertEquals("we're", learned("the lantern we're here", "the lantern we're home").typed(boards[0], "were", before).written)
    }

    /** The same two words by the odds alone, before a letter is typed. */
    @Test
    fun theNextWordsAreSpelledAsTheyAreMeant() {
        assertTrue("${tap.predictNextWords("I", 8)}", tap.predictNextWords("I", 8).none { it in listOf("dont", "im", "ill") })
        val local = engine().apply {
            updatePersonalModel(PersonalTypingModel.Builder(::isVerifiedWord).apply {
                addOrdinaryText()
                for ((i, message) in listOf("because its late", "in its box", "because were home", "they were home").withIndex()) repeat(5) { addTypedText(message, sessionId = 90_000L + 10 * i + it) }
            }.build())
        }
        assertEquals(listOf("it's", "we're"), local.predictNextWords("because", 3).filter { lettersOf(it) in listOf("its", "were") })
        assertTrue("its" in local.predictNextWords("in", 3) && "it's" !in local.predictNextWords("in", 3))
        assertTrue("were" in local.predictNextWords("they", 3) && "we're" !in local.predictNextWords("they", 3))
        assertNull("no name comes by itself", local.predictNextWords("because", 8).firstOrNull { it in TestLexiconAssets.commonNames })
    }

    /** The counts of the web know pairs that nobody writes, and a contraction by its two words. */
    @Test
    fun theNextWordsAreWords() {
        val words = listOf("i", "do", "not", "helpsearchmemberscalendar", "know", "am")
        val local = TapWordSuggester.fromParsed(
            ListedWords(words, SwipeBigramTable.parse("0 3:1 1:3 5:5\n1 2:2\n2 4:3 3:1\n")), TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
            webList = emptyList(), OneLetterWords.parse(""),
        )
        assertEquals(setOf("do", "don't", "am"), local.predictNextWords("I", 4).toSet())
        for (before in listOf("don't", "can't")) assertEquals(before, if (before == "don't") listOf("know") else emptyList(), local.predictNextWords(before, 3))
    }
}
