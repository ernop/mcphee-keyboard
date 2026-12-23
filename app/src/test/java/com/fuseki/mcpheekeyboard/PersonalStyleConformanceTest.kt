package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.ConsistencyRule
import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalCustomWordRule
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.knowledge.PersonalStyleBundle
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Executes upstream `spec/style-conformance-tests.json` verbatim against Android's
 * [PersonalFormIndex] and native [McPheeEngine] (with live Rust Harper JNI protection),
 * and tests [TapWordSuggester], [SwipeDecoder], and [InMemoryPersonalKnowledge] integration.
 */
class PersonalStyleConformanceTest {

    @Serializable
    private data class SpanSpec(val start: Int, val end: Int, val text: String)

    @Serializable
    private data class IssueSpec(
        val kind: String,
        val value: String,
        val expected: String,
        val automatic: Boolean = false,
    )

    @Serializable
    private data class ValidationCase(
        val id: String,
        val bundle: PersonalStyleBundle,
        val expectValid: Boolean,
        val expectedErrorCode: String? = null,
    )

    @Serializable
    private data class ProtectedFormCase(
        val id: String,
        val bundle: PersonalStyleBundle,
        val text: String,
        val profile: String = "standard",
        val useCoreExclusions: Boolean = false,
        val expectedProtectedSpans: List<SpanSpec> = emptyList(),
        val mustNotContainKinds: List<String> = emptyList(),
    )

    @Serializable
    private data class PreferredFormCase(
        val id: String,
        val bundle: PersonalStyleBundle,
        val text: String,
        val profile: String = "standard",
        val expectedIssues: List<IssueSpec> = emptyList(),
        val expectedLocalFix: String? = null,
    )

    @Serializable
    private data class ConsistencyCase(
        val id: String,
        val bundle: PersonalStyleBundle,
        val text: String,
        val profile: String = "standard",
        val expectedIssues: List<IssueSpec> = emptyList(),
    )

    @Serializable
    private data class StyleConformanceFixture(
        val schemaVersion: Int,
        val validationCases: List<ValidationCase> = emptyList(),
        val protectedFormCases: List<ProtectedFormCase> = emptyList(),
        val preferredFormCases: List<PreferredFormCase> = emptyList(),
        val consistencyCases: List<ConsistencyCase> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val assetsRoot: Path = Path.of("src/main/assets/mcphee")

    private fun newEngine(): McPheeEngine {
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray = Files.readAllBytes(assetsRoot.resolve(relativePath))
            override fun readText(relativePath: String): String = String(readBytes(relativePath), Charsets.UTF_8)
        }
        val memStore = HashMap<String, String>()
        val storage = object : McPheeStorage {
            override fun getItem(key: String): String? = memStore[key]
            override fun setItem(key: String, value: String) {
                memStore[key] = value
            }
            override fun removeItem(key: String) {
                memStore.remove(key)
            }
        }
        val logger = object : McPheeLogger {
            override fun info(message: String) {}
            override fun error(message: String, error: Throwable?) {}
        }
        return McPheeEngine(loader, storage, logger).also { engine ->
            runBlocking { engine.initialize(defaultProfile = "standard") }
        }
    }

    private fun coreExcludedRanges(text: String): List<Pair<Int, Int>> =
        McPheeSpec.get().coreExclusionRegex.findAll(text).map { it.range.first to (it.range.last + 1) }.toList()

    @Test
    fun executesSharedUpstreamStyleConformanceSuiteVerbatim() {
        val fixtureText = Files.readString(assetsRoot.resolve("spec/style-conformance-tests.json"))
        val fixture = json.decodeFromString<StyleConformanceFixture>(fixtureText)
        val engine = newEngine()

        // 1. Save-time conflict & cycle validation
        for (tc in fixture.validationCases) {
            val res = PersonalFormIndex.validate(tc.bundle)
            assertEquals("validation [${tc.id}] valid mismatch (errors=${res.errors})", tc.expectValid, res.valid)
            if (!tc.expectValid && tc.expectedErrorCode != null) {
                assertTrue(
                    "validation [${tc.id}] expected code=${tc.expectedErrorCode}, got ${res.errors}",
                    res.errors.any { it.code == tc.expectedErrorCode },
                )
            }
        }

        // 2. Protected punctuated forms (including live Harper JNI suppression)
        for (tc in fixture.protectedFormCases) {
            val idx = PersonalFormIndex.fromBundle(tc.bundle)
            val excluded = if (tc.useCoreExclusions) coreExcludedRanges(tc.text) else emptyList()
            val spans = idx.findProtectedSpans(tc.text, excluded).map { SpanSpec(it.start, it.end, it.text) }
            assertEquals("protected spans [${tc.id}]", tc.expectedProtectedSpans, spans)

            engine.setPersonalFormIndex(idx)
            val analysis = runBlocking { engine.analyze(tc.text, profile = tc.profile) }
            for (forbidden in tc.mustNotContainKinds) {
                assertFalse(
                    "protected [${tc.id}] must not emit $forbidden, got ${analysis.issues}",
                    analysis.issues.any { it.kind == forbidden || it.classification == forbidden },
                )
            }
            // Verify Harper JNI grammar does not flag inside any protected personal form span.
            for (ps in spans) {
                assertFalse(
                    "protected [${tc.id}] Harper grammar must not overlap protected span $ps, got ${analysis.issues}",
                    analysis.issues.any { it.kind == "grammar" && it.start < ps.end && it.end > ps.start },
                )
            }
        }

        // 3. Profile-scoped preferred form rules & localFix
        for (tc in fixture.preferredFormCases) {
            val idx = PersonalFormIndex.fromBundle(tc.bundle)
            engine.setPersonalFormIndex(idx)
            val analysis = runBlocking { engine.analyze(tc.text, profile = tc.profile) }
            val got = analysis.issues
                .filter { it.kind == PersonalFormIndex.KIND_STYLE_PREFERENCE }
                .map {
                    IssueSpec(
                        kind = it.kind,
                        value = it.value,
                        expected = it.bestFix?.to.orEmpty(),
                        automatic = it.bestFix?.automatic == true,
                    )
                }
            assertEquals("preferred issues [${tc.id}]", tc.expectedIssues, got)

            if (tc.expectedLocalFix != null) {
                val fixed = runBlocking { engine.planLocalFix(tc.text, profile = tc.profile) }
                assertEquals("preferred localFix [${tc.id}]", tc.expectedLocalFix, fixed.text)
            }
        }

        // 4. Document-level consistency checks
        for (tc in fixture.consistencyCases) {
            val idx = PersonalFormIndex.fromBundle(tc.bundle)
            engine.setPersonalFormIndex(idx)
            val analysis = runBlocking { engine.analyze(tc.text, profile = tc.profile) }
            val got = analysis.issues
                .filter { it.kind == PersonalFormIndex.KIND_STYLE_CONSISTENCY }
                .map {
                    IssueSpec(
                        kind = it.kind,
                        value = it.value,
                        expected = it.bestFix?.to.orEmpty(),
                        automatic = it.bestFix?.automatic == true,
                    )
                }
            assertEquals("consistency issues [${tc.id}]", tc.expectedIssues, got)
        }
        engine.close()
    }

    @Test
    fun tapSuggesterSwipeDecoderAndKnowledgeStoreIntegratePunctuatedFormsAndShorthands() {
        val knowledge = InMemoryPersonalKnowledge()
        knowledge.addCustomWord("to'")
        knowledge.addCustomWord("w/o")
        val shRes = knowledge.upsertShorthand(
            PersonalShorthandRule(
                id = "sh_omw",
                trigger = "omw",
                expansion = "on my way",
                activation = PersonalShorthandRule.ACTIVATION_AUTO,
                profiles = listOf("casual"),
            ),
        )
        assertTrue("Valid shorthand must save: ${shRes.errors}", shRes.valid)

        // Reject cyclic preference on save.
        assertTrue(
            knowledge.upsertPreferredForm(
                PreferredFormRule("p1", "grey", "gray", listOf("standard"), PreferredFormRule.MODE_SUGGEST),
            ).valid,
        )
        val cycleRes = knowledge.upsertPreferredForm(
            PreferredFormRule("p2", "gray", "grey", listOf("standard"), PreferredFormRule.MODE_SUGGEST),
        )
        assertFalse("Cycle must be rejected on save", cycleRes.valid)
        assertTrue(cycleRes.errors.any { it.code == "CYCLE" })

        val snap = knowledge.snapshot()
        val formIdx = snap.formIndex

        // Round-trip private JSON export/import bundle.
        val bundleJson = snap.toStyleBundle(exportedAtMs = 1_700_000_000L).toJsonString()
        val imported = InMemoryPersonalKnowledge()
        val importRes = imported.importStyleBundle(PersonalStyleBundle.fromJsonString(bundleJson))
        assertTrue("Exported bundle must re-import cleanly: ${importRes.errors}", importRes.valid)
        assertEquals("to'", imported.snapshot().formIndex.exactProtectedDisplay("to\u2019"))
        assertEquals("w/o", imported.snapshot().formIndex.exactProtectedDisplay("w/o"))

        // TapWordSuggester: protects exact punctuated forms, extracts w/o, offers chips, expands auto shorthand by profile.
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        suggester.updateUserLists(snap.customWords.values, snap.ignoredWords)
        suggester.updatePersonalFormIndex(formIdx)

        assertFalse("Exact protected to' must not trigger autocorrect", suggester.needsBoundaryAutoCorrectCheck("to'", "standard", emptySet()))
        assertFalse("Curly protected to’ must not trigger autocorrect", suggester.needsBoundaryAutoCorrectCheck("to\u2019", "standard", emptySet()))
        assertFalse("Exact protected w/o must not trigger autocorrect", suggester.needsBoundaryAutoCorrectCheck("w/o", "standard", emptySet()))
        assertEquals("to'", suggester.suggestForBoundary("to'").firstOrNull()?.word)
        assertEquals("w/o", suggester.suggestForBoundary("w/o").firstOrNull()?.word)

        val slashSlice = TapWordSuggester.extractActiveWord("tea w/o", "", formIdx)
        assertNotNull(slashSlice)
        assertEquals("w/o", slashSlice!!.word)
        assertEquals("tea", slashSlice.previousWord)

        // Typing "to" keeps "to" at slot 0 and surfaces "to'" as an optional non-auto-commit chip.
        val liveTo = suggester.suggest("to")
        assertEquals("to", liveTo.firstOrNull()?.word)
        assertTrue("Expected to' chip when typing 'to', got $liveTo", liveTo.any { it.word == "to'" && !it.autoCommit })

        // Auto shorthand expands in 'casual' but NOT in 'strict'.
        val casualAuto = suggester.suggestForBoundary("omw", profile = "casual")
        assertEquals("on my way", casualAuto.firstOrNull()?.word)
        assertTrue("Auto shorthand must autoCommit in active profile", casualAuto.first().autoCommit)
        val strictAuto = suggester.suggestForBoundary("omw", profile = "strict")
        assertFalse("Auto shorthand must NOT fire outside its profile", strictAuto.any { it.word == "on my way" && it.autoCommit })

        // Merged-key C16 Astra taps for "wo" surface "w/o" as a chip.
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        suggester.updateLayoutGeometry(c16Geom)
        val mergedWo = suggester.suggest("ek") // 'e' shares EQRW with 'w'; 'k' shares KOP with 'o'
        assertTrue("C16 Astra merged taps 'ek' should surface 'w/o' chip, got $mergedWo", mergedWo.any { it.word == "w/o" && !it.autoCommit })

        // SwipeDecoder surfaces punctuated personal form "to'" when swiping "to", without displacing "to".
        val swipe = SwipeDecoder.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        swipe.updatePersonalFormIndex(formIdx)
        val stdGeom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val toPath = listOf(
            SwipePoint(stdGeom.keyX('t' - 'a'), stdGeom.keyY('t' - 'a')),
            SwipePoint(stdGeom.keyX('t' - 'a'), stdGeom.keyY('t' - 'a')),
            SwipePoint(stdGeom.keyX('o' - 'a'), stdGeom.keyY('o' - 'a')),
            SwipePoint(stdGeom.keyX('o' - 'a'), stdGeom.keyY('o' - 'a')),
        )
        val swiped = swipe.decode(toPath, maxResults = 4)
        assertEquals("to", swiped.firstOrNull()?.word)
        assertTrue("SwipeDecoder should surface to' chip alongside 'to', got $swiped", swiped.any { it.word == "to'" })
    }
}
