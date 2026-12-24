package com.fuseki.mcpheekeyboard.writing

import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport

/**
 * What the engine found in [text]. In any other text its positions point at other words, so they are
 * given out only for this one. [origins] is null when the word origins were not asked for.
 */
class WriterFindings(
    private val text: String,
    private val analysis: McPheeAnalysis,
    private val origins: McPheeOriginReport?,
) {
    val issueCount: Int get() = analysis.issues.size
    val grammarFailureNote: String? get() = analysis.grammarFailureNote

    fun analysisOf(shown: CharSequence): McPheeAnalysis? = analysis.takeIf { shown.contentEquals(text) }

    fun originsOf(shown: CharSequence): McPheeOriginReport? = origins?.takeIf { shown.contentEquals(text) }
}

/** True when the colors of [mode] need a new analysis of [shown]. */
fun WriterFindings?.lacks(mode: WritingHighlightMode, shown: CharSequence): Boolean = when (mode) {
    WritingHighlightMode.ISSUES -> this?.analysisOf(shown) == null
    WritingHighlightMode.ORIGINS -> this?.originsOf(shown) == null
    WritingHighlightMode.CLEAN -> false
}
