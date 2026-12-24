package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.NearestWords
import com.fuseki.mcpheekeyboard.suggest.PressReading
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TouchChances
import com.fuseki.mcpheekeyboard.suggest.WordsByLetters
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The search gives up on a word as soon as it can: what it finds must be what looking at every word in full finds. */
class NearestWordsTest {
    private val board = SwipeGeometry.DEFAULT_GEOMETRY
    private val touches = TouchChances(board, FloatArray(26) { board.keyX(it) }, FloatArray(26) { board.keyY(it) }, TestLexiconAssets.meantWordRule)
    private val rng = Random(11)

    private fun madeUpWords(count: Int, letters: String, apostrophes: Boolean): List<String> = List(count) {
        val word = String(CharArray(rng.nextInt(1, 7)) { letters.random(rng) })
        if (apostrophes && word.length > 2 && rng.nextInt(5) == 0) word.dropLast(1) + "'" + word.last() else word
    }.distinct()

    private fun check(found: NearestWords.Best, most: Int, words: List<String>, way: String, fit: (String) -> Float?) {
        val expected = words.indices.mapNotNull { place -> fit(words[place].replace("'", ""))?.let { place to it } }.sortedByDescending { it.second }.take(most)
        assertEquals("$way: how many", expected.size, found.size)
        for ((i, best) in expected.withIndex()) {
            assertEquals("$way: number $i", best.second, found.fitAt(i), 0.01f)
            assertEquals("$way: the word with it", best.second, checkNotNull(fit(words[found.places[i]].replace("'", ""))), 0.01f)
        }
        assertEquals("$way: each once", found.size, found.places.take(found.size).toSet().size)
    }

    @Test
    fun theNearestWordsAreThoseThatFitBest() {
        repeat(60) { round ->
            val letters = if (round % 2 == 0) "asdewq" else "abcdefghijklmnopqrstuvwxyz"
            val listed = madeUpWords(400, letters, apostrophes = true)
            val own = madeUpWords(60, letters, apostrophes = false).filter { it !in listed }
            val typed = String(CharArray(rng.nextInt(1, 7)) { letters.random(rng) })
            val presses = typed.map { ch ->
                val at = SwipePoint(board.keyX(ch - 'a') + rng.nextFloat() - 0.5f, board.keyY(ch - 'a') + rng.nextFloat() - 0.5f)
                TapStreamBuffer.Entry(ch, at, isSpace = false)
            }
            val reading = PressReading(typed, presses, touches)
            val nearest = NearestWords(reading)
            nearest.search(WordsByLetters(listed), offset = 0)
            nearest.search(WordsByLetters(own), offset = listed.size)
            val words = listed + own
            val n = typed.length
            fun fit(i: Int, ch: Char) = reading.fit[i * 26 + (ch - 'a')]
            fun inOrder(word: String, press: (Int) -> Int) = word.indices.sumOf { fit(press(it), word[it]).toDouble() }.toFloat()
            check(nearest.sameNumber, 30, words, "$typed, as many letters") { word -> if (word.length == n) inOrder(word) { it } else null }
            check(nearest.swapped, 8, words, "$typed, two swapped") { word ->
                if (word.length != n) null else (0 until n - 1).filter { word[it] != word[it + 1] }.maxOfOrNull { at ->
                    inOrder(word) { if (it == at) at + 1 else if (it == at + 1) at else it }
                }
            }
            check(nearest.onePressTooMany, 15, words, "$typed, one press too many") { word ->
                if (n < 3 || word.length != n - 1) null else (0 until n).maxOf { dropped -> inOrder(word) { if (it < dropped) it else it + 1 } }
            }
            check(nearest.oneLetterMissed, 15, words, "$typed, one letter missed") { word ->
                if (n < 2 || word.length != n + 1) null else (0..n).maxOf { missed -> inOrder(word.removeRange(missed, missed + 1)) { it } }
            }
        }
    }

    @Test
    fun ofWordsThatFitAlikeTheFirstOfTheListStays() {
        val best = NearestWords.Best(2)
        for ((place, fit) in listOf(5f, 7f, 7f, 6f, 9f, 7f).withIndex()) best.offer(place, fit)
        assertEquals(listOf(4, 1), best.places.toList())
        assertEquals(2, best.size)
        assertEquals(7f, best.bar, 0f)
        assertTrue(NearestWords.Best(3).apply { offer(0, 1f) }.bar == Float.NEGATIVE_INFINITY)
    }
}
