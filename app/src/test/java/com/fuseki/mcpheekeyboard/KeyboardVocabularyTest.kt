package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.LexiconWordTier
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardVocabularyTest {
    private val publicWords = """
        Cupertino Palo alto Los Gatos SLO ADB SMS dumpsys OEM Tesla GPU grok Anthropic
        combinable autocompleter vibecoders lockin botlike calc doze slay gunk cron nav desc WIP pho
    """.trimIndent().split(Regex("""\s+"""))

    private val tap = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText,
        TestLexiconAssets.lexiconFilter, TestLexiconAssets.commonNamesText,
    )

    @Test
    fun literalWordsSurviveAndHaveCanonicalDisplayForms() {
        for (word in publicWords + listOf("Kubernetes", "GitHub", "Seattle", "Portland", "GPT",
            "HTML", "BTW", "tats", "vape", "kale", "yawn", "zest", "ssh")) {
            val lower = word.lowercase()
            assertTrue(word, tap.isKnownWord(lower))
            assertFalse(word, tap.needsBoundaryAutoCorrectCheck(lower))
            val choices = tap.suggest(lower)
            assertTrue("$word: $choices", choices.any { it.word == word && !it.autoCommit })
        }
        assertEquals("SSH", tap.suggest("SSH").first().word)
        for (ac in listOf("AI", "UI", "UX", "SF", "OS", "PC", "IP")) {
            assertTrue(ac, tap.isKnownWord(ac))
            assertFalse(ac, tap.needsBoundaryAutoCorrectCheck(ac))
            assertEquals(ac, tap.suggest(ac).first().word)
            val lowChoices = tap.suggest(ac.lowercase())
            assertTrue("$ac lowercase: $lowChoices", lowChoices.any { it.word == ac && !it.autoCommit })
        }
        assertTrue("lowercase 'os' still allows typo recovery", tap.needsBoundaryAutoCorrectCheck("os"))
        for (junk in "teh taht dont http www nbsp href gif abbr advt xxiv amongst colour".split(' ')) {
            assertFalse(junk, tap.isKnownWord(junk))
            assertTrue(junk, tap.needsBoundaryAutoCorrectCheck(junk))
        }
        assertEquals("don't", tap.suggestForBoundary("dint").first().word)
        assertTrue(tap.suggest("dint").any { it.word == "dint" && !it.autoCommit })
        assertEquals("gunk", tap.suggest("gunk").first().word)
        assertTrue(tap.suggest("gunk").any { it.word == "funk" && !it.autoCommit })
        assertEquals("good", tap.suggestForBoundary("goos").first().word)
        assertEquals("don't", tap.suggestForBoundary("dont").first().word)
        assertEquals("the", tap.suggestForBoundary("teh").first().word)
    }

    @Test
    fun shippedFrequencyLexiconHasZeroDiscardedRows() {
        val rawWords = LexiconConstants.parseWordList(TestLexiconAssets.en30kText)
        assertTrue("Expected cleaned en-30k.txt > 20k words", rawWords.size > 20_000)
        val rejected = rawWords.filter { w ->
            w.length >= 2 && '\'' !in w &&
                TestLexiconAssets.lexiconFilter.classify(w) == LexiconWordTier.REJECTED
        }
        assertTrue(
            "Shipped en-30k.txt must have zero runtime-discarded rows (got ${rejected.size}: ${rejected.take(10)})",
            rejected.isEmpty(),
        )
    }

    @Test
    fun reviewedWordsAndUnrankedFourLetterEntriesStayReachable() {
        val vocab = McPheeSpec.get().vocabulary
        for ((key, display) in vocab.displayByLower) {
            if (key in vocab.shortAcronymsByLower) {
                assertTrue(display, tap.isKnownWord(display))
            } else {
                assertTrue(key, tap.isKnownWord(key))
            }
        }
        val ranked = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toHashSet()
        TestLexiconAssets.lexiconFilter.forEachExtension(4, includeLongLower = false) { key, display ->
            if (key == display && key !in ranked && key !in LexiconConstants.WEB_TYPO_TOKENS) {
                val choices = tap.suggest(key)
                assertTrue("$key: $choices", choices.any { it.word == key && !it.autoCommit })
            }
        }
    }

    @Test
    fun c16ExactCodesKeepAlternativesWithoutReplacingOrdinaryWords() {
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16)
        tap.updateLayoutGeometry(geom)
        for (target in publicWords + listOf("GitHub", "Kubernetes", "tats")) {
            val keys = target.lowercase().map { geom.tapLetterOf(it) }.joinToString("")
            val points = keys.map { SwipePoint(geom.keyX(it - 'a'), geom.keyY(it - 'a')) }
            val options = tap.suggest(keys, tapPoints = points, maxResults = 4)
            assertTrue("$target from $keys: $options", options.any { it.word == target })
            val boundary = tap.suggestForBoundary(keys, maxResults = 4)
            assertTrue("$target from $keys: $boundary", boundary.any { it.word == target })
        }
        val collision = tap.suggestForBoundary("junk".map { geom.tapLetterOf(it) }.joinToString(""))
        assertEquals("junk", collision.first().word)
        assertTrue(collision.any { it.word == "gunk" && !it.autoCommit })
        tap.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        assertTrue(tap.suggest("anthropi").any { it.word == "Anthropic" })
    }

    @Test
    fun unrankedCasedWordsKeepDisplayAndRespectLowercaseAndNoSuggest() {
        val dict = HunspellDictionary.parse("NOSUGGEST !", """
            7
            ByteForge
            XYZ
            Lumen
            lumen
            SecretBrand/!
            hidden/!
            hiddenword
        """.trimIndent())
        val filter = LexiconFilter.fromHunspell(dict)
        assertEquals(LexiconWordTier.NO_SUGGEST, filter.classify("secretbrand"))
        assertEquals(LexiconWordTier.STANDARD, filter.classify("lumen"))
        val local = TapWordSuggester.fromParsed(
            listOf("lumen", "hidden"), SwipeBigramTable.parse(""), filter,
        )
        assertTrue(local.isKnownWord("XYZ"))
        assertTrue(local.isKnownWord("secretbrand"))
        assertTrue(local.suggest("secretbrand").isEmpty())
        assertEquals("lumen", local.suggest("lumen").first().word)
        assertTrue(local.suggest("bytefor").any { it.word == "ByteForge" })
        assertFalse(local.suggest("secretbra").any { it.word == "SecretBrand" })
        assertFalse(local.suggest("hidde").any { it.word == "hidden" })
    }
}
