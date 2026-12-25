package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.GeneralWords
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.WordOdds
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** How likely a word is after the one before it: six estimates, each checked alone and then together. */
class WordOddsTest {
    // Five words, each a place rarer than the one before; "didn't" has no pairs of its own.
    private val words = listOf("the", "fox", "red", "didn't", "vixen").mapIndexed { rank, text ->
        GeneralWords.Word(text, rank, listId = if ('\'' in text) -1 else rank, mayBeWritten = text != "vixen")
    }
    private val general = GeneralWords(words.shuffled(), rareCount = 199)

    // After "the", "fox" has odds of 2^-3 (six half bits) and "red" of 2^-1.5.
    private val bigrams = SwipeBigramTable.parse("0 2:3 1:6\n")

    // Eight words in three sentences: "red" begins two of them, and "fox" follows it twice of three times.
    private val personal = PersonalTypingModel.Builder { true }.apply {
        addTypedText("Red fox. Red vixen", sessionId = 1L)
        addTypedText("the old red fox", sessionId = 2L)
    }.build()
    private val listed = setOf("the", "fox", "red", "didn't", "vixen", "quagga")

    private fun mixture(ownPair: Float = 0f, ownWord: Float = 0f, generalPair: Float = 0f, generalWord: Float = 0f, rareWord: Float = 0f, spelling: Float = 0f) =
        MeantWordRule.Mixture(ownPair, ownWord, generalPair, generalWord, rareWord, spelling)

    private fun logOf(word: String, previous: String, mixture: MeantWordRule.Mixture): Float =
        WordOdds(general, bigrams, mixture).After(previous, personal, isTyped = false) { it in listed }.logOf(word)

    private val impossible = -69f

    @Test
    fun ownPairsAndWordsCountAsOftenAsTheyWereWritten() {
        val pair = mixture(ownPair = 1f)
        assertEquals(ln(2f / 3f), logOf("fox", "red", pair), 1e-5f)
        assertEquals(ln(1f / 3f), logOf("vixen", "red", pair), 1e-5f)
        assertEquals("the first word of a sentence", ln(2f / 3f), logOf("red", PersonalTypingModel.SENTENCE_START, pair), 1e-5f)
        assertEquals("not across the end of a sentence", impossible, logOf("red", "fox", pair), 0f)
        val word = mixture(ownWord = 1f)
        assertEquals(ln(3f / 8f), logOf("red", "fox", word), 1e-5f)
        assertEquals(impossible, logOf("didn't", "fox", word), 0f)
    }

    @Test
    fun generalWordsAndPairsCountByTheLists() {
        val pair = mixture(generalPair = 1f)
        assertEquals(ln(0.125f), logOf("fox", "the", pair), 1e-5f)
        assertEquals("a pair the list lacks", impossible, logOf("the", "fox", pair), 0f)
        assertEquals("a word without pairs", impossible, logOf("fox", "didn't", pair), 0f)
        val word = mixture(generalWord = 1f)
        val shares = words.map { exp(logOf(it.text, "", word).toDouble()) }
        assertEquals("all of them together", 1.0, shares.sum(), 1e-5)
        assertEquals("by Zipf's law", (4 + 2.7) / 2.7, shares[0] / shares[4], 1e-4)
        assertEquals(impossible, logOf("quagga", "", word), 0f)
    }

    @Test
    fun aListedWordWithoutAPlaceInFrequencyHasTheShareOfARareOne() {
        val rare = mixture(rareWord = 1f)
        assertEquals(ln(1f / 200f), logOf("quagga", "the", rare), 1e-5f)
        assertEquals("on no list", impossible, logOf("qzxgga", "the", rare), 0f)
        assertEquals("its place says more", impossible, logOf("vixen", "the", rare), 0f)
    }

    @Test
    fun aSpellingCountsByTheLettersThatFollowEachOther() {
        // One word of two letters, seen four times over since it is common: after its start `a`, then `b`, then the end.
        val general = GeneralWords(listOf(GeneralWords.Word("ab", 0, 0, true)), rareCount = 0)
        val seen = ln(4.1f / 7f)
        assertEquals(3 * seen, general.spelling("ab"), 1e-4f)
        // `ac`: as above, then a letter that never followed, and an end after two letters never seen.
        assertEquals(seen + ln(0.1f / 7f) + ln(0.1f / 3f), general.spelling("ac"), 1e-4f)
        val spelled = WordOdds(general, bigrams, mixture(spelling = 1f)).After("", personal, isTyped = false) { false }
        assertEquals(general.spelling("ac"), spelled.logOf("ac"), 1e-4f)
        assertEquals("however long", -60f, general.spelling("z".repeat(40)), 0f)
        assertEquals("the second letter and the end", ln(0.1f / 7f) + ln(0.1f / 3f), general.spellingFrom("ac", 1), 1e-4f)
    }

    /** What stands in front of an apostrophe is a word like any other, and most endings are the few that listed words have. */
    @Test
    fun aTypedApostropheDividesTheWord() {
        val general = GeneralWords(
            listOf("the", "it's", "didn't", "fox", "we'll", "i'm").mapIndexed { rank, text -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) },
            rareCount = 199,
        )
        val shares = mixture(ownWord = 0.2f, generalPair = 0.2f, generalWord = 0.44f, rareWord = 0.1f, spelling = 0.06f)
        val odds = WordOdds(general, SwipeBigramTable.parse("0 3:6\n"), shares)
        fun share(word: String) = general.share(general.placeOf(word))
        val marked = share("it's") + share("didn't") + share("we'll") + share("i'm")
        val endings = mapOf("s" to share("it's") / marked, "d" to 0f, "ll" to share("we'll") / marked, "re" to 0f, "ve" to 0f)
        assertEquals("`n't` and `'m` belong to their words", endings.keys, odds.endings.keys)
        for ((ending, share) in endings) assertEquals(ending, share, odds.endings.getValue(ending), 1e-6f)

        val (divided, whole) = listOf(true, false).map { odds.After("the", personal, isTyped = it) { word -> word == "quagga" } }
        for ((front, ending) in listOf("fox" to "s", "red" to "ll", "quagga" to "s", "qzx" to "s", "it" to "s", "fox" to "zz")) {
            val word = "$front'$ending"
            val expected = exp(whole.logOf(word)) + exp(whole.logOf(front)) * ((endings[ending] ?: 0f) + 0.06f * exp(general.spellingFrom(word, front.length + 1)))
            assertEquals(word, ln(expected), divided.logOf(word), 1e-3f)
        }
        assertEquals("the word in front is divided too", divided.logOf("fox's") + ln(endings.getValue("ll")), divided.logOf("fox's'll"), 1e-1f)
        for (word in listOf("fox", "quagga", "the fox")) assertEquals(word, whole.logOf(word), divided.logOf(word), 0f)
    }

    @Test
    fun theEstimatesAddUpByTheirShares() {
        val parts = floatArrayOf(0.1f, 0.2f, 0.3f, 0.25f, 0.1f, 0.05f)
        val odds = WordOdds(general, bigrams, mixture(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5])).After("the", personal, isTyped = false) { it in listed }
        for (word in listOf("red", "fox", "quagga", "didn't", "zzz")) {
            val estimates = odds.estimates(word)
            assertEquals(WordOdds.ESTIMATES.size, estimates.size)
            assertEquals(word, ln(estimates.indices.sumOf { (estimates[it] * parts[it]).toDouble() }).toFloat(), odds.logOf(word), 1e-4f)
        }
        // Each alone, in the order of their names in the rule's file.
        assertEquals(listOf("own pair of words", "own word", "general pair of words", "general word", "rare word", "spelling"), WordOdds.ESTIMATES)
        val red = odds.estimates("red")
        assertEquals(0f, red[0], 0f)
        assertEquals(3f / 8f, red[1], 1e-6f)
        assertEquals(exp(-1.5f * ln(2f)), red[2], 1e-6f)
        assertEquals(0f, red[4], 0f)
        assertEquals(1f / 200f, odds.estimates("quagga")[4], 1e-9f)
    }

    @Test
    fun ofTwoWordsTheSecondFollowsTheFirst() {
        val all = mixture(0.3f, 0.2f, 0.2f, 0.2f, 0.05f, 0.05f)
        val first = logOf("red", "the", all)
        val second = logOf("fox", "red", all)
        assertEquals(first + second, logOf("red fox", "the", all), 1e-4f)
        assertTrue("another order is another text", logOf("fox red", "the", all) < first + second - 1)
    }

    @Test
    fun theWordBeforeIsTheLastOneOfTheSameSentence() {
        for ((text, previous) in listOf(
            "" to "", "The red " to "red", "the red, " to "red", "the red (" to "red", "Stop. " to "", "Stop? " to "", "one\n" to "", "list: " to "",
            "don\u2019t " to "don't", "in 2 " to "in", "the RED " to "red", "the 'red' " to "red",
        )) {
            assertEquals("after <$text>", previous, PersonalTypingModel.contextOf(text))
        }
    }
}
