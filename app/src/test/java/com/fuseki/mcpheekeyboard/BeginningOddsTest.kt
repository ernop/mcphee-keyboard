package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.BeginningOdds
import com.fuseki.mcpheekeyboard.suggest.GeneralWords
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordOdds
import com.fuseki.mcpheekeyboard.suggest.letterIndex
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

/** The odds of a beginning are those of all words that begin with it, by the estimates that Space has for each word. */
class BeginningOddsTest {
    private val ranked = listOf("the", "their", "then", "don't", "done", "he", "fox", "foxes")
    private val known = listOf("thespian", "foxglove", "o'clock", "dont")
    private val general = GeneralWords(
        ranked.mapIndexed { rank, text -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) }.shuffled(), known.take(2), known.drop(2), web = setOf("thx"),
    )

    // After "the" come "fox", "foxes", "don't" and "done", the last two in another order than that of their letters.
    private val listedWords = ListedWords(ranked, SwipeBigramTable.parse("0 6:4 7:6 3:9 4:8\n6 0:3\n"))
    private val text = listOf("the glimmerbox is the fox. The foxglove, then", "we don't use gpt-6 or the fox-2, but it's its box")
    private val personal = PersonalTypingModel.Builder { true }.apply { text.forEachIndexed { i, part -> addTypedText(part, sessionId = i + 1L) } }.build()

    /** Words that the user saved and no list has. */
    private val saved = listOf("glimmerwick", "zorblat")
    private val shares = MeantWordRule.Mixture(ownPair = 0.1f, ownWord = 0.25f, generalPair = 0.2f, generalWord = 0.3f, knownWord = 0.07f, webWord = 0.03f, spelling = 0.05f)

    @Test
    fun theOddsOfABeginningAreThoseOfItsWords() {
        val own = text.flatMap { it.lowercase().split(Regex("[ .,]+")) }.distinct()
        assertEquals("those of letters", own.filter { word -> word.all { it in 'a'..'z' || it == '\'' } }.toSet(), personal.words.toSet())
        assertTrue("${own.size}", own.size > personal.words.size + 1)
        val words = (ranked + known + saved + own).distinct()
        val odds = BeginningOdds(general, listedWords, shares)
        for (previous in listOf("the", "fox", "", "zorp")) {
            val after = odds.After(previous, odds.OwnWords(personal, personal.words, saved))
            // What Space says of each word, but for its spelling.
            val space = WordOdds(general, listedWords, shares).After(previous, personal, isTyped = false) { it in known || it in saved }
            val each = words.filter { word -> word.all { it in 'a'..'z' || it == '\'' } }.associateWith { word ->
                val estimates = space.estimates(word)
                with(shares) { listOf(ownPair, ownWord, generalPair, generalWord, knownWord) }.withIndex().sumOf { (i, share) -> (share * estimates[i]).toDouble() }
            }
            for (letters in listOf("t", "th", "the", "then", "thes", "thx", "d", "dont", "do", "f", "fox", "foxe", "g", "gl", "glimmer", "glimmerbox", "gpt", "o", "oc", "z", "zz")) {
                val beginning = letters.fold(after.start) { begun, letter -> begun.with(letter - 'a') }
                assertEquals(letters, beginning.letters)
                fun sumOf(count: (String) -> Boolean) = each.entries.sumOf { (word, share) -> if (count(word.replace("'", ""))) share else 0.0 }
                val spelled = letters.indices.fold(0f) { sum, i -> sum + general.nextLetter(letters.take(i), letters[i] - 'a') }
                assertEquals("$letters after <$previous>", sumOf { it.startsWith(letters) } + shares.spelling * exp(spelled.toDouble()), beginning.begins, 1e-6)
                assertEquals("$letters alone after <$previous>", sumOf { it == letters }, beginning.whole, 1e-6)
            }
        }
    }

    /** An apostrophe that was typed divides the word: the one in front of it is finished, with the odds that it has at Space. */
    @Test
    fun anApostropheDividesABeginningAsItDividesTheWord() {
        val ranked = listOf("the", "it's", "don't", "fox", "foxes", "we'll", "done")
        val general = GeneralWords(
            ranked.mapIndexed { rank, text -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) },
            known.take(1), listOf("o'clock"), web = emptySet(),
        )
        val listedWords = ListedWords(ranked, SwipeBigramTable.parse("0 3:4 2:6\n"))
        val odds = BeginningOdds(general, listedWords, shares)
        val space = WordOdds(general, listedWords, shares)
        for (previous in listOf("the", "fox", "")) {
            val after = odds.After(previous, odds.OwnWords(personal, personal.words, saved))
            val atSpace = space.After(previous, personal, isTyped = true) { it == "o'clock" || it in known.take(1) || it in saved }
            fun beginning(letters: String) = letters.fold(after.start) { begun, letter -> begun.with(letterIndex(letter)) }
            fun wordAtSpace(word: String) = exp(atSpace.logOf(word).toDouble())
            for (word in listOf("fox", "fox's", "fox'll", "foxe's", "zorblat's", "it's", "don't", "o'clock", "qzx's", "fox'q", "it's's")) {
                assertEquals("$word after <$previous>", 1.0, beginning(word).alone() / wordAtSpace(word), 1e-3)
            }
            fun spelled(letters: String, from: Int = 0) =
                shares.spelling * exp((from until letters.length).sumOf { general.nextLetter(letters.take(it), letterIndex(letters[it])).toDouble() })
            fun begins(letters: String, listed: Double, inFront: String, ending: Double) =
                assertEquals("$letters after <$previous>", spelled(letters) + listed + wordAtSpace(inFront) * ending, beginning(letters).begins, 1e-6)
            begins("fox'", listed = 0.0, inFront = "fox", ending = 1.0)
            begins("fox'l", listed = 0.0, inFront = "fox", ending = space.endings.getValue("ll") + spelled("fox'l", from = 4))
            begins("fox'x", listed = 0.0, inFront = "fox", ending = spelled("fox'x", from = 4))
            // No other word has these letters without the mark.
            begins("don'", listed = beginning("dont").whole, inFront = "don", ending = 1.0)
            begins("don't", listed = beginning("dont").whole, inFront = "don", ending = spelled("don't", from = 4))
            assertEquals("a word with one of the endings", wordAtSpace("fox") * space.endings.getValue("s"), beginning("fox's").whole, 1e-6)
            assertEquals("other endings belong to the words that have them", 0.0, beginning("fox't").whole, 0.0)
        }
    }

    /** The app's own words: Space takes no word for known that [TapWordSuggester.isVerifiedWord] does not. */
    @Test
    fun theSameWordsAreKnownBeforeTheEndOfAWordAsAtIt() {
        val tap = with(TestLexiconAssets) { TapWordSuggester.fromAssets(en30kText, bigramsText, lexiconFilter, meantWordRule, commonNamesText, webListText) }
        assertTrue("${tap.general.known.size}", tap.general.known.size > 10_000)
        assertEquals(emptyList<String>(), tap.general.known.filterNot(tap::isVerifiedWord))
    }
}
