package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineCoordinator
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * A letter above Space typed in place of Space (docs/issues/04): each layout's letters above Space
 * are candidates, and the press decides — low on its key, and within where this layout's Space
 * presses land (measured per layout and height, or the Space key's own span until measured).
 */
class MissedSpacePressScoringTest {

    private fun geometry(design: PrefsStore.QwertyDesign): KeyGeometry = KeyboardLayout.computeKeyGeometry(design)

    private fun centers(word: String, g: KeyGeometry): List<SwipePoint> =
        word.lowercase().map { SwipePoint(g.keyX(it - 'a'), g.keyY(it - 'a')) }

    /** Key centers, with the presses at [lowAt] moved down near the lower edge of their key. */
    private fun withLowPresses(word: String, g: KeyGeometry, vararg lowAt: Int): List<SwipePoint> =
        centers(word, g).mapIndexed { i, p -> if (i in lowAt) SwipePoint(p.x, p.y + 0.45f * SwipeGeometry.ROW_ASPECT) else p }

    private fun use(design: PrefsStore.QwertyDesign, reach: TouchCalibration.SpaceReach): KeyGeometry {
        val g = geometry(design)
        suggester.updateLayoutGeometry(g, TouchCalibration.Profile(spaceReach = reach))
        return g
    }

    private fun List<TapSuggestion>.top(): TapSuggestion = first()

    @Test
    fun spaceReachIsReadyFromItsOwnPressesWhateverTheLetters() {
        fun reach(xs: List<Double>) = TouchCalibration.buildSpaceReach(xs.size, xs.sum(), xs.sumOf { it * it })
        assertFalse(reach(List(7) { 5.0 + it * 0.1 }).isReady)
        val eight = reach(List(8) { 5.0 + it * 0.1 })
        assertTrue(eight.isReady)
        assertEquals(8, eight.count)
        assertEquals(5.35f, eight.meanX, 1e-4f)
        assertEquals(0.2291f, eight.stdX, 1e-3f)
        assertFalse(TouchCalibration.buildSpaceReach(9, Double.NaN, 1.0).isReady)
        // Too few letter taps for letter calibration does not hold back the Space reach.
        val profile = TouchCalibration.buildProfile(emptyList()).copy(spaceReach = eight)
        assertFalse(profile.isReady)
        assertTrue(profile.spaceReach.isReady)
    }

    @Test
    fun newlyBuiltEnginesGetAProfileWhoseOnlyMeasurementIsTheSpaceReach() {
        class Engine {
            var touch: TouchCalibration.Profile = TouchCalibration.EMPTY
        }
        val coord = SwipeEngineCoordinator<Engine, Engine>(
            applyUserLists = { _, _, _, _, _ -> },
            applyPersonalization = { _, sug, touch, _ -> sug.touch = touch },
        )
        val gen = coord.beginStart {}!!
        val spaceOnly = TouchCalibration.Profile(spaceReach = TouchCalibration.SpaceReach(count = 12, meanX = 5.9f, stdX = 0.4f))
        coord.updatePersonalization(spaceOnly, com.fuseki.mcpheekeyboard.swipe.SwipeGeometry.DEFAULT_GEOMETRY, PersonalTypingModel.EMPTY)
        val sug = Engine()
        assertTrue(coord.publishIfCurrent(gen, Engine(), sug) {})
        assertSame(spaceOnly, sug.touch)
    }

    @Test
    fun spaceSpansUseTheCanonicalXThatPressesInTheSpaceRowGet() {
        // `KeyboardView` maps presses in the bottom letter row and the Space row of classic-shaped
        // layouts from `z`'s center (canonical 2), one unit per `q`-to-`p` pitch over 9. The Space
        // spans use the same mapping, so Space presses and spans share one x.
        for (design in listOf(PrefsStore.QwertyDesign.CLASSIC, PrefsStore.QwertyDesign.A1_INVERTED_T, PrefsStore.QwertyDesign.A2_NAV_STRIP, PrefsStore.QwertyDesign.A3_ONE_HANDED)) {
            val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
            val toCanonicalX = KeyboardLayout.legacyCanonicalX(rows)
            fun centerFraction(label: String): Float {
                val row = rows.first { r -> r.any { it.label == label } }
                val total = row.sumOf { it.width.toDouble() }.toFloat()
                var left = 0f
                for (key in row) {
                    if (key.label == label) return (left + key.width / 2f) / total
                    left += key.width
                }
                error(label)
            }
            assertEquals("$design `z`", SwipeGeometry.keyX('z' - 'a'), toCanonicalX(centerFraction("z")), 1e-4f)
            assertEquals("$design q to p", 9f, toCanonicalX(centerFraction("p")) - toCanonicalX(centerFraction("q")), 1e-4f)
            val g = geometry(design)
            for (ch in g.spaceNeighbors) {
                val i = ch - 'a'
                assertTrue("$design `$ch` must sit over its Space", g.keyX(i) + 0.5f > g.spaceBelowX[2 * i] && g.keyX(i) - 0.5f < g.spaceBelowX[2 * i + 1])
            }
        }
        assertEquals(2.225f, geometry(PrefsStore.QwertyDesign.CLASSIC).spaceBelowX[2 * ('b' - 'a')], 1e-3f)
        assertEquals(6.775f, geometry(PrefsStore.QwertyDesign.CLASSIC).spaceBelowX[2 * ('b' - 'a') + 1], 1e-3f)
        // The number row sits above the letters and changes no Space span.
        for (design in PrefsStore.QwertyDesign.entries) {
            val without = KeyboardLayout.spaceBelowSpans(KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)) { it }
            val with = KeyboardLayout.spaceBelowSpans(KeyboardLayout.QWERTY.getRows(includeNumberRow = true, qwertyDesign = design)) { it }
            assertTrue("$design", without.contentEquals(with))
        }
    }

    @Test
    fun aLayoutWithTheSameLettersButAnotherSpaceDropsTheOldSpaceReach() {
        val local = TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateLayoutGeometry(geometry(PrefsStore.QwertyDesign.CLASSIC), TouchCalibration.Profile(spaceReach = CLASSIC))
        val a1 = geometry(PrefsStore.QwertyDesign.A1_INVERTED_T)
        assertTrue(a1.samePositions(geometry(PrefsStore.QwertyDesign.CLASSIC)))
        assertNotEquals(geometry(PrefsStore.QwertyDesign.CLASSIC), a1)
        local.updateLayoutGeometry(a1)
        assertFalse(local.activeTouchCalibrationForTest().spaceReach.isReady)
    }

    @Test
    fun onMeasuredClassicAPressOnCIsNotSpace() {
        // Classic Space presses land 4.5 standard deviations right of `c` (real v34 leaks split on `c`).
        val g = use(PrefsStore.QwertyDesign.CLASSIC, CLASSIC)
        for ((typed, split) in listOf("outcone" to "out one", "becone" to "be one", "sixcone" to "six one")) {
            val cAt = typed.indexOf('c')
            for (presses in listOf(null, centers(typed, g), withLowPresses(typed, g, cAt))) {
                val out = suggester.suggestForBoundary(typed, tapPoints = presses)
                assertNotEquals("$typed with $presses: $out", split, out.top().word)
                assertFalse("$typed: $out", out.any { it.word == split && it.autoCommit })
            }
        }
        // `b` is where classic Space presses land: the same words with `b` split as before.
        val inbthe = suggester.suggestForBoundary("inbthe", tapPoints = withLowPresses("inbthe", g, 2))
        assertEquals("in the", inbthe.top().word)
        assertTrue(inbthe.top().autoCommit)
    }

    @Test
    fun untilMeasuredOnlyALowPressCommitsASplitOnItsOwn() {
        val g = use(PrefsStore.QwertyDesign.CLASSIC, TouchCalibration.SpaceReach.NONE)
        for (presses in listOf(null, centers("inbthe", g))) {
            val out = suggester.suggestForBoundary("inbthe", tapPoints = presses)
            assertEquals("in the", out.top().word)
            assertFalse("unmeasured, a centered or unknown press is only offered: $out", out.top().autoCommit)
        }
        val low = suggester.suggestForBoundary("inbthe", tapPoints = withLowPresses("inbthe", g, 2))
        assertEquals("in the", low.top().word)
        assertTrue(low.top().autoCommit)
        // The Space span covers `c` too, so until measured "out one" is offered for "outcone", never committed.
        for (presses in listOf(null, centers("outcone", g))) {
            assertFalse(suggester.suggestForBoundary("outcone", tapPoints = presses).any { it.word == "out one" && it.autoCommit })
        }
    }

    @Test
    fun beforeMeasurementTheRecordedRecoveriesStillRankFirst() {
        // The field-test words `TapWordSuggesterTest` checks on measured classic, on a fresh layout:
        // the same reading ranks first, and a split from a press that is not low waits for a choice.
        val g = use(PrefsStore.QwertyDesign.CLASSIC, TouchCalibration.SpaceReach.NONE)
        for ((typed, expected) in listOf(
            "inbthe" to "in the",
            "oiecebof" to "piece of",
            "sayvrude" to "say rude",
            "Onlybslight" to "Only slight",
            "itcwas" to "it was",
            "ofthe" to "of the",
            "thecat" to "the cat",
            "ibfo" to "info",
        )) {
            for (presses in listOf(null, centers(typed, g))) {
                val out = suggester.suggestForBoundary(typed, tapPoints = presses)
                assertEquals("$typed with ${if (presses == null) "no" else "centered"} presses: $out", expected, out.top().word)
                if (out.top().kind == TapSuggestion.Kind.SPLIT && typed.length == expected.length) {
                    assertFalse("$typed: $out", out.top().autoCommit)
                }
            }
        }
        val canbage = suggester.suggestForBoundary("canbage")
        assertEquals("cabbage", canbage.top().word)
    }

    @Test
    fun c16LetterAboveSpaceSplitsWhereHeadOnlyKnewVbn() {
        // Real C16 word: `l` pressed low, where C16 Space presses land; the text went on "it out".
        val g = use(PrefsStore.QwertyDesign.C16_C9_10K, C16)
        val out = suggester.suggestForBoundary("itloht", tapPoints = withLowPresses("itloht", g, 2))
        assertEquals("it out", out.top().word)
        assertTrue(out.top().autoCommit)
        // C16's `n` key is far left of its Space presses: a low `n` is still `n`, not Space.
        val nFar = suggester.suggestForBoundary("itnoht", tapPoints = withLowPresses("itnoht", g, 2))
        assertFalse(nFar.any { it.word == "it out" && it.autoCommit })
    }

    @Test
    fun multiWordChainsSplitOnTheLayoutsLettersAboveSpace() {
        // R1's `x` sits above Space; presses on it in place of Space chain three words.
        val g = use(PrefsStore.QwertyDesign.R1_BIG8_QUASI, R1)
        val out = suggester.suggest("tryxtixreally", tapPoints = withLowPresses("tryxtixreally", g, 3, 6), maxResults = 4)
        assertTrue("$out", out.any { it.word == "try it really" })
    }

    companion object {
        // Space presses pulled 2026-12-21: classic at normal height, C16 (10K) and R1 tall.
        private val CLASSIC = TouchCalibration.SpaceReach(count = 405, meanX = 5.89f, stdX = 0.42f)
        private val C16 = TouchCalibration.SpaceReach(count = 955, meanX = 2.62f, stdX = 0.24f)
        private val R1 = TouchCalibration.SpaceReach(count = 35, meanX = 4.57f, stdX = 0.24f)

        private lateinit var suggester: TapWordSuggester

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            suggester = TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)
        }
    }
}
