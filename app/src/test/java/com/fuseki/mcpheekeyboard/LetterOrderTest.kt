package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.letterOrderOf
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** The order that saves time at the start of the keyboard is the one that comparing the words gives. */
class LetterOrderTest {
    private fun check(words: List<String>) {
        val order = words.indices.filter { place -> words[place].all { it in 'a'..'z' || it == '\'' } }.sortedBy { words[it].replace("'", "") }
        assertEquals(order, letterOrderOf(words).toList())
    }

    @Test
    fun wordsStandByTheirLetters() {
        check(emptyList())
        check(listOf("its", "gpt-6", "it's", "", "itself", "'", "its"))
        check(TestLexiconAssets.en30kText.lines())
        val rng = Random(5)
        repeat(300) { round ->
            // Of two letters many words begin alike, also for longer than the number for a word has room for.
            val letters = if (round % 2 == 0) "ab" else "abcdefghijklmnopqrstuvwxyz"
            check(
                List(rng.nextInt(80)) {
                    val word = String(CharArray(rng.nextInt(20)) { letters.random(rng) })
                    when (rng.nextInt(6)) {
                        0 -> word + "'s"
                        1 -> "$word-2"
                        else -> word
                    }
                },
            )
        }
    }
}
