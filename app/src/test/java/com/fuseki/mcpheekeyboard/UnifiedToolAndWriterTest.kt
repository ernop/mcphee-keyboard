package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginInfo
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.telemetry.LayoutTelemetryStats
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaPlanner
import com.fuseki.mcpheekeyboard.writing.HighlightTone
import com.fuseki.mcpheekeyboard.writing.WritingArchiveEntry
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper
import com.fuseki.mcpheekeyboard.writing.WritingHighlightMode
import com.fuseki.mcpheekeyboard.writing.WritingSpanHighlighter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedToolAndWriterTest {

    private fun makeIssue(
        id: String,
        kind: String,
        classification: String,
        value: String,
        start: Int,
        end: Int,
        fixTo: String? = null,
    ): McPheeIssue = McPheeIssue(
        id = id,
        kind = kind,
        classification = classification,
        value = value,
        start = start,
        end = end,
        bestFix = fixTo?.let { McPheeFix(start, end, it) },
        suggestions = fixTo?.let { listOf(McPheeFix(start, end, it)) } ?: emptyList(),
    )

    @Test
    fun theArchiveLineSaysWhatIsSavedAndWhatAListShowsOfIt() {
        assertEquals("Auto-archive ON \u00b7 92 saved entries", WritingArchiveHelper.statusText(true, 92))
        assertEquals("Auto-archive OFF \u00b7 1 saved entry", WritingArchiveHelper.statusText(false, 1, shown = 1))
        assertEquals("Auto-archive ON \u00b7 92 saved entries \u00b7 2 shown", WritingArchiveHelper.statusText(true, 92, shown = 2))
        assertEquals("Auto-archive ON \u00b7 saved entries cannot be read", WritingArchiveHelper.statusText(true, entries = null))
    }

    @Test
    fun unifiedToolPlannerPrioritizesPredictionsAndFillsUnusedSpaceWithoutDuplicates() {
        val bf = McPheeBackwardFix(found = true, from = "teh", to = "the")
        val issues = listOf(
            makeIssue("i1", "word", "misspelled", "teh", 0, 3, "the"),
            makeIssue("i2", "word", "misspelled", "wrld", 10, 14, "world"),
            makeIssue("i3", "grammar", "grammar", "is are", 20, 26, "are"),
            makeIssue("i4", "echo", "echo", "really", 30, 36),
        )
        val analysis = McPheeAnalysis(issues = issues)

        // When predictions fill the lower bar (4 chips), global fixes stay out of the way.
        val busyPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = 4,
            backwardFix = bf,
            analysis = analysis,
            urgentNoticeActive = false,
            fieldDisabled = false,
        )
        assertNull(busyPlan.lowerOverflowFix)
        assertTrue("Lower band must stay clear for predictions when full", busyPlan.lowerOverflowIssues.isEmpty())

        // When predictions are sparse (1 chip), backward fix + non-duplicate global issues fill unused lower space.
        val sparsePlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = 1,
            backwardFix = bf,
            analysis = analysis,
            urgentNoticeActive = false,
            fieldDisabled = false,
        )
        assertEquals("teh", sparsePlan.lowerOverflowFix?.from)
        assertEquals(listOf("i2", "i3"), sparsePlan.lowerOverflowIssues.map { it.id })
        assertTrue(
            "Backward fix word must not duplicate an issue chip",
            sparsePlan.lowerOverflowIssues.none { it.value.equals("teh", ignoreCase = true) },
        )

        // When an urgent notice occupies 1 lower slot alongside 1 prediction, 2 slots remain for fix + top issue.
        val urgentPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = 1,
            backwardFix = bf,
            analysis = analysis,
            urgentNoticeActive = true,
            fieldDisabled = false,
        )
        assertEquals("teh", urgentPlan.lowerOverflowFix?.from)
        assertEquals(listOf("i2"), urgentPlan.lowerOverflowIssues.map { it.id })

        // Password / disabled field emits zero global corrections.
        val disabledPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = 0,
            backwardFix = bf,
            analysis = analysis,
            urgentNoticeActive = false,
            fieldDisabled = true,
        )
        assertNull(disabledPlan.lowerOverflowFix)
        assertTrue(disabledPlan.lowerOverflowIssues.isEmpty())
    }

    @Test
    fun enlargedBackspaceAndDelAndAuthoritativeChooserSpecsMatchRuntimeGeometry() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val spec = KeyboardChangerState.geometrySpec(design)
            assertTrue("${design.name} must have positive rowCount", spec.rowCount in 4..5)
            assertTrue("${design.name} must have positive Backspace", spec.bkspWidthU > 0f && spec.bkspRowPct >= 14)
            val minDelPct = if (design.isCombinableSeries) 12 else 14
            assertTrue(
                "${design.name} Del should be >= $minDelPct% of row width, got ${spec.delRowPct}% (${spec.delWidthU}u)",
                spec.delWidthU > 0f && spec.delRowPct >= minDelPct,
            )
            val details = KeyboardChangerState.detailsLine(design)
            assertTrue(details.contains("\u232b"))
            assertTrue(details.contains("Del"))
        }

        // Honest empty stats vs populated stats formatting
        val emptyStats = KeyboardChangerState.statsLine(null)
        assertTrue(emptyStats.contains("no recorded sessions"))
        val realStats = KeyboardChangerState.statsLine(
            LayoutTelemetryStats(
                designId = "r2_merged_qwerty",
                sessions = 12,
                taps = 420,
                backspaces = 50,
                forwardDeletes = 14,
                mergedTaps = 31,
                autoCorrects = 20,
                autoCorrectReverts = 2,
                avgHoldMs = 64,
            ),
        )
        assertTrue(realStats.contains("420 taps"))
        assertTrue(realStats.contains("11.9%"))
        assertTrue(realStats.contains("Del 14"))
        assertTrue(realStats.contains("AC 90%"))
        assertTrue(realStats.contains("31 merged"))
        assertTrue(realStats.contains("64ms hold"))
    }

    @Test
    fun writingArchiveHelpersFilterHashAndExportCleanMarkdown() {
        assertEquals(0, WritingArchiveHelper.countWords("   \n\t "))
        assertEquals(4, WritingArchiveHelper.countWords("one  two\nthree four"))
        assertEquals("Hello world", WritingArchiveHelper.deriveTitle("\n\n  Hello world \nsecond line"))
        assertEquals("Untitled", WritingArchiveHelper.deriveTitle("   "))

        assertFalse("Short 1-word query must not auto-archive", WritingArchiveHelper.shouldArchiveImeText("weather"))
        assertTrue("Multi-word prose should auto-archive", WritingArchiveHelper.shouldArchiveImeText("see you soon"))
        assertTrue("Long single token >=12 chars should auto-archive", WritingArchiveHelper.shouldArchiveImeText("extraordinary"))

        val h1 = WritingArchiveHelper.contentSha256("  hello world ")
        val h2 = WritingArchiveHelper.contentSha256("hello world")
        val h3 = WritingArchiveHelper.contentSha256("hello world!")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)

        val md = WritingArchiveHelper.exportMarkdown(
            listOf(
                WritingArchiveEntry(
                    id = 1L,
                    createdAtMs = 1_700_000_000_000L,
                    updatedAtMs = 1_700_000_000_000L,
                    source = "writer",
                    appPackage = "com.google.android.gm",
                    title = "Draft note",
                    body = "Draft note\nBody line.",
                    wordCount = 4,
                    charCount = 21,
                    contentSha256 = h1,
                    isPinned = true,
                ),
            ),
        )
        assertTrue(md.contains("# McPhee Writing Archive"))
        assertTrue(md.contains("## Draft note [pinned]"))
        assertTrue(md.contains("Body line."))
    }

    @Test
    fun writingSpanHighlighterResolvesOverlapsAndColorsOriginsAndStepsIssues() {
        val issues = listOf(
            makeIssue("rep", "echo", "echo", "teh", 0, 3),
            makeIssue("sp", "word", "misspelled", "teh", 0, 3, "the"),
            makeIssue("gr", "grammar", "grammar", "is are", 10, 16, "are"),
            makeIssue("ds", "doublespace", "doublespace", "  ", 20, 22, " "),
        )
        val analysis = McPheeAnalysis(issues = issues)

        val spans = WritingSpanHighlighter.buildSpans(30, WritingHighlightMode.ISSUES, analysis, null)
        assertEquals(3, spans.size)
        // Spelling beats overlapping echo repeat on [0, 3)
        assertEquals(HighlightTone.SPELLING, spans[0].tone)
        assertTrue(spans[0].underline)
        assertEquals(HighlightTone.GRAMMAR, spans[1].tone)
        assertEquals(HighlightTone.SPACING, spans[2].tone)

        // Clean mode produces zero spans
        assertTrue(WritingSpanHighlighter.buildSpans(30, WritingHighlightMode.CLEAN, analysis, null).isEmpty())

        // Origin lens colors Germanic vs Romance vs Greek spans cleanly
        val originReport = McPheeOriginReport(
            totalWords = 3,
            knownWords = 3,
            germanicCount = 1,
            germanicPercent = 33,
            suggestions = listOf(
                McPheeOriginSuggestion("house", "house", McPheeOriginInfo("OE", "Old English", "Germanic", germanic = true), spans = listOf(listOf(0, 5))),
                McPheeOriginSuggestion("mansion", "mansion", McPheeOriginInfo("FR", "French", "Romance", germanic = false), spans = listOf(listOf(6, 13))),
                McPheeOriginSuggestion("phone", "phone", McPheeOriginInfo("GR", "Greek", "Greek", germanic = false), spans = listOf(listOf(14, 19))),
            ),
        )
        val originSpans = WritingSpanHighlighter.buildSpans(25, WritingHighlightMode.ORIGINS, analysis, originReport)
        assertEquals(
            listOf(HighlightTone.ORIGIN_GERMANIC, HighlightTone.ORIGIN_ROMANCE, HighlightTone.ORIGIN_GREEK),
            originSpans.map { it.tone },
        )

        // Caret lookup & issue stepping wrap around cleanly
        assertEquals("gr", WritingSpanHighlighter.issueAtCaret(analysis, 12)?.id)
        assertEquals("gr", WritingSpanHighlighter.stepIssue(analysis, 4, +1)?.id)
        assertEquals("ds", WritingSpanHighlighter.stepIssue(analysis, 12, +1)?.id)
        assertEquals("rep", WritingSpanHighlighter.stepIssue(analysis, 25, +1)?.id)
        assertEquals("ds", WritingSpanHighlighter.stepIssue(analysis, 0, -1)?.id)
    }

    /** The place of a missing end mark is one letter, that of two spaces blank: neither says what is wrong there. */
    @Test
    fun aChipNamesWhatIsWrongWhereNoWordIs() {
        fun shown(kind: String, value: String) =
            McPheeIssue(id = "i", kind = kind, classification = kind, value = value, start = 0, end = value.length).shownAs
        assertEquals("no end mark", shown("punctuation", "r"))
        assertEquals("2 spaces", shown("doublespace", "  "))
        assertEquals("river", shown("echo", " river"))
        val ui = ServiceSource.main.resolve("ui")
        val chip = ui.resolve("UnifiedToolAreaView.kt").readText().substringAfter("private fun compactIssueLabel(").substringBefore("\n    }\n")
        assertTrue("iss.shownAs" in chip && "iss.value" !in chip)
        assertTrue("\"\${issue.shownAs}  [\${issue.classification}]\"" in ui.resolve("McpheePanelView.kt").readText())
    }

    @Test
    fun mergedKeyRawUnknownChipsAreSuppressedWhenExactMergedReadingExists() {
        val mergedMatches = listOf(
            TapSuggestion("keyboard", autoCommit = true, kind = TapSuggestion.Kind.CORRECTION, isMergedExact = true),
            TapSuggestion("keyboards", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION, isMergedExact = false),
            TapSuggestion("keyboarded", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION, isMergedExact = false),
            TapSuggestion("keyboarder", autoCommit = false, kind = TapSuggestion.Kind.COMPLETION, isMergedExact = false),
        )
        assertFalse(
            "Merged-key gibberish like 'oehdoae' must not emit +add or cap chips when exact merged readings exist",
            UnifiedToolAreaPlanner.shouldShowRawUnknownChips(activeWordIsUnknown = true, activeSuggestions = mergedMatches),
        )
        assertEquals(8, UnifiedToolAreaPlanner.suggestionChipPadHDp(mergedMatches))

        val oovOnly = listOf(
            TapSuggestion("kits", autoCommit = false, kind = TapSuggestion.Kind.CORRECTION, isMergedExact = false),
        )
        assertTrue(
            "Genuinely unknown word with no exact merged reading must still show +add chip",
            UnifiedToolAreaPlanner.shouldShowRawUnknownChips(activeWordIsUnknown = true, activeSuggestions = oovOnly),
        )
        assertEquals(12, UnifiedToolAreaPlanner.suggestionChipPadHDp(oovOnly))
        assertFalse(UnifiedToolAreaPlanner.shouldShowRawUnknownChips(activeWordIsUnknown = false, activeSuggestions = oovOnly))
    }
}
