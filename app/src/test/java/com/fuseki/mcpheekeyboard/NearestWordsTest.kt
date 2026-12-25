package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.NearestWords
import com.fuseki.mcpheekeyboard.suggest.PressReading
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.WordsByLetters
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.round
import kotlin.random.Random

/** The search leaves out all words with a beginning that cannot do: what it finds must be what looking at every word in full finds. */
class NearestWordsTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
    private val rng = Random(11)

    private fun madeUpWords(count: Int, letters: String, apostrophes: Boolean): List<String> = List(count) {
        val word = String(CharArray(rng.nextInt(1, 7)) { letters.random(rng) })
        if (apostrophes && word.length > 2 && rng.nextInt(5) == 0) word.dropLast(1) + "'" + word.last() else word
    }.distinct()

    /** Letters pressed somewhere round their keys, or, now and then, known only by their key. */
    private fun reading(typed: String, board: KeyGeometry): PressReading {
        val touches = touchesOn(board)
        val placed = rng.nextInt(4) > 0
        return PressReading(typed, typed.map { ch ->
            val at = SwipePoint(board.keyX(ch - 'a') + rng.nextFloat() - 0.5f, board.keyY(ch - 'a') + rng.nextFloat() - 0.5f)
            TapStreamBuffer.Entry(ch, at.takeIf { placed }, isSpace = false)
        }, touches)
    }

    /** How well press [i] fits [ch], in the steps of the search, which add up without error. */
    private fun PressReading.fit(i: Int, ch: Char): Double = round(fit[i * 26 + (ch - 'a')] * 1024.0) / 1024

    private fun PressReading.inOrder(word: String, press: (Int) -> Int): Double = word.indices.sumOf { fit(press(it), word[it]) }

    /** [found] has the [most] words that fit best by [fit], in this order; of words that fit alike, the first ones of the list. */
    private fun check(found: NearestWords.Best, most: Int, words: List<String>, way: String, fit: (letters: String, place: Int) -> Double?) {
        val expected = words.indices.mapNotNull { place -> fit(words[place].replace("'", ""), place)?.let { place to it } }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first }).take(most)
        assertEquals(way, expected.map { words[it.first] }, List(found.size) { words[found.places[it]] })
        for ((i, best) in expected.withIndex()) assertEquals("$way: ${words[best.first]}", best.second, found.fitAt(i).toDouble(), 1e-4)
    }

    @Test
    fun theNearestWordsAreThoseThatFitBest() {
        for (board in listOf(classic, astra)) repeat(60) { round ->
            // Many words of few letters share their beginnings, and many fit alike.
            val letters = listOf("asdewq", "abcdefghijklmnopqrstuvwxyz", "io")[round % 3]
            val listed = madeUpWords(400, letters, apostrophes = true)
            val own = madeUpWords(60, letters, apostrophes = false).filter { it !in listed }
            val typed = String(CharArray(rng.nextInt(1, 7)) { letters.random(rng) })
            val reading = reading(typed, board)
            val found = NearestWords.Found(sameNumber = 30, swapped = 8, onePressTooMany = 15, oneLetterMissed = 12)
            NearestWords(reading).run {
                // In whatever order the lists are searched.
                val searches = listOf({ search(WordsByLetters(listed), found) }, { search(WordsByLetters(own), found, offset = listed.size) })
                (if (round % 2 == 0) searches else searches.reversed()).forEach { it() }
            }
            val words = listed + own
            val n = typed.length
            check(found.sameNumber, 30, words, "$typed, as many letters") { word, _ -> if (word.length == n) reading.inOrder(word) { it } else null }
            check(found.swapped, 8, words, "$typed, two swapped") { word, _ ->
                if (word.length != n) null else (0 until n - 1).filter { word[it] != word[it + 1] }.maxOfOrNull { at ->
                    reading.inOrder(word) { if (it == at) at + 1 else if (it == at + 1) at else it }
                }
            }
            check(found.onePressTooMany, 15, words, "$typed, one press too many") { word, _ ->
                if (n < 3 || word.length != n - 1) null else (0 until n).maxOf { dropped -> reading.inOrder(word) { if (it < dropped) it else it + 1 } }
            }
            check(found.oneLetterMissed, 12, words, "$typed, one letter missed") { word, _ ->
                if (n < 2 || word.length != n + 1) null else (0..n).maxOf { missed -> reading.inOrder(word.removeRange(missed, missed + 1)) { it } }
            }
            val places = ArrayList<Int>().apply { found.forEach { add(it) } }
            assertEquals("all of them", listOf(found.sameNumber, found.swapped, found.onePressTooMany, found.oneLetterMissed).flatMap { it.places.take(it.size) }, places)
        }
    }

    @Test
    fun aPartOfThePressesFindsTheWordsThatFitItAndAreFrequent() {
        repeat(60) { round ->
            val words = madeUpWords(400, if (round % 2 == 0) "asdewq" else "abcdefghijklmnopqrstuvwxyz", apostrophes = true)
            val typed = String(CharArray(rng.nextInt(2, 9)) { "asdewq".random(rng) })
            val reading = reading(typed, classic)
            // In steps as well, so that a word less frequent can still end up level with another one.
            val frequency = FloatArray(words.size) { -(it / 40) / 8f }
            val from = rng.nextInt(typed.length)
            val count = rng.nextInt(1, typed.length - from + 1)
            val found = NearestWords.Best(5)
            NearestWords(reading).searchPart(WordsByLetters(words), from, count, found) { frequency[it] }
            check(found, 5, words, "$typed from $from, $count presses") { word, place ->
                if (word.length != count) null else reading.inOrder(word) { from + it } + frequency[place]
            }
        }
    }

    @Test
    fun wordsStandByTheirLettersWithWhatTheyShare() {
        val words = listOf("ten", "tea", "a", "its", "team", "it's", "ate", "zoo", "'")
        val three = WordsByLetters(words).of(3)
        assertEquals(listOf("ate", "its", "it's", "tea", "ten", "zoo"), three.places.map { words[it] })
        assertEquals(listOf(0, 0, 3, 0, 2, 0), three.shared.map { it.toInt() })
        assertEquals("ateitsitsteatenzoo", three.letters.joinToString("") { ('a' + it.toInt()).toString() })
        assertEquals(0, three.first)
        assertEquals(2, WordsByLetters(words).of(1).first)
        for (none in listOf(0, 2, 5, 40)) assertNull("$none letters", WordsByLetters(words).of(none).first)
        assertNull(WordsByLetters(emptyList()).of(1).first)
        // A long word leaves no groups for the numbers of letters that no word has: sorting each would take a second.
        val long = "ab".repeat(100)
        val groups = WordsByLetters(listOf("a", long))
        assertSame(groups.of(0), groups.of(199))
        // However long they are.
        assertEquals(listOf(0, 199), WordsByLetters(listOf(long.dropLast(1) + "c", long)).of(200).shared.map { it.toInt() })
    }

    @Test
    fun ofWordsThatFitAlikeTheFirstOfTheListStays() {
        val offered = listOf(5f, 7f, 7f, 6f, 9f, 7f).withIndex().toList()
        repeat(20) {
            val best = NearestWords.Best(2)
            for ((place, fit) in offered.shuffled(rng)) best.offer(place, fit)
            assertEquals(listOf(4, 1), best.places.toList())
            assertEquals(2, best.size)
            assertEquals(7f, best.bar, 0f)
        }
        val few = NearestWords.Best(3).apply { offer(0, 1f) }
        assertTrue("as long as there is room, every word will do", few.bar == Float.NEGATIVE_INFINITY)
        few.offer(1, Float.NEGATIVE_INFINITY)
        assertEquals("but not one that cannot be read at all", 1, few.size)
    }
}
