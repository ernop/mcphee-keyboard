package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Executes the shared cross-platform parity fixture suite (`spec/parity-fixtures.json`)
 * against the native Kotlin [McPheeEngine]. Web McPhee executes the exact same JSON
 * fixture file in `mcphee/test/node/parity.js` so semantic rules cannot drift silently.
 */
class CrossPlatformParityTest {

    @Serializable
    private data class ExpectedIssueSpec(
        val kind: String,
        val value: String,
        val expected: String? = null,
    )

    @Serializable
    private data class LocalFixCase(
        val id: String,
        val text: String,
        val profile: String = "standard",
        val expected: String,
    )

    @Serializable
    private data class AnalysisCase(
        val id: String,
        val text: String,
        val profile: String = "standard",
        val useCoreExclusions: Boolean = false,
        val mustNotContainKinds: List<String> = emptyList(),
        val expectedIssueValues: List<ExpectedIssueSpec> = emptyList(),
        val expectedDoubleSpaceCount: Int? = null,
    )

    @Serializable
    private data class WordOriginCase(
        val word: String,
        val expectedCode: String,
        val expectedGermanic: Boolean,
    )

    @Serializable
    private data class PersonalTypoCase(
        val id: String,
        val personalTypos: Map<String, String> = emptyMap(),
        val text: String,
        val profile: String = "standard",
        val expected: String,
    )

    @Serializable
    private data class ThesaurusCase(
        val id: String,
        val word: String,
        val prevWord: String = "",
        val expectedLemma: String,
        val expectedSlot: String,
        val expectedOriginCode: String,
        val expectedDeepCode: String? = null,
        val expectInStratum: Map<String, List<String>> = emptyMap(),
    )

    @Serializable
    private data class ParityFixtures(
        val schemaVersion: Int,
        val localFixCases: List<LocalFixCase> = emptyList(),
        val dictionaryAndClassificationCases: List<AnalysisCase> = emptyList(),
        val sentenceBoundaryAndCapsCases: List<AnalysisCase> = emptyList(),
        val morphologyAndRepetitionCases: List<AnalysisCase> = emptyList(),
        val wordOriginCases: List<WordOriginCase> = emptyList(),
        val thesaurusCases: List<ThesaurusCase> = emptyList(),
        val personalTypoCases: List<PersonalTypoCase> = emptyList(),
    )

    private lateinit var engine: McPheeEngine
    private lateinit var fixtures: ParityFixtures

    @Before
    fun setUp() = runBlocking {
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
        val storage = object : McPheeStorage {
            private val map = linkedMapOf<String, String>()
            override fun getItem(key: String): String? = map[key]
            override fun setItem(key: String, value: String) {
                map[key] = value
            }
            override fun removeItem(key: String) {
                map.remove(key)
            }
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) {}
            override fun error(msg: String, t: Throwable?) {
                t?.printStackTrace()
            }
        }
        engine = McPheeEngine(loader, storage, logger)
        engine.initialize()
        val json = Json { ignoreUnknownKeys = true }
        fixtures = json.decodeFromString(loader.readText("spec/parity-fixtures.json"))
    }

    @After
    fun tearDown() {
        engine.close()
    }

    @Test
    fun localFixParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.localFixCases.isNotEmpty())
        for (tc in fixtures.localFixCases) {
            val res = engine.planLocalFix(tc.text, profile = tc.profile)
            assertEquals("parity localFix [${tc.id}]", tc.expected, res.text)
        }
    }

    @Test
    fun dictionaryAndClassificationParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.dictionaryAndClassificationCases.isNotEmpty())
        for (tc in fixtures.dictionaryAndClassificationCases) {
            val analysis = engine.analyze(tc.text, profile = tc.profile, caret = null, includeFixes = true)
            for (forbidden in tc.mustNotContainKinds) {
                assertFalse(
                    "parity dict [${tc.id}] must not contain kind=$forbidden (got ${analysis.issues.map { "${it.kind}:${it.value}" }})",
                    analysis.issues.any { it.kind == forbidden },
                )
            }
            for (want in tc.expectedIssueValues) {
                val match = analysis.issues.firstOrNull { issue ->
                    issue.kind == want.kind && issue.value == want.value &&
                        (want.expected == null || issue.bestFix?.to == want.expected)
                }
                assertNotNull(
                    "parity dict [${tc.id}] expects ${want.kind}:${want.value} -> ${want.expected} (got ${analysis.issues.map { "${it.kind}:${it.value}->${it.bestFix?.to}" }})",
                    match,
                )
            }
        }
    }

    @Test
    fun sentenceBoundaryAndCapsParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.sentenceBoundaryAndCapsCases.isNotEmpty())
        for (tc in fixtures.sentenceBoundaryAndCapsCases) {
            val analysis = engine.analyze(tc.text, profile = tc.profile, caret = null, includeFixes = true)
            for (forbidden in tc.mustNotContainKinds) {
                assertFalse(
                    "parity sentence [${tc.id}] must not contain kind=$forbidden (got ${analysis.issues.map { "${it.kind}:${it.value}" }})",
                    analysis.issues.any { it.kind == forbidden },
                )
            }
            for (want in tc.expectedIssueValues) {
                assertTrue(
                    "parity sentence [${tc.id}] expects ${want.kind}:${want.value} (got ${analysis.issues.map { "${it.kind}:${it.value}" }})",
                    analysis.issues.any { it.kind == want.kind && it.value == want.value },
                )
            }
            if (tc.expectedDoubleSpaceCount != null) {
                val ds = analysis.issues.count { it.kind == "doublespace" }
                assertEquals("parity sentence [${tc.id}] doublespace count", tc.expectedDoubleSpaceCount, ds)
            }
        }
    }

    @Test
    fun morphologyAndRepetitionParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.morphologyAndRepetitionCases.isNotEmpty())
        for (tc in fixtures.morphologyAndRepetitionCases) {
            val analysis = engine.analyze(tc.text, profile = tc.profile, caret = null, includeFixes = true)
            for (forbidden in tc.mustNotContainKinds) {
                assertFalse(
                    "parity morph [${tc.id}] must not contain kind=$forbidden (got ${analysis.issues.map { "${it.kind}:${it.value}" }})",
                    analysis.issues.any { it.kind == forbidden },
                )
            }
            for (want in tc.expectedIssueValues) {
                assertTrue(
                    "parity morph [${tc.id}] expects ${want.kind}:${want.value} (got ${analysis.issues.map { "${it.kind}:${it.value}" }})",
                    analysis.issues.any { it.kind == want.kind && it.value == want.value },
                )
            }
        }
    }

    @Test
    fun wordOriginParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.wordOriginCases.isNotEmpty())
        for (tc in fixtures.wordOriginCases) {
            val info = engine.wordOrigin(tc.word)
            assertNotNull("parity origin [${tc.word}] returned null", info)
            assertEquals("parity origin [${tc.word}] code", tc.expectedCode, info!!.code)
            assertEquals("parity origin [${tc.word}] germanic", tc.expectedGermanic, info.germanic)
        }
    }

    @Test
    fun personalTypoParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.personalTypoCases.isNotEmpty())
        for (tc in fixtures.personalTypoCases) {
            for ((wrong, right) in tc.personalTypos) {
                engine.setPersonalTypo(wrong, right)
            }
            val res = engine.planLocalFix(tc.text, profile = tc.profile)
            for (wrong in tc.personalTypos.keys) {
                engine.removePersonalTypo(wrong)
            }
            assertEquals("parity personalTypo [${tc.id}]", tc.expected, res.text)
        }
    }

    @Test
    fun thesaurusParityMatchesWebSpec() = runBlocking {
        assertTrue(fixtures.thesaurusCases.isNotEmpty())
        for (tc in fixtures.thesaurusCases) {
            val res = engine.lookupSynonyms(tc.word, tc.prevWord)
            assertNotNull("parity thesaurus [${tc.id}] returned null", res)
            assertEquals("parity thesaurus [${tc.id}] lemma", tc.expectedLemma, res!!.lemma)
            assertEquals("parity thesaurus [${tc.id}] slot", tc.expectedSlot, res.slot)
            assertEquals("parity thesaurus [${tc.id}] origin", tc.expectedOriginCode, res.origin?.code)
            if (tc.expectedDeepCode != null) {
                assertEquals("parity thesaurus [${tc.id}] deepCode", tc.expectedDeepCode, res.origin?.deepCode)
            }
            val byStratum = HashMap<String, MutableSet<String>>()
            for (s in res.senses) {
                for (g in s.groups) {
                    val set = byStratum.getOrPut(g.id) { linkedSetOf() }
                    for (it in g.items) set.add(it.text)
                }
            }
            for ((stratum, wantedList) in tc.expectInStratum) {
                val got = byStratum[stratum].orEmpty()
                for (wanted in wantedList) {
                    assertTrue(
                        "parity thesaurus [${tc.id}] stratum=$stratum expects '$wanted' (got ${got.take(12)})",
                        got.contains(wanted),
                    )
                }
            }
        }
    }
}
