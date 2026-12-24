package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginInfo
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginSuggestion
import com.fuseki.mcpheekeyboard.writing.WriterFindings
import com.fuseki.mcpheekeyboard.writing.WritingHighlightMode
import com.fuseki.mcpheekeyboard.writing.WritingSpanHighlighter
import com.fuseki.mcpheekeyboard.writing.lacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Writer colors, selects and offers fixes only at positions of the text it shows. */
class WriterFindingsTest {

    private val text = "teh old mansion"
    private val analysis = McPheeAnalysis(
        issues = listOf(McPheeIssue(id = "sp", kind = "word", classification = "misspelled", value = "teh", start = 0, end = 3)),
    )
    private val origins = McPheeOriginReport(
        suggestions = listOf(
            McPheeOriginSuggestion(
                word = "mansion",
                key = "mansion",
                origin = McPheeOriginInfo("FR", "French", "Romance", germanic = false),
                spans = listOf(listOf(8, 15)),
            ),
        ),
    )
    private val findings = WriterFindings(text, analysis, origins)

    private fun coloredWords(shown: CharSequence, mode: WritingHighlightMode): List<String> =
        WritingSpanHighlighter.buildSpans(shown.length, mode, findings.analysisOf(shown), findings.originsOf(shown))
            .map { shown.substring(it.start, it.end) }

    @Test
    fun theWordsTheEngineFoundAreColored() {
        assertEquals(listOf("teh"), coloredWords(StringBuilder(text), WritingHighlightMode.ISSUES))
        assertEquals(listOf("mansion"), coloredWords(StringBuilder(text), WritingHighlightMode.ORIGINS))
    }

    @Test
    fun afterAnEditNoWordIsColoredUntilTheNewAnalysis() {
        for (edited in listOf("A teh old mansion", "teh older mansion", "the old mansion", "teh old mansion.", "")) {
            for (mode in WritingHighlightMode.entries) {
                assertEquals("$mode in \"$edited\"", emptyList<String>(), coloredWords(edited, mode))
            }
        }
    }

    @Test
    fun aModeAsksForANewAnalysisWhenItsFindingsAreMissingOrOld() {
        val issuesOnly = WriterFindings(text, analysis, origins = null)
        assertFalse(issuesOnly.lacks(WritingHighlightMode.ISSUES, text))
        assertTrue(issuesOnly.lacks(WritingHighlightMode.ORIGINS, text))
        assertFalse(findings.lacks(WritingHighlightMode.ORIGINS, text))

        assertTrue(findings.lacks(WritingHighlightMode.ORIGINS, "$text!"))
        assertTrue(findings.lacks(WritingHighlightMode.ISSUES, "$text!"))
        assertFalse(findings.lacks(WritingHighlightMode.CLEAN, "$text!"))
        assertTrue(null.lacks(WritingHighlightMode.ISSUES, text))
    }

    /** The Writer cannot run here. */
    @Test
    fun theWriterHoldsNoPositionsApartFromTheirText() {
        val writer = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard/writing/WritingComposerActivity.kt").readText()
        val loose = Regex("""private var \w+: McPhee(?:Analysis|OriginReport)\b""").findAll(writer).map { it.value }.toList()
        assertEquals(emptyList<String>(), loose)

        val pill = writer.substringAfter("for (mode in WritingHighlightMode.entries)").substringBefore("modeBtns[mode] = pair")
        assertTrue("applyHighlightsToEditor()" in pill)
        assertTrue(Regex("""if \(findings\.lacks\(mode, .*\)\) scheduleAnalysis\(""").containsMatchIn(pill))
    }
}
