package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable

@Serializable
data class McPheeInitInfo(
    val version: String,
    val checkers: List<String> = emptyList(),
    val customWords: Int = 0,
    val ignoredWords: Int = 0,
    val notRareWords: Int = 0,
)

@Serializable
data class McPheeFix(
    val start: Int,
    val end: Int,
    val to: String,
    val automatic: Boolean = false,
    val viterbi: Boolean = false,
)

@Serializable
data class McPheeSpan(
    val start: Int,
    val end: Int,
    val value: String,
)

@Serializable
data class McPheeIssue(
    val id: String,
    val kind: String,
    val classification: String,
    val value: String,
    val norm: String? = null,
    val start: Int,
    val end: Int,
    val bestFix: McPheeFix? = null,
    val suggestions: List<McPheeFix> = emptyList(),
    val occurrences: List<McPheeSpan> = emptyList(),
    val distance: Int? = null,
    val phraseWords: Int? = null,
    val capsKind: String? = null,
    val message: String? = null,
    val count: Int = 1,
    val sectionOrder: Int = 0,
)

@Serializable
data class McPheeIssueCounts(
    val misspelled: Int = 0,
    val grammar: Int = 0,
    val unknown: Int = 0,
    val culture: Int = 0,
    val doublespace: Int = 0,
    val echo: Int = 0,
    val obscure: Int = 0,
    val caps: Int = 0,
    val punctuation: Int = 0,
    val capitalization: Int = 0,
    val other: Int = 0,
) {
    val total: Int
        get() = misspelled + grammar + unknown + culture + doublespace + echo + obscure + caps + punctuation + capitalization + other
}

@Serializable
data class McPheeCapsStarts(
    val upper: Int = 0,
    val lower: Int = 0,
    val neutral: Int = 0,
)

@Serializable
data class McPheeCapsGaps(
    val one: Int = 0,
    val two: Int = 0,
    val more: Int = 0,
)

@Serializable
data class McPheeCapsStyle(
    val id: String,
    val label: String,
    val relevant: Int = 0,
    val changes: Int = 0,
    val matchPercent: Int? = null,
)

@Serializable
data class McPheeCapsReport(
    val starts: McPheeCapsStarts = McPheeCapsStarts(),
    val gaps: McPheeCapsGaps = McPheeCapsGaps(),
    val startCase: String? = null,
    val gapWidth: String? = null,
    val consistent: Boolean = true,
    val styles: List<McPheeCapsStyle> = emptyList(),
)

@Serializable
data class McPheeAnalysis(
    val issues: List<McPheeIssue> = emptyList(),
    val caps: McPheeCapsReport = McPheeCapsReport(),
    val counts: McPheeIssueCounts = McPheeIssueCounts(),
    val wordCount: Int = 0,
)

@Serializable
data class McPheeBackwardFix(
    val found: Boolean = false,
    val start: Int = 0,
    val end: Int = 0,
    val from: String = "",
    val to: String = "",
    val automatic: Boolean = false,
    val viterbi: Boolean = false,
    val alternatives: List<McPheeFix> = emptyList(),
)

@Serializable
data class McPheeImeCheck(
    val analysis: McPheeAnalysis = McPheeAnalysis(),
    val backwardFix: McPheeBackwardFix = McPheeBackwardFix(),
)

@Serializable
data class McPheeLocalFixPlan(
    val text: String,
    val edits: List<McPheeFix> = emptyList(),
    val wordChangeCount: Int = 0,
    val spaceRuns: Int = 0,
)

@Serializable
data class McPheeCapsConversion(
    val text: String,
    val changeCount: Int = 0,
)

@Serializable
data class McPheeOriginInfo(
    val code: String = "",
    val label: String = "",
    val group: String = "",
    val germanic: Boolean = false,
)

@Serializable
data class McPheeOriginGroup(
    val id: String,
    val label: String,
    val germanic: Boolean = false,
    val count: Int = 0,
    val percent: Int = 0,
)

@Serializable
data class McPheeOriginSuggestion(
    val word: String,
    val key: String,
    val origin: McPheeOriginInfo = McPheeOriginInfo(),
    val alternatives: List<String> = emptyList(),
    val count: Int = 1,
    val start: Int = 0,
    val spans: List<List<Int>> = emptyList(),
)

@Serializable
data class McPheeOriginReport(
    val totalWords: Int = 0,
    val knownWords: Int = 0,
    val unknownWords: Int = 0,
    val germanicCount: Int = 0,
    val germanicPercent: Int? = null,
    val groups: List<McPheeOriginGroup> = emptyList(),
    val suggestions: List<McPheeOriginSuggestion> = emptyList(),
)

@Serializable
data class McPheeDictSummary(
    val customWords: List<String> = emptyList(),
    val ignoredWords: List<String> = emptyList(),
    val notRareWords: List<String> = emptyList(),
)

@Serializable
data class McPheeEngineMetrics(
    val version: String,
    val initDurationMs: Long,
    val lastAnalyzeDurationMs: Long,
)
