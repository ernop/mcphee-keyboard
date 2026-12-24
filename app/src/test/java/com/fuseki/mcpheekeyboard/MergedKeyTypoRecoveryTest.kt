package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Typo recovery on merged-key layouts counts slips in key presses, not in letters. */
class MergedKeyTypoRecoveryTest {

    private val design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
    private val geom: KeyGeometry = KeyboardLayout.computeKeyGeometry(design)

    private fun suggester(g: KeyGeometry = geom): TapWordSuggester =
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
            .also { it.updateLayoutGeometry(g, TouchCalibration.EMPTY) }

    /** The letter each key types on [design]. */
    private val typedLetter: Map<Char, Char> = HashMap<Char, Char>().also { m ->
        for (k in KeyboardLayout.QWERTY.getRows(false, design).flatten()) {
            val p = k.primaryLetter ?: continue
            for (ch in k.representedLetters()) m[ch] = p
        }
    }

    private fun center(ch: Char) = SwipePoint(geom.keyX(ch - 'a'), geom.keyY(ch - 'a'))

    /**
     * Presses for [target], each at its key's center, except press [slipAt], which lands on the key
     * of [slipTo] just past the edge between the two keys.
     */
    private fun typeWithSlip(target: String, slipAt: Int, slipTo: Char): Pair<String, List<SwipePoint>> {
        val from = center(target[slipAt])
        val to = center(slipTo)
        assertFalse("$slipTo must be on another key than ${target[slipAt]}", geom.sameKey(target[slipAt], slipTo))
        assertTrue("$slipTo's key must border ${target[slipAt]}'s", hypot(to.x - from.x, to.y - from.y) <= 1.3f)
        val raw = target.indices.map { if (it == slipAt) typedLetter.getValue(slipTo) else typedLetter.getValue(target[it]) }.joinToString("")
        val taps = target.indices.map {
            if (it == slipAt) SwipePoint(from.x + 0.6f * (to.x - from.x), from.y + 0.6f * (to.y - from.y)) else center(target[it])
        }
        return raw to taps
    }

    @Test
    fun lettersOnOneKeyAreOnePress() {
        assertTrue(geom.hasMergedKeys)
        assertTrue(geom.sameKey('q', 'r'))
        assertTrue(geom.sameKey('m', 'l'))
        assertTrue(geom.sameKey('e', 'e'))
        assertFalse(geom.sameKey('e', 't'))
        assertFalse(geom.sameKey('s', 'a'))
        assertFalse(geom.sameKey('\'', 'a'))
        fun mask(letters: String) = letters.fold(0) { acc, c -> acc or (1 shl (c - 'a')) }
        assertEquals(geom.keyMask(mask("e")), geom.keyMask(mask("qwr")))
        assertEquals(geom.keyMask(mask("et")), geom.keyMask(mask("wt")))
        assertNotEquals(geom.keyMask(mask("e")), geom.keyMask(mask("t")))

        val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        assertFalse(classic.hasMergedKeys)
        assertFalse(classic.sameKey('q', 'w'))
        assertTrue(classic.sameKey('q', 'q'))
        assertEquals(mask("qwr"), classic.keyMask(mask("qwr")))
        // The letter distance helper still counts letters.
        assertEquals(1, TapWordSuggester.osaDistanceMax2("qe", "we"))
        assertEquals(2, TapWordSuggester.osaDistanceMax2("dloao", "dlock"))
    }

    @Test
    fun oneSlipBesideMergedLettersIsOneSlip() {
        val s = suggester()
        // "coast": c types 'a', and the s press lands on the a key, so the raw text is "aoaat".
        // Letters differ twice (c/a, s/a); presses differ once.
        val (coastRaw, coastTaps) = typeWithSlip("coast", 3, 'a')
        assertEquals("aoaat", coastRaw)
        val coast = s.suggest(coastRaw, presses = pressesAt(coastRaw, coastTaps), maxResults = 4).map { it.word }
        assertEquals("one slip on 'coast' leads the strip, got $coast", "coast", coast.firstOrNull())

        // "because" types "deaahse" (b/d, c/a, u/h share keys); the first e press lands on the a key.
        // Four letters differ, more than a two-slip search admits; one press differs.
        val (becauseRaw, becauseTaps) = typeWithSlip("because", 1, 'a')
        assertEquals("daaahse", becauseRaw)
        val because = s.suggestForBoundary(becauseRaw, presses = pressesAt(becauseRaw, becauseTaps), maxResults = 4)
        assertEquals("one slip on 'because' is corrected at Space, got $because", "because", because.first().word)
        assertTrue(because.first().autoCommit)

        // "family" types "dalilh"; the a press lands on the s key.
        val (familyRaw, familyTaps) = typeWithSlip("family", 1, 's')
        assertEquals("dslilh", familyRaw)
        val family = s.suggestForBoundary(familyRaw, presses = pressesAt(familyRaw, familyTaps), maxResults = 4)
        assertEquals("one slip on 'family' is corrected at Space, got $family", "family", family.first().word)
        assertTrue(family.first().autoCommit)
    }

    @Test
    fun oneSlipBesideMergedLettersIsOneEditWithoutTapPositions() {
        val s = suggester()
        // "could" types "aohld"; the d press lands on the s key. Three letters differ, one press.
        // A word reached without its taps (a field read, a Backspace edit) has no slip search.
        val raw = "could".mapIndexed { i, c -> if (i == 4) 's' else typedLetter.getValue(c) }.joinToString("")
        assertEquals("aohls", raw)
        val noTaps = s.suggestForBoundary(raw, maxResults = 4).map { it.word }
        assertTrue("could is offered without taps, got $noTaps", "could" in noTaps)
        val partialTaps = listOf(center('c'), center('o'), null, center('l'), center('s'))
        val partial = s.suggestForBoundary(raw, presses = pressesAt(raw, partialTaps), maxResults = 4).map { it.word }
        assertTrue("could is offered with a tap missing, got $partial", "could" in partial)
    }

    @Test
    fun wordsOnThePressedKeysStayMergedMatchesNotLiteralTyping() {
        val s = suggester()
        val raw = "block".map { typedLetter.getValue(it) }.joinToString("")
        assertEquals("dloao", raw)
        val sugs = s.suggest(raw, presses = pressesAt(raw, "block".map { center(it) }), maxResults = 4)
        assertEquals("block", sugs.first().word)
        assertEquals(TapSuggestion.Kind.CORRECTION, sugs.first().kind)
    }

    @Test
    fun contractionTypedOnMergedKeysOnlyLacksItsApostrophe() {
        val s = suggester()
        // w types 'e' on this layout: "eell" is the keys of "well" and of "we'll".
        val raw = "well".map { typedLetter.getValue(it) }.joinToString("")
        assertEquals("eell", raw)
        val strip = s.suggest(raw, presses = pressesAt(raw, "well".map { center(it) }), maxResults = 4).map { it.word.lowercase() }
        assertTrue("we'll is on the strip, got $strip", "we'll" in strip)
    }

    @Test
    fun aLayoutWithoutMergedKeysStillCountsLetters() {
        val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val s = suggester(classic)
        fun pt(ch: Char) = SwipePoint(classic.keyX(ch - 'a'), classic.keyY(ch - 'a'))
        // "rhe" -> "the": one slip on a single-letter-key layout.
        val sugs = s.suggestForBoundary("rhe", presses = pressesAt("rhe", "rhe".map { pt(it) }), maxResults = 4)
        assertEquals("the", sugs.first().word)
    }
}
