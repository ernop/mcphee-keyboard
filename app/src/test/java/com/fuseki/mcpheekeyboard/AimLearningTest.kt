package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.AimLearning
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** What presses with a known meaning say about where the user aims for each key. */
class AimLearningTest {
    private val compact = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    /** The usual board of three straight rows, each key one unit wide. */
    private val straight = KeyGeometry(
        keyX = FloatArray(26) { i -> ROWS.withIndex().firstNotNullOf { (r, row) -> row.indexOf('a' + i).takeIf { it >= 0 }?.let { ROW_STARTS[r] + it } } },
        keyY = FloatArray(26) { i -> ROWS.indexOfFirst { ('a' + i) in it } * SwipeGeometry.ROW_ASPECT },
        rowWidth = 10f,
        spaceBelowX = FloatArray(52) { Float.NaN },
    )

    /** A press meant for [letter], off the painted middle by [across] of the board's width and [down] rows. */
    private fun AimLearning.press(board: KeyGeometry, letter: Char, across: Double = 0.0, down: Double = 0.0) =
        add(letter, board.keyX(letter - 'a') + across * board.rowWidth, board.keyY(letter - 'a') + down * SwipeGeometry.ROW_ASPECT)

    private operator fun List<Aim>.get(letter: Char): Aim = this[letter - 'a']

    /** 480 made-up presses in 40 fields, against the numbers of the program that the rule was found with. */
    @Test
    fun learnsWhatTheReferenceProgramLearns() {
        var seed = 1L
        fun random(): Double {
            seed = seed * 48271 % 2147483647
            return seed / 2147483647.0
        }
        val text = "thequickbrownfoxjumpsoverthelazydog"
        val learning = AimLearning(straight)
        for (field in 0 until 40) {
            learning.openField()
            repeat(12) { k ->
                val letter = text[(field * 12 + k) % text.length]
                val stray = random() < 0.06
                val x = straight.keyX(letter - 'a') + 0.12 - 0.002 * field + (random() - 0.5) * if (stray) 4.0 else 0.9
                val y = straight.keyY(letter - 'a') - 0.15 + 0.004 * field + (random() - 0.5) * if (stray) 3.0 else 0.8
                learning.add(letter, x.toFloat().toDouble(), y.toFloat().toDouble())
            }
        }
        val learned = learning.aims()
        for ((letter, expected) in mapOf(
            'a' to Aim(0.0027398887, 0.0128501821, 0.0298735411, 0.1735117377),
            'e' to Aim(0.0015469923, 0.0250621280, 0.0253118635, 0.1962040311),
            'q' to Aim(0.0054605807, 0.0372818854, 0.0288189778, 0.1598232485),
            'z' to Aim(0.0131015655, -0.0261182882, 0.0234505104, 0.1589478438),
            'm' to Aim(0.0097919250, 0.0109222627, 0.0274165615, 0.1749664257),
            'p' to Aim(0.0052523357, 0.0046264832, 0.0274269292, 0.1694064147),
        )) {
            val aim = learned[letter]
            assertEquals("$letter across", expected.shiftX, aim.shiftX, 1e-9)
            assertEquals("$letter down", expected.shiftY, aim.shiftY, 1e-9)
            assertEquals("$letter spread across", expected.spreadX, aim.spreadX, 1e-9)
            assertEquals("$letter spread down", expected.spreadY, aim.spreadY, 1e-9)
        }
    }

    /** The phone reads only the newest presses of each letter (`LearningQueries.letterPresses`). */
    @Test
    fun thePressesBeforeTheNewestOfEachLetterChangeNothingToSpeakOf() {
        val random = java.util.Random(7)
        // `e` is pressed far more often than its newest presses are read, `z` seldom; the thumbs drift all the time.
        val presses = List(6 * AimLearning.PRESSES_THAT_COUNT) { i -> "eeeeeeeeaaattoz"[i % 15] to 0.02 * i / 2754 + 0.02 * random.nextGaussian() }
        fun learned(from: List<IndexedValue<Pair<Char, Double>>>) = AimLearning(straight).apply {
            for ((i, press) in from) {
                if (i % 10 == 0) openField()
                press(straight, press.first, across = press.second)
            }
        }.aims()
        val newest = presses.withIndex().groupBy { it.value.first }.values.flatMap { it.takeLast(AimLearning.PRESSES_THAT_COUNT) }.sortedBy { it.index }
        assertTrue("${newest.size}", newest.size < presses.size * 0.7)
        for ((all, some) in learned(presses.withIndex().toList()) zip learned(newest)) assertEquals(all.shiftX, some.shiftX, 0.05 * Aim.SPREAD_X)
    }

    @Test
    fun withoutPressesEveryKeyIsPressedInItsPaintedMiddle() {
        assertEquals(List(26) { Aim.PAINTED }, AimLearning(compact).aims())
    }

    @Test
    fun theSpreadOfAKeyWithoutPressesIsThatOfTheRuleForWords() {
        val spread = TestLexiconAssets.meantWordRule.spread
        assertEquals(spread.x, Aim.SPREAD_X.toFloat(), 0f)
        assertEquals(spread.y, Aim.SPREAD_Y.toFloat(), 0f)
    }

    @Test
    fun theLettersOfOneKeyShareItsPresses() {
        val learning = AimLearning(compact)
        for (field in 0 until 30) {
            learning.openField()
            for (letter in "qwer") learning.press(compact, letter, across = 0.02, down = -0.1)
        }
        val aims = learning.aims()
        assertEquals(1, "qwer".map { aims[it] }.toSet().size)
        assertTrue("${aims['w']}", aims['w'].shiftX > 0.015 && aims['w'].shiftY < -0.075)
    }

    @Test
    fun aKeyThatIsSeldomPressedFollowsTheOthers() {
        val learning = AimLearning(straight)
        for (field in 0 until 60) {
            learning.openField()
            for (letter in "etaoinsr") learning.press(straight, letter, across = 0.015)
        }
        val aims = learning.aims()
        // `d` was never pressed, and is in the same part of the board as `e`.
        assertTrue("${aims['d']}", aims['d'].shiftX in 0.010..0.015)
        assertTrue(aims['e'].shiftX > aims['d'].shiftX)
    }

    @Test
    fun whatIsLeftOverMovesOnlyItsQuarterOfTheBoard() {
        val learning = AimLearning(straight)
        fun type(letters: String, across: Double, fields: Int) = repeat(fields) {
            learning.openField()
            for (letter in letters) learning.press(straight, letter, across)
        }
        type("qwertasdfgyuiophjklzxcvbnm", across = 0.0, fields = 100)
        // Now the left thumb holds the phone differently.
        type("asdfqwer", across = 0.02, fields = 3)
        val aims = learning.aims()
        val left = aims['t'].shiftX
        assertTrue("left $left", left > 0.008)
        // `t` itself was not pressed since, nor were the keys on the right and in the lowest row.
        for (other in "pzm") assertTrue("$other ${aims[other]}", abs(aims[other].shiftX) < 0.004)
    }

    @Test
    fun newPressesCountMoreThanOldOnes() {
        val learning = AimLearning(straight)
        for (across in listOf(-0.02, 0.02)) for (field in 0 until 300) {
            learning.openField()
            for (letter in "ehn") learning.press(straight, letter, across)
        }
        val shift = learning.aims()['e'].shiftX
        assertTrue("after 300 presses to the left and 300 to the right: $shift", shift in 0.014..0.021)
    }

    @Test
    fun aPressFarFromTheKeyIsNoneForIt() {
        val learning = AimLearning(straight)
        repeat(50) { learning.press(straight, 'g') }
        val before = learning.aims()
        assertEquals(50, learning.presses)
        learning.openField()
        // More than five standard deviations off, or no place at all.
        learning.press(straight, 'g', across = 0.2)
        learning.press(straight, 'g', down = 1.0)
        for (nowhere in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            learning.add('g', nowhere, 1.25)
            learning.add('g', 5.0, nowhere)
        }
        assertEquals(before, learning.aims())
        assertEquals(50, learning.presses)
        // Between two and a half and five it counts in part.
        val across = 4 * before['g'].spreadX
        learning.press(straight, 'g', across)
        val part = learning.aims()['g'].shiftX
        assertEquals(51, learning.presses)
        assertTrue("$part", part > 0 && part < across / 20)
    }

    /** What is far away is told by the aim points as they were when the field opened, not by the presses in it. */
    @Test
    fun aimPointsStayAsTheyAreWithinAField() {
        val learning = AimLearning(straight)
        repeat(10) { learning.press(straight, 'g', across = 4.5 * Aim.SPREAD_X) }
        learning.press(straight, 'g', across = 5.5 * Aim.SPREAD_X)
        assertEquals(10, learning.presses)
        learning.openField()
        learning.press(straight, 'g', across = 5.5 * Aim.SPREAD_X)
        assertEquals(11, learning.presses)
    }

    private companion object {
        val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val ROW_STARTS = listOf(0.5f, 1f, 2f)
    }
}
