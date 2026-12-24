package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Candidate scoring fails in one place, the same way for every caller, for one word at a time. */
class HarperScoringFailureTest {

    @Before
    fun setUp() {
        HarperGrammarBridge.ensureLoaded()
        assertNotNull(scoreWell())
    }

    @After
    fun tearDown() = HarperGrammarBridge.setScoringFailureListener(null)

    private fun scoreWell(): FloatArray? =
        HarperGrammarBridge.scoreCandidatesIfLoaded("this", "", listOf("hear", "year"))

    /**
     * harper-core 3.2.0 panics on "THERE'S" in capitals before a plural (there_is_agreement.rs); where a
     * later version scores it, these tests need another clause.
     */
    private fun scoreWithPanic(second: String): FloatArray? =
        HarperGrammarBridge.scoreCandidatesIfLoaded("THERE'S", "", listOf("children", second))

    private fun awaitNextLinter() = runBlocking { HarperGrammarBridge.scoringRenewal!!.join() }

    @Test
    fun aWordWhoseScoringPanicsIsReportedWithThePlaceAndLaterWordsAreScored() {
        val reported = mutableListOf<String>()
        HarperGrammarBridge.setScoringFailureListener { reported.add(it) }
        for (second in listOf("people", "dogs")) {
            assertNull(scoreWithPanic(second))
            val code = reported.single()
            assertTrue(code, Regex("""HARPER_SCORE_PANIC harper-core-[\d.]+/src/[\w/]+\.rs:\d+""").matches(code))
            awaitNextLinter()
            assertEquals(2, scoreWell()!!.size)
            assertEquals(listOf(code), reported)
            reported.clear()
        }
    }

    @Test
    fun aFailureFromBeforeThereIsAListenerIsToldToItOnce() {
        HarperGrammarBridge.setScoringFailureListener(null)
        assertNull(scoreWithPanic("cats"))
        awaitNextLinter()
        val told = mutableListOf<String>()
        HarperGrammarBridge.setScoringFailureListener { told.add(it) }
        assertEquals(1, told.size)
        HarperGrammarBridge.setScoringFailureListener { told.add(it) }
        assertEquals(1, told.size)
    }

    @Test
    fun keyPressCallersUseTheFailureBoundaryAndNothingSwallowsItsErrors() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val service = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        assertFalse("the input thread must not call the throwing variant", "HarperGrammarBridge.scoreCandidates(" in service)
        assertEquals(3, Regex("""HarperGrammarBridge(::|\.)scoreCandidatesIfLoaded""").findAll(service).count())
        assertTrue("HarperGrammarBridge.setScoringFailureListener {" in service)
        val suggester = File(src, "com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt").readText()
        val call = suggester.indexOf("grammarScorer(prefixClause")
        assertTrue(call > 0)
        assertFalse("runCatching" in suggester.substring(call - 200, call))
    }
}
