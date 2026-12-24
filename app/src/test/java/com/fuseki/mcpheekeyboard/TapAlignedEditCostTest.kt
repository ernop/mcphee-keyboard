package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Missed, extra and swapped presses are scored by where the taps landed, in the slip search's
 * terms, and counted in key presses.
 */
class TapAlignedEditCostTest {

    private class Board(val design: PrefsStore.QwertyDesign) {
        val geom: KeyGeometry = KeyboardLayout.computeKeyGeometry(design)
        val typedLetter: Map<Char, Char> = HashMap<Char, Char>().also { m ->
            for (k in KeyboardLayout.QWERTY.getRows(false, design).flatten()) {
                val p = k.primaryLetter ?: continue
                for (ch in k.representedLetters()) m[ch] = p
            }
        }
        fun center(ch: Char) = SwipePoint(geom.keyX(ch - 'a'), geom.keyY(ch - 'a'))
        fun typed(word: String) = word.map { typedLetter.getValue(it) }.joinToString("")
        /** A tap on [to]'s key just past its edge with [from]'s key. */
        fun slipTap(from: Char, to: Char): SwipePoint {
            val a = center(from)
            val b = center(to)
            return SwipePoint(a.x + 0.6f * (b.x - a.x), a.y + 0.6f * (b.y - a.y))
        }
        val suggester: TapWordSuggester =
            TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
                .also { it.updateLayoutGeometry(geom, TouchCalibration.EMPTY) }
        fun committedAtSpace(raw: String, taps: List<SwipePoint>): String? {
            val sugs = suggester.suggestForBoundary(raw, presses = pressesAt(raw, taps), maxResults = 4)
            return sugs.firstOrNull { it.autoCommit }?.word
        }
    }

    private val c16 = Board(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
    private val classic = Board(PrefsStore.QwertyDesign.QWERTY_CLASSIC)

    /** Taps scattered around their key centers, as real typing is. */
    private fun Board.scatteredTaps(word: String) = word.mapIndexed { i, c ->
        val p = center(c)
        SwipePoint(p.x + 0.3f * cos(i * 2.1f), p.y + 0.25f * sin(i * 1.7f))
    }

    @Test
    fun extraPressOnAMergedLayoutIsOneEdit() {
        // "people" types "oeoole" on C16 Astra; a stray press on the yuh key after the first p.
        val raw = c16.typed("people").let { it.substring(0, 1) + c16.typedLetter.getValue('h') + it.substring(1) }
        assertEquals("oheoole", raw)
        val taps = "people".map { c16.center(it) }.toMutableList().also { it.add(1, c16.slipTap('p', 'h')) }
        assertEquals("people", c16.committedAtSpace(raw, taps))
    }

    @Test
    fun missedPressOnAMergedLayoutIsOneEdit() {
        // "because" types "deaahse"; the first e press is missed.
        val raw = c16.typed("because").removeRange(1, 2)
        assertEquals("daahse", raw)
        val taps = "because".map { c16.center(it) }.toMutableList().also { it.removeAt(1) }
        assertEquals("because", c16.committedAtSpace(raw, taps))
    }

    @Test
    fun swappedPressesOnAMergedLayoutAreOneEdit() {
        // The b and e presses of "because" in the wrong order.
        val raw = c16.typed("because").let { it[1].toString() + it[0] + it.substring(2) }
        assertEquals("edaahse", raw)
        val taps = "because".map { c16.center(it) }.toMutableList().also { val t = it[0]; it[0] = it[1]; it[1] = t }
        assertEquals("because", c16.committedAtSpace(raw, taps))
    }

    @Test
    fun aSlipIsNotCrowdedByEditsThatIgnoreWhereTheTapsLanded() {
        // Scattered taps and one slip. Before tap-aligned scoring the edit search's words paid nothing
        // for these taps and stayed within the Space margin.
        for ((target, slipAt, slipTo) in listOf(Triple("large", 4, 'r'), Triple("truth", 2, 'i'), Triple("method", 5, 's'))) {
            val raw = target.substring(0, slipAt) + slipTo + target.substring(slipAt + 1)
            val taps = classic.scatteredTaps(target).toMutableList().also { it[slipAt] = classic.slipTap(target[slipAt], slipTo) }
            assertEquals("$raw with one slip", target, classic.committedAtSpace(raw, taps))
        }
    }

    @Test
    fun aWordTypedOnItsKeysIsNotChangedToAWordOneEditAway() {
        // Each word has a neighbour one swap, missed or extra press, or slip away. (Between words that share
        // every key, as `angle` and `anime` do on C16 Astra, the taps cannot decide.)
        val words = listOf("form", "from", "trail", "trial", "united", "untied", "angel", "angle", "lose", "loose", "quiet", "bear", "clothes", "cloths")
        for (board in listOf(classic, c16)) {
            for (word in words) {
                val committed = board.committedAtSpace(board.typed(word), board.scatteredTaps(word))
                assertTrue("${board.design.id} $word committed $committed", committed == null || board.typed(committed) == board.typed(word))
            }
        }
    }

    @Test
    fun aWordAtTheLengthLimitIsAlignedToItsLastLetter() {
        val word = "internationalization"
        assertEquals(20, word.length)
        val missed = c16.suggester.suggestForBoundary(
            c16.typed(word).removeRange(9, 10),
            presses = pressesAt(c16.typed(word).removeRange(9, 10), word.map { c16.center(it) }.toMutableList().also { it.removeAt(9) }),
            maxResults = 4,
        )
        assertEquals(word, missed.firstOrNull { it.autoCommit }?.word)
        // The last two presses, on different keys, swapped: the alignment's last row and column.
        assertTrue(!c16.geom.sameKey('o', 'n'))
        val swapped = c16.suggester.suggestForBoundary(
            c16.typed(word).let { it.dropLast(2) + it.last() + it[it.lastIndex - 1] },
            presses = pressesAt(c16.typed(word).let { it.dropLast(2) + it.last() + it[it.lastIndex - 1] }, word.map { c16.center(it) }.toMutableList().also { val t = it[18]; it[18] = it[19]; it[19] = t }),
            maxResults = 4,
        )
        assertEquals(word, swapped.firstOrNull { it.autoCommit }?.word)
    }

    @Test
    fun withoutTapsTheFixedEditCostsStillFindTheWord() {
        val sugs = c16.suggester.suggestForBoundary(c16.typed("because").removeRange(1, 2), maxResults = 4)
        assertEquals("because without taps, got ${sugs.map { it.word }}", "because", sugs.firstOrNull()?.word)
    }
}
