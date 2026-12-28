package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WordAlignmentTest {

    private fun placesIn(from: List<String>, to: List<String>): IntArray = McpheeNativeBridge.placesIn(from, to)

    private fun places(from: String, to: String): List<Int> = placesIn(from.words(), to.words()).toList()

    private fun String.words(): List<String> = split(' ').filter { it.isNotEmpty() }

    @Test
    fun wordsAreFoundAgainAroundWhatChanged() {
        assertEquals(listOf(0, 1, 2), places("one two three", "one two three"))
        assertEquals("replaced", listOf(0, -1, 2), places("one two three", "one too three"))
        assertEquals("left out", listOf(0, -1, 1), places("one two three", "one three"))
        assertEquals("put between", listOf(0, 1, 4), places("one two three", "one two and a three"))
        assertEquals("inside a longer text", listOf(2, 3), places("two three", "zero one two three four"))
        assertEquals(listOf(-1, -1), places("one two", ""))
        assertEquals(emptyList<Int>(), places("", "one two"))
    }

    /** Against every way to leave words out, on small texts of few different words, where many repeat. */
    @Test
    fun asManyWordsAreFoundAsCanBe() {
        val random = Random(7)
        repeat(300) {
            val from = List(random.nextInt(8)) { "abc"[random.nextInt(3)].toString() }
            val to = List(random.nextInt(8)) { "abc"[random.nextInt(3)].toString() }
            val places = placesIn(from, to)
            val found = places.filter { it >= 0 }
            assertEquals("in order, each place once", found.distinct().sorted(), found)
            places.forEachIndexed { i, at -> if (at >= 0) assertEquals(from[i], to[at]) }
            val best = (0 until (1 shl from.size)).filter { kept ->
                var at = 0
                from.indices.filter { kept shr it and 1 == 1 }.all { i ->
                    while (at < to.size && to[at] != from[i]) at++
                    at++ < to.size
                }
            }.maxOf(Int::countOneBits)
            assertEquals("$from in $to", best, found.size)
        }
    }

    /** A long document with a long dictation in it: within the memory of a phone. */
    @Test
    fun aLongDocumentTakesLittleMemory() {
        val document = List(40_000) { "w${it % 977}" }
        val said = document.subList(20_000, 20_800)
        val runtime = Runtime.getRuntime()
        System.gc()
        val before = runtime.totalMemory() - runtime.freeMemory()
        val places = placesIn(said, document)
        val used = runtime.totalMemory() - runtime.freeMemory() - before
        assertTrue(places.none { it < 0 })
        assertTrue("used ${used / 1_000_000} MB", used < 40_000_000)
    }
}
