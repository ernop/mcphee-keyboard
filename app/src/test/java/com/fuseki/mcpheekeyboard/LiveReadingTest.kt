package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.BeginningOdds
import com.fuseki.mcpheekeyboard.suggest.GeneralWords
import com.fuseki.mcpheekeyboard.suggest.LiveReading
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Which letters stand on the screen while a word is typed: each part of the rule with a few words of its own. */
class LiveReadingTest {
    private val board = SwipeGeometry.DEFAULT_GEOMETRY

    /** Words by their place in frequency; without [known] ones, and with letters that follow each other counting for little. */
    private fun reading(
        vararg words: Pair<String, Int>,
        known: List<String> = emptyList(),
        pairs: String = "",
        previous: String = "",
        personal: PersonalTypingModel = PersonalTypingModel.EMPTY,
        odds: MeantWordRule.Mixture = shares(),
        whole: Float = 3f,
        lead: Float = 1.5f,
        strayPresses: Float = 0.0005f,
    ): LiveReading {
        val general = GeneralWords(words.map { (text, rank) -> GeneralWords.Word(text, rank, listId = rank, mayBeWritten = true) }, known, emptyList(), emptySet())
        val texts = words.associate { (text, rank) -> rank to text }
        val listedWords = ListedWords(List(1 + (texts.keys.maxOrNull() ?: -1)) { texts[it].orEmpty() }, SwipeBigramTable.parse(pairs))
        val beginnings = BeginningOdds(general, listedWords, odds)
        return LiveReading(
            beginnings.After(previous, beginnings.OwnWords(personal, personal.words, emptyList())), touchesOn(board, strayPresses),
            MeantWordRule.WhileTyping(whole, lead, strayPresses),
        )
    }

    private fun shares(ownPair: Float = 0.1f, ownWord: Float = 0.3f, generalPair: Float = 0.2f, generalWord: Float = 0.3f, knownWord: Float = 0.05f, spelling: Float = 0.05f) =
        MeantWordRule.Mixture(ownPair, ownWord, generalPair, generalWord, knownWord, webWord = 0f, spelling)

    private fun middleOf(letter: Char) = SwipePoint(board.keyX(letter - 'a'), board.keyY(letter - 'a'))

    private fun press(key: Char, at: SwipePoint? = middleOf(key), chosen: Boolean = false, whole: Boolean = false, again: Boolean = false) =
        TapStreamBuffer.Entry(key, at, isSpace = false, chosen = chosen, whole = whole, again = again)

    /** A press on the way from the middle of one key to that of the other. */
    private fun between(one: Char, other: Char, way: Float = 0.5f): TapStreamBuffer.Entry {
        val (from, to) = middleOf(one) to middleOf(other)
        return press(if (way < 0.5f) one else other, SwipePoint(from.x + way * (to.x - from.x), from.y + way * (to.y - from.y)))
    }

    private fun presses(letters: String): List<TapStreamBuffer.Entry> = letters.map { press(it) }

    /** What stands on the screen after each of the [presses]. */
    private fun LiveReading.strings(presses: List<TapStreamBuffer.Entry>): List<String> =
        presses.indices.fold(emptyList()) { shown, i -> shown + read(presses.take(i + 1), shown.lastOrNull().orEmpty(), mayChange = true) }

    @Test
    fun anEarlierLetterChangesWhenTheWordBecomesClear() {
        // Nearer to the p, and `pot` is the commoner word.
        val word = listOf(between('o', 'p', 0.55f)) + presses("ver")
        assertEquals(listOf("p", "ov", "ove", "over"), reading("pot" to 0, "over" to 1).strings(word))
    }

    @Test
    fun lettersThatStandThereChangeOnlyWithTheLead() {
        // More words begin with p, but `oat` is half as common again as `pat`.
        val word = listOf(between('o', 'p')) + presses("at")
        fun strings(lead: Float) = reading("pit" to 0, "oat" to 1, "pat" to 3, lead = lead).strings(word)
        assertEquals(listOf("p", "pa", "pat"), strings(1.5f))
        assertEquals(listOf("p", "oa", "oat"), strings(0.3f))
    }

    /** While it is not known what stands there, the new letter is still read, behind the ones on the screen. */
    @Test
    fun lettersThatMayNotChangeStay() {
        val words = arrayOf("over" to 0, "pat" to 1, "put" to 2)
        val word = listOf(between('o', 'p', 0.55f)) + presses("ver")
        val local = reading(*words)
        assertEquals("pv", local.read(word.take(2), onScreen = "p", mayChange = false))
        assertEquals("the best one behind them", "pu", local.read(listOf(press('p'), between('u', 'i', 0.55f)), onScreen = "p", mayChange = false))
        assertEquals("once it is known again, all of them count", "ove", local.read(word.take(3), onScreen = "pv", mayChange = true))
    }

    @Test
    fun aWordThatIsCompleteCountsMoreThanOneThatGoesOn() {
        val word = presses("ca") + between('r', 't', 0.45f)
        fun last(whole: Float) = reading(known = listOf("cat", "cards"), whole = whole).strings(word).last()
        assertEquals("cat", last(whole = 3f))
        assertEquals("the press is nearer to the r", "car", last(whole = 0f))
    }

    @Test
    fun aLetterFarFromTheFingerIsNotShown() {
        // One of them is fifty thousand times as common as the other.
        val odds = shares(ownPair = 0f, ownWord = 0f, generalPair = 0f, generalWord = 0.8f, knownWord = 0.00003f, spelling = 0f)
        fun last(strayPresses: Float) = reading("hat" to 0, known = listOf("hkt"), odds = odds, strayPresses = strayPresses).strings(presses("hkt")).last()
        assertEquals("hkt", last(strayPresses = 0.0005f))
        assertEquals("as at the end of the word", "hat", last(strayPresses = 0.02f))
    }

    @Test
    fun aLetterThatWasPickedOrCameWithAWholeWordOrWasTouchedAgainIsCertain() {
        val onTheA = middleOf('a')
        for (certain in listOf(press('u', onTheA, chosen = true), press('u', onTheA, whole = true), press('u', onTheA, again = true))) {
            assertEquals(listOf("h", "hu", "hut"), reading("hat" to 0).strings(listOf(press('h'), certain, press('t'))))
        }
        assertEquals("else it is read like any other", "hat", reading("hat" to 0).strings(listOf(press('h'), press('u', onTheA), press('t'))).last())
    }

    /** It is typed on purpose, and shows that the word in front of it is finished. */
    @Test
    fun anApostropheStandsWhereItIsTyped() {
        val word = presses("ca") + between('r', 't', 0.45f)
        fun shown(mark: TapStreamBuffer.Entry) = reading("it's" to 0, known = listOf("cat", "cards"), whole = 0f).strings(word + mark + presses("s"))
        for (mark in listOf(press('\'', at = middleOf('e')), press('\'', at = null))) assertEquals(listOf("c", "ca", "car", "cat'", "cat's"), shown(mark))
        assertEquals("a letter in its place", listOf("card", "cards"), shown(press('d')).drop(3))
    }

    @Test
    fun theWordBeforeCounts() {
        // `the` is followed by `fox` half of the time, and the user wrote `red dog` and `old fox`.
        val words = arrayOf("the" to 0, "red" to 1, "old" to 2, "dog" to 3, "fox" to 4)
        val personal = PersonalTypingModel.Builder { true }.apply { addTypedText("red dog. old fox", sessionId = 1L) }.build()
        val first = listOf(between('d', 'f'))
        for ((previous, shown) in listOf("the" to "f", "red" to "d", "old" to "f")) {
            assertEquals("after $previous", shown, reading(*words, pairs = "0 4:2\n", previous = previous, personal = personal).strings(first).single())
        }
    }

    /** So letters that were not read, such as those of a word that stays as touched, go on standing there as well. */
    @Test
    fun whatStandsOnTheScreenIsWeighedHoweverManyAreBetter() {
        // Far off the letters every one is as likely as any other, so hundreds of strings are as good as this one.
        val nowhere = press('q', at = SwipePoint(-9f, -9f))
        assertEquals("zxq", reading().read(listOf(nowhere, nowhere, press('q')), onScreen = "zx", mayChange = true))
        assertEquals("letters that nobody touched change", "ove", reading("over" to 0).read(presses("ove"), onScreen = "zx", mayChange = true))
    }

    /** To save time a letter is tried only behind beginnings that can still be among the best with it. */
    @Test
    fun aWordIsFoundThoughFewOthersBeginLikeIt() {
        // The places say nothing. Two longer words begin with a or b and any other letter, and one word is `cd`.
        val nowhere = press('q', at = SwipePoint(-9f, -9f))
        val longer = "ab".flatMap { first -> ('a'..'z').flatMap { listOf("$first${it}x", "$first${it}y") } }
        assertEquals("cd", reading(known = longer + "cd", odds = shares(spelling = 0f), lead = 0.1f).strings(listOf(nowhere, nowhere)).last())
    }

    /** Many letters are likelier at first, and none of them goes on like the presses. */
    @Test
    fun aWordIsFoundThoughOthersBeginLikelier() {
        val nowhere = press('q', at = SwipePoint(-9f, -9f))
        val others = ('a'..'t').flatMap { first -> listOf("${first}xx", "${first}xy", "${first}xz") }
        assertEquals("zebra", reading(known = others + "zebra", odds = shares(spelling = 0.001f), lead = 0.1f).strings(listOf(nowhere) + presses("ebra")).last())
    }

    /** No place is known of letters that were put in whole, so two of them can only be told apart by the letters. */
    @Test
    fun aWordPutInWholeIsNotTakenForTheOneBefore() {
        val local = reading("cats" to 0, "dogs" to 1)
        for (word in listOf("cat", "dog", "cat")) {
            val whole = word.map { press(it, at = null, whole = true) }
            assertEquals(word + "s", local.read(whole + press('s'), onScreen = word, mayChange = true))
        }
    }

    @Test
    fun typingGoesOnFromTheLettersThatAreLeft() {
        val words = arrayOf("over" to 0, "oven" to 1, "pot" to 2, "poem" to 3, "opera" to 4, "liver" to 5, "lover" to 6)
        val local = reading(*words)
        val draw = Random(4)
        var deleted = 0
        repeat(300) {
            val typed = ArrayList<TapStreamBuffer.Entry>()
            val shown = ArrayList<String>()
            repeat(8) {
                // The caret can have been in another word in between.
                if (draw.nextInt(4) == 0) local.strings(presses(words[draw.nextInt(words.size)].first))
                if (typed.isNotEmpty() && draw.nextInt(3) == 0) {
                    typed.removeLast()
                    shown.removeLast()
                    deleted++
                } else {
                    val meant = words[draw.nextInt(words.size)].first.let { it[typed.size % it.length] }
                    val at = middleOf(meant)
                    typed += press(meant, SwipePoint(at.x + draw.nextFloat() - 0.5f, at.y + draw.nextFloat() - 0.5f))
                    val before = shown.lastOrNull().orEmpty()
                    shown += local.read(typed, before, mayChange = true)
                    assertEquals("as if nothing else had been typed", reading(*words).read(typed, before, mayChange = true), shown.last())
                }
            }
        }
        assertTrue("$deleted", deleted > 300)
    }
}
