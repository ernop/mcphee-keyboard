package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import java.util.Locale
import kotlin.math.ln

/**
 * Pure-Kotlin on-device personal language and error model trained strictly from the user's own
 * local typing telemetry (`typing_sessions.final_text` and `correction_events`).
 *
 * Verified words train unigrams and bigrams. Unknown words need three independent sessions,
 * plus varied contexts or an applied undo, before becoming actual local candidates. A retained
 * manual correction vetoes the spelling, and retained automatic corrections must be outnumbered
 * by sessions whose recorded text contains it. Reverts cancel the referenced operation, not every occurrence of the pair.
 */
class PersonalTypingModel private constructor(
    private val unigramCounts: Map<String, Int>,
    private val bigramCounts: Map<String, Map<String, Int>>,
    private val charConfusions: IntArray, // 26 * 26: [typed * 26 + target]
    private val verifiedCorrections: Map<String, Pair<String, Int>>,
    /** Recomputed from telemetry, never copied to the persistent user dictionary. */
    val learnedWords: Set<String>,
    val sessionCount: Int,
    val totalTokens: Int,
) {
    val isReady: Boolean get() = totalTokens > 0 || verifiedCorrections.isNotEmpty() || charConfusionTotal > 0

    private val charConfusionTotal: Int = charConfusions.sum()

    /** Bayesian log-boost (in score bits to subtract) for words the user actually writes. */
    fun unigramBoostBits(wordLower: String): Float {
        val c = unigramCounts[wordLower] ?: return 0f
        if (c <= 0) return 0f
        return (ln(1.0 + c.toDouble()).toFloat() * 0.52f).coerceAtMost(MAX_UNIGRAM_BOOST)
    }

    /** Bayesian log-boost (in score bits to subtract) for `(prevLower, wordLower)` pairs the user writes. */
    fun bigramBoostBits(prevLower: String?, wordLower: String): Float {
        if (prevLower.isNullOrEmpty()) return 0f
        val nextMap = bigramCounts[prevLower] ?: return 0f
        val c = nextMap[wordLower] ?: return 0f
        if (c <= 0) return 0f
        return (ln(1.0 + c.toDouble()).toFloat() * 0.85f).coerceAtMost(MAX_BIGRAM_BOOST)
    }

    /** Top next-word predictions learned from the user's own phrasing. */
    fun topNextWords(prevLower: String?, limit: Int = 3): List<String> {
        if (prevLower.isNullOrEmpty() || limit <= 0) return emptyList()
        val nextMap = bigramCounts[prevLower] ?: return emptyList()
        if (nextMap.isEmpty()) return emptyList()
        return nextMap.entries
            .asSequence()
            .filter { it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    /**
     * Smooth substitution-cost discount (in score bits) when the user frequently mistypes
     * [typedChar] instead of [targetChar]. Generalizes across every word in the dictionary.
     */
    fun substitutionCostDiscount(typedChar: Char, targetChar: Char): Float {
        val t = typedChar.lowercaseChar()
        val g = targetChar.lowercaseChar()
        if (t !in 'a'..'z' || g !in 'a'..'z' || t == g) return 0f
        val count = charConfusions[(t - 'a') * 26 + (g - 'a')]
        if (count <= 0) return 0f
        return ((count.toFloat() / (count + 3f)) * 0.65f).coerceAtMost(MAX_CONFUSION_DISCOUNT)
    }

    /** Verified personal typo -> target pair (with acceptance count), or null if unseen/reverted. */
    fun verifiedCorrection(rawLower: String): Pair<String, Int>? = verifiedCorrections[rawLower]

    data class CorrectionSample(
        val kind: String,
        val beforeWord: String?,
        val afterWord: String?,
        val operationId: String? = null,
        val targetOperationId: String? = null,
        val outcome: String = "applied",
    )

    enum class TextSource {
        /**
         * User-authored draft (`enter_send`, `clear_all`, or unsent live text at close). Rows that
         * share a `message_id` are one message: only its last recorded text counts.
         */
        DRAFT_COMMIT,
        /** Pre-fix `draft_commits(trigger='session_close')` row that may echo a prior `enter_send`. */
        LEGACY_SESSION_CLOSE_DRAFT,
        /** Session-end `typing_sessions.final_text` mirror (only counted when not already in drafts). */
        SESSION_FINAL_TEXT,
    }

    class Builder(
        private val isVerifiedWord: (String) -> Boolean,
    ) {
        private data class PendingCorrection(
            val kind: String,
            val beforeLow: String,
            val afterDisplay: String,
            val afterLow: String,
            val operationId: String?,
        )

        private val sessionUnigramCounts = HashMap<String, Int>(1024)
        private class Evidence {
            val sessions = HashSet<Long>()
            val contexts = HashSet<Pair<String?, String?>>()
        }

        private val unknown = HashMap<String, Evidence>()
        private val lastDraftBySession = HashMap<Long, String>()
        private val latestDraftByMessage = LinkedHashMap<String, Pair<Long, String>>()
        private val distinctSessions = HashSet<Long>()
        private val bigramCounts = HashMap<String, HashMap<String, Int>>(1024)
        private val pendingAccepts = ArrayList<PendingCorrection>()
        private val revertedOperationIds = HashSet<String>()
        private val legacyRevertPairCounts = HashMap<Pair<String, String>, Int>()
        private var syntheticSessionSeq = 0L
        private var sessionTotalTokens = 0

        /**
         * Adds a session's committed text.
         *
         * - [TextSource.DRAFT_COMMIT] entries for separate messages within one [sessionId] are ALL
         *   counted so legitimate repeated messages (e.g. sending "sounds good" twice in one chat
         *   session) preserve their real unigram/bigram counts, while still counting as ONE
         *   distinct session toward the 3-session unknown-word promotion threshold.
         * - [TextSource.DRAFT_COMMIT] entries sharing a [messageId] are ONE message (a send the
         *   editor rejected, a Search/Next that kept its text, then the unsent text at close):
         *   only the last recorded text for that message counts. Rows without a [messageId]
         *   (pre-v5 telemetry) each count, as before.
         * - [TextSource.LEGACY_SESSION_CLOSE_DRAFT] and [TextSource.SESSION_FINAL_TEXT] skip only
         *   when they mirror the session's immediately preceding recorded draft, preventing
         *   double-counting across `draft_commits` and `typing_sessions.final_text`.
         */
        fun addSessionText(
            finalText: String?,
            sessionId: Long? = null,
            source: TextSource = TextSource.DRAFT_COMMIT,
            messageId: String? = null,
        ) {
            if (finalText.isNullOrBlank()) return
            val trimmed = finalText.trim()
            if (trimmed.isEmpty()) return
            val realSid = sessionId != null && sessionId > 0L
            val sidKey = if (realSid) {
                sessionId
            } else {
                --syntheticSessionSeq
            }
            val previous = if (realSid) lastDraftBySession.put(sidKey, trimmed) else null
            val fromClose = source != TextSource.DRAFT_COMMIT
            if (fromClose && previous == trimmed) return
            // A session's focus-time message ID may already belong to an earlier send.
            val msgKey = messageId?.trim()?.takeIf { it.isNotEmpty() && !(fromClose && previous != null) }
            if (msgKey != null) {
                latestDraftByMessage[msgKey] = sidKey to trimmed
                return
            }
            countText(trimmed, sidKey)
        }

        private fun countText(trimmed: String, sidKey: Long) {
            val tokens = extractCleanTokens(McPheeSpec.get().coreExclusionRegex.replace(trimmed, " "))
            if (tokens.isEmpty()) return
            distinctSessions.add(sidKey)
            var prevVerified: String? = null
            for ((i, tok) in tokens.withIndex()) {
                val verified = isVerifiedWord(tok)
                if (verified) {
                    sessionUnigramCounts[tok] = (sessionUnigramCounts[tok] ?: 0) + 1
                    sessionTotalTokens++
                    if (prevVerified != null) {
                        val nextMap = bigramCounts.getOrPut(prevVerified) { HashMap() }
                        nextMap[tok] = (nextMap[tok] ?: 0) + 1
                    }
                    prevVerified = tok
                } else {
                    if (tok.length >= 3 && tok.all { it in 'a'..'z' } &&
                        tok !in LexiconConstants.WEB_TYPO_TOKENS && !MASH.containsMatchIn(tok)
                    ) {
                        val evidence = unknown.getOrPut(tok) { Evidence() }
                        evidence.sessions.add(sidKey)
                        evidence.contexts.add(tokens.getOrNull(i - 1) to tokens.getOrNull(i + 1))
                    }
                    prevVerified = null
                }
            }
        }

        fun addCorrection(sample: CorrectionSample) {
            if (sample.outcome != "applied") return
            val opId = sample.operationId?.trim()?.takeIf { it.isNotEmpty() }
            val targetOpId = sample.targetOperationId?.trim()?.takeIf { it.isNotEmpty() }

            if (sample.kind in REVERT_KINDS) {
                if (targetOpId != null) {
                    // Causal v2 revert: cancels ONLY the specific reverted operation_id,
                    // never imposing a permanent global ban across unrelated history.
                    revertedOperationIds.add(targetOpId)
                    return
                }
                val before = sample.beforeWord?.trim()?.replace('\u2019', '\'')?.lowercase(Locale.US)
                val afterLow = sample.afterWord?.trim()?.replace('\u2019', '\'')?.lowercase(Locale.US)
                if (!before.isNullOrEmpty() && !afterLow.isNullOrEmpty()) {
                    val unordered = canonicalUnorderedPair(before, afterLow)
                    legacyRevertPairCounts[unordered] = (legacyRevertPairCounts[unordered] ?: 0) + 1
                }
                return
            }

            val before = sample.beforeWord?.trim()?.replace('\u2019', '\'')?.lowercase(Locale.US)
            val after = sample.afterWord?.trim()?.replace('\u2019', '\'')
            val afterLow = after?.lowercase(Locale.US)
            if (before.isNullOrEmpty() || after.isNullOrEmpty() || afterLow.isNullOrEmpty()) return

            when (sample.kind) {
                "tap_suggestion_accepted",
                "backward_fix_accepted",
                "backward_alt_accepted",
                "issue_chip_accepted",
                "panel_fix_accepted",
                "auto_correct",
                "erased_retype",
                -> {
                    if (before == afterLow) return
                    pendingAccepts.add(
                        PendingCorrection(
                            kind = sample.kind,
                            beforeLow = before,
                            afterDisplay = after,
                            afterLow = afterLow,
                            operationId = opId,
                        ),
                    )
                }
            }
        }

        private fun canonicalUnorderedPair(a: String, b: String): Pair<String, String> =
            if (a <= b) a to b else b to a

        private fun recordCharConfusion(charConfusions: IntArray, typed: Char, target: Char) {
            if (typed in 'a'..'z' && target in 'a'..'z' && typed != target) {
                charConfusions[(typed - 'a') * 26 + (target - 'a')]++
            }
        }

        fun build(): PersonalTypingModel {
            for ((sidKey, text) in latestDraftByMessage.values) countText(text, sidKey)
            latestDraftByMessage.clear()
            val unigramCounts = HashMap<String, Int>(sessionUnigramCounts.size + 64)
            unigramCounts.putAll(sessionUnigramCounts)
            var totalTokens = sessionTotalTokens
            val charConfusions = IntArray(26 * 26)
            val pairAccepts = HashMap<String, HashMap<String, Int>>()
            val remainingLegacyReverts = HashMap(legacyRevertPairCounts)
            val restored = HashSet<String>()
            val manuallyCorrected = HashSet<String>()
            val keptAutoCorrections = HashMap<String, Int>()

            for (entry in pendingAccepts) {
                if (entry.operationId != null) {
                    if (entry.operationId in revertedOperationIds) {
                        if (entry.kind == "auto_correct") restored.add(entry.beforeLow)
                        continue
                    }
                } else {
                    // Legacy pre-v2 unlinked rows: cancel 1-for-1 instead of permanently banning a pair.
                    val key = canonicalUnorderedPair(entry.beforeLow, entry.afterLow)
                    val rem = remainingLegacyReverts[key] ?: 0
                    if (rem > 0) {
                        if (rem == 1) remainingLegacyReverts.remove(key) else remainingLegacyReverts[key] = rem - 1
                        continue
                    }
                }

                if (isVerifiedWord(entry.afterLow)) {
                    unigramCounts[entry.afterLow] = (unigramCounts[entry.afterLow] ?: 0) + 1
                    totalTokens++
                }

                val before = entry.beforeLow
                val afterLow = entry.afterLow
                if (before.length == afterLow.length && before.length in 2..20) {
                    var diffs = 0
                    var p1 = -1
                    var p2 = -1
                    for (i in before.indices) {
                        if (before[i] != afterLow[i]) {
                            diffs++
                            if (diffs == 1) p1 = i
                            else if (diffs == 2) p2 = i
                            else break
                        }
                    }
                    if (diffs == 1) {
                        recordCharConfusion(charConfusions, before[p1], afterLow[p1])
                    } else if (diffs == 2 && !(p2 == p1 + 1 && before[p1] == afterLow[p2] && before[p2] == afterLow[p1])) {
                        recordCharConfusion(charConfusions, before[p1], afterLow[p1])
                        recordCharConfusion(charConfusions, before[p2], afterLow[p2])
                    }
                }

                if (!isVerifiedWord(before) && isVerifiedWord(afterLow)) {
                    if (entry.kind == "auto_correct") {
                        keptAutoCorrections[before] = (keptAutoCorrections[before] ?: 0) + 1
                    } else {
                        manuallyCorrected.add(before)
                    }
                    val targets = pairAccepts.getOrPut(before) { HashMap() }
                    targets[entry.afterDisplay] = (targets[entry.afterDisplay] ?: 0) + 1
                }
            }

            val learned = HashSet<String>()
            for ((tok, evidence) in unknown) {
                val count = evidence.sessions.size
                // Each kept automatic correction is a vote that the spelling is a typo. Sessions, not
                // occurrences, so several recorded snapshots of one message cannot outvote them.
                if (count < 3 || tok in manuallyCorrected || count <= (keptAutoCorrections[tok] ?: 0)) continue
                unigramCounts[tok] = count
                totalTokens += count
                if (evidence.contexts.size > 1 || tok in restored) {
                    learned.add(tok)
                    pairAccepts.remove(tok)
                }
            }

            val verifiedPairs = HashMap<String, Pair<String, Int>>(pairAccepts.size)
            for ((beforeLow, targetCounts) in pairAccepts) {
                var bestTarget: String? = null
                var bestCount = 0
                for ((target, count) in targetCounts) {
                    if (count > bestCount) {
                        bestCount = count
                        bestTarget = target
                    }
                }
                if (bestTarget != null && bestCount > 0) {
                    verifiedPairs[beforeLow] = bestTarget to bestCount
                }
            }

            return PersonalTypingModel(
                unigramCounts = unigramCounts,
                bigramCounts = bigramCounts.mapValues { HashMap(it.value) },
                charConfusions = charConfusions,
                verifiedCorrections = verifiedPairs,
                learnedWords = learned,
                sessionCount = distinctSessions.size,
                totalTokens = totalTokens,
            )
        }
    }

    companion object {
        val EMPTY = PersonalTypingModel(
            unigramCounts = emptyMap(),
            bigramCounts = emptyMap(),
            charConfusions = IntArray(26 * 26),
            verifiedCorrections = emptyMap(),
            learnedWords = emptySet(),
            sessionCount = 0,
            totalTokens = 0,
        )

        private val MASH = Regex("""(.)\1\1""")
        private const val MAX_UNIGRAM_BOOST = 2.4f
        private const val MAX_BIGRAM_BOOST = 2.6f
        private const val MAX_CONFUSION_DISCOUNT = 0.65f
        private val REVERT_KINDS = setOf(
            "auto_correct_reverted",
            "suggestion_reverted",
            "capitalize_reverted",
            "edit_undone",
            "swipe_reverted",
        )

        internal fun extractCleanTokens(text: String): List<String> {
            val out = ArrayList<String>(16)
            var i = 0
            val n = text.length
            while (i < n) {
                while (i < n && !isTokenChar(text[i])) i++
                val start = i
                while (i < n && isTokenChar(text[i])) i++
                if (i > start) {
                    val raw = text.substring(start, i)
                        .replace('\u2019', '\'')
                        .trim('\'')
                        .lowercase(Locale.US)
                    if (raw.isNotEmpty() && raw.any { it in 'a'..'z' }) {
                        out.add(raw)
                    }
                }
            }
            return out
        }

        private fun isTokenChar(ch: Char): Boolean =
            (ch in 'a'..'z') || (ch in 'A'..'Z') || ch == '\'' || ch == '\u2019'
    }
}
