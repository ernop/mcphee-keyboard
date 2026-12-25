package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.GeneralWords
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.WordOdds
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** How likely a word is after the one before it: seven estimates, each checked alone and then together. */
class WordOddsTest {
    // Five words, each a place rarer than the one before; "didn't" has no pairs of its own.
    private val words = listOf("the", "fox", "red", "didn't", "vixen").mapIndexed { rank, text ->
        GeneralWords.Word(text, rank, listId = if ('\'' in text) -1 else rank, mayBeWritten = text != "vixen")
    }
    private val general = GeneralWords(words.shuffled(), knownOffered = emptyList(), knownTyped = List(199) { "known$it" }, web = setOf("zorp", "wibnet", "foxx", "quagga"))

    // After "the", "fox" has odds of 2^-3 (six half bits) and "red" of 2^-1.5.
    private val listedWords = ListedWords(words.map { it.text }, SwipeBigramTable.parse("0 2:3 1:6\n"))

    // Eight words in three sentences: "red" begins two of them, and "fox" follows it twice of three times.
    private val personal = PersonalTypingModel.Builder { true }.apply {
        addTypedText("Red fox. Red vixen", sessionId = 1L)
        addTypedText("the old red fox", sessionId = 2L)
    }.build()
    private val listed = setOf("the", "fox", "red", "didn't", "vixen", "quagga")

    private fun mixture(ownPair: Float = 0f, ownWord: Float = 0f, generalPair: Float = 0f, generalWord: Float = 0f, knownWord: Float = 0f, webWord: Float = 0f, spelling: Float = 0f) =
        MeantWordRule.Mixture(ownPair, ownWord, generalPair, generalWord, knownWord, webWord, spelling)

    private fun after(previous: String, mixture: MeantWordRule.Mixture) = WordOdds(general, listedWords, mixture).After(previous, personal, isTyped = false) { it in listed }

    private fun logOf(word: String, previous: String, mixture: MeantWordRule.Mixture): Float = after(previous, mixture).logOf(word)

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
    fun aListedWordWithoutAPlaceInFrequencyIsAsLikelyAsAnyOther() {
        val known = mixture(knownWord = 1f)
        assertEquals(ln(1f / 200f), logOf("quagga", "the", known), 1e-5f)
        assertEquals("on no list", impossible, logOf("qzxgga", "the", known), 0f)
        assertEquals("its place says more", impossible, logOf("vixen", "the", known), 0f)
    }

    /** Four strings: each has a quarter, and only for the letters typed. */
    @Test
    fun aStringOfTheWebListCountsOnlyWhereItIsWhatWasTyped() {
        val web = mixture(webWord = 1f)
        assertEquals(ln(1f / 4f), after("the", web).logOfTyped("wibnet"), 1e-5f)
        assertEquals("on no list", impossible, after("the", web).logOfTyped("wibnat"), 0f)
        for (word in listOf("wibnet", "zorp", "foxx")) assertEquals("$word for other letters", impossible, logOf(word, "the", web), 0f)
        assertEquals("nor as one of two", impossible, logOf("wibnet zorp", "the", web), 0f)
        // Beside it the letters typed have all that other words have.
        val all = mixture(0.3f, 0.2f, 0.2f, 0.1f, 0.1f, 0.05f, 0.05f)
        for (word in listOf("fox", "red", "vixen", "didn't", "zzz")) assertEquals(word, logOf(word, "red", all), after("red", all).logOfTyped(word), 0f)
        for (word in listOf("wibnet", "quagga")) {
            assertEquals(word, ln(exp(logOf(word, "red", all)) + 0.05f / 4), after("red", all).logOfTyped(word), 1e-4f)
        }
    }

    @Test
    fun aSpellingCountsByTheLettersThatFollowEachOther() {
        // One word of two letters, seen four times over since it is common: after its start `a`, then `b`, then the end.
        val general = GeneralWords(listOf(GeneralWords.Word("ab", 0, 0, true)), knownOffered = emptyList(), knownTyped = emptyList(), web = emptySet())
        val seen = ln(4.1f / 7f)
        assertEquals(3 * seen, general.spelling("ab"), 1e-4f)
        // `ac`: as above, then a letter that never followed, and an end after two letters never seen.
        assertEquals(seen + ln(0.1f / 7f) + ln(0.1f / 3f), general.spelling("ac"), 1e-4f)
        val spelled = WordOdds(general, listedWords, mixture(spelling = 1f)).After("", personal, isTyped = false) { false }
        assertEquals(general.spelling("ac"), spelled.logOf("ac"), 1e-4f)
        assertEquals("however long", -60f, general.spelling("z".repeat(40)), 0f)
        // Letter by letter, for a word that is not finished.
        assertEquals(seen, general.nextLetter("", 0), 1e-4f)
        assertEquals(seen, general.nextLetter("a", 1), 1e-4f)
        assertEquals(ln(0.1f / 7f), general.nextLetter("a", 2), 1e-4f)
        assertEquals("only the last two before it count", general.nextLetter("ab", 0), general.nextLetter("xyzab", 0), 0f)
        assertEquals("the second letter and the end", ln(0.1f / 7f) + ln(0.1f / 3f), general.spellingFrom("ac", 1), 1e-4f)
    }

    /** What stands in front of an apostrophe is a word like any other, and most endings are the few that listed words have. */
    @Test
    fun aTypedApostropheDividesTheWord() {
        val general = GeneralWords(
            listOf("the", "it's", "didn't", "fox", "we'll", "i'm").mapIndexed { rank, text -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) },
            knownOffered = emptyList(), knownTyped = listOf("quagga"), web = setOf("zorp"),
        )
        val shares = mixture(ownWord = 0.2f, generalPair = 0.2f, generalWord = 0.4f, knownWord = 0.1f, webWord = 0.04f, spelling = 0.06f)
        val odds = WordOdds(general, ListedWords(words.map { it.text }, SwipeBigramTable.parse("0 3:6\n")), shares)
        fun share(word: String) = general.share(general.placeOf(word))
        val marked = share("it's") + share("didn't") + share("we'll") + share("i'm")
        val endings = mapOf("s" to share("it's") / marked, "d" to 0f, "ll" to share("we'll") / marked, "re" to 0f, "ve" to 0f)
        assertEquals("`n't` and `'m` belong to their words", endings.keys, odds.endings.keys)
        for ((ending, share) in endings) assertEquals(ending, share, odds.endings.getValue(ending), 1e-6f)

        val (divided, whole) = listOf(true, false).map { odds.After("the", personal, isTyped = it) { word -> word == "quagga" } }
        for ((front, ending) in listOf("fox" to "s", "red" to "ll", "quagga" to "s", "zorp" to "s", "qzx" to "s", "it" to "s", "fox" to "zz")) {
            val word = "$front'$ending"
            fun expected(log: WordOdds.After.(String) -> Float) =
                ln(exp(whole.log(word)) + exp(whole.log(front)) * ((endings[ending] ?: 0f) + 0.06f * exp(general.spellingFrom(word, front.length + 1))))
            assertEquals(word, expected { logOf(it) }, divided.logOf(word), 1e-3f)
            assertEquals("$word as typed", expected { logOfTyped(it) }, divided.logOfTyped(word), 1e-3f)
        }
        assertEquals("the word in front is divided too", divided.logOf("fox's") + ln(endings.getValue("ll")), divided.logOf("fox's'll"), 1e-1f)
        for (word in listOf("fox", "quagga", "the fox")) assertEquals(word, whole.logOf(word), divided.logOf(word), 0f)
    }

    /** A list of these words, most frequent first, with the pairs of [pairs], and texts of the user. */
    private fun odds(words: List<String>, pairs: String, vararg texts: String, mixture: MeantWordRule.Mixture = mixture(ownPair = 0.4f, ownWord = 0.2f, generalPair = 0.2f, generalWord = 0.2f)): (String, String) -> List<Float> {
        val listedWords = ListedWords(words, SwipeBigramTable.parse(pairs))
        val general = GeneralWords(words.mapIndexed { rank, text -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) }, emptyList(), emptyList(), emptySet())
        val personal = PersonalTypingModel.Builder { true }.apply { texts.forEachIndexed { i, text -> addTypedText(text, sessionId = 1L + i) } }.build()
        val odds = WordOdds(general, listedWords, mixture)
        return { word, previous -> odds.After(previous, personal, isTyped = false) { false }.estimates(word).toList() }
    }

    /** Who leaves the apostrophe out writes `its` for both words, and "it's" only for one. */
    @Test
    fun aPlainSpellingInTheUsersTextsCountsForBothWords() {
        // After "red", "it's" is four times as likely as "its" in general English; elsewhere only their places count.
        val estimates = odds(listOf("the", "its", "red", "it's"), "2 1:8 3:4\n", "red its the", "red its the", "red its the", "the it's")
        val share = 2.7f
        fun parts(pairs: List<Float>, places: List<Float>) = pairs.zip(places) { pair, place -> 0.2f * pair + 0.2f * place }.let { it[0] / it.sum() }
        val all = (0..3).sumOf { 1.0 / (it + share) }.toFloat()
        val places = listOf(1 / (1 + share) / all, 1 / (3 + share) / all)
        for ((previous, pairs) in listOf("red" to listOf(1 / 16f, 1 / 4f), "the" to listOf(0f, 0f))) {
            val plain = parts(pairs, places)
            assertEquals("of 11 words three are `its`", 3f / 11 * plain, estimates("its", previous)[1], 1e-5f)
            assertEquals("one is \"it's\" for sure", 1f / 11 + 3f / 11 * (1 - plain), estimates("it's", previous)[1], 1e-5f)
        }
        val afterRed = parts(listOf(1 / 16f, 1 / 4f), places)
        assertEquals("all that followed \"red\"", afterRed, estimates("its", "red")[0], 1e-5f)
        assertEquals(1 - afterRed, estimates("it's", "red")[0], 1e-5f)
        assertEquals("a word without such a pair has all of its uses", 3f / 11, estimates("red", "the")[1], 1e-6f)
    }

    /** Behind `so` a sentence can begin, and behind `my` none does. */
    @Test
    fun aWordThatBeginsAClauseIsLikelierWhereSubjectsFollow() {
        val words = listOf("the", "we", "so", "my", "are", "were", "we're", "let's", "she", "lamp")
        // `so we` is frequent. `my lamp` is, and the rarest pair of `my` is so rare that `my we` would have been seen.
        val estimates = odds(words, "2 1:3 9:c\n3 0:k 9:4\n", "a lantern we saw", "the lantern we had", "one lantern she lit", "a tree fell")
        fun place(word: String, previous: String) = estimates(word, previous)[3]
        for (word in listOf("we", "we're", "let's")) {
            val anywhere = place(word, "nowhere")
            assertTrue("so $word", place(word, "so") > 1.5f * anywhere)
            assertTrue("my $word", place(word, "my") < 0.6f * anywhere)
            assertTrue("in the user's texts clauses begin behind it", place(word, "lantern") > 1.2f * anywhere)
        }
        assertTrue("the rarer subject was not seen behind \"so\"", place("she", "so") / place("she", "nowhere") < place("we", "so") / place("we", "nowhere"))
        for (word in listOf("were", "are", "lamp")) assertEquals("$word begins none", 1, listOf("so", "my", "lantern", "nowhere").map { place(word, it) }.toSet().size)
        // "are we" and "are she" are questions. A contraction has a verb of its own.
        for (previous in listOf("are", "she", "we're")) {
            assertTrue("$previous we're", place("we're", previous) < 0.05f * place("we're", "nowhere"))
            assertTrue("$previous we", place("we", previous) > 0.5f * place("we", "nowhere"))
        }
    }

    @Test
    fun theEstimatesAddUpByTheirShares() {
        val parts = floatArrayOf(0.1f, 0.2f, 0.3f, 0.2f, 0.1f, 0.06f, 0.04f)
        val odds = after("the", mixture(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6]))
        for (word in listOf("red", "fox", "quagga", "didn't", "zzz", "wibnet")) {
            val estimates = odds.estimates(word)
            assertEquals(WordOdds.ESTIMATES.size, estimates.size)
            assertEquals(word, ln(estimates.indices.sumOf { (estimates[it] * parts[it]).toDouble() }).toFloat(), odds.logOfTyped(word), 1e-4f)
        }
        // Each alone, in the order of their names in the rule's file.
        assertEquals(
            listOf("own pair of words", "own word", "general pair of words", "general word", "known word", "word of the web list", "spelling"),
            WordOdds.ESTIMATES,
        )
        val red = odds.estimates("red")
        assertEquals(0f, red[0], 0f)
        assertEquals(3f / 8f, red[1], 1e-6f)
        assertEquals(exp(-1.5f * ln(2f)), red[2], 1e-6f)
        assertEquals(0f, red[4], 0f)
        assertEquals(1f / 200f, odds.estimates("quagga")[4], 1e-9f)
        assertEquals(listOf(0f, 0.25f), listOf(red[5], odds.estimates("wibnet")[5]))
    }

    @Test
    fun ofTwoWordsTheSecondFollowsTheFirst() {
        val all = mixture(0.3f, 0.2f, 0.2f, 0.2f, 0.05f, 0f, 0.05f)
        val first = logOf("red", "the", all)
        val second = logOf("fox", "red", all)
        assertEquals(first + second, logOf("red fox", "the", all), 1e-4f)
        assertTrue("another order is another text", logOf("fox red", "the", all) < first + second - 1)
    }

    @Test
    fun theWordBeforeIsTheLastOneOfTheSameClause() {
        for ((text, previous) in listOf(
            "" to "", "The red " to "red", "the red (" to "red", "Stop. " to "", "Stop? " to "", "one\n" to "", "list: " to "",
            "don\u2019t " to "don't", "in 2 " to "in", "the RED " to "red", "the 'red' " to "red",
            "the red, " to ",", "the red," to ",", "the red - " to ",", "the red \u2014 " to ",", "the red-" to "red", "a red-hot " to "hot",
        )) {
            assertEquals("after <$text>", previous, PersonalTypingModel.contextOf(text))
        }
    }
}
