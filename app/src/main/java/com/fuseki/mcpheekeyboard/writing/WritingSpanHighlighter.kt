package com.fuseki.mcpheekeyboard.writing

import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssueCategory
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport

enum class WritingHighlightMode(val label: String) {
    ISSUES("Issues"),
    ORIGINS("Origins"),
    CLEAN("Clean"),
}

enum class HighlightTone {
    SPELLING,
    UNKNOWN,
    GRAMMAR,
    REPEAT,
    SPACING,
    ORIGIN_GERMANIC,
    ORIGIN_ROMANCE,
    ORIGIN_GREEK,
    ORIGIN_OTHER,
}

data class TextHighlightSpan(
    val start: Int,
    val end: Int,
    val tone: HighlightTone,
    val underline: Boolean = false,
    val issueId: String? = null,
)

/**
 * Pure-Kotlin span planner for [WritingComposerActivity]. Produces range-clamped, sorted,
 * non-overlapping semantic highlight spans for either McPhee/Harper issue review or etymology
 * word-origin coloring.
 */
object WritingSpanHighlighter {

    fun buildSpans(
        textLength: Int,
        mode: WritingHighlightMode,
        analysis: McPheeAnalysis?,
        originReport: McPheeOriginReport?,
    ): List<TextHighlightSpan> {
        if (textLength <= 0 || mode == WritingHighlightMode.CLEAN) return emptyList()
        return when (mode) {
            WritingHighlightMode.ISSUES -> buildIssueSpans(textLength, analysis)
            WritingHighlightMode.ORIGINS -> buildOriginSpans(textLength, originReport)
            WritingHighlightMode.CLEAN -> emptyList()
        }
    }

    private fun buildIssueSpans(textLength: Int, analysis: McPheeAnalysis?): List<TextHighlightSpan> {
        val issues = analysis?.issues.orEmpty()
        if (issues.isEmpty()) return emptyList()
        val raw = ArrayList<Pair<Int, TextHighlightSpan>>(issues.size * 2)
        for (iss in issues) {
            val tone = toneForCategory(iss.category)
            val underline = tone == HighlightTone.SPELLING || tone == HighlightTone.GRAMMAR
            val prio = priorityForTone(tone)
            if (iss.occurrences.isNotEmpty()) {
                for (occ in iss.occurrences) {
                    val s = occ.start.coerceIn(0, textLength)
                    val e = occ.end.coerceIn(s, textLength)
                    if (e > s) {
                        raw.add(prio to TextHighlightSpan(s, e, tone, underline, iss.id))
                    }
                }
            } else {
                val s = iss.start.coerceIn(0, textLength)
                val e = iss.end.coerceIn(s, textLength)
                if (e > s) {
                    raw.add(prio to TextHighlightSpan(s, e, tone, underline, iss.id))
                }
            }
        }
        return resolveOverlaps(raw)
    }

    private fun buildOriginSpans(textLength: Int, report: McPheeOriginReport?): List<TextHighlightSpan> {
        val sugs = report?.suggestions.orEmpty()
        if (sugs.isEmpty()) return emptyList()
        val raw = ArrayList<Pair<Int, TextHighlightSpan>>(sugs.size * 2)
        for (item in sugs) {
            val tone = when {
                item.origin.germanic -> HighlightTone.ORIGIN_GERMANIC
                item.origin.group.contains("greek", ignoreCase = true) ||
                    item.origin.label.contains("greek", ignoreCase = true) -> HighlightTone.ORIGIN_GREEK
                item.origin.group.contains("latin", ignoreCase = true) ||
                    item.origin.group.contains("french", ignoreCase = true) ||
                    item.origin.group.contains("romance", ignoreCase = true) ||
                    item.origin.label.contains("latin", ignoreCase = true) ||
                    item.origin.label.contains("french", ignoreCase = true) -> HighlightTone.ORIGIN_ROMANCE
                else -> HighlightTone.ORIGIN_OTHER
            }
            if (item.spans.isNotEmpty()) {
                for (pair in item.spans) {
                    if (pair.size >= 2) {
                        val s = pair[0].coerceIn(0, textLength)
                        val e = pair[1].coerceIn(s, textLength)
                        if (e > s) {
                            raw.add(0 to TextHighlightSpan(s, e, tone, underline = false))
                        }
                    }
                }
            } else if (item.word.isNotEmpty()) {
                val s = item.start.coerceIn(0, textLength)
                val e = (item.start + item.word.length).coerceIn(s, textLength)
                if (e > s) {
                    raw.add(0 to TextHighlightSpan(s, e, tone, underline = false))
                }
            }
        }
        return resolveOverlaps(raw)
    }

    /** Finds the McPhee issue whose span covers [caret] (or sits immediately adjacent to it). */
    fun issueAtCaret(analysis: McPheeAnalysis?, caret: Int): McPheeIssue? {
        val issues = analysis?.issues.orEmpty()
        if (issues.isEmpty() || caret < 0) return null
        for (iss in issues) {
            if (iss.occurrences.isNotEmpty()) {
                if (iss.occurrences.any { caret in it.start..it.end }) return iss
            } else if (caret in iss.start..iss.end) {
                return iss
            }
        }
        return null
    }

    /** Returns the next (`delta > 0`) or previous (`delta < 0`) issue relative to [caret], wrapping cleanly. */
    fun stepIssue(analysis: McPheeAnalysis?, caret: Int, delta: Int): McPheeIssue? {
        val sorted = analysis?.issues.orEmpty().sortedBy { it.start }
        if (sorted.isEmpty()) return null
        return if (delta >= 0) {
            sorted.firstOrNull { it.start > caret } ?: sorted.first()
        } else {
            sorted.lastOrNull { it.end < caret } ?: sorted.last()
        }
    }

    private fun toneForCategory(cat: McPheeIssueCategory): HighlightTone = when (cat) {
        McPheeIssueCategory.SPELLING -> HighlightTone.SPELLING
        McPheeIssueCategory.UNKNOWN_WORD -> HighlightTone.UNKNOWN
        McPheeIssueCategory.GRAMMAR, McPheeIssueCategory.STYLE, McPheeIssueCategory.CULTURE, McPheeIssueCategory.PUNCTUATION -> HighlightTone.GRAMMAR
        McPheeIssueCategory.ECHO, McPheeIssueCategory.OBSCURE_REPEAT -> HighlightTone.REPEAT
        McPheeIssueCategory.DOUBLE_SPACE, McPheeIssueCategory.CAPITALIZATION, McPheeIssueCategory.CAPS_STYLE -> HighlightTone.SPACING
        McPheeIssueCategory.OTHER -> HighlightTone.UNKNOWN
    }

    private fun priorityForTone(tone: HighlightTone): Int = when (tone) {
        HighlightTone.SPELLING -> 0
        HighlightTone.GRAMMAR -> 1
        HighlightTone.SPACING -> 2
        HighlightTone.UNKNOWN -> 3
        HighlightTone.REPEAT -> 4
        else -> 5
    }

    private fun resolveOverlaps(raw: List<Pair<Int, TextHighlightSpan>>): List<TextHighlightSpan> {
        val chosen = ArrayList<TextHighlightSpan>(raw.size)
        val ordered = raw.sortedWith(compareBy<Pair<Int, TextHighlightSpan>> { it.first }.thenBy { it.second.start })
        for ((_, span) in ordered) {
            val overlaps = chosen.any { span.start < it.end && span.end > it.start }
            if (!overlaps) chosen.add(span)
        }
        chosen.sortBy { it.start }
        return chosen
    }
}
