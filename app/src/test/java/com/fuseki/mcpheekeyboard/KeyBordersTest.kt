package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.GeneralWords
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.BorderKey
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

/** Between which points a press belongs to which key. */
class KeyBordersTest {
    private fun painted(vararg moved: Pair<Char, Aim>): List<Aim> = List(26) { i -> moved.toMap()['a' + i] ?: Aim.PAINTED }

    private fun shifted(x: Double = 0.0, y: Double = 0.0) = Aim.PAINTED.copy(shiftX = x, shiftY = y)

    /** Keys beside each other, 100 wide on a board of 1000, in rows 100 high. */
    private fun board(vararg rows: String): List<BorderKey> =
        rows.flatMapIndexed { r, row -> row.split(" ").mapIndexed { c, letters -> BorderKey(letters, x = 50.0 + 100 * c, y = 50.0 + 100 * r) } }

    private fun borders(keys: List<BorderKey>, aims: List<Aim> = painted(), gap: Double = 0.0) =
        KeyBorders(keys, aims, width = 1000.0, rowPitch = 100.0, gapX = gap, gapY = gap)

    /** Where a press stops to belong to the first key on the way from [from] to [to], in the row or column at [at]. */
    private fun KeyBorders.crossing(from: Double, to: Double, at: Double, down: Boolean = false): Double {
        fun key(v: Double) = if (down) keyAt(at, v) else keyAt(v, at)
        val first = key(from)
        var lo = from
        var hi = to
        repeat(60) { ((lo + hi) / 2).let { if (key(it) == first) lo = it else hi = it } }
        return lo
    }

    @Test
    fun theSharesOfTheLettersAreThoseOfTheWordList() {
        val words = LexiconConstants.parseWordList(TestLexiconAssets.en30kText)
        val general = GeneralWords(
            words.mapIndexed { i, word -> GeneralWords.Word(word, i, i, mayBeWritten = true) },
            knownOffered = emptyList(), knownTyped = emptyList(), web = emptySet(),
        )
        val counted = DoubleArray(26)
        for (word in words) for (ch in word) if (ch in 'a'..'z') counted[ch - 'a'] += general.share(general.placeOf(word)).toDouble()
        val all = counted.sum()
        for (i in 0 until 26) assertEquals("${'a' + i}", counted[i] / all, KeyBorders.SHARES[i], 0.000006)
    }

    /** With aim points d apart, the border is (difference of the logs) x step² / 2d nearer to the rarer key than the middle. */
    @Test
    fun theLetterThatIsMeantMoreOftenHasMoreRoom() {
        val keys = borders(board("e w", "s x"))
        val share = { ch: Char -> KeyBorders.SHARES[ch - 'a'] }
        val across = 26.5 * 26.5 / (2 * 100)
        val down = 18.0 * 18.0 / (2 * 100)
        assertEquals(100 + across * ln(share('e') / share('w')), keys.crossing(50.0, 150.0, at = 50.0), 1e-6)
        assertEquals(100 + down * ln(share('e') / share('s')), keys.crossing(50.0, 150.0, at = 50.0, down = true), 1e-6)
        assertEquals(100 + down * ln(share('w') / share('x')), keys.crossing(50.0, 150.0, at = 150.0, down = true), 1e-6)
        // The letters of one key count together.
        val merged = borders(board("we rt"))
        assertEquals(
            100 + across * ln((share('w') + share('e')) / (share('r') + share('t'))),
            merged.crossing(50.0, 150.0, at = 50.0),
            1e-6,
        )
    }

    @Test
    fun theBorderMovesWithBothAimPointsInFull() {
        val keys = board("e e")
        val still = borders(keys).crossing(50.0, 150.0, at = 50.0)
        assertEquals(100.0, still, 1e-6)
        // Both letters are the same, so both keys move: by 0.01 of the board's width, and down without any effect here.
        assertEquals(110.0, borders(keys, painted('e' to shifted(x = 0.01, y = 0.3))).crossing(50.0, 150.0, at = 50.0), 1e-6)
        val apart = board("n m")
        val before = borders(apart).crossing(50.0, 150.0, at = 50.0)
        // One of two aim points 20 further to the right: the middle between them 10 further.
        val after = borders(apart, painted('n' to shifted(x = 0.02))).crossing(50.0, 150.0, at = 50.0)
        val weights = ln(KeyBorders.SHARES['n' - 'a'] / KeyBorders.SHARES['m' - 'a']) * 26.5 * 26.5 / 2
        assertEquals(before + 10 + weights * (1 / 80.0 - 1 / 100.0), after, 1e-6)
    }

    @Test
    fun theDrawnBorderIsTheOneThatDecides() {
        val aims = painted('e' to shifted(-0.02, 0.2), 'r' to shifted(0.01, -0.1), 'd' to shifted(0.03, 0.1), 'f' to shifted(0.0, 0.25))
        val keys = borders(board("e r", "d f"), aims)
        for (x in 0..200 step 5) for (y in 0..200 step 5) {
            val hit = keys.keyAt(x + 0.3, y + 0.7)
            for (other in 0 until 4) if (other != hit) {
                val border = keys.border(hit, other)
                assertTrue("($x, $y) $hit beside $other", border.a * (x + 0.3) + border.b * (y + 0.7) <= border.c)
            }
        }
    }

    @Test
    fun aPressInThePaintedMiddleAlwaysTypesItsKey() {
        // `q` is rare and the user aims for `w` far to its left: by the aim points alone, the middle of `q` types `w`.
        val aims = painted('w' to shifted(x = -0.065))
        val fromW = (35 / 26.5) * (35 / 26.5) - ln(KeyBorders.SHARES['w' - 'a'])
        assertTrue("the case is one", fromW < -ln(KeyBorders.SHARES['q' - 'a']))
        val keys = borders(board("q w e"), aims, gap = 10.0)
        assertTrue(keys.middlesHold)
        assertEquals(1, keys.lifted)
        assertEquals(0, keys.keyAt(50.0, 50.0))
        // The border is one gap from the painted middle, no more.
        assertEquals(60.0, keys.crossing(50.0, 150.0, at = 50.0), 1e-6)
        // Nothing else moves.
        assertEquals(borders(board("a w e"), aims).crossing(150.0, 250.0, at = 50.0), keys.crossing(150.0, 250.0, at = 50.0), 1e-6)
    }

    @Test
    fun aKeyThatNeededNothingKeepsTheWeightOfItsLetters() {
        assertEquals(0, borders(board("q w e r t y u i o p", "a s d f g h j k l"), gap = 11.0).lifted)
    }

    @Test
    fun moreRoomForOneKeyLeavesTheNextOneItsMiddle() {
        // `q` pushes the border into `z`, which then needs more against `e`'s neighbour itself.
        val aims = painted('w' to shifted(x = -0.06), 'z' to shifted(x = -0.05))
        val keys = board("q z w e")
        val solved = borders(keys, aims, gap = 10.0)
        assertTrue(solved.middlesHold)
        assertTrue("${solved.lifted}", solved.lifted >= 1)
        for ((k, key) in keys.withIndex()) assertEquals(key.letters, k, solved.keyAt(key.x, key.y))
    }

    /**
     * The last key has far more room than all others, so each one needs a little less than the one after it. Anybody can write a
     * file with keys like these, and it must not keep the app busy. Going through all pairs once for each key takes far longer.
     */
    @Test(timeout = 10_000)
    fun keysThatLiftEachOtherOneAfterTheOtherTakeNoLonger() {
        val keys = List(1_500) { BorderKey("", x = 0.6 * it, y = 0.0, weight = if (it == 1_499) 2_000.0 else 0.0) }
        // One step across and one down are 1 here.
        val borders = KeyBorders(keys, painted(), width = 1 / KeyBorders.ACROSS, rowPitch = 1 / KeyBorders.DOWN, gapX = 0.25, gapY = 0.25)
        assertTrue(borders.middlesHold)
        assertEquals(1_499, borders.lifted)
        for ((k, key) in keys.withIndex()) for (beside in listOf(-0.2499, 0.2499)) assertEquals(k, borders.keyAt(key.x + beside, 0.0))
    }

    /** Then no weights can help, and it must not pass unnoticed. */
    @Test
    fun aimPointsInTheWrongOrderAreAFault() {
        val aims = painted('q' to shifted(x = 0.1), 'w' to shifted(x = -0.1))
        assertFalse(borders(board("q w e"), aims, gap = 10.0).middlesHold)
        assertTrue(borders(board("q w e"), painted(), gap = 10.0).middlesHold)
    }
}
