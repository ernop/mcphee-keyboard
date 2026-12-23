package com.fuseki.mcpheekeyboard.mcphee

import java.util.TreeMap

enum class SpellSpanKind {
    VALID,
    TYPO,
    GRAMMAR,
}

data class MappedSpellSpan(
    val offset: Int,
    val length: Int,
    val kind: SpellSpanKind,
    val hasRecommended: Boolean,
    val suggestions: List<String>,
)

/**
 * Maps canonical [McPheeAnalysis] issues into non-overlapping Android spell-checker spans.
 *
 * Emits both error spans (`TYPO` / `GRAMMAR`) and clean `VALID` word spans so Android's
 * `TextView` clears stale underlines after edits or `+Dict` additions.
 */
object SpellCheckerMapper {

    private const val MAX_ANDROID_SUGGESTIONS = 5

    // Mirrors WORD_RE in McPhee `src/01-constants.js`.
    private val WORD_REGEX = Regex("""[\p{L}\p{M}\p{N}_]+(?:['\u2019][\p{L}\p{M}\p{N}_]+)*""")

    private data class CandidateSpan(
        val start: Int,
        val end: Int,
        val priority: Int,
        val span: MappedSpellSpan,
    )

    fun mapSentence(
        text: String,
        analysis: McPheeAnalysis,
        suggestionsLimit: Int,
        checkCancelled: () -> Unit = {},
    ): List<MappedSpellSpan> {
        if (text.isEmpty()) return emptyList()
        checkCancelled()
        val limit = suggestionsLimit.coerceIn(0, MAX_ANDROID_SUGGESTIONS)

        val candidates = ArrayList<CandidateSpan>(analysis.issues.size)
        var issueIter = 0
        for (issue in analysis.issues) {
            if ((++issueIter and 0x3F) == 0) checkCancelled()
            // Repetitions stay author-choice in the keyboard panel; never underline as typos/grammar.
            val (kind, priority) = when (issue.category) {
                McPheeIssueCategory.SPELLING -> SpellSpanKind.TYPO to 0
                McPheeIssueCategory.GRAMMAR -> SpellSpanKind.GRAMMAR to 1
                McPheeIssueCategory.STYLE -> SpellSpanKind.GRAMMAR to 1
                McPheeIssueCategory.UNKNOWN_WORD -> SpellSpanKind.TYPO to 2
                McPheeIssueCategory.CULTURE -> SpellSpanKind.GRAMMAR to 3
                McPheeIssueCategory.CAPITALIZATION -> SpellSpanKind.GRAMMAR to 4
                McPheeIssueCategory.PUNCTUATION -> SpellSpanKind.GRAMMAR to 5
                McPheeIssueCategory.CAPS_STYLE -> SpellSpanKind.GRAMMAR to 6
                McPheeIssueCategory.DOUBLE_SPACE -> SpellSpanKind.GRAMMAR to 7
                McPheeIssueCategory.ECHO,
                McPheeIssueCategory.OBSCURE_REPEAT,
                McPheeIssueCategory.OTHER,
                -> continue
            }

            val best = issue.bestFix
            val (spanStart, spanEnd) = if (
                best != null &&
                best.start >= 0 &&
                best.end > best.start &&
                best.end <= text.length
            ) {
                best.start to best.end
            } else {
                issue.start to issue.end
            }
            if (spanStart < 0 || spanEnd <= spanStart || spanEnd > text.length) continue

            // Filter suggestions to the exact replacement span so single-word sub-fixes never replace a region span.
            val ordered = linkedSetOf<String>()
            if (best != null && best.start == spanStart && best.end == spanEnd && best.to.isNotEmpty()) {
                ordered.add(best.to)
            }
            for (fix in issue.suggestions) {
                if (fix.start == spanStart && fix.end == spanEnd && fix.to.isNotEmpty()) {
                    ordered.add(fix.to)
                }
            }
            val suggestions = ordered.take(limit)
            if (kind == SpellSpanKind.GRAMMAR && suggestions.isEmpty()) continue

            val hasRecommended = best != null &&
                best.automatic &&
                best.start == spanStart &&
                best.end == spanEnd &&
                suggestions.isNotEmpty()

            candidates.add(
                CandidateSpan(
                    start = spanStart,
                    end = spanEnd,
                    priority = priority,
                    span = MappedSpellSpan(
                        offset = spanStart,
                        length = spanEnd - spanStart,
                        kind = kind,
                        hasRecommended = hasRecommended,
                        suggestions = suggestions,
                    ),
                ),
            )
        }

        checkCancelled()
        val sortedCandidates = candidates.sortedWith(
            compareBy<CandidateSpan>({ it.priority }, { it.start }, { -(it.end - it.start) }),
        )
        // Disjoint interval index: O(log N) overlap rejection per candidate instead of O(N^2).
        val acceptedByStart = TreeMap<Int, Int>()
        val acceptedErrors = ArrayList<CandidateSpan>(sortedCandidates.size)
        var candIter = 0
        for (cand in sortedCandidates) {
            if ((++candIter and 0x3F) == 0) checkCancelled()
            val floor = acceptedByStart.floorEntry(cand.start)
            if (floor != null && floor.value > cand.start) continue
            val ceil = acceptedByStart.ceilingEntry(cand.start)
            if (ceil != null && ceil.key < cand.end) continue
            acceptedByStart[cand.start] = cand.end
            acceptedErrors.add(cand)
        }

        val errCount = acceptedByStart.size
        val errStarts = IntArray(errCount)
        val errEnds = IntArray(errCount)
        var idx = 0
        for (entry in acceptedByStart.entries) {
            errStarts[idx] = entry.key
            errEnds[idx] = entry.value
            idx++
        }

        val result = ArrayList<MappedSpellSpan>(acceptedErrors.size + 16)
        for (c in acceptedErrors) {
            result.add(c.span)
        }

        // Two-pointer sweep over sorted disjoint error intervals: O(N + M) for word spans.
        var errIdx = 0
        var wordIter = 0
        for (match in WORD_REGEX.findAll(text)) {
            if ((++wordIter and 0x3F) == 0) checkCancelled()
            val wStart = match.range.first
            val wEnd = match.range.last + 1
            while (errIdx < errCount && errEnds[errIdx] <= wStart) {
                errIdx++
            }
            if (errIdx < errCount && errStarts[errIdx] < wEnd) continue
            result.add(
                MappedSpellSpan(
                    offset = wStart,
                    length = wEnd - wStart,
                    kind = SpellSpanKind.VALID,
                    hasRecommended = false,
                    suggestions = emptyList(),
                ),
            )
        }

        if (result.isEmpty()) {
            return listOf(
                MappedSpellSpan(
                    offset = 0,
                    length = text.length,
                    kind = SpellSpanKind.VALID,
                    hasRecommended = false,
                    suggestions = emptyList(),
                ),
            )
        }

        return result.sortedBy { it.offset }
    }

    fun mapSingleWord(
        word: String,
        analysis: McPheeAnalysis,
        suggestionsLimit: Int,
        checkCancelled: () -> Unit = {},
    ): MappedSpellSpan {
        if (word.isEmpty()) {
            return MappedSpellSpan(0, 0, SpellSpanKind.VALID, hasRecommended = false, emptyList())
        }
        val spans = mapSentence(word, analysis, suggestionsLimit, checkCancelled = checkCancelled)
        return spans.firstOrNull { it.kind == SpellSpanKind.TYPO }
            ?: spans.firstOrNull { it.kind != SpellSpanKind.VALID }
            ?: MappedSpellSpan(0, word.length, SpellSpanKind.VALID, hasRecommended = false, emptyList())
    }
}
