package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Candidate scoring fails in one place, the same way for every caller, and says so once. */
class HarperScoringFailureTest {

    @Test
    fun aNativeFailureIsReportedOnceAndEveryLaterScoreIsNoEvidence() {
        HarperGrammarBridge.ensureLoaded()
        val reported = mutableListOf<String>()
        HarperGrammarBridge.onScoringFailure = { reported.add(it) }
        try {
            val scores = HarperGrammarBridge.scoreCandidatesIfLoaded("this", "", listOf("hear", "year"))
            assertNotNull(scores)
            assertEquals(2, scores!!.size)
            assertNull(HarperGrammarBridge.scoringFailure)

            HarperGrammarBridge.failScoringForTest("HARPER_JNI_SCORE_NULL")
            HarperGrammarBridge.failScoringForTest("HARPER_JNI_SCORE_NULL")
            assertEquals(listOf("HARPER_JNI_SCORE_NULL"), reported)
            assertEquals("HARPER_JNI_SCORE_NULL", HarperGrammarBridge.scoringFailure)
            assertNull(HarperGrammarBridge.scoreCandidatesIfLoaded("this", "", listOf("hear", "year")))
        } finally {
            HarperGrammarBridge.onScoringFailure = null
            HarperGrammarBridge.resetScoringFailureForTest()
        }
    }

    @Test
    fun keyPressCallersUseTheFailureBoundaryAndNothingSwallowsItsErrors() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val service = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        assertFalse("the input thread must not call the throwing variant", "HarperGrammarBridge.scoreCandidates(" in service)
        assertEquals(3, Regex("""HarperGrammarBridge(::|\.)scoreCandidatesIfLoaded""").findAll(service).count())
        assertTrue("HarperGrammarBridge.onScoringFailure = {" in service)
        val suggester = File(src, "com/fuseki/mcpheekeyboard/suggest/TapWordSuggester.kt").readText()
        val call = suggester.indexOf("grammarScorer(prefixClause")
        assertTrue(call > 0)
        assertFalse("runCatching" in suggester.substring(call - 200, call))
    }
}
