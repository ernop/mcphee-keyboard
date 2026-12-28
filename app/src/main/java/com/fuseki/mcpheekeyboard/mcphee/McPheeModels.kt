package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable

/** Honest provenance of how a [McPheeFix] was produced. */
@Serializable
enum class McPheeFixSource {
    COMMON_TYPO,
    PERSONAL_TYPO,
    SINGLE_WORD,
    REGION_PAIR,
    VITERBI_PHRASE,
    CONTEXTUAL_BIGRAM,
    CONTEXTUAL_RULE,
    HARPER_GRAMMAR,
    CULTURE,
    CAPITALIZATION,
    DOUBLE_SPACE,
    CAPS_STYLE,
    STYLE_PREFERENCE,
    STYLE_CONSISTENCY,
    UNKNOWN,
}

/**
 * Exhaustive typed diagnostic category replacing ad-hoc string switches across
 * SpellCheckerMapper, McpheePanelView, UnifiedToolAreaView, and SettingsActivity.
 */
@Serializable
enum class McPheeIssueCategory {
    SPELLING,
    UNKNOWN_WORD,
    GRAMMAR,
    STYLE,
    CULTURE,
    ECHO,
    OBSCURE_REPEAT,
    CAPITALIZATION,
    PUNCTUATION,
    CAPS_STYLE,
    DOUBLE_SPACE,
    OTHER;

    val isAuthorAdvisory: Boolean
        get() = this == ECHO || this == OBSCURE_REPEAT

    val isMechanicalError: Boolean
        get() = !isAuthorAdvisory && this != OTHER

    companion object {
        fun fromKindAndClassification(kind: String, classification: String): McPheeIssueCategory = when {
            kind == "word" && classification == "misspelled" -> SPELLING
            kind == "word" && classification == "unknown" -> UNKNOWN_WORD
            kind == "grammar" -> GRAMMAR
            kind == "style_preference" || kind == "style_consistency" -> STYLE
            kind == "culture" -> CULTURE
            kind == "echo" -> ECHO
            kind == "obscure" -> OBSCURE_REPEAT
            kind == "capitalization" -> CAPITALIZATION
            kind == "punctuation" -> PUNCTUATION
            kind == "caps" -> CAPS_STYLE
            kind == "doublespace" -> DOUBLE_SPACE
            else -> OTHER
        }
    }
}

@Serializable
data class McPheeInitInfo(
    val version: String,
    val checkers: List<String> = emptyList(),
    val customWords: Int = 0,
    val ignoredWords: Int = 0,
    val notRareWords: Int = 0,
    val specDigest: String = "",
)

@Serializable
data class McPheeFix(
    val start: Int,
    val end: Int,
    val to: String,
    val automatic: Boolean = false,
    val viterbi: Boolean = false,
    val source: McPheeFixSource = if (viterbi) McPheeFixSource.VITERBI_PHRASE else McPheeFixSource.UNKNOWN,
    val from: String? = null,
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
) {
    val category: McPheeIssueCategory
        get() = McPheeIssueCategory.fromKindAndClassification(kind, classification)

    /** What the user reads of the place: its words, or what is wrong there where it has none. */
    val shownAs: String
        get() = when (category) {
            McPheeIssueCategory.DOUBLE_SPACE -> "2 spaces"
            McPheeIssueCategory.PUNCTUATION -> "no end mark"
            else -> value.trim()
        }
}

@Serializable
data class McPheeIssueCounts(
    val misspelled: Int = 0,
    val grammar: Int = 0,
    val style: Int = 0,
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
        get() = misspelled + grammar + style + unknown + culture + doublespace + echo + obscure + caps + punctuation + capitalization + other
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
    /**
     * Where in its code the grammar checker panicked on this text; null when it did not. [issues] then
     * holds only what the other checks found, so a text without issues is not known to be clean.
     */
    val grammarFailure: String? = null,
) {
    /** What the user reads of [grammarFailure]. */
    val grammarFailureNote: String? get() = grammarFailure?.let { "Grammar not checked: error at $it" }
}

@Serializable
data class McPheeBackwardFix(
    val found: Boolean = false,
    val issueId: String? = null,
    val start: Int = 0,
    val end: Int = 0,
    val from: String = "",
    val to: String = "",
    val automatic: Boolean = false,
    val viterbi: Boolean = false,
    val source: McPheeFixSource = McPheeFixSource.UNKNOWN,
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
    val grammarFailure: String? = null,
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
    val personalTypos: Map<String, String> = emptyMap(),
    val repeatExemptWords: List<String> = emptyList(),
)

@Serializable
data class McPheeEngineMetrics(
    val version: String,
    val initDurationMs: Long,
    val lastAnalyzeDurationMs: Long,
)
