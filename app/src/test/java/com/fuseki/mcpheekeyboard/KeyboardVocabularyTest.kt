package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class KeyboardVocabularyTest {
    private val publicWords = """
        Cupertino Palo alto Los Gatos SLO ADB SMS dumpsys OEM Tesla GPU grok Anthropic
        combinable autocompleter vibecoders lockin botlike calc doze slay gunk cron nav desc WIP pho
    """.trimIndent().split(Regex("""\s+"""))

    private val tap = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText,
        TestLexiconAssets.lexiconFilter,
        TestLexiconAssets.meantWordRule, TestLexiconAssets.commonNamesText,
    )

    @Test
    fun literalWordsSurviveAndHaveCanonicalDisplayForms() {
        for (word in publicWords + listOf("Kubernetes", "GitHub", "Seattle", "Portland", "GPT",
            "HTML", "BTW", "tats", "vape", "kale", "yawn", "zest", "ssh")) {
            val lower = word.lowercase()
            assertTrue(word, tap.isKnownWord(lower))
            assertEquals(lower, tap.written(lower))
            val choices = tap.suggest(lower)
            assertTrue("$word: $choices", choices.any { it.word == word && !it.autoCommit })
        }
        assertEquals("SSH", tap.suggest("SSH").first().word)
        for (ac in listOf("AI", "UI", "UX", "SF", "OS", "PC", "IP")) {
            assertTrue(ac, tap.isKnownWord(ac))
            assertEquals(ac, tap.written(ac))
            assertEquals(ac, tap.suggest(ac).first().word)
            val lowChoices = tap.suggest(ac.lowercase())
            assertTrue("$ac lowercase: $lowChoices", lowChoices.any { it.word == ac && !it.autoCommit })
        }
        assertFalse("lowercase 'os' may be a typo", tap.isKnownWord("os"))
        for (junk in "teh taht dont http www nbsp href gif abbr advt xxiv amongst colour".split(' ')) {
            assertFalse(junk, tap.isKnownWord(junk))
        }
        assertEquals("don't", tap.suggestForBoundary("dint").first().word)
        assertTrue(tap.suggest("dint").any { it.word == "dint" && !it.autoCommit })
        assertEquals("gunk", tap.suggest("gunk").first().word)
        assertTrue(tap.suggest("gunk").any { it.word == "funk" && !it.autoCommit })
        assertEquals("good", tap.suggestForBoundary("goos").first().word)
        assertEquals("don't", tap.suggestForBoundary("dont").first().word)
        assertEquals("the", tap.suggestForBoundary("teh").first().word)
    }

    private fun classifyWords(filter: LexiconFilter, words: List<String>): List<String> {
        val raw = McpheeNativeBridge.typingUtil(
            "lexiconClassify",
            buildJsonObject {
                put("hunspellHandle", JsonPrimitive(filter.hunspellHandle))
                put("words", JsonArray(words.map(::JsonPrimitive)))
            },
        ) ?: error("lexiconClassify returned null")
        return McpheeNativeBridge.json.decodeFromJsonElement(raw)
    }

    @Test
    fun shippedFrequencyLexiconHasZeroDiscardedRows() {
        val rawWords = LexiconConstants.parseWordList(TestLexiconAssets.en30kText)
        assertTrue("Expected cleaned en-30k.txt > 20k words", rawWords.size > 20_000)
        val candidates = rawWords.filter { w -> w.length >= 2 && '\'' !in w }
        val tiers = classifyWords(TestLexiconAssets.lexiconFilter, candidates)
        val rejected = candidates.filterIndexed { i, _ -> tiers[i] == "REJECTED" }
        assertTrue(
            "Shipped en-30k.txt must have zero runtime-discarded rows (got ${rejected.size}: ${rejected.take(10)})",
            rejected.isEmpty(),
        )
    }

    @Test
    fun reviewedWordsAndUnrankedFourLetterEntriesStayReachable() {
        val vocab = McPheeSpec.vocab
        for ((key, display) in vocab.displayByLower) {
            if (key in vocab.shortAcronymsByLower) {
                assertTrue(display, tap.isKnownWord(display))
            } else {
                assertTrue(key, tap.isKnownWord(key))
            }
        }
        val ranked = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toHashSet()
        val extRaw = McpheeNativeBridge.typingUtil(
            "lexiconExtensions",
            buildJsonObject {
                put("hunspellHandle", JsonPrimitive(TestLexiconAssets.lexiconFilter.hunspellHandle))
                put("maxLen", JsonPrimitive(4))
                put("includeLongLower", JsonPrimitive(false))
            },
        ) ?: error("lexiconExtensions returned null")
        val extensions = McpheeNativeBridge.json.decodeFromJsonElement<List<List<String>>>(extRaw)
        for ((key, display) in extensions) {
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
            val options = tap.suggest(keys, presses = pressesAt(keys, points), maxResults = 4)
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

    /** What the other tests give the suggester has to reach it in the app too, whose start needs Android. */
    @Test
    fun theAppGivesTheSuggesterItsRuleAndItsOwnLists() {
        val start = Files.readString(Path.of("src/main/java/com/fuseki/mcpheekeyboard/swipe/SwipeEngineHolder.kt"))
        for (step in listOf(
            "val ruleText = ownAsset(MeantWordRule.ASSET)",
            "val webListText = ownAsset(LexiconConstants.WEB_LIST)",
            "val oneLetterWordsText = ownAsset(OneLetterWords.ASSET)",
            "TapWordSuggester.fromShared(shared, ruleText, webListText, oneLetterWordsText)",
        )) assertTrue(step, step in start)
    }

    @Test
    fun unrankedCasedWordsKeepDisplayAndRespectLowercaseAndNoSuggest() {
        val dict = HunspellDictionary.parseBytes(
            id = "test",
            affBytes = "SET UTF-8\nNOSUGGEST !\n".toByteArray(Charsets.UTF_8),
            dicBytes = """
                7
                ByteForge
                XYZ
                Lumen
                lumen
                SecretBrand/!
                hidden/!
                hiddenword
            """.trimIndent().toByteArray(Charsets.UTF_8),
        )
        val filter = LexiconFilter.fromHunspell(dict)
        assertEquals(listOf("NO_SUGGEST", "STANDARD"), classifyWords(filter, listOf("secretbrand", "lumen")))
        val local = TapWordSuggester.fromAssets(
            en30kText = "lumen\nhidden",
            bigramsText = "",
            lexiconFilter = filter,
            rule = TestLexiconAssets.meantWordRule,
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
