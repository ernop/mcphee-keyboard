package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckerMapper
import com.fuseki.mcpheekeyboard.mcphee.SpellSpanKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class SpellCheckerMapperTest {

    private lateinit var storage: InMemoryStorage
    private lateinit var engine: McPheeEngine

    @Before
    fun setUp() {
        storage = InMemoryStorage()
        engine = createEngine(storage)
    }

    @After
    fun tearDown() {
        engine.close()
    }

    @Test
    fun mapsTyposContractionsViterbiAndEmojiWithExactUtf16Offsets() = runBlocking {
        engine.initialize()

        val text = "😀 teh im thequick"
        val analysis = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
        val spans = SpellCheckerMapper.mapSentence(text, analysis, suggestionsLimit = 5)

        val tehSpan = spans.firstOrNull { it.offset == 3 }
        assertNotNull("Expected span for 'teh' at offset 3", tehSpan)
        assertEquals(3, tehSpan!!.length)
        assertEquals(SpellSpanKind.TYPO, tehSpan.kind)
        assertTrue(tehSpan.hasRecommended)
        assertEquals("the", tehSpan.suggestions.firstOrNull())

        val imSpan = spans.firstOrNull { it.offset == 7 }
        assertNotNull("Expected span for 'im' at offset 7", imSpan)
        assertEquals(2, imSpan!!.length)
        assertEquals(SpellSpanKind.TYPO, imSpan.kind)
        assertTrue(imSpan.hasRecommended)
        assertEquals("I'm", imSpan.suggestions.firstOrNull())

        val viterbiSpan = spans.firstOrNull { it.offset == 10 }
        assertNotNull("Expected span for 'thequick' at offset 10", viterbiSpan)
        assertEquals(8, viterbiSpan!!.length)
        assertEquals(SpellSpanKind.TYPO, viterbiSpan.kind)
        assertTrue(viterbiSpan.hasRecommended)
        assertEquals("the quick", viterbiSpan.suggestions.firstOrNull())
    }

    @Test
    fun mapsRegionFixesWithoutSubSpanLeakage() = runBlocking {
        engine.initialize()

        val autoText = "a beauti ful day"
        val autoAnalysis = engine.analyze(autoText, profile = "standard", caret = null, includeFixes = true)
        val autoSpans = SpellCheckerMapper.mapSentence(autoText, autoAnalysis, suggestionsLimit = 5)
        val regionAuto = autoSpans.firstOrNull { it.kind != SpellSpanKind.VALID }
        assertNotNull("Expected region typo for 'beauti ful'", regionAuto)
        assertEquals(2, regionAuto!!.offset)
        assertEquals(10, regionAuto.length)
        assertEquals("beauti ful", autoText.substring(regionAuto.offset, regionAuto.offset + regionAuto.length))
        assertEquals(listOf("beautiful"), regionAuto.suggestions)
        assertTrue(regionAuto.hasRecommended)
        // Individual sub-tokens must NOT also be emitted as VALID spans overlapping the region.
        assertFalse(autoSpans.any { it.kind == SpellSpanKind.VALID && it.offset in 2 until 12 })

        val manualText = "a pro blem here"
        val manualAnalysis = engine.analyze(manualText, profile = "standard", caret = null, includeFixes = true)
        val manualSpans = SpellCheckerMapper.mapSentence(manualText, manualAnalysis, suggestionsLimit = 5)
        val regionManual = manualSpans.firstOrNull { it.kind != SpellSpanKind.VALID }
        assertNotNull("Expected region typo for 'pro blem'", regionManual)
        assertEquals(2, regionManual!!.offset)
        assertEquals(8, regionManual.length)
        assertEquals(SpellSpanKind.TYPO, regionManual.kind)
        assertFalse(regionManual.hasRecommended)
        assertEquals(listOf("problem"), regionManual.suggestions)
    }

    @Test
    fun mapsCultureDoublespaceAndStrictCapitalizationToGrammar() = runBlocking {
        engine.initialize()

        val stdText = "cat  dog in japanese"
        val stdAnalysis = engine.analyze(stdText, profile = "standard", caret = null, includeFixes = true)
        val stdSpans = SpellCheckerMapper.mapSentence(stdText, stdAnalysis, suggestionsLimit = 5)

        val spaceSpan = stdSpans.firstOrNull { it.offset == 3 }
        assertNotNull("Expected doublespace grammar span", spaceSpan)
        assertEquals(2, spaceSpan!!.length)
        assertEquals(SpellSpanKind.GRAMMAR, spaceSpan.kind)
        assertEquals(listOf(" "), spaceSpan.suggestions)

        val cultureSpan = stdSpans.firstOrNull { it.offset == 12 }
        assertNotNull("Expected culture grammar span", cultureSpan)
        assertEquals(8, cultureSpan!!.length)
        assertEquals(SpellSpanKind.GRAMMAR, cultureSpan.kind)
        assertEquals(listOf("Japanese"), cultureSpan.suggestions)

        val strictText = "hello world."
        val strictAnalysis = engine.analyze(strictText, profile = "strict", caret = null, includeFixes = true)
        val strictSpans = SpellCheckerMapper.mapSentence(strictText, strictAnalysis, suggestionsLimit = 5)
        val capSpan = strictSpans.firstOrNull { it.offset == 0 && it.kind == SpellSpanKind.GRAMMAR }
        assertNotNull("Expected strict sentence capitalization grammar span", capSpan)
        assertEquals(5, capSpan!!.length)
        assertEquals(listOf("Hello"), capSpan.suggestions)
    }

    @Test
    fun keepsRepetitionsAsValidAndHandlesCleanEmptyAndPunctuationOnly() = runBlocking {
        engine.initialize()

        val repeatText = "obstreperous cat and obstreperous dog"
        val repeatAnalysis = engine.analyze(repeatText, profile = "standard", caret = null, includeFixes = true)
        val repeatSpans = SpellCheckerMapper.mapSentence(repeatText, repeatAnalysis, suggestionsLimit = 5)
        assertTrue(repeatSpans.isNotEmpty())
        assertTrue("Echo/obscure repeats must stay VALID", repeatSpans.all { it.kind == SpellSpanKind.VALID })

        val cleanText = "The cat sat."
        val cleanAnalysis = engine.analyze(cleanText, profile = "standard", caret = null, includeFixes = true)
        val cleanSpans = SpellCheckerMapper.mapSentence(cleanText, cleanAnalysis, suggestionsLimit = 5)
        assertEquals(3, cleanSpans.size)
        assertTrue(cleanSpans.all { it.kind == SpellSpanKind.VALID })
        assertEquals(listOf("The", "cat", "sat"), cleanSpans.map { cleanText.substring(it.offset, it.offset + it.length) })

        val punctSpans = SpellCheckerMapper.mapSentence("...", McPheeAnalysis(), suggestionsLimit = 5)
        assertEquals(1, punctSpans.size)
        assertEquals(0, punctSpans[0].offset)
        assertEquals(3, punctSpans[0].length)
        assertEquals(SpellSpanKind.VALID, punctSpans[0].kind)

        assertTrue(SpellCheckerMapper.mapSentence("", McPheeAnalysis(), suggestionsLimit = 5).isEmpty())
    }

    @Test
    fun deduplicatesOverlappingIssuesWithTypoWinningAndEnforcesSuggestionsLimit() = runBlocking {
        engine.initialize()

        val text = "teh cat."
        val strictAnalysis = engine.analyze(text, profile = "strict", caret = null, includeFixes = true)
        val spans = SpellCheckerMapper.mapSentence(text, strictAnalysis, suggestionsLimit = 2)

        val tehSpans = spans.filter { it.offset == 0 }
        assertEquals("Overlapping issues on 'teh' must resolve to a single span", 1, tehSpans.size)
        assertEquals(SpellSpanKind.TYPO, tehSpans[0].kind)
        assertTrue(tehSpans[0].suggestions.size <= 2)

        val capped = SpellCheckerMapper.mapSentence(
            "teh",
            McPheeAnalysis(
                issues = listOf(
                    McPheeIssue(
                        id = "misspelled:0:3:teh",
                        kind = "word",
                        classification = "misspelled",
                        value = "teh",
                        start = 0,
                        end = 3,
                        bestFix = McPheeFix(0, 3, "the", automatic = true),
                        suggestions = listOf(
                            McPheeFix(0, 3, "the", automatic = true),
                            McPheeFix(0, 3, "tea"),
                            McPheeFix(0, 3, "ten"),
                            McPheeFix(0, 3, "eh"),
                        ),
                    ),
                ),
            ),
            suggestionsLimit = 2,
        )
        assertEquals(listOf("the", "tea"), capped.first().suggestions)
    }

    @Test
    fun mapsSingleWordsAndReflectsAddedCustomWords() = runBlocking {
        engine.initialize()

        val typoAnalysis = engine.analyze("teh", profile = "standard", caret = null, includeFixes = true)
        val typo = SpellCheckerMapper.mapSingleWord("teh", typoAnalysis, suggestionsLimit = 5)
        assertEquals(SpellSpanKind.TYPO, typo.kind)
        assertTrue(typo.hasRecommended)
        assertEquals("the", typo.suggestions.firstOrNull())

        val validAnalysis = engine.analyze("cat", profile = "standard", caret = null, includeFixes = true)
        val valid = SpellCheckerMapper.mapSingleWord("cat", validAnalysis, suggestionsLimit = 5)
        assertEquals(SpellSpanKind.VALID, valid.kind)

        val coined = "zxqplover"
        val beforeDict = engine.analyze(coined, profile = "standard", caret = null, includeFixes = true)
        assertEquals(SpellSpanKind.TYPO, SpellCheckerMapper.mapSingleWord(coined, beforeDict, 5).kind)

        engine.addCustomWord(coined)
        val afterDict = engine.analyze(coined, profile = "standard", caret = null, includeFixes = true)
        assertEquals(SpellSpanKind.VALID, SpellCheckerMapper.mapSingleWord(coined, afterDict, 5).kind)
    }

    private fun createEngine(store: McPheeStorage): McPheeEngine {
        val assetRoot = Path.of("src/main/assets")
        check(Files.isDirectory(assetRoot)) {
            "Expected src/main/assets under working dir ${Path.of("").toAbsolutePath()}"
        }
        val loader = object : McPheeAssetLoader {
            override fun readText(relativePath: String): String {
                val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                val target = if (relativePath == "mcphee_bridge.js") {
                    assetRoot.resolve("mcphee_bridge.js")
                } else {
                    assetRoot.resolve("mcphee").resolve(clean)
                }
                return Files.newInputStream(target).use { input ->
                    McPheeAssetLoader.readStream(input, relativePath)
                }
            }
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) {}
            override fun error(msg: String, t: Throwable?) {
                t?.printStackTrace()
            }
        }
        return McPheeEngine(loader, store, logger)
    }

    private class InMemoryStorage : McPheeStorage {
        private val map = linkedMapOf<String, String>()
        override fun getItem(key: String): String? = map[key]
        override fun setItem(key: String, value: String) {
            map[key] = value
        }
        override fun removeItem(key: String) {
            map.remove(key)
        }
    }
}
