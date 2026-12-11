package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.ContractionSpec
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import java.util.Arrays
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

data class TapSuggestion(
    val word: String,
    val autoCommit: Boolean,
    val kind: Kind,
) {
    enum class Kind {
        CONTRACTION,
        CORRECTION,
        SPLIT,
        COMPLETION,
        LITERAL,
    }
}

data class ActiveWordSlice(
    val word: String,
    val previousWord: String?,
)

/**
 * Pure-Kotlin live tap suggester combining curated contraction recovery, 2D key-hit coordinates,
 * edit-1 corrections, spacebar-miss splits, bigram language priors, and prefix completions.
 */
class TapWordSuggester private constructor(
    private val entryByLower: HashMap<String, LexEntry>,
    private val wordToId: HashMap<String, Int>,
    private val byLength: Array<Array<LexEntry>>,
    private val byFirstLetter: Array<Array<LexEntry>>,
    private val byFirstTwoLetters: Array<Array<LexEntry>>,
    private val bigrams: SwipeBigramTable,
) {

    private class LexEntry(
        val lower: String,
        val display: String,
        val rank: Int,
        val wordId: Int,
        val mask: Int,
    )

    private class UserOverlay(
        val customLowerToDisplay: Map<String, String>,
        val ignoredLower: Set<String>,
    ) {
        companion object {
            val EMPTY = UserOverlay(emptyMap(), emptySet())
        }
    }

    private class ScoredCand(
        var display: String,
        var normLower: String,
        var kind: TapSuggestion.Kind,
        var score: Float,
        var autoEligible: Boolean,
        var isCurated: Boolean,
    )

    private class OsaScratch {
        val r0 = IntArray(MAX_SPATIAL_LEN + 4)
        val r1 = IntArray(MAX_SPATIAL_LEN + 4)
        val r2 = IntArray(MAX_SPATIAL_LEN + 4)
        val countScratch = IntArray(26)
    }

    private val scratchLocal = ThreadLocal.withInitial { OsaScratch() }

    @Volatile
    private var userOverlay: UserOverlay = UserOverlay.EMPTY

    fun updateUserLists(customWords: Collection<String>, ignoredWords: Collection<String>) {
        val customMap = LinkedHashMap<String, String>(customWords.size)
        for (raw in customWords) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val low = trimmed.replace('\u2019', '\'').lowercase(Locale.US)
            customMap.putIfAbsent(low, trimmed)
        }
        val ignoredSet = HashSet<String>(ignoredWords.size)
        for (raw in ignoredWords) {
            val low = raw.trim().replace('\u2019', '\'').lowercase(Locale.US)
            if (low.isNotEmpty()) ignoredSet.add(low)
        }
        userOverlay = UserOverlay(customMap, ignoredSet)
    }

    /**
     * O(1) fast-path check for Space/punctuation commits: returns false whenever [rawWord]
     * cannot possibly trigger an automatic replacement, avoiding any lexicon scan on valid words.
     */
    fun needsBoundaryAutoCorrectCheck(
        rawWord: String,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
    ): Boolean {
        if (rawWord.isEmpty()) return false
        val lower = rawWord.replace('\u2019', '\'').lowercase(Locale.US)
        if (lower == "i") {
            return rawWord != "I" && profile != "casual" && !sessionReverted.contains("i")
        }
        var letterCount = 0
        var hasLower = false
        for (k in 0 until rawWord.length) {
            val ch = rawWord[k]
            if (ch.isLetter()) {
                letterCount++
                if (ch.isLowerCase()) hasLower = true
            }
        }
        if (letterCount == 0) return false
        if (letterCount >= 2 && !hasLower) return false
        if (sessionReverted.contains(lower)) return false
        val overlay = userOverlay
        if (overlay.customLowerToDisplay.containsKey(lower) || overlay.ignoredLower.contains(lower)) {
            return false
        }
        if (CURATED_AUTO_MAP.containsKey(lower)) return true
        if (entryByLower.containsKey(lower)) return false
        return lower.length >= 2
    }

    /**
     * Boundary-only suggestion lookup for Space/punctuation auto-correct.
     * Skips prefix completions and real-word neighbors since neither can auto-commit.
     */
    fun suggestForBoundary(
        rawWord: String,
        previousWord: String? = null,
        tapPoints: List<SwipePoint?>? = null,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
        maxResults: Int = 4,
    ): List<TapSuggestion> = suggestInternal(
        rawWord = rawWord,
        previousWord = previousWord,
        tapPoints = tapPoints,
        profile = profile,
        sessionReverted = sessionReverted,
        recentContextWords = emptySet(),
        maxResults = maxResults,
        includeCompletions = false,
        includeRealWordNeighbors = false,
    )

    fun suggest(
        rawWord: String,
        previousWord: String? = null,
        tapPoints: List<SwipePoint?>? = null,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
        recentContextWords: Set<String> = emptySet(),
        maxResults: Int = 4,
    ): List<TapSuggestion> = suggestInternal(
        rawWord = rawWord,
        previousWord = previousWord,
        tapPoints = tapPoints,
        profile = profile,
        sessionReverted = sessionReverted,
        recentContextWords = recentContextWords,
        maxResults = maxResults,
        includeCompletions = true,
        includeRealWordNeighbors = true,
    )

    private fun suggestInternal(
        rawWord: String,
        previousWord: String?,
        tapPoints: List<SwipePoint?>?,
        profile: String,
        sessionReverted: Set<String>,
        recentContextWords: Set<String>,
        maxResults: Int,
        includeCompletions: Boolean,
        includeRealWordNeighbors: Boolean,
    ): List<TapSuggestion> {
        if (rawWord.isEmpty() || maxResults <= 0) return emptyList()

        val lower = rawWord.replace('\u2019', '\'').lowercase(Locale.US)
        val letterCount = rawWord.count { it.isLetter() }
        if (letterCount == 0) return emptyList()

        val isAllCaps = letterCount >= 2 && rawWord.none { it.isLetter() && it.isLowerCase() }
        val overlay = userOverlay
        val isCustomWord = overlay.customLowerToDisplay.containsKey(lower)
        val isIgnoredWord = overlay.ignoredLower.contains(lower)
        val isUserWord = isCustomWord || isIgnoredWord
        val knownEntry = entryByLower[lower]
        val isKnownWord = isUserWord || knownEntry != null

        val prevNorm = previousWord?.replace('\u2019', '\'')?.lowercase(Locale.US)
        val prevId = prevNorm?.let { wordToId[it] ?: wordToId[it.replace("'", "")] } ?: -1

        val cands = LinkedHashMap<String, ScoredCand>(24)
        fun push(
            display: String,
            kind: TapSuggestion.Kind,
            score: Float,
            autoEligible: Boolean,
            isCurated: Boolean = false,
        ) {
            val norm = display.replace('\u2019', '\'').lowercase(Locale.US)
            val existing = cands[norm]
            if (existing == null) {
                cands[norm] = ScoredCand(display, norm, kind, score, autoEligible, isCurated)
            } else {
                val preserveCorrectionKind =
                    kind == TapSuggestion.Kind.COMPLETION && existing.kind != TapSuggestion.Kind.COMPLETION
                if (score < existing.score) {
                    existing.score = score
                    existing.display = display
                    if (!preserveCorrectionKind) {
                        existing.kind = kind
                    }
                }
                existing.autoEligible = existing.autoEligible || autoEligible
                existing.isCurated = existing.isCurated || isCurated
            }
        }

        // 1. Standalone lowercase "i"
        if (lower == "i") {
            if (rawWord == "I") return emptyList()
            val canAuto = profile != "casual" && !sessionReverted.contains("i")
            return listOf(TapSuggestion(word = "I", autoCommit = canAuto, kind = TapSuggestion.Kind.CORRECTION))
        }

        // 2. Curated contractions and classic finger slips
        val curated = CURATED_AUTO_MAP[lower]
        if (curated != null && !isUserWord) {
            val styled = styleCandidate(rawWord, curated)
            val targetEntry = entryByLower[curated.lowercase(Locale.US)]
            val rank = targetEntry?.rank ?: 250
            val wid = targetEntry?.wordId ?: -1
            val kind = when {
                styled.indexOf('\'') >= 0 || styled.indexOf('\u2019') >= 0 -> TapSuggestion.Kind.CONTRACTION
                styled.indexOf(' ') >= 0 -> TapSuggestion.Kind.SPLIT
                else -> TapSuggestion.Kind.CORRECTION
            }
            push(styled, kind, lmBits(rank, wid, prevId) - 4.5f, autoEligible = true, isCurated = true)
            if (isKnownWord && (lower == "cant" || lower == "wont")) {
                push(rawWord, TapSuggestion.Kind.LITERAL, lmBits(knownEntry!!.rank, knownEntry.wordId, prevId) + 0.5f, autoEligible = false)
            }
        }

        // 3. Valid words with high-frequency apostrophe contractions ("its"/"it's", "ill"/"I'll", "id"/"I'd", ...)
        val ambiguousSpec = AMBIGUOUS_CONTRACTIONS[lower]
        if (ambiguousSpec != null && !isUserWord && knownEntry != null) {
            val contrStyled = styleCandidate(rawWord, ambiguousSpec.display)
            var litScore = lmBits(knownEntry.rank, knownEntry.wordId, prevId)
            var contrScore = lmBits(ambiguousSpec.rank, wordToId[ambiguousSpec.letters] ?: -1, prevId)
            when {
                prevNorm != null && prevNorm in PREV_CONTRACTION_CUES -> contrScore -= 3.2f
                prevNorm != null && prevNorm in PREV_LITERAL_CUES -> litScore -= 2.8f
                else -> litScore -= 0.7f
            }
            push(rawWord, TapSuggestion.Kind.LITERAL, litScore - 2.0f, autoEligible = false)
            push(contrStyled, TapSuggestion.Kind.CONTRACTION, contrScore - 2.0f, autoEligible = false)
        }

        val hasTapPoints = tapPoints != null &&
            tapPoints.size == rawWord.length &&
            tapPoints.all { it != null }
        val isAsciiLetters = lower.all { it in 'a'..'z' }
        val tapDistSq = if (hasTapPoints && isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            buildTapDistSqTable(tapPoints, lower.length)
        } else {
            null
        }

        // 4. Spatial touch-coordinate, unrestricted OSA<=2 typos, and real-word neighbor surfacing
        if (isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            if (hasTapPoints && tapDistSq != null) {
                scoreSpatialNeighbors(
                    rawWord = rawWord,
                    lower = lower,
                    tapPoints = tapPoints,
                    tapDistSq = tapDistSq,
                    prevId = prevId,
                    isUserWord = isUserWord,
                    push = ::push,
                )
                if (!isKnownWord) {
                    addUnrestrictedOsaCandidates(
                        rawWord = rawWord,
                        lower = lower,
                        prevId = prevId,
                        tapDistSq = tapDistSq,
                        hasTapPoints = true,
                        skipSameLenSub = true,
                        push = ::push,
                    )
                } else if (includeRealWordNeighbors && knownEntry != null && !isUserWord && curated == null && ambiguousSpec == null) {
                    val litFloor = (cands[lower]?.score ?: lmBits(knownEntry.rank, knownEntry.wordId, prevId)) + 0.35f
                    addRealWordNeighbors(
                        rawWord = rawWord,
                        lower = lower,
                        knownEntry = knownEntry,
                        prevId = prevId,
                        allowSameLength = false,
                        litFloorScore = litFloor,
                        push = ::push,
                    )
                }
            } else if (!isKnownWord) {
                addUnrestrictedOsaCandidates(
                    rawWord = rawWord,
                    lower = lower,
                    prevId = prevId,
                    tapDistSq = null,
                    hasTapPoints = false,
                    skipSameLenSub = false,
                    push = ::push,
                )
            } else if (includeRealWordNeighbors && knownEntry != null && !isUserWord && curated == null && ambiguousSpec == null) {
                val litScore = lmBits(knownEntry.rank, knownEntry.wordId, prevId) -
                    if (knownEntry.rank <= REAL_WORD_COMMON_RANK) 2.2f else 1.6f
                push(rawWord, TapSuggestion.Kind.LITERAL, litScore, autoEligible = false)
                addRealWordNeighbors(
                    rawWord = rawWord,
                    lower = lower,
                    knownEntry = knownEntry,
                    prevId = prevId,
                    allowSameLength = true,
                    litFloorScore = litScore + 0.35f,
                    push = ::push,
                )
            }
        }

        // 5. Missing apostrophes, stripped contractions, and custom dictionary recovery
        if (!isKnownWord && isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            addMissingApostropheAndCustomCandidates(rawWord, lower, prevId, overlay, ::push)
        }

        // 6. Missing spacebar & bottom-row fat-finger splits
        if (!isKnownWord && isAsciiLetters && lower.length in 4..20) {
            addSpaceSplits(rawWord, lower, tapPoints, hasTapPoints, prevId, ::push)
        }

        // 7. Prefix completions (1-letter completions, document-context cache boost, and edit-1 prefix fallback)
        if (includeCompletions && isAsciiLetters && lower.length in 1..20) {
            if (lower.length == 1 && knownEntry != null) {
                push(rawWord, TapSuggestion.Kind.LITERAL, -1.0f, autoEligible = false)
            }
            addPrefixCompletions(
                rawWord = rawWord,
                lower = lower,
                prevId = prevId,
                isKnownWord = isKnownWord,
                overlay = overlay,
                recentContextWords = recentContextWords,
                push = ::push,
            )
        }

        // Keep user's custom word visible if typed closely or exact
        val customMatch = overlay.customLowerToDisplay[lower]
        if (customMatch != null) {
            push(customMatch, TapSuggestion.Kind.LITERAL, -5.0f, autoEligible = false)
        }

        if (cands.isEmpty()) return emptyList()

        val sorted = cands.values.sortedWith(
            compareBy<ScoredCand> { it.score }.thenBy { it.normLower },
        )

        val top = sorted[0]
        val second = sorted.getOrNull(1)
        val canAutoCommitBase = !isAllCaps && !isUserWord && !sessionReverted.contains(lower)
        val topAuto = if (!canAutoCommitBase || !top.autoEligible) {
            false
        } else if (top.isCurated) {
            !top.normLower.equals(lower, ignoreCase = false)
        } else {
            !isKnownWord &&
                lower.length >= 3 &&
                (top.kind == TapSuggestion.Kind.CORRECTION ||
                    top.kind == TapSuggestion.Kind.SPLIT ||
                    top.kind == TapSuggestion.Kind.CONTRACTION) &&
                (second == null || second.kind == TapSuggestion.Kind.COMPLETION || (second.score - top.score) >= 1.15f)
        }

        val out = ArrayList<TapSuggestion>(minOf(maxResults, sorted.size))
        for (i in sorted.indices) {
            if (out.size >= maxResults) break
            val item = sorted[i]
            out.add(
                TapSuggestion(
                    word = item.display,
                    autoCommit = (i == 0) && topAuto,
                    kind = item.kind,
                ),
            )
        }
        return out
    }

    private fun buildTapDistSqTable(tapPoints: List<SwipePoint?>, len: Int): FloatArray {
        val table = FloatArray(len * 26)
        for (i in 0 until len) {
            val pt = tapPoints[i]!!
            val px = pt.x
            val py = pt.y
            val base = i * 26
            for (k in 0 until 26) {
                val dx = px - SwipeGeometry.keyX(k)
                val dy = py - SwipeGeometry.keyY(k)
                table[base + k] = dx * dx + dy * dy
            }
        }
        return table
    }

    private fun scoreSpatialNeighbors(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>,
        tapDistSq: FloatArray,
        prevId: Int,
        isUserWord: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val len = lower.length
        val bucket = byLength.getOrNull(len) ?: return

        // Always score curated 1-key-neighbor targets too (e.g. "om" with 1st tap near 'i' -> "im" -> "I'm").
        for (pos in 0 until len) {
            val pt = tapPoints[pos] ?: continue
            val nearKeys = SwipeGeometry.nearestKeyIndices(pt.x, pt.y, maxRadius = 1.65f, maxCount = 5)
            for (kIdx in nearKeys) {
                val sub = ('a'.code + kIdx).toChar()
                if (sub == lower[pos]) continue
                val mutated = lower.substring(0, pos) + sub + lower.substring(pos + 1)
                val curated = CURATED_AUTO_MAP[mutated] ?: continue
                val targetEntry = entryByLower[curated.lowercase(Locale.US)]
                val rank = targetEntry?.rank ?: 250
                val wid = targetEntry?.wordId ?: -1
                val spatialSum = spatialCostForWord(lower, pos, sub, tapDistSq)
                val uni = lmBits(rank, wid, prevId)
                val apostropheExtra = if ('\'' in curated) 0.9f else 0f
                val styled = styleCandidate(rawWord, curated)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(styled, kind, spatialSum + 1.4f + apostropheExtra + uni, !isUserWord, false)
            }
        }

        // Scan same-length valid lexicon entries (up to 2 spatial substitutions within key proximity).
        val maxDiffs = if (len <= 8) 2 else 1
        val radius1Sq = 1.75f * 1.75f
        val radius2Sq = 1.6f * 1.6f
        val closeSubSq = 0.55f * 0.55f
        for (entry in bucket) {
            val w = entry.lower
            var diffs = 0
            var spatialCost = 0f
            var maxSubDistSq = 0f
            var rejected = false
            for (i in 0 until len) {
                val ch = w[i]
                if (ch !in 'a'..'z') {
                    rejected = true
                    break
                }
                val d2 = tapDistSq[i * 26 + (ch - 'a')]
                if (ch != lower[i]) {
                    diffs++
                    if (diffs > maxDiffs) {
                        rejected = true
                        break
                    }
                    val radiusLimitSq = if (maxDiffs == 2 && diffs == 2) radius2Sq else radius1Sq
                    if (d2 > radiusLimitSq) {
                        rejected = true
                        break
                    }
                    if (d2 > maxSubDistSq) maxSubDistSq = d2
                }
                spatialCost += 2.6f * d2
            }
            if (rejected) continue
            if (diffs == 0) {
                push(
                    if (w == "i") "I" else styleCandidate(rawWord, entry.display),
                    TapSuggestion.Kind.LITERAL,
                    spatialCost + lmBits(entry.rank, entry.wordId, prevId),
                    false,
                    false,
                )
            } else {
                val editPenalty = when {
                    diffs == 1 && maxSubDistSq <= closeSubSq -> 0.55f
                    diffs == 1 -> 1.15f
                    else -> 2.75f
                }
                val uni = lmBits(entry.rank, entry.wordId, prevId)
                val styled = styleCandidate(rawWord, entry.display)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(styled, kind, spatialCost + editPenalty + uni, diffs == 1 && entry.rank <= 15_000, false)
            }
        }
    }

    private fun spatialCostForWord(
        base: String,
        pos: Int,
        subChar: Char,
        tapDistSq: FloatArray,
    ): Float {
        var sum = 0f
        for (i in 0 until base.length) {
            val ch = if (i == pos) subChar else base[i]
            if (ch !in 'a'..'z') continue
            sum += 2.6f * tapDistSq[i * 26 + (ch - 'a')]
        }
        return sum
    }

    private fun addUnrestrictedOsaCandidates(
        rawWord: String,
        lower: String,
        prevId: Int,
        tapDistSq: FloatArray?,
        hasTapPoints: Boolean,
        skipSameLenSub: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val m = lower.length
        val mMask = letterBitmask(lower)
        val scratch = scratchLocal.get()!!
        val r0 = scratch.r0
        val r1 = scratch.r1
        val r2 = scratch.r2
        val countScratch = scratch.countScratch
        val minLen = maxOf(2, m - 2)
        val maxLen = minOf(MAX_SPATIAL_LEN, m + 2)

        for (targetLen in minLen..maxLen) {
            val bucket = byLength.getOrNull(targetLen) ?: continue
            val lenDiff = abs(targetLen - m)
            // Exact length-differential bitmask limits for OSA <= 2: cannot exceed len-forced ins/del budget.
            val maxAOnly = when (targetLen - m) {
                2 -> 0
                1 -> 1
                else -> 2
            }
            val maxBOnly = when (m - targetLen) {
                2 -> 0
                1 -> 1
                else -> 2
            }

            for (entry in bucket) {
                val wMask = entry.mask
                if (Integer.bitCount(mMask and wMask.inv()) > maxAOnly) continue
                if (Integer.bitCount(wMask and mMask.inv()) > maxBOnly) continue
                val w = entry.lower
                val dist = osaDistanceMax2(lower, w, r0, r1, r2)
                if (dist == 0 || dist > 2) continue

                val channelCost: Float
                val autoEligible: Boolean
                if (dist == 1) {
                    if (targetLen == m) {
                        var diffPos = -1
                        var diffs = 0
                        for (i in 0 until m) {
                            if (w[i] != lower[i]) {
                                diffs++
                                diffPos = i
                            }
                        }
                        if (diffs == 1) {
                            if (skipSameLenSub) continue
                            val kd = LexiconConstants.qwertyDistance(lower[diffPos], w[diffPos])
                            channelCost = 1.6f + 1.15f * minOf(kd, 2.5f) * minOf(kd, 2.5f)
                        } else {
                            channelCost = 2.4f + (if (hasTapPoints) 1.2f else 0f)
                        }
                    } else if (targetLen == m + 1) {
                        var pos = 0
                        while (pos < m && lower[pos] == w[pos]) pos++
                        val ch = w[pos]
                        val prevC = if (pos > 0) w[pos - 1] else '\u0000'
                        val nextC = if (pos + 1 < w.length) w[pos + 1] else '\u0000'
                        channelCost = when {
                            ch == prevC || ch == nextC -> 2.4f
                            (prevC != '\u0000' && LexiconConstants.qwertyDistance(ch, prevC) <= 1.25f) ||
                                (nextC != '\u0000' && LexiconConstants.qwertyDistance(ch, nextC) <= 1.25f) -> 3.0f
                            else -> 3.9f
                        }
                    } else {
                        var pos = 0
                        while (pos < targetLen && lower[pos] == w[pos]) pos++
                        val ch = lower[pos]
                        val prevC = if (pos > 0) lower[pos - 1] else '\u0000'
                        val nextC = if (pos + 1 < m) lower[pos + 1] else '\u0000'
                        var delCost = when {
                            ch == prevC || ch == nextC -> 2.1f
                            (prevC != '\u0000' && LexiconConstants.qwertyDistance(ch, prevC) <= 1.25f) ||
                                (nextC != '\u0000' && LexiconConstants.qwertyDistance(ch, nextC) <= 1.25f) -> 2.6f
                            else -> 3.3f
                        }
                        if (hasTapPoints && tapDistSq != null) {
                            var keptSpatial = 0f
                            var kIdx = 0
                            for (j in 0 until m) {
                                if (j == pos) continue
                                val c = w[kIdx++]
                                if (c in 'a'..'z') {
                                    keptSpatial += 2.6f * tapDistSq[j * 26 + (c - 'a')]
                                }
                            }
                            delCost += 1.2f + keptSpatial
                        }
                        channelCost = delCost
                    }
                    val maxAutoRank = if (m <= 3) REAL_WORD_COMMON_RANK else 28_000
                    autoEligible = entry.rank <= maxAutoRank
                } else {
                    val sameSet = targetLen == m && sameCharCounts(lower, w, countScratch)
                    if (!sameSet) {
                        if (m < 5 || targetLen < 4) continue
                        if (lenDiff == 2 && (m < 6 || targetLen < 5)) continue
                    } else if (m < 4) {
                        continue
                    }
                    channelCost = when {
                        sameSet -> 4.6f
                        lenDiff == 1 -> 5.7f
                        else -> 6.3f
                    } + (if (hasTapPoints) 1.0f else 0f)
                    autoEligible = entry.rank <= 5_000
                }

                val styled = styleCandidate(rawWord, entry.display)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(styled, kind, channelCost + lmBits(entry.rank, entry.wordId, prevId), autoEligible, false)
            }
        }
    }

    private fun addRealWordNeighbors(
        rawWord: String,
        lower: String,
        knownEntry: LexEntry,
        prevId: Int,
        allowSameLength: Boolean,
        litFloorScore: Float,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val m = lower.length
        val knownRank = knownEntry.rank
        if (knownRank < REAL_WORD_COMMON_RANK && prevId < 0) return

        val mMask = letterBitmask(lower)
        val knownLm = lmBits(knownRank, knownEntry.wordId, prevId)
        val scratch = scratchLocal.get()!!
        val r0 = scratch.r0
        val r1 = scratch.r1
        val r2 = scratch.r2
        val minLen = maxOf(2, m - 1)
        val maxLen = minOf(MAX_SPATIAL_LEN, m + 1)

        for (targetLen in minLen..maxLen) {
            if (!allowSameLength && targetLen == m) continue
            val bucket = byLength.getOrNull(targetLen) ?: continue
            val maxAOnly = if (targetLen > m) 1 else 2
            val maxBOnly = if (m > targetLen) 1 else 2

            for (entry in bucket) {
                if (entry.rank > REAL_WORD_COMMON_RANK) break
                val wMask = entry.mask
                if (Integer.bitCount(mMask and wMask.inv()) > maxAOnly) continue
                if (Integer.bitCount(wMask and mMask.inv()) > maxBOnly) continue
                val w = entry.lower
                if (w == lower) continue
                val dist = osaDistanceMax2(lower, w, r0, r1, r2)
                if (dist != 1) continue

                val candLm = lmBits(entry.rank, entry.wordId, prevId)
                val contextuallyFavored = prevId >= 0 && (knownLm - candLm) >= 0.85f
                val muchCommoner = knownRank >= REAL_WORD_COMMON_RANK &&
                    (knownRank >= entry.rank * 8 || contextuallyFavored)
                if (!muchCommoner && !(prevId >= 0 && (knownLm - candLm) >= 1.15f)) continue

                val channelCost = if (targetLen == m) {
                    var diffPos = -1
                    var diffs = 0
                    for (i in 0 until m) {
                        if (w[i] != lower[i]) {
                            diffs++
                            diffPos = i
                        }
                    }
                    if (diffs == 1) {
                        val kd = LexiconConstants.qwertyDistance(lower[diffPos], w[diffPos])
                        if (kd > 1.5f && !contextuallyFavored) continue
                        1.6f + 0.85f * minOf(kd, 2.0f)
                    } else {
                        2.3f
                    }
                } else {
                    2.1f
                }

                val rawScore = candLm + channelCost - (if (contextuallyFavored) 0.45f else 0f)
                val finalScore = maxOf(litFloorScore, rawScore)
                val styled = styleCandidate(rawWord, entry.display)
                push(styled, TapSuggestion.Kind.CORRECTION, finalScore, false, false)
            }
        }
    }

    private fun addMissingApostropheAndCustomCandidates(
        rawWord: String,
        lower: String,
        prevId: Int,
        overlay: UserOverlay,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        // Missing apostrophe recovery
        for (ap in 1 until lower.length) {
            val withAp = lower.substring(0, ap) + "'" + lower.substring(ap)
            val entry = entryByLower[withAp] ?: continue
            push(
                styleCandidate(rawWord, entry.display),
                TapSuggestion.Kind.CONTRACTION,
                1.8f + lmBits(entry.rank, entry.wordId, prevId),
                true,
                false,
            )
        }

        // Stripped-contraction OSA==1 recovery ("dnot" -> "don't", "youer" -> "you're")
        val scratch = scratchLocal.get()!!
        if (lower.length in 2..10) {
            val r0 = scratch.r0
            val r1 = scratch.r1
            val r2 = scratch.r2
            for (spec in LexiconConstants.CONTRACTIONS) {
                val stripped = spec.letters
                if (abs(stripped.length - lower.length) > 1) continue
                if (osaDistanceMax2(lower, stripped, r0, r1, r2) == 1) {
                    val targetEntry = entryByLower[spec.display.lowercase(Locale.US)]
                    val rank = targetEntry?.rank ?: spec.rank
                    val wid = targetEntry?.wordId ?: -1
                    push(
                        styleCandidate(rawWord, spec.display),
                        TapSuggestion.Kind.CONTRACTION,
                        3.2f + lmBits(rank, wid, prevId),
                        spec.rank <= REAL_WORD_COMMON_RANK,
                        false,
                    )
                }
            }
        }

        // Custom user dictionary OSA<=2 recovery
        if (overlay.customLowerToDisplay.isNotEmpty()) {
            val cr0 = scratch.r0
            val cr1 = scratch.r1
            val cr2 = scratch.r2
            for ((cLow, cDisp) in overlay.customLowerToDisplay) {
                if (cLow == lower || cLow.length > MAX_SPATIAL_LEN) continue
                val d = osaDistanceMax2(lower, cLow, cr0, cr1, cr2)
                if (d in 1..2) {
                    val cost = if (d == 1) 7.5f else 9.8f
                    push(cDisp, TapSuggestion.Kind.CORRECTION, cost, d == 1, false)
                }
            }
        }
    }

    private fun addSpaceSplits(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>?,
        hasTapPoints: Boolean,
        prevId: Int,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        fun resolvePart(raw: String, maxRank: Int): LexEntry? {
            if (raw == "a") return entryByLower["a"]
            if (raw == "i") return entryByLower["i"]
            val contr = LexiconConstants.CONTRACTION_BY_LETTERS[raw]
            if (contr != null && raw in LexiconConstants.SKIP_STRIPPED && contr.rank <= maxRank) {
                return entryByLower[contr.display.lowercase(Locale.US)]
            }
            val e = entryByLower[raw] ?: return null
            return if (e.rank <= maxRank) e else null
        }

        // Pure missing space: "ofthe" -> "of the", "thecat" -> "the cat"
        // Plus missing-space + 1-key slip on short ultra-common right word: "readyti" -> "ready to", "onteh" -> "on the"
        for (i in 1 until lower.length) {
            val leftStr = lower.substring(0, i)
            val rightRaw = lower.substring(i)
            val left = resolvePart(leftStr, maxRank = 4_000) ?: continue
            val right = resolvePart(rightRaw, maxRank = 4_000)
            if (right != null) {
                val pairCost = pairPhraseScore(left, right, prevId)
                val phrase = "${left.display} ${right.display}"
                push(
                    styleCandidate(rawWord, phrase),
                    TapSuggestion.Kind.SPLIT,
                    3.6f + pairCost,
                    left.rank <= 2_500 && right.rank <= 2_500,
                    false,
                )
            } else if (left.rank <= 2_500 && rightRaw.length in 2..3) {
                val exactRight = entryByLower[rightRaw]
                if (exactRight == null || exactRight.rank > 4_000) {
                    val rightBucket = byLength.getOrNull(rightRaw.length) ?: continue
                    for (rightCand in rightBucket) {
                        if (rightCand.rank > 150) break
                        val w = rightCand.lower
                        var diffs = 0
                        var diffPos = -1
                        for (k in 0 until w.length) {
                            if (w[k] != rightRaw[k]) {
                                diffs++
                                diffPos = k
                            }
                        }
                        if (diffs == 1) {
                            val kd = LexiconConstants.qwertyDistance(rightRaw[diffPos], w[diffPos])
                            if (kd > 1.25f) continue
                            val pairCost = pairPhraseScore(left, rightCand, prevId)
                            val phrase = "${left.display} ${rightCand.display}"
                            push(
                                styleCandidate(rawWord, phrase),
                                TapSuggestion.Kind.SPLIT,
                                4.2f + 0.9f * kd + pairCost,
                                true,
                                false,
                            )
                        } else if (diffs == 2) {
                            var isTransposition = false
                            for (p in 0 until w.length - 1) {
                                if (rightRaw[p] == w[p + 1] && rightRaw[p + 1] == w[p]) {
                                    isTransposition = true
                                    break
                                }
                            }
                            if (!isTransposition) continue
                            val pairCost = pairPhraseScore(left, rightCand, prevId)
                            val phrase = "${left.display} ${rightCand.display}"
                            push(
                                styleCandidate(rawWord, phrase),
                                TapSuggestion.Kind.SPLIT,
                                4.2f + 1.2f + pairCost,
                                true,
                                false,
                            )
                        }
                    }
                }
            }
        }

        // Bottom-row key hit instead of spacebar: "inbthe" -> "in the"
        for (i in 1 until lower.length - 1) {
            val mid = lower[i]
            if (mid !in BOTTOM_SPACE_NEIGHBORS) continue
            val left = resolvePart(lower.substring(0, i), maxRank = 2_500) ?: continue
            val right = resolvePart(lower.substring(i + 1), maxRank = 2_500) ?: continue
            val yBonus = if (hasTapPoints && (tapPoints!![i]?.y ?: 0f) >= 1.95f) 1.0f else 0f
            val pairCost = pairPhraseScore(left, right, prevId)
            val phrase = "${left.display} ${right.display}"
            push(
                styleCandidate(rawWord, phrase),
                TapSuggestion.Kind.SPLIT,
                3.8f - yBonus + pairCost,
                true,
                false,
            )
        }
    }

    private fun pairPhraseScore(left: LexEntry, right: LexEntry, prevId: Int): Float {
        val leftCost = lmBits(left.rank, left.wordId, prevId)
        val rightCost = lmBits(right.rank, right.wordId, left.wordId)
        return (leftCost + rightCost) * 0.56f
    }

    private fun addPrefixCompletions(
        rawWord: String,
        lower: String,
        prevId: Int,
        isKnownWord: Boolean,
        overlay: UserOverlay,
        recentContextWords: Set<String>,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        var hits = 0
        fun collectPrefix(prefix: String, extraPenalty: Float) {
            val pLen = prefix.length
            if (pLen == 0) return
            val firstChar = prefix[0]
            if (firstChar !in 'a'..'z') return
            val firstIdx = firstChar - 'a'
            if (pLen == 1) {
                val bucket = byFirstLetter[firstIdx]
                val limit = minOf(bucket.size, 500)
                for (i in 0 until limit) {
                    val entry = bucket[i]
                    if (entry.lower == lower) continue
                    val extraLen = (entry.lower.length - 1).coerceAtLeast(1)
                    val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                    val score = lmBits(entry.rank, entry.wordId, prevId) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                    push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                    hits++
                }
                return
            }
            val secondChar = prefix[1]
            if (secondChar in 'a'..'z') {
                val bucket = byFirstTwoLetters[firstIdx * 26 + (secondChar - 'a')]
                if (pLen == 2) {
                    val limit = minOf(bucket.size, 120)
                    for (i in 0 until limit) {
                        val entry = bucket[i]
                        if (entry.lower == lower) continue
                        val extraLen = (entry.lower.length - 2).coerceAtLeast(1)
                        val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                        val score = lmBits(entry.rank, entry.wordId, prevId) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                        push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                        hits++
                    }
                    return
                }
                val thirdChar = prefix[2]
                var matched = 0
                for (entry in bucket) {
                    val w = entry.lower
                    if (w.length < pLen || w[2] != thirdChar || !w.startsWith(prefix)) continue
                    matched++
                    if (w != lower) {
                        val extraLen = (w.length - pLen).coerceAtLeast(1)
                        val cacheBonus = if (w in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                        val score = lmBits(entry.rank, entry.wordId, prevId) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                        push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                        hits++
                    }
                    if (matched >= 120) break
                }
                return
            }
            val bucket = byFirstLetter[firstIdx]
            var matched = 0
            for (entry in bucket) {
                if (!entry.lower.startsWith(prefix)) continue
                matched++
                if (entry.lower != lower) {
                    val extraLen = (entry.lower.length - pLen).coerceAtLeast(1)
                    val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                    val score = lmBits(entry.rank, entry.wordId, prevId) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                    push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                    hits++
                }
                if (matched >= 120) break
            }
        }

        collectPrefix(lower, extraPenalty = 0f)

        // Document-cache boost for matching topic words earlier in the field, even outside top-500 or lexicon.
        for (ctx in recentContextWords) {
            if (ctx == lower || !ctx.startsWith(lower)) continue
            if (ctx in overlay.ignoredLower) continue
            val customDisp = overlay.customLowerToDisplay[ctx]
            val entry = entryByLower[ctx]
            val rank = entry?.rank ?: 5000
            val wid = entry?.wordId ?: -1
            val disp = customDisp ?: entry?.display ?: ctx
            val extraLen = (ctx.length - lower.length).coerceAtLeast(1)
            val score = lmBits(rank, wid, prevId) + 0.22f * extraLen + 1.6f - CONTEXT_CACHE_BONUS
            push(styleCandidate(rawWord, disp), TapSuggestion.Kind.COMPLETION, score, false, false)
            hits++
        }

        // Custom dictionary prefix completions
        for ((cLow, cDisp) in overlay.customLowerToDisplay) {
            if (cLow != lower && cLow.startsWith(lower)) {
                val cacheBonus = if (cLow in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                push(cDisp, TapSuggestion.Kind.COMPLETION, 8.5f + 0.4f * (cLow.length - lower.length) - cacheBonus, false, false)
                hits++
            }
        }

        // Typo-tolerant prefix completion for unknown prefixes >= 4 chars (e.g. "becu" -> "becau..." -> "because")
        if (!isKnownWord && hits == 0 && lower.length in 4..10) {
            val probes = LinkedHashSet<String>(16)
            for (pos in 1 until lower.length) {
                probes.add(lower.substring(0, pos) + lower.substring(pos + 1))
            }
            for (i in 1 until lower.length - 1) {
                if (lower[i] != lower[i + 1]) {
                    probes.add(lower.substring(0, i) + lower[i + 1] + lower[i] + lower.substring(i + 2))
                }
            }
            for (pos in 2..lower.length) {
                val pre = lower.substring(0, pos)
                val post = lower.substring(pos)
                for (vowel in charArrayOf('a', 'e', 'i', 'o', 'u')) {
                    probes.add(pre + vowel + post)
                }
            }
            for (probe in probes) {
                collectPrefix(probe, extraPenalty = 3.2f)
            }
        }
    }

    private fun lmBits(rank: Int, wordId: Int, prevId: Int): Float {
        val uni = (ln((rank + 10).toDouble()) / LN2).toFloat()
        val bits = if (prevId >= 0 && wordId >= 0) {
            val q = bigrams.lookupHalfBits(prevId, wordId)
            if (q > 0) q * 0.5f else uni + 3.5f
        } else {
            uni + (if (prevId >= 0) 3.5f else 0f)
        }
        return bits * 0.45f
    }

    private fun styleCandidate(input: String, candidate: String): String {
        var out = candidate
        if (input.isNotEmpty() && input[0].isUpperCase()) {
            val isAllCaps = input.count { it.isLetter() } >= 2 && input.none { it.isLetter() && it.isLowerCase() }
            if (isAllCaps && !out.startsWith("I'") && out != "I") {
                out = out.uppercase(Locale.US)
            } else if (out.isNotEmpty() && out[0].isLowerCase()) {
                out = out[0].uppercaseChar() + out.substring(1)
            }
        }
        if (input.indexOf('\u2019') >= 0) {
            out = out.replace('\'', '\u2019')
        }
        return out
    }

    companion object {
        private const val MAX_SPATIAL_LEN = 20
        private const val REAL_WORD_COMMON_RANK = 4_000
        private const val BOTTOM_SPACE_NEIGHBORS = "cvbnm"
        private const val CONTEXT_CACHE_BONUS = 4.2f
        private val LN2 = ln(2.0)

        internal fun letterBitmask(s: String): Int {
            var m = 0
            for (i in 0 until s.length) {
                val c = s[i]
                if (c in 'a'..'z') {
                    m = m or (1 shl (c - 'a'))
                }
            }
            return m
        }

        private fun sameCharCounts(a: String, b: String, counts: IntArray): Boolean {
            if (a.length != b.length) return false
            for (i in 0 until a.length) {
                counts[a[i] - 'a']++
                counts[b[i] - 'a']--
            }
            var same = true
            for (i in 0 until a.length) {
                val ia = a[i] - 'a'
                val ib = b[i] - 'a'
                if (counts[ia] != 0 || counts[ib] != 0) same = false
                counts[ia] = 0
                counts[ib] = 0
            }
            return same
        }

        internal fun osaDistanceMax2(a: String, b: String): Int {
            val n = b.length
            val r0 = IntArray(n + 4)
            val r1 = IntArray(n + 4)
            val r2 = IntArray(n + 4)
            return osaDistanceMax2(a, b, r0, r1, r2)
        }

        /**
         * Exact Optimal String Alignment distance capped at 3 (meaning >= 3), using a
         * zero-allocation banded rolling DP. Any path of total OSA cost <= 2 stays within |i - j| <= 2.
         */
        private fun osaDistanceMax2(
            a: String,
            b: String,
            r0: IntArray,
            r1: IntArray,
            r2: IntArray,
        ): Int {
            val m = a.length
            val n = b.length
            if (m == 0) return minOf(n, 3)
            if (n == 0) return minOf(m, 3)
            if (abs(m - n) > 2) return 3
            if (a == b) return 0

            var p2 = r0
            var p1 = r1
            var cur = r2

            val initEnd = minOf(n, 2)
            for (j in 0..initEnd) {
                p1[j] = j
            }
            if (n >= 3) p1[3] = 3

            for (i in 1..m) {
                val jStart = maxOf(1, i - 2)
                val jEnd = minOf(n, i + 2)
                cur[jStart - 1] = if (jStart == 1) minOf(i, 3) else 3
                if (i + 2 <= n) p1[i + 2] = 3

                var rowMin = 3
                val ai = a[i - 1]
                for (j in jStart..jEnd) {
                    val bj = b[j - 1]
                    var v = p1[j - 1] + (if (ai == bj) 0 else 1)
                    val del = p1[j] + 1
                    if (del < v) v = del
                    val ins = cur[j - 1] + 1
                    if (ins < v) v = ins
                    if (i >= 2 && j >= 2 && ai == b[j - 2] && a[i - 2] == bj) {
                        val trans = p2[j - 2] + 1
                        if (trans < v) v = trans
                    }
                    if (v > 3) v = 3
                    cur[j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > 2) return 3

                val tmp = p2
                p2 = p1
                p1 = cur
                cur = tmp
            }

            return p1[n]
        }

        private val CONTEXT_STOPWORDS = hashSetOf(
            "to", "of", "in", "on", "at", "by", "as", "is", "it", "be",
            "or", "an", "so", "my", "we", "he", "do", "no", "if", "up",
            "the", "and", "for", "that", "with", "this", "from", "have", "but", "not",
            "you", "all", "can", "had", "her", "was", "one", "our", "out", "are",
            "his", "they", "were", "been", "has", "into", "over", "than", "then", "them",
            "when", "what", "will", "would", "there", "their", "about", "which", "could", "other",
            "after", "first", "never", "before", "just", "more", "some", "very", "also", "only",
            "even", "she", "end",
        )

        private val PREV_CONTRACTION_CUES = hashSetOf(
            "think", "know", "hope", "believe", "guess", "suppose", "assume", "feel",
            "say", "said", "told", "sure", "bet", "maybe", "probably", "actually",
            "honestly", "yes", "no", "if", "because", "since", "though", "although",
        )

        private val PREV_LITERAL_CUES = hashSetOf(
            "in", "for", "of", "on", "at", "by", "from", "into", "with", "over",
            "under", "as", "very", "quite", "felt", "feeling", "user", "photo", "your",
        )

        private val AMBIGUOUS_CONTRACTIONS: Map<String, ContractionSpec> = listOf(
            "its", "ill", "id", "were", "well", "lets", "wheres", "shed", "wed", "hell",
        ).mapNotNull { key ->
            LexiconConstants.CONTRACTION_BY_LETTERS[key]?.let { key to it }
        }.toMap()

        private val CURATED_AUTO_MAP: Map<String, String> = buildMap {
            for (spec in LexiconConstants.CONTRACTIONS) {
                if (spec.letters in LexiconConstants.SKIP_STRIPPED ||
                    spec.letters == "cant" ||
                    spec.letters == "wont"
                ) {
                    put(spec.letters, spec.display)
                }
            }
            // Classic McPhee COMMON_TYPOS
            put("teh", "the")
            put("hte", "the")
            put("taht", "that")
            put("thsi", "this")
            put("tihs", "this")
            put("adn", "and")
            put("jsut", "just")
            put("waht", "what")
            put("wiht", "with")
            put("thier", "their")
            put("woudl", "would")
            put("coudl", "could")
            put("shoudl", "should")
            put("beleive", "believe")
            put("untill", "until")
            put("wierd", "weird")
            put("becuase", "because")
            put("tommorow", "tomorrow")
            put("tommorrow", "tomorrow")
            put("recieve", "receive")
            put("recieved", "received")
            put("recieving", "receiving")
            put("speling", "spelling")
            put("writting", "writing")
            put("canot", "cannot")
            put("definately", "definitely")
            put("goverment", "government")
            put("mispelled", "misspelled")
            put("somthing", "something")
            put("pleae", "please")
            put("yuor", "your")
            put("hteir", "their")
            put("seperate", "separate")
            put("occured", "occurred")
            put("accomodate", "accommodate")
            put("alot", "a lot")
            // Mobile high-frequency slips (strictly non-words)
            put("tht", "that")
            put("nad", "and")
            put("yuo", "you")
            put("abotu", "about")
            put("ahve", "have")
            put("hvae", "have")
            put("cna", "can")
            put("wnat", "want")
            put("knwo", "know")
            put("lkie", "like")
            put("tme", "time")
        }

        private fun isWordChar(ch: Char): Boolean =
            (ch in 'a'..'z') || (ch in 'A'..'Z') || ch == '\'' || ch == '\u2019'

        /**
         * Extracts the word immediately before the cursor only when the cursor sits at its right
         * boundary (not inside an identifier, number, or mid-word).
         */
        fun extractActiveWord(textBeforeCursor: String, textAfterCursor: String): ActiveWordSlice? {
            if (textBeforeCursor.isEmpty()) return null
            if (textAfterCursor.isNotEmpty()) {
                val next = textAfterCursor[0]
                if (isWordChar(next) || next.isDigit() || next == '_') return null
            }
            var start = textBeforeCursor.length
            while (start > 0 && isWordChar(textBeforeCursor[start - 1])) {
                start--
            }
            if (start == textBeforeCursor.length) return null
            val wordLen = textBeforeCursor.length - start
            if (wordLen > 24) return null
            if (start > 0 && (textBeforeCursor[start - 1].isDigit() || textBeforeCursor[start - 1] == '_')) {
                return null
            }
            val word = textBeforeCursor.substring(start)
            if (word.none { it.isLetter() }) return null
            val prev = SwipeTextHelper.extractPreviousWord(textBeforeCursor.substring(0, start))
            return ActiveWordSlice(word = word, previousWord = prev)
        }

        /**
         * Extracts distinct lowercase content words preceding the active word for document-cache boosting.
         */
        fun extractContextWords(textBeforeActiveWord: String): Set<String> {
            if (textBeforeActiveWord.isEmpty()) return emptySet()
            val out = LinkedHashSet<String>()
            var i = 0
            val len = textBeforeActiveWord.length
            while (i < len) {
                while (i < len && !isWordChar(textBeforeActiveWord[i])) i++
                val start = i
                while (i < len && isWordChar(textBeforeActiveWord[i])) i++
                if (i - start >= 2) {
                    val word = textBeforeActiveWord.substring(start, i)
                        .replace('\u2019', '\'')
                        .lowercase(Locale.US)
                    if (word.length >= 2 && word !in CONTEXT_STOPWORDS) {
                        out.add(word)
                    }
                }
            }
            return out
        }

        fun fromAssets(en30kText: String, bigramsText: String): TapWordSuggester {
            val rawWords = LexiconConstants.parseWordList(en30kText)
            val bigrams = SwipeBigramTable.parse(bigramsText)
            return fromParsed(rawWords, bigrams)
        }

        fun fromParsed(rawWords: List<String>, bigrams: SwipeBigramTable): TapWordSuggester {
            val wordToId = HashMap<String, Int>(rawWords.size * 3 / 2)
            for (i in rawWords.indices) {
                wordToId[rawWords[i]] = i
            }

            val entryByLower = HashMap<String, LexEntry>(48_000)
            val lenBuckets = Array(MAX_SPATIAL_LEN + 1) { ArrayList<LexEntry>() }
            val firstLetterBuckets = Array(26) { ArrayList<LexEntry>(1500) }
            val firstTwoBuckets = Array(26 * 26) { ArrayList<LexEntry>() }

            fun registerEntry(entry: LexEntry) {
                if (entryByLower.putIfAbsent(entry.lower, entry) != null) return
                val lower = entry.lower
                val len = lower.length
                if (len == 0) return
                var asciiLetters = true
                var asciiOrApos = true
                for (k in 0 until len) {
                    val c = lower[k]
                    if (c !in 'a'..'z') {
                        asciiLetters = false
                        if (c != '\'') {
                            asciiOrApos = false
                            break
                        }
                    }
                }
                val first = lower[0]
                if (asciiOrApos && first in 'a'..'z') {
                    val fIdx = first - 'a'
                    firstLetterBuckets[fIdx].add(entry)
                    if (len >= 2) {
                        val second = lower[1]
                        if (second in 'a'..'z') {
                            firstTwoBuckets[fIdx * 26 + (second - 'a')].add(entry)
                        }
                    }
                }
                if (asciiLetters && len in 2..MAX_SPATIAL_LEN) {
                    lenBuckets[len].add(entry)
                }
            }

            registerEntry(LexEntry("a", "a", 4, wordToId["a"] ?: -1, letterBitmask("a")))
            registerEntry(LexEntry("i", "I", 10, wordToId["i"] ?: -1, letterBitmask("i")))

            for (spec in LexiconConstants.CONTRACTIONS) {
                val low = spec.display.lowercase(Locale.US)
                registerEntry(LexEntry(low, spec.display, spec.rank, wordToId[spec.letters] ?: -1, letterBitmask(low)))
            }

            for (i in rawWords.indices) {
                val w = rawWords[i]
                if (!LexiconConstants.isFilteredLexiconWord(w)) continue
                registerEntry(LexEntry(w, w, i + 1, i, letterBitmask(w)))
            }

            val byLength = Array(MAX_SPATIAL_LEN + 1) { len ->
                val arr = lenBuckets[len].toTypedArray()
                Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                arr
            }
            val byFirstLetter = Array(26) { idx ->
                val arr = firstLetterBuckets[idx].toTypedArray()
                Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                arr
            }
            val emptyEntries = emptyArray<LexEntry>()
            val byFirstTwoLetters = Array(26 * 26) { idx ->
                val list = firstTwoBuckets[idx]
                if (list.isEmpty()) {
                    emptyEntries
                } else {
                    val arr = list.toTypedArray()
                    Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                    arr
                }
            }

            return TapWordSuggester(
                entryByLower = entryByLower,
                wordToId = wordToId,
                byLength = byLength,
                byFirstLetter = byFirstLetter,
                byFirstTwoLetters = byFirstTwoLetters,
                bigrams = bigrams,
            )
        }
    }
}
