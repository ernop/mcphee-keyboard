package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckExecutor
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckSentenceOutcome
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckWordOutcome
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckerMapper
import com.fuseki.mcpheekeyboard.mcphee.SpellSpanKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.coroutineContext
import kotlin.system.measureTimeMillis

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

    @Test
    fun mapsLargeSentencesNonQuadraticallyAndPreservesDisjointSpans() {
        val wordCount = 1200
        val sb = StringBuilder(wordCount * 6)
        val issues = ArrayList<McPheeIssue>(wordCount)
        for (i in 0 until wordCount) {
            val start = sb.length
            val token = if (i % 2 == 0) "teh" else "cat"
            sb.append(token)
            val end = sb.length
            if (i % 2 == 0) {
                issues.add(
                    McPheeIssue(
                        id = "typo:$start:$end",
                        kind = "word",
                        classification = "misspelled",
                        value = token,
                        start = start,
                        end = end,
                        bestFix = McPheeFix(start, end, "the", automatic = true),
                        suggestions = listOf(McPheeFix(start, end, "the", automatic = true)),
                    ),
                )
                // Overlapping lower-priority grammar issue on same token must lose to TYPO.
                issues.add(
                    McPheeIssue(
                        id = "cap:$start:$end",
                        kind = "capitalization",
                        classification = "capitalization",
                        value = token,
                        start = start,
                        end = end,
                        bestFix = McPheeFix(start, end, "Teh", automatic = true),
                        suggestions = listOf(McPheeFix(start, end, "Teh", automatic = true)),
                    ),
                )
            }
            if (i + 1 < wordCount) sb.append(' ')
        }
        val text = sb.toString()
        lateinit var spans: List<com.fuseki.mcpheekeyboard.mcphee.MappedSpellSpan>
        val elapsedMs = measureTimeMillis {
            spans = SpellCheckerMapper.mapSentence(text, McPheeAnalysis(issues = issues), suggestionsLimit = 5)
        }
        assertEquals(wordCount, spans.size)
        assertEquals(wordCount / 2, spans.count { it.kind == SpellSpanKind.TYPO })
        assertEquals(wordCount / 2, spans.count { it.kind == SpellSpanKind.VALID })
        for (i in 1 until spans.size) {
            assertTrue("Spans must stay sorted and non-overlapping", spans[i - 1].offset + spans[i - 1].length <= spans[i].offset)
        }
        assertTrue("Expected fast non-quadratic mapping, took ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun enforcesBatchBoundsLengthCapsSharedBudgetAndCooperativeTimeouts() = runBlocking {
        engine.initialize()

        // 1. Batch cap, char length cap, and real analysis in one batch.
        val longText = "a".repeat(50)
        val batchOutcomes = SpellCheckExecutor.checkSentenceBatch(
            texts = listOf("teh cat", longText, "", "the dog", "extra item"),
            suggestionsLimit = 3,
            maxBatchSize = 4,
            maxSentenceChars = 32,
            perSentenceTimeoutMs = 500L,
            batchBudgetMs = 2_000L,
        ) { s -> engine.analyze(s, profile = "standard", caret = null, includeFixes = true, includeCaps = false) }

        assertTrue(batchOutcomes[0] is SpellCheckSentenceOutcome.Mapped)
        assertEquals(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_TEXT_TOO_LONG"), batchOutcomes[1])
        assertEquals(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_EMPTY_INPUT"), batchOutcomes[2])
        assertTrue(batchOutcomes[3] is SpellCheckSentenceOutcome.Mapped)
        assertEquals(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_BATCH_CAPPED"), batchOutcomes[4])

        // 2. Shared batch deadline stops analyzing once exhausted.
        var fakeNow = 1000L
        val budgetOutcomes = SpellCheckExecutor.checkSentenceBatch(
            texts = listOf("teh", "cat"),
            suggestionsLimit = 3,
            perSentenceTimeoutMs = 500L,
            batchBudgetMs = 100L,
            clockMs = { fakeNow },
        ) { s ->
            fakeNow += 150L
            engine.analyze(s, profile = "standard", caret = null, includeFixes = true, includeCaps = false)
        }
        assertTrue(budgetOutcomes[0] is SpellCheckSentenceOutcome.Mapped)
        assertEquals(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_BATCH_BUDGET_EXCEEDED"), budgetOutcomes[1])

        // 3. Cooperative timeout aborts slow work and reports explicit timeout (never Mapped VALID).
        var sawCancellation = false
        val timeoutOutcomes = SpellCheckExecutor.checkSentenceBatch(
            texts = listOf("teh"),
            suggestionsLimit = 3,
            perSentenceTimeoutMs = 40L,
            batchBudgetMs = 500L,
        ) {
            try {
                repeat(1_000) {
                    coroutineContext.ensureActive()
                    delay(10L)
                }
                McPheeAnalysis()
            } catch (ce: CancellationException) {
                sawCancellation = true
                throw ce
            }
        }
        assertTrue("Timeout must cooperatively cancel active work", sawCancellation)
        assertEquals(
            SpellCheckSentenceOutcome.Failed("SPELLCHECK_TIMEOUT", "TimeoutCancellationException"),
            timeoutOutcomes.single(),
        )

        // 4. Engine errors surface as Failed (never masked as VALID / IN_THE_DICTIONARY).
        val errorOutcomes = SpellCheckExecutor.checkSentenceBatch(
            texts = listOf("teh"),
            suggestionsLimit = 3,
        ) { throw IllegalStateException("boom") }
        assertEquals(
            SpellCheckSentenceOutcome.Failed("SPELLCHECK_ANALYZE_FAILED", "IllegalStateException"),
            errorOutcomes.single(),
        )

        // 5. Single-word length cap and timeout.
        val tooLongWord = SpellCheckExecutor.checkSingleWord(
            word = "x".repeat(80),
            suggestionsLimit = 3,
            maxWordChars = 64,
        ) { McPheeAnalysis() }
        assertEquals(SpellCheckWordOutcome.Skipped("SPELLCHECK_WORD_TOO_LONG"), tooLongWord)

        val timedOutWord = SpellCheckExecutor.checkSingleWord(
            word = "teh",
            suggestionsLimit = 3,
            timeoutMs = 30L,
        ) {
            delay(500L)
            McPheeAnalysis()
        }
        assertEquals(
            SpellCheckWordOutcome.Failed("SPELLCHECK_WORD_TIMEOUT", "TimeoutCancellationException"),
            timedOutWord,
        )
    }

    @Test
    fun runsEngineAnalysisOffCallerThreadAndHonorsCooperativeCancellation() = runBlocking {
        engine.initialize()
        val callerThread = Thread.currentThread().name
        val analysis = engine.analyze("teh cat sat", profile = "standard", caret = null, includeFixes = true)
        assertTrue(analysis.issues.any { it.value == "teh" })

        // Verify mapper checkCancelled hook aborts cleanly when cancelled.
        var cancelled = false
        val bigText = (0 until 200).joinToString(" ") { "word$it" }
        try {
            SpellCheckerMapper.mapSentence(bigText, McPheeAnalysis(), suggestionsLimit = 3) {
                throw CancellationException("stop")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Expected SpellCheckerMapper to propagate cancellation", cancelled)

        // Verify McPheeEngine honors pre-cancelled coroutine context immediately and does not hang on mid-flight cancel.
        var preCancelled = false
        val cancelledJob = Job().apply { cancel() }
        try {
            withContext(cancelledJob) {
                engine.analyze("teh cat sat", profile = "standard", caret = null, includeFixes = true)
            }
        } catch (_: CancellationException) {
            preCancelled = true
        }
        assertTrue("Expected McPheeEngine.analyze to honor cancelled context", preCancelled)

        var engineCanceled = false
        val hugeMisspelled = (0 until 400).joinToString(" ") { "zxqtypo$it" }
        val job = launch(Dispatchers.Default) {
            try {
                engine.analyze(hugeMisspelled, profile = "standard", caret = null, includeFixes = true)
            } catch (ce: CancellationException) {
                engineCanceled = true
                throw ce
            }
        }
        delay(5L)
        job.cancel()
        job.join()
        assertTrue("Caller thread remained unblocked ($callerThread); canceled=$engineCanceled", job.isCompleted)
    }

    @Test
    fun mapsGrammarAndPunctuationIssuesInsteadOfSilentlyDroppingThem() {
        val text = "He should of gone home"
        val grammarFix = McPheeFix(start = 3, end = 12, to = "should have", automatic = true)
        val punctFix = McPheeFix(start = 18, end = 22, to = "home.", automatic = false)
        val analysis = McPheeAnalysis(
            issues = listOf(
                McPheeIssue(
                    id = "grammar:3:12:should of",
                    kind = "grammar",
                    classification = "grammar",
                    value = "should of",
                    norm = "should of",
                    start = 3,
                    end = 12,
                    bestFix = grammarFix,
                    suggestions = listOf(grammarFix),
                ),
                McPheeIssue(
                    id = "punctuation:18:22:home",
                    kind = "punctuation",
                    classification = "punctuation",
                    value = "home",
                    norm = "home",
                    start = 18,
                    end = 22,
                    bestFix = punctFix,
                    suggestions = listOf(punctFix),
                ),
            ),
        )
        val spans = SpellCheckerMapper.mapSentence(text, analysis, suggestionsLimit = 5)
        val flagged = spans.filter { it.kind != SpellSpanKind.VALID }
        assertEquals(2, flagged.size)
        assertEquals(3, flagged[0].offset)
        assertEquals(9, flagged[0].length)
        assertEquals(SpellSpanKind.GRAMMAR, flagged[0].kind)
        assertEquals(listOf("should have"), flagged[0].suggestions)
        assertEquals(18, flagged[1].offset)
        assertEquals(4, flagged[1].length)
        assertEquals(SpellSpanKind.GRAMMAR, flagged[1].kind)
        assertEquals(listOf("home."), flagged[1].suggestions)
    }

    private fun createEngine(store: McPheeStorage): McPheeEngine {
        val assetRoot = Path.of("src/main/assets")
        check(Files.isDirectory(assetRoot)) {
            "Expected src/main/assets under working dir ${Path.of("").toAbsolutePath()}"
        }
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray {
                val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                return Files.readAllBytes(assetRoot.resolve("mcphee").resolve(clean))
            }

            override fun readText(relativePath: String): String =
                String(readBytes(relativePath), Charsets.UTF_8)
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
