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
            TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)
                .also { it.updateLayoutGeometry(geom, TouchCalibration.EMPTY) }
        fun committedAtSpace(raw: String, taps: List<SwipePoint>): String? {
            val sugs = suggester.suggestForBoundary(raw, tapPoints = taps, maxResults = 4)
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
        // Each word has a neighbour one swap, missed or extra press, or slip away. (Words sharing every
        // key with a commoner word, as `quite` and `white` do on C16 Astra, are a different question.)
        val words = listOf("form", "from", "trail", "trial", "united", "untied", "angel", "angle", "lose", "loose", "quiet", "bear", "clothes", "cloths")
        for (board in listOf(classic, c16)) {
            for (word in words) {
                val committed = board.committedAtSpace(board.typed(word), board.scatteredTaps(word))
                assertTrue("${board.design.id} $word committed $committed", committed == null || committed == word)
            }
        }
    }

    @Test
    fun aWordAtTheLengthLimitIsAlignedToItsLastLetter() {
        val word = "internationalization"
        assertEquals(20, word.length)
        val missed = c16.suggester.suggestForBoundary(
            c16.typed(word).removeRange(9, 10),
            tapPoints = word.map { c16.center(it) }.toMutableList().also { it.removeAt(9) },
            maxResults = 4,
        )
        assertEquals(word, missed.firstOrNull { it.autoCommit }?.word)
        // The last two presses, on different keys, swapped: the alignment's last row and column.
        assertTrue(!c16.geom.sameKey('o', 'n'))
        val swapped = c16.suggester.suggestForBoundary(
            c16.typed(word).let { it.dropLast(2) + it.last() + it[it.lastIndex - 1] },
            tapPoints = word.map { c16.center(it) }.toMutableList().also { val t = it[18]; it[18] = it[19]; it[19] = t },
            maxResults = 4,
        )
        assertEquals(word, swapped.firstOrNull { it.autoCommit }?.word)
    }

    @Test
    fun theTouchPartOfAScoreIsWhatThePressesAddToIt() {
        fun Board.weighed(raw: String, taps: List<SwipePoint>) = suggester.weighForBoundary(
            rawWord = raw, previousWord = null, tapPoints = taps, profile = "standard", sessionReverted = emptySet(),
            recentContextWords = emptySet(), leadingCapsAreAutomatic = false, prefixClause = null, grammarScorer = null,
            presses = emptyList(), boundary = " ",
        ).filter { it.score != null }.associateBy { it.word }
        // Two presses swapped, one missing, one too many, one on another key, two of them, two swapped in a
        // contraction, a missed Space; and on the plain layout a letter for Space, and three missed Spaces.
        val slips = listOf(
            "peolpe" to "people", "becuse" to "because", "wohrld" to "world", "worls" to "world", "rhanj" to "thank",
            "dnot" to "don't", "ofthe" to "of the",
        )
        val onlyPlain = listOf("ofbthe" to "of the", "alotofthem" to "a lot of them")
        for ((board, typing) in listOf(classic to slips + onlyPlain, c16 to slips)) {
            for ((typed, word) in typing) {
                val name = "${board.design.id} $typed"
                val raw = board.typed(typed)
                val centered = board.weighed(raw, typed.map { board.center(it) })
                val scattered = board.weighed(raw, board.scatteredTaps(typed))
                // The presses moved, and nothing else.
                for ((other, now) in scattered) {
                    val before = centered[other] ?: continue
                    assertEquals("$name $other", now.score!! - before.score!!, now.touchBits!! - before.touchBits!!, 1e-3f)
                }
                val found = centered[word] ?: error("$name lacks $word")
                assertEquals("$name $word", found.score!!, found.languageBits!! + found.touchBits!! + found.otherBits!!, 1e-3f)
                assertTrue("$name $word costs a slip", found.touchBits!! > 1f)
                if (!word.all { it.isLetter() }) continue
                // The word without a slip costs the same but for the touch part, and for the bonus of exact merged keys.
                val right = board.weighed(board.typed(word), word.map { board.center(it) }).getValue(word)
                assertEquals("$name $word", right.languageBits!!, found.languageBits!!, 1e-3f)
                assertEquals("$name $word", right.score!! - right.otherBits!!, found.score!! - found.otherBits!! - found.touchBits!!, 1e-3f)
                assertEquals("$name $word", 0f, right.touchBits!!, 1e-3f)
            }
        }
    }

    @Test
    fun withoutTapsTheFixedEditCostsStillFindTheWord() {
        val sugs = c16.suggester.suggestForBoundary(c16.typed("because").removeRange(1, 2), tapPoints = null, maxResults = 4)
        assertEquals("because without taps, got ${sugs.map { it.word }}", "because", sugs.firstOrNull()?.word)
    }
}
