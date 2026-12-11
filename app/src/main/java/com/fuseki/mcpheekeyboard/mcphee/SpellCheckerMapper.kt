package com.fuseki.mcpheekeyboard.mcphee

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
    ): List<MappedSpellSpan> {
        if (text.isEmpty()) return emptyList()
        val limit = suggestionsLimit.coerceIn(0, MAX_ANDROID_SUGGESTIONS)

        val candidates = mutableListOf<CandidateSpan>()
        for (issue in analysis.issues) {
            // Repetitions stay author-choice in the keyboard panel; never underline as typos/grammar.
            if (issue.kind == "echo" || issue.kind == "obscure") continue

            val (kind, priority) = when {
                issue.kind == "word" && issue.classification == "misspelled" -> SpellSpanKind.TYPO to 0
                issue.kind == "word" && issue.classification == "unknown" -> SpellSpanKind.TYPO to 1
                issue.kind == "culture" -> SpellSpanKind.GRAMMAR to 2
                issue.kind == "capitalization" -> SpellSpanKind.GRAMMAR to 3
                issue.kind == "caps" -> SpellSpanKind.GRAMMAR to 4
                issue.kind == "doublespace" -> SpellSpanKind.GRAMMAR to 5
                else -> continue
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

        val sortedCandidates = candidates.sortedWith(
            compareBy<CandidateSpan>({ it.priority }, { it.start }, { -(it.end - it.start) }),
        )
        val acceptedErrors = mutableListOf<CandidateSpan>()
        for (cand in sortedCandidates) {
            if (acceptedErrors.none { rangesOverlap(it.start, it.end, cand.start, cand.end) }) {
                acceptedErrors.add(cand)
            }
        }

        val result = mutableListOf<MappedSpellSpan>()
        for (c in acceptedErrors) {
            result.add(c.span)
        }

        for (match in WORD_REGEX.findAll(text)) {
            val wStart = match.range.first
            val wEnd = match.range.last + 1
            if (acceptedErrors.none { rangesOverlap(it.start, it.end, wStart, wEnd) }) {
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
    ): MappedSpellSpan {
        if (word.isEmpty()) {
            return MappedSpellSpan(0, 0, SpellSpanKind.VALID, hasRecommended = false, emptyList())
        }
        val spans = mapSentence(word, analysis, suggestionsLimit)
        return spans.firstOrNull { it.kind == SpellSpanKind.TYPO }
            ?: spans.firstOrNull { it.kind != SpellSpanKind.VALID }
            ?: MappedSpellSpan(0, word.length, SpellSpanKind.VALID, hasRecommended = false, emptyList())
    }

    private fun rangesOverlap(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Boolean =
        aStart < bEnd && bStart < aEnd
}
