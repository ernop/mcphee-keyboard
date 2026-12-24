package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * harper-core panics on some texts. Such a text goes without a grammar check and says so; its other
 * checks and the grammar of the next text do not depend on it. The texts here are such ones for
 * harper-core 3.2.0; where a later version checks them, these tests need others.
 */
class GrammarCheckFailureTest {

    private val logged = mutableListOf<String>()
    private lateinit var engine: McPheeEngine

    @Before
    fun setUp() {
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray =
                Files.readAllBytes(Path.of("src/main/assets/mcphee", relativePath.removePrefix("/").removePrefix("mcphee/")))

            override fun readText(relativePath: String): String = String(readBytes(relativePath), Charsets.UTF_8)
        }
        val storage = object : McPheeStorage {
            override fun getItem(key: String): String? = null
            override fun setItem(key: String, value: String) = Unit
            override fun removeItem(key: String) = Unit
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) = Unit
            override fun error(msg: String, t: Throwable?) {
                logged.add(if (t == null) msg else "$msg $t")
            }
        }
        engine = McPheeEngine(loader, storage, logger)
        runBlocking { engine.initialize() }
    }

    @After
    fun tearDown() = engine.close()

    /** "THERE'S" in capitals before a plural: there_is_agreement.rs. */
    @Test
    fun aTextTheCheckerPanicsOnKeepsItsOtherIssuesAndNamesThePlace() = runBlocking {
        val text = "THERE'S children in the huose."
        val analysis = engine.analyze(text)
        assertTrue(analysis.issues.any { it.value == "huose" })
        val place = analysis.grammarFailure
        assertNotNull(place)
        assertTrue(place!!, Regex("""harper-core-[\d.]+/src/[\w/]+\.rs:\d+""").matches(place))
        assertEquals("Grammar not checked: error at $place", analysis.grammarFailureNote)
        // The log names the place too, and nothing of the text.
        assertEquals(listOf("HARPER_LINT_FAILED profile=standard len=${text.length} at=$place"), logged)
    }

    /** "barely" before a lone "h", which is what "barely hear" is while it is typed: char_string.rs. */
    @Test
    fun aTextThatPanicsInTheMiddleOfAWordIsCheckedWhenTypingGoesOn() = runBlocking {
        for (profile in listOf("casual", "standard", "strict")) {
            val halfway = engine.analyzeForIme("I can barely h", profile, caret = 14)
            assertNotNull(profile, halfway.analysis.grammarFailure)
            val next = engine.analyzeForIme("I can barely hear you. He go to school.", profile, caret = 39)
            assertNull(profile, next.analysis.grammarFailure)
            assertEquals(profile, listOf("go"), next.analysis.issues.filter { it.kind == "grammar" }.map { it.value })
        }
    }

    @Test
    fun fixAllStillFixesTheSpellingOfATextTheCheckerPanicsOn() = runBlocking {
        assertEquals("THERE'S children in the house.", engine.planLocalFix("THERE'S children in teh house.").text)
    }

    /** The keyboard service cannot run here, so this reads its source. */
    @Test
    fun theIssueButtonsDoNotCallSuchATextFreeOfIssues() {
        val service = Files.readString(Path.of("src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt"))
        assertEquals(
            listOf("latestAnalysis?.grammarFailureNote ?: \"No McPhee issues\""),
            Regex("""showTransientNotice\((.*"No McPhee issues")\)""").findAll(service).map { it.groupValues[1] }.toList(),
        )
    }
}
