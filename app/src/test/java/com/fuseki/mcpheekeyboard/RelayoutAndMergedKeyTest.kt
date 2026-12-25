package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayoutAndMergedKeyTest {

    @Test
    fun mergedKeysDisambiguateExactWordsAndPrefixesAtZeroEditCost() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
        )
        val r2Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_03_JK)
        assertTrue(r2Geom.hasMergedKeys)
        assertEquals('w', r2Geom.partnerOf('q'))
        assertEquals('q', r2Geom.partnerOf('w'))
        assertEquals('x', r2Geom.partnerOf('z'))
        assertEquals('z', r2Geom.partnerOf('x'))
        assertEquals('k', r2Geom.partnerOf('j'))
        assertEquals('j', r2Geom.partnerOf('k'))
        assertEquals(0f, r2Geom.distance('q', 'w'), 1e-5f)
        assertEquals(0f, r2Geom.distance('z', 'x'), 1e-5f)
        assertEquals(0f, r2Geom.distance('j', 'k'), 1e-5f)

        suggester.updateLayoutGeometry(r2Geom)

        // Merged [q·w] emits 'w': "wuick" -> "quick", "wuite" -> "quite", "wuestion" -> "question"
        val quickSugs = suggester.suggest("wuick")
        assertTrue("Expected 'quick' at rank 0, got $quickSugs", quickSugs.firstOrNull()?.word == "quick")
        assertTrue("Expected 'quick' to auto-commit on Space", quickSugs.first().autoCommit)

        val quiteSugs = suggester.suggest("wuite")
        assertEquals("quite", quiteSugs.firstOrNull()?.word)
        assertTrue(quiteSugs.first().autoCommit)

        // Merged [z·x] emits 'x': "xero" -> "zero", "xone" -> "zone", while "exit" stays exact!
        val zeroSugs = suggester.suggest("xero")
        assertEquals("zero", zeroSugs.firstOrNull()?.word)
        assertTrue(zeroSugs.first().autoCommit)

        val exitSugs = suggester.suggest("exit")
        assertFalse("Valid word 'exit' must not auto-replace", exitSugs.firstOrNull()?.autoCommit == true)

        // Merged [j·k] emits 'k': "kump" -> "jump", "kust" -> "just"
        val justSugs = suggester.suggest("kust")
        assertEquals("just", justSugs.firstOrNull()?.word)
        assertTrue(justSugs.first().autoCommit)

        // Prefix completion across merged key: typing "[z·x]er" ("xer") immediately suggests "zero"
        val zeroPrefix = suggester.suggest("xer")
        assertTrue("Expected 'zero' in merged prefix suggestions for 'xer', got $zeroPrefix", zeroPrefix.any { it.word == "zero" })

        val quickPrefix = suggester.suggest("wui")
        assertTrue("Expected 'quick' or 'quite' in merged prefix suggestions for 'wui', got $quickPrefix", quickPrefix.any { it.word == "quick" || it.word == "quite" })

        // ERGO_PERSONAL merges [q·z] (primary 'z'): "zuick" -> "quick", "zuestion" -> "question", while "zero" stays exact!
        val r5Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.ERGO_PERSONAL)
        assertEquals('q', r5Geom.partnerOf('z'))
        assertEquals('z', r5Geom.partnerOf('q'))
        suggester.updateLayoutGeometry(r5Geom)
        val r5Quick = suggester.suggest("zuick")
        assertEquals("quick", r5Quick.firstOrNull()?.word)
        assertTrue(r5Quick.first().autoCommit)
        val r5Zero = suggester.suggest("zero")
        assertFalse("Valid word 'zero' must not auto-replace", r5Zero.firstOrNull()?.autoCommit == true)
    }

    @Test
    fun splitErgoGeometryUsesItsOwnNeighborsForSpatialCorrection() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
        )
        val splitGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.ERGO_PERSONAL)
        val qwertyGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_NAV)
        suggester.updateLayoutGeometry(splitGeom)

        // On ES, 'e' and 'i' are horizontal neighbors (dist = 1.0), unlike QWERTY where they are far apart.
        assertTrue("On ES, 'i' and 'e' must be adjacent", splitGeom.distance('i', 'e') <= 1.15f)
        assertTrue("On QWERTY, 'i' and 'e' must be far apart", qwertyGeom.distance('i', 'e') >= 4.5f)

        fun splitPt(ch: Char) = SwipePoint(splitGeom.keyX(ch - 'a'), splitGeom.keyY(ch - 'a'))
        val nearEPt = SwipePoint(
            (splitGeom.keyX('i' - 'a') + splitGeom.keyX('e' - 'a')) * 0.5f,
            splitGeom.keyY('e' - 'a'),
        )
        // Short 3-letter slip "thi" ranks "the" #1 on ES:
        val thiSugs = suggester.suggest("thi", presses = pressesAt("thi", listOf(splitPt('t'), splitPt('h'), nearEPt)))
        assertEquals("ES spatial slip 'thi' -> 'the'", "the", thiSugs.firstOrNull()?.word)

        // Longer neighbor slip "thire" -> "there" auto-commits at Space boundary:
        val thirePts = listOf(splitPt('t'), splitPt('h'), nearEPt, splitPt('r'), splitPt('e'))
        val thireSugs = suggester.suggestForBoundary("thire", presses = pressesAt("thire", thirePts))
        assertEquals("ES spatial slip 'thire' -> 'there'", "there", thireSugs.firstOrNull()?.word)
        assertTrue("Expected 'thire' -> 'there' to auto-commit on ES", thireSugs.first().autoCommit)
    }

    @Test
    fun progressiveCombinableSeriesDisambiguatesAllPairsAndKWaySuperkeys() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
        )
        suggester.updateUserLists(customWords = listOf("zram", "jing", "shaq"), ignoredWords = emptyList())

        // C6 (7-col 6 pairs: a·q, w·e, i·j, o·k, y·u, z·x)
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_06))
        assertEquals("my", suggester.suggestForBoundary("mu").firstOrNull()?.word)
        assertEquals("we", suggester.suggestForBoundary("ee").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("ee").first().autoCommit)
        assertEquals("work", suggester.suggestForBoundary("eoro").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("eoro").first().autoCommit)
        assertEquals("question", suggester.suggestForBoundary("auestion").firstOrNull()?.word)
        assertEquals("knowledge", suggester.suggestForBoundary("onoeledge").firstOrNull()?.word)

        // C8N (18-key Super-QWERTY with 3-way y·u·h + q·z·x, w·e, g·v, i·j, o·k)
        val c8nGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_08_NAV)
        assertEquals("yuh", c8nGeom.mergedGroupOf('u'))
        suggester.updateLayoutGeometry(c8nGeom)
        assertEquals("very", suggester.suggestForBoundary("gerh").firstOrNull()?.word)
        assertTrue(suggester.suggestForBoundary("gerh").first().autoCommit)
        val everythingSugs = suggester.suggestForBoundary("egerhthing")
        assertEquals("everything", everythingSugs.firstOrNull()?.word)
        assertTrue("Expected 7-merge 'everything' to auto-commit on C8N", everythingSugs.first().autoCommit)
        assertFalse("Valid word 'good' must stay exact on C8N", suggester.suggestForBoundary("good").firstOrNull()?.autoCommit == true)

        // All deeper merged/compact/ultra boards
        val deeperDesigns = listOf(
            PrefsStore.QwertyDesign.MERGE_10,
            PrefsStore.QwertyDesign.MERGE_13,
            PrefsStore.QwertyDesign.COMPACT_16,
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            PrefsStore.QwertyDesign.COMPACT_14_VOWEL,
            PrefsStore.QwertyDesign.COMPACT_16_LOCAL,
            PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            PrefsStore.QwertyDesign.COMPACT_14_LOCAL,
            PrefsStore.QwertyDesign.COMPACT_16_RAISED,
            PrefsStore.QwertyDesign.COMPACT_15_VOWEL,
            PrefsStore.QwertyDesign.ULTRA_17,
            PrefsStore.QwertyDesign.ULTRA_18,
        )
        for (design in deeperDesigns) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            suggester.updateLayoutGeometry(geom)
            val rows = KeyboardLayout.QWERTY.getRows(false, design)
            val charToPrimary = HashMap<Char, Char>(26)
            for (k in rows.flatten()) {
                val p = k.primaryLetter ?: continue
                for (ch in k.representedLetters()) {
                    charToPrimary[ch] = p
                }
            }
            fun tapFor(word: String): String = word.map { charToPrimary.getValue(it) }.joinToString("")
            for (target in listOf("everything", "question", "keyboard", "people", "because", "different", "important")) {
                val tapped = tapFor(target)
                val sugs = suggester.suggestForBoundary(tapped)
                assertEquals("$design failed to decode '$target' from '$tapped' (got ${sugs.take(3).map { it.word }})", target, sugs.firstOrNull()?.word)
                assertTrue("$design should auto-commit '$target' from '$tapped'", sugs.first().autoCommit || tapped == target)
            }
            assertEquals('a', charToPrimary['a'])
            assertEquals('i', charToPrimary['i'])
        }
    }

    @Test
    fun ofTwoEquallyLikelyWordsOneIsWrittenAndTheOtherOffered() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
        )
        suggester.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_06))
        // Two saved words that the dictionary lacks, so that neither has a frequency of its own, on the same C6 keys.
        suggester.updateUserLists(customWords = listOf("kwewek", "keweek"), ignoredWords = emptyList())
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_06)
        val keys = "kwewek".map(geom::tapLetterOf).joinToString("")
        assertEquals(keys, "keweek".map(geom::tapLetterOf).joinToString(""))
        val sugs = suggester.suggestForBoundary(keys)
        assertEquals(setOf("kwewek", "keweek"), sugs.take(2).map { it.word }.toSet())
        assertTrue(sugs.first().autoCommit)
    }
}
