package com.fuseki.mcpheekeyboard.swipe

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin offline glide/swipe decoder built over McPhee's bundled en-30k lexicon,
 * en-bigrams conditional costs, and the user's personal custom dictionary.
 *
 * Uses SHARK2 (resampled location + normalized shape), monotonic key-hit alignment DP,
 * user turn-point coverage, path-length penalty, and unigram/bigram language priors.
 *
 * Word templates depend on the layout's letter positions and take about 7 MB for the full
 * lexicon, so they are built by the first [decode] on a layout, never by a layout switch, and
 * only one set is kept: the set for the letter positions of the last decode.
 */
class SwipeDecoder private constructor(
    private val displayWords: Array<String>,
    private val collapsedWords: Array<String>,
    private val ranks: IntArray,
    private val wordIds: IntArray,
    private val isProperNoun: BooleanArray,
    private val isPersonName: BooleanArray,
    private val buckets: Array<IntArray>,
    private val wordToId: HashMap<String, Int>,
    private val bigrams: SwipeBigramTable,
    private val standardLowerWords: Set<String>,
) {

    /** Every lexicon word's resampled path over [positions]' letter positions. */
    private class BaseTemplates(
        val positions: KeyGeometry,
        val templateLens: FloatArray,
        val templatesXY: FloatArray,
    )

    private class CustomEntry(
        val display: String,
        val collapsed: String,
        val bucketKey: Int,
        val rank: Int,
        val wordId: Int,
        val templateLen: Float,
        val templateXY: FloatArray,
        val isPersonName: Boolean = false,
    )

    /** Custom, contact and learned words' resampled paths over [positions]' letter positions. */
    private class CustomOverlay(
        val positions: KeyGeometry,
        val entries: Array<CustomEntry>,
        val bucketEntries: Array<Array<CustomEntry>?>,
    )

    /** What one [decode] reads: a geometry and templates built over its letter positions. */
    private class DecoderSnapshot(
        val geometry: KeyGeometry,
        val base: BaseTemplates,
        val custom: CustomOverlay,
    )

    private val stateLock = Any()

    @Volatile
    private var activeGeometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY

    // Guarded by stateLock. Kept across layouts nobody swipes on, so a detour through them
    // (a password field's Classic, browsing the layout switcher) costs no rebuild.
    private var builtBase: BaseTemplates? = null
    private var builtOverlay: CustomOverlay? = null

    private var lastCustomWords: List<String> = emptyList()
    private var lastContactNames: List<String> = emptyList()
    private var lastIgnoredWords: Set<String> = emptySet()

    data class ScoringConfig(
        val stage1EndDistWeight: Float = 0.55f,
        val stage2EndDistWeight: Float = 0.55f,
        val stage1UniWeight: Float = 0.06f,
        val stage2UniWeight: Float = 0.075f,
        val uniRankOffset: Float = 2f,
        val rareTailRank: Int = 18_000,
        val rareTailWeight: Float = 0.14f,
        val properNounPenalty: Float = 0.28f,
        val bigramScale: Float = 0.105f,
        val personalUniWeight: Float = 0.03f,
        val personalBiWeight: Float = 0.18f,
        val contextBonus: Float = 0.15f,
    ) {
        companion object {
            val DEFAULT = ScoringConfig()
            val V34_BASELINE = ScoringConfig(
                stage1EndDistWeight = 0.55f,
                stage2EndDistWeight = 0.55f,
                stage1UniWeight = 0.06f,
                stage2UniWeight = 0.075f,
                uniRankOffset = 2f,
                rareTailRank = Int.MAX_VALUE,
                rareTailWeight = 0f,
                properNounPenalty = 0f,
                bigramScale = 0.085f,
                personalUniWeight = 0f,
                personalBiWeight = 0f,
                contextBonus = 0f,
            )
        }
    }

    @Volatile
    private var scoringConfig: ScoringConfig = ScoringConfig.DEFAULT

    @Volatile
    private var personalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    @Volatile
    private var personalFormIndex: PersonalFormIndex = PersonalFormIndex.EMPTY

    fun updatePersonalFormIndex(index: PersonalFormIndex) {
        personalFormIndex = index
    }

    fun updateScoringConfig(config: ScoringConfig) {
        scoringConfig = config
    }

    fun updatePersonalModel(model: PersonalTypingModel) {
        synchronized(stateLock) {
            if (model.learnedWords != personalModel.learnedWords ||
                model.learnedWordDisplay != personalModel.learnedWordDisplay
            ) {
                builtOverlay = null
            }
            personalModel = model
        }
    }

    /** Records the layout's geometry. Templates for it are built by the next [decode] that needs them. */
    fun updateLayoutGeometry(newGeometry: KeyGeometry) {
        activeGeometry = newGeometry
    }

    /** Frees the built templates; the next [decode] builds them again. */
    fun releaseTemplates() {
        synchronized(stateLock) {
            builtBase = null
            builtOverlay = null
        }
    }

    internal fun activeGeometryForTest(): KeyGeometry = activeGeometry

    /** The kept base templates, or null when none are built. */
    internal fun builtTemplatesForTest(): FloatArray? = synchronized(stateLock) { builtBase?.templatesXY }

    /** The letter positions of the kept custom-word templates, or null when none are built. */
    internal fun builtOverlayPositionsForTest(): KeyGeometry? = synchronized(stateLock) { builtOverlay?.positions }

    private fun snapshotForDecode(): DecoderSnapshot = synchronized(stateLock) {
        val geom = activeGeometry
        dropSetsBuiltElsewhere(geom)
        DecoderSnapshot(geom, baseFor(geom), overlayFor(geom))
    }

    /**
     * Caller holds [stateLock]. Drops kept sets built over other letter positions before any
     * replacement is allocated, so the old ones can be collected first. This frame holds no
     * reference to them once it returns.
     */
    private fun dropSetsBuiltElsewhere(geom: KeyGeometry) {
        if (builtBase?.positions?.samePositions(geom) == false) builtBase = null
        if (builtOverlay?.positions?.samePositions(geom) == false) builtOverlay = null
    }

    /** Caller holds [stateLock] and has called [dropSetsBuiltElsewhere] for [geom]. */
    private fun baseFor(geom: KeyGeometry): BaseTemplates =
        builtBase ?: buildBaseTemplates(geom).also { builtBase = it }

    /** Caller holds [stateLock] and has called [dropSetsBuiltElsewhere] for [geom]. */
    private fun overlayFor(geom: KeyGeometry): CustomOverlay {
        builtOverlay?.let { return it }
        // Ignored spellings are never offered, as in tap; preserve observed proper-noun casing.
        val learned = (personalModel.learnedWords - lastIgnoredWords).mapTo(LinkedHashSet()) {
            personalModel.displayForLearnedWord(it) ?: it
        }
        val contacts = lastContactNames.filter { LexiconConstants.userListKey(it) !in lastIgnoredWords }
        return buildCustomOverlay(lastCustomWords, contacts, learned, geom).also { builtOverlay = it }
    }

    private fun buildBaseTemplates(geom: KeyGeometry): BaseTemplates {
        val total = collapsedWords.size
        val lens = FloatArray(total)
        val templates = FloatArray(total * STRIDE)
        var xs = FloatArray(24)
        var ys = FloatArray(24)
        for (i in 0 until total) {
            val collapsed = collapsedWords[i]
            val m = collapsed.length
            if (m > xs.size) {
                xs = FloatArray(m)
                ys = FloatArray(m)
            }
            for (j in 0 until m) {
                val idx = collapsed[j] - 'a'
                xs[j] = geom.keyX(idx)
                ys[j] = geom.keyY(idx)
            }
            lens[i] = SwipeGeometry.pathLength(xs, ys, m)
            SwipeGeometry.resamplePolyline(xs, ys, m, templates, outOffset = i * STRIDE)
        }
        return BaseTemplates(geom, lens, templates)
    }

    val wordCount: Int
        get() = displayWords.size

    val bigramCount: Int
        get() = bigrams.size

    val customWordCount: Int
        get() = synchronized(stateLock) {
            val geom = activeGeometry
            dropSetsBuiltElsewhere(geom)
            overlayFor(geom)
        }.entries.count { it.rank == CUSTOM_WORD_RANK }

    fun updateCustomWords(words: Collection<String>) {
        val snap = words.toList()
        synchronized(stateLock) {
            lastCustomWords = snap
            builtOverlay = null
        }
    }

    fun updateUserLists(
        customWords: Collection<String>,
        contactNames: Collection<String> = emptyList(),
        ignoredWords: Collection<String> = emptyList(),
    ) {
        synchronized(stateLock) {
            lastCustomWords = customWords.toList()
            lastContactNames = contactNames.toList()
            lastIgnoredWords = ignoredWords.mapTo(HashSet()) { LexiconConstants.userListKey(it) }
            builtOverlay = null
        }
    }

    private fun buildCustomOverlay(
        words: List<String>,
        contactNames: List<String>,
        learned: Set<String>,
        geom: KeyGeometry,
    ): CustomOverlay {
        val list = ArrayList<CustomEntry>(words.size + contactNames.size)
        val bucketLists = arrayOfNulls<ArrayList<CustomEntry>>(BUCKET_COUNT)
        val seen = HashSet<String>(words.size + contactNames.size)

        fun appendEntries(source: Collection<String>, rank: Int, isPersonName: Boolean) {
            for (raw in source) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.any { it.isWhitespace() || it.isDigit() }) continue
                val low = trimmed.lowercase(Locale.US)
                if (isPersonName && low in standardLowerWords) continue
                val collapsed = SwipeGeometry.collapseLetters(trimmed)
                if (collapsed.length < 2) continue
                if (!seen.add(low)) continue

                val xs = FloatArray(collapsed.length)
                val ys = FloatArray(collapsed.length)
                for (i in collapsed.indices) {
                    val idx = collapsed[i] - 'a'
                    xs[i] = geom.keyX(idx)
                    ys[i] = geom.keyY(idx)
                }
                val tLen = SwipeGeometry.pathLength(xs, ys, collapsed.length)
                val tXY = FloatArray(SAMPLE_COUNT * 2)
                SwipeGeometry.resamplePolyline(xs, ys, collapsed.length, tXY)

                val bucketKey = (collapsed[0] - 'a') * 26 + (collapsed[collapsed.length - 1] - 'a')
                val lettersOnly = buildString(trimmed.length) {
                    for (c in trimmed) {
                        if (c in 'a'..'z' || c in 'A'..'Z') append(c.lowercaseChar())
                    }
                }
                val entry = CustomEntry(
                    display = trimmed,
                    collapsed = collapsed,
                    bucketKey = bucketKey,
                    rank = rank,
                    wordId = wordToId[trimmed.lowercase(Locale.US)] ?: wordToId[lettersOnly] ?: -1,
                    templateLen = tLen,
                    templateXY = tXY,
                    isPersonName = isPersonName,
                )
                list.add(entry)
                var b = bucketLists[bucketKey]
                if (b == null) {
                    b = ArrayList(2)
                    bucketLists[bucketKey] = b
                }
                b.add(entry)
            }
        }

        appendEntries(words, CUSTOM_WORD_RANK, isPersonName = false)
        appendEntries(contactNames, CONTACT_NAME_RANK, isPersonName = true)
        appendEntries(learned, EXTENDED_HUNSPELL_RANK, isPersonName = false)

        val frozenBuckets = arrayOfNulls<Array<CustomEntry>>(BUCKET_COUNT)
        for (i in 0 until BUCKET_COUNT) {
            val b = bucketLists[i]
            if (b != null) {
                frozenBuckets[i] = b.toTypedArray()
            }
        }
        return CustomOverlay(geom, list.toTypedArray(), frozenBuckets)
    }

    fun decode(
        points: List<SwipePoint>,
        previousWord: String? = null,
        maxResults: Int = 5,
        recentContextWords: Set<String> = emptySet(),
    ): List<SwipeCandidate> {
        if (points.size < 2 || maxResults <= 0) return emptyList()

        val cfg = scoringConfig
        val personal = personalModel

        val rawXs = FloatArray(points.size)
        val rawYs = FloatArray(points.size)
        var rawCount = 0
        for (pt in points) {
            if (rawCount == 0) {
                rawXs[0] = pt.x
                rawYs[0] = pt.y
                rawCount = 1
            } else {
                val d = hypot(pt.x - rawXs[rawCount - 1], pt.y - rawYs[rawCount - 1])
                if (d >= 0.04f) {
                    rawXs[rawCount] = pt.x
                    rawYs[rawCount] = pt.y
                    rawCount++
                }
            }
        }
        // Always retain the final release point if it differs at all from the last retained sample.
        val lastPt = points[points.size - 1]
        if (rawCount > 0 && hypot(lastPt.x - rawXs[rawCount - 1], lastPt.y - rawYs[rawCount - 1]) > 1e-4f) {
            if (rawCount < rawXs.size) {
                rawXs[rawCount] = lastPt.x
                rawYs[rawCount] = lastPt.y
                rawCount++
            } else {
                rawXs[rawCount - 1] = lastPt.x
                rawYs[rawCount - 1] = lastPt.y
            }
        }
        if (rawCount < 2) return emptyList()

        val userLen = SwipeGeometry.pathLength(rawXs, rawYs, rawCount)
        if (userLen < MIN_SWIPE_PATH_LEN) return emptyList()

        val uXY = FloatArray(SAMPLE_COUNT * 2)
        SwipeGeometry.resamplePolyline(rawXs, rawYs, rawCount, uXY)
        val uShape = FloatArray(SAMPLE_COUNT * 2)
        SwipeGeometry.normalizeShape(uXY, 0, uShape)
        val userTurnsXY = detectTurns(uXY)

        val sx = uXY[0]
        val sy = uXY[1]
        val ex = uXY[(SAMPLE_COUNT - 1) * 2]
        val ey = uXY[(SAMPLE_COUNT - 1) * 2 + 1]

        val snapshot = snapshotForDecode()
        val geom = snapshot.geometry
        val templateLens = snapshot.base.templateLens
        val templatesXY = snapshot.base.templatesXY

        val startKeys = geom.nearestKeyIndices(sx, sy, ENDPOINT_RADIUS, ENDPOINT_TOP_K)
        val endKeys = geom.nearestKeyIndices(ex, ey, ENDPOINT_RADIUS, ENDPOINT_TOP_K)

        val stage1Pool = ArrayList<Stage1Hit>(96)
        val maxTemplateLen = userLen * 2.4f + 1.2f
        val minTemplateLen = userLen * 0.42f
        val overlay = snapshot.custom

        for (sk in startKeys) {
            val sd = hypot(geom.keyX(sk) - sx, geom.keyY(sk) - sy)
            val rowBase = sk * 26
            for (ek in endKeys) {
                val ed = hypot(geom.keyX(ek) - ex, geom.keyY(ek) - ey)
                val endDist = sd + ed
                val bucketKey = rowBase + ek

                val baseIndices = buckets[bucketKey]
                for (entryIdx in baseIndices) {
                    val tLen = templateLens[entryIdx]
                    if (tLen < minTemplateLen || tLen > maxTemplateLen) continue
                    val loc = meanLocationDistance(uXY, templatesXY, entryIdx * STRIDE)
                    val lpen = abs(userLen - tLen) / max(max(userLen, tLen), 1.0f)
                    val uni = ln((ranks[entryIdx] + cfg.uniRankOffset).toDouble()).toFloat()
                    val tailPen = if (ranks[entryIdx] > cfg.rareTailRank && cfg.rareTailWeight > 0f) {
                        cfg.rareTailWeight * 0.5f * ln((ranks[entryIdx].toDouble() / cfg.rareTailRank.toDouble())).toFloat()
                    } else {
                        0f
                    }
                    val pnPen = if (isProperNoun[entryIdx]) cfg.properNounPenalty * 0.7f else 0f
                    val s1 = loc + cfg.stage1EndDistWeight * endDist + 0.65f * lpen + cfg.stage1UniWeight * uni + tailPen + pnPen
                    stage1Pool.add(
                        Stage1Hit(
                            baseIdx = entryIdx,
                            customEntry = null,
                            s1Score = s1,
                            loc = loc,
                            endDist = endDist,
                            lpen = lpen,
                        )
                    )
                }

                val customList = overlay.bucketEntries[bucketKey]
                if (customList != null) {
                    for (entry in customList) {
                        val tLen = entry.templateLen
                        if (tLen < minTemplateLen || tLen > maxTemplateLen) continue
                        val loc = meanLocationDistance(uXY, entry.templateXY, 0)
                        val lpen = abs(userLen - tLen) / max(max(userLen, tLen), 1.0f)
                        val uni = ln((entry.rank + cfg.uniRankOffset).toDouble()).toFloat()
                        val s1 = loc + cfg.stage1EndDistWeight * endDist + 0.65f * lpen + cfg.stage1UniWeight * uni
                        stage1Pool.add(
                            Stage1Hit(
                                baseIdx = -1,
                                customEntry = entry,
                                s1Score = s1,
                                loc = loc,
                                endDist = endDist,
                                lpen = lpen,
                            )
                        )
                    }
                }
            }
        }

        if (stage1Pool.isEmpty()) return emptyList()
        stage1Pool.sortWith { a, b -> a.s1Score.compareTo(b.s1Score) }

        val prevLow = previousWord?.replace('\u2019', '\'')?.lowercase(Locale.US)
        val prevId = prevLow?.let { wordToId[it] ?: wordToId[it.replace("'", "")] } ?: -1
        val limit = min(stage1Pool.size, STAGE1_TOP_N)
        val tShape = FloatArray(SAMPLE_COUNT * 2)
        var prevDp = FloatArray(SAMPLE_COUNT)
        var curDp = FloatArray(SAMPLE_COUNT)
        val scored = ArrayList<ScoredSwipeCandidate>(limit)

        for (k in 0 until limit) {
            val hit = stage1Pool[k]
            val custom = hit.customEntry
            val display: String
            val collapsed: String
            val rank: Int
            val wid: Int
            val properNoun: Boolean
            val personName: Boolean
            val tmplArr: FloatArray
            val tmplOffset: Int

            if (custom != null) {
                display = custom.display
                collapsed = custom.collapsed
                rank = custom.rank
                wid = custom.wordId
                properNoun = custom.isPersonName
                personName = custom.isPersonName
                tmplArr = custom.templateXY
                tmplOffset = 0
            } else {
                val idx = hit.baseIdx
                display = displayWords[idx]
                collapsed = collapsedWords[idx]
                rank = ranks[idx]
                wid = wordIds[idx]
                properNoun = isProperNoun[idx]
                personName = isPersonName[idx]
                tmplArr = templatesXY
                tmplOffset = idx * STRIDE
            }

            SwipeGeometry.normalizeShape(tmplArr, tmplOffset, tShape)
            val shape = meanShapeDistance(uShape, tShape)

            // Monotonic key-hit alignment DP: O(collapsed.length * SAMPLE_COUNT)
            val m = collapsed.length
            prevDp.fill(INF_DIST)
            val k0 = collapsed[0] - 'a'
            val kx0 = geom.keyX(k0)
            val ky0 = geom.keyY(k0)
            for (t in 0 until 3) {
                val d = hypot(kx0 - uXY[t * 2], ky0 - uXY[t * 2 + 1])
                prevDp[t] = d + 0.35f * d * d
            }
            for (j in 1 until m) {
                val kj = collapsed[j] - 'a'
                val kx = geom.keyX(kj)
                val ky = geom.keyY(kj)
                var best = INF_DIST
                for (t in 0 until SAMPLE_COUNT) {
                    if (prevDp[t] < best) best = prevDp[t]
                    if (best < INF_DIST) {
                        val d = hypot(kx - uXY[t * 2], ky - uXY[t * 2 + 1])
                        curDp[t] = best + d + 0.35f * d * d
                    } else {
                        curDp[t] = INF_DIST
                    }
                }
                val tmp = prevDp
                prevDp = curDp
                curDp = tmp
            }
            var endAlignBest = INF_DIST
            for (t in SAMPLE_COUNT - 3 until SAMPLE_COUNT) {
                if (prevDp[t] < endAlignBest) endAlignBest = prevDp[t]
            }
            val align = endAlignBest / m.toFloat()

            val turnPen = computeTurnPenalty(userTurnsXY, collapsed, geom)
            val uni = ln((rank + cfg.uniRankOffset).toDouble()).toFloat()
            val rareTailPen = if (rank > cfg.rareTailRank && cfg.rareTailWeight > 0f) {
                cfg.rareTailWeight * ln((rank.toDouble() / cfg.rareTailRank.toDouble())).toFloat()
            } else {
                0f
            }
            val bgBonus = if (prevId >= 0 && wid >= 0) {
                val q = bigrams.lookupHalfBits(prevId, wid)
                if (q > 0) max(0f, (12.0f - q * 0.5f) * cfg.bigramScale) else 0f
            } else {
                0f
            }
            val dispLow = display.lowercase(Locale.US)
            // Skip personal unigram / doc-context boosts on top stop words (rank < 250) so "the"/"to"/"in"
            // don't hijack neighboring swipes like "these" or "this"; bigrams still apply to all words.
            val nonStop = rank >= 250
            val personalBonus = (if (nonStop) cfg.personalUniWeight * personal.unigramBoostBits(dispLow) else 0f) +
                cfg.personalBiWeight * personal.bigramBoostBits(prevLow, dispLow) +
                (if (nonStop && recentContextWords.isNotEmpty() && dispLow in recentContextWords) cfg.contextBonus else 0f)

            val pnPen = if (properNoun) cfg.properNounPenalty else 0f

            val finalScore =
                1.0f * hit.loc +
                    1.5f * shape +
                    0.85f * align +
                    0.45f * turnPen +
                    cfg.stage2EndDistWeight * hit.endDist +
                    0.85f * hit.lpen +
                    cfg.stage2UniWeight * uni +
                    rareTailPen +
                    pnPen -
                    bgBonus -
                    personalBonus

            val deferToOrdinaryWord = personName || rank == EXTENDED_HUNSPELL_RANK
            scored.add(ScoredSwipeCandidate(SwipeCandidate(word = display, score = finalScore), deferToOrdinaryWord))
        }

        // Reserve only the winning slot for a plausible ordinary word. Sorting every name
        // behind every ordinary word used to hide even excellent matches from the strip.
        scored.sortBy { it.candidate.score }
        if (scored.firstOrNull()?.deferToOrdinaryWord == true) {
            val regular = scored.indexOfFirst { !it.deferToOrdinaryWord }
            if (regular >= 0 && scored[regular].candidate.score <= scored.first().candidate.score + ORDINARY_WORD_MARGIN) {
                scored.add(0, scored.removeAt(regular))
            }
        }
        val deduped = ArrayList<SwipeCandidate>(min(maxResults, scored.size))
        val seenLower = HashSet<String>(maxResults * 2)
        for (item in scored) {
            val cand = item.candidate
            if (seenLower.add(cand.word.lowercase(Locale.US))) {
                deduped.add(cand)
                if (deduped.size >= maxResults) break
            }
        }
        val formIdx = personalFormIndex
        if (!formIdx.isEmpty && deduped.isNotEmpty()) {
            val punctAdds = ArrayList<SwipeCandidate>(2)
            for (cand in deduped.take(2)) {
                val skel = cand.word.lowercase(Locale.US).filter { it in 'a'..'z' }
                for (pForm in formIdx.punctuatedFormsForSkeleton(skel)) {
                    val pLow = pForm.lowercase(Locale.US)
                    if (seenLower.add(pLow)) {
                        punctAdds.add(SwipeCandidate(word = pForm, score = cand.score + 0.35f))
                    }
                }
            }
            for (add in punctAdds) {
                if (deduped.size < maxResults) {
                    deduped.add(add)
                } else if (maxResults >= 2) {
                    deduped[maxResults - 1] = add
                }
            }
        }
        return deduped
    }

    private fun meanLocationDistance(uXY: FloatArray, tXY: FloatArray, tOffset: Int): Float {
        var sum = 0f
        for (i in 0 until SAMPLE_COUNT) {
            val dx = uXY[i * 2] - tXY[tOffset + i * 2]
            val dy = uXY[i * 2 + 1] - tXY[tOffset + i * 2 + 1]
            sum += hypot(dx, dy)
        }
        return sum / SAMPLE_COUNT.toFloat()
    }

    private fun meanShapeDistance(uShape: FloatArray, tShape: FloatArray): Float {
        var sum = 0f
        for (i in 0 until SAMPLE_COUNT) {
            val dx = uShape[i * 2] - tShape[i * 2]
            val dy = uShape[i * 2 + 1] - tShape[i * 2 + 1]
            sum += hypot(dx, dy)
        }
        return sum / SAMPLE_COUNT.toFloat()
    }

    private fun detectTurns(uXY: FloatArray): FloatArray {
        val peakIndices = IntArray(SAMPLE_COUNT)
        val peakStrengths = FloatArray(SAMPLE_COUNT)
        var peakCount = 0

        for (i in 2 until SAMPLE_COUNT - 2) {
            val vx1 = uXY[i * 2] - uXY[(i - 2) * 2]
            val vy1 = uXY[i * 2 + 1] - uXY[(i - 2) * 2 + 1]
            val vx2 = uXY[(i + 2) * 2] - uXY[i * 2]
            val vy2 = uXY[(i + 2) * 2 + 1] - uXY[i * 2 + 1]
            val l1 = hypot(vx1, vy1)
            val l2 = hypot(vx2, vy2)
            if (l1 < 1e-4f || l2 < 1e-4f) continue
            val cosA = (vx1 * vx2 + vy1 * vy2) / (l1 * l2)
            if (cosA < TURN_COS_THRESHOLD) {
                val strength = 1.0f - cosA
                if (peakCount == 0 || i - peakIndices[peakCount - 1] > 2) {
                    peakIndices[peakCount] = i
                    peakStrengths[peakCount] = strength
                    peakCount++
                } else if (strength > peakStrengths[peakCount - 1]) {
                    peakIndices[peakCount - 1] = i
                    peakStrengths[peakCount - 1] = strength
                }
            }
        }

        if (peakCount == 0) return EMPTY_FLOAT_ARRAY
        val turnsXY = FloatArray(peakCount * 2)
        for (p in 0 until peakCount) {
            val idx = peakIndices[p]
            turnsXY[p * 2] = uXY[idx * 2]
            turnsXY[p * 2 + 1] = uXY[idx * 2 + 1]
        }
        return turnsXY
    }

    private fun computeTurnPenalty(userTurnsXY: FloatArray, collapsed: String, geom: KeyGeometry): Float {
        val turnCount = userTurnsXY.size / 2
        if (turnCount == 0) return 0f
        var sumMin = 0f
        for (t in 0 until turnCount) {
            val tx = userTurnsXY[t * 2]
            val ty = userTurnsXY[t * 2 + 1]
            var best = Float.POSITIVE_INFINITY
            for (j in collapsed.indices) {
                val k = collapsed[j] - 'a'
                val d = hypot(tx - geom.keyX(k), ty - geom.keyY(k))
                if (d < best) best = d
            }
            sumMin += best
        }
        return sumMin / turnCount.toFloat()
    }

    private class Stage1Hit(
        val baseIdx: Int,
        val customEntry: CustomEntry?,
        val s1Score: Float,
        val loc: Float,
        val endDist: Float,
        val lpen: Float,
    )

    private class ScoredSwipeCandidate(
        val candidate: SwipeCandidate,
        val deferToOrdinaryWord: Boolean,
    )

    companion object {
        private const val SAMPLE_COUNT = SwipeGeometry.SAMPLE_COUNT
        private const val STRIDE = SAMPLE_COUNT * 2
        private const val BUCKET_COUNT = 26 * 26
        private const val MIN_SWIPE_PATH_LEN = 0.45f
        private const val ENDPOINT_RADIUS = 1.85f
        private const val ENDPOINT_TOP_K = 6
        private const val STAGE1_TOP_N = 96
        private const val CUSTOM_WORD_RANK = 350
        private const val CONTACT_NAME_RANK = 1_500
        private const val ORDINARY_WORD_MARGIN = 1.6f
        private const val TURN_COS_THRESHOLD = 0.72f
        private const val INF_DIST = 1e9f
        private val EMPTY_FLOAT_ARRAY = FloatArray(0)

        fun fromAssets(
            en30kText: String,
            bigramsText: String,
            lexiconFilter: LexiconFilter,
            commonNamesText: String = "",
        ): SwipeDecoder {
            val rawWords = LexiconConstants.parseWordList(en30kText)
            val bigrams = SwipeBigramTable.parse(bigramsText)
            val commonNames = if (commonNamesText.isEmpty()) emptyList() else LexiconConstants.parseCommonNames(commonNamesText)
            return fromParsed(rawWords, bigrams, lexiconFilter, commonNames)
        }

        fun fromParsed(
            rawWords: List<String>,
            bigrams: SwipeBigramTable,
            lexiconFilter: LexiconFilter,
            commonNames: List<String> = emptyList(),
        ): SwipeDecoder {
            val wordToId = HashMap<String, Int>(rawWords.size * 3 / 2)
            for (i in rawWords.indices) {
                wordToId[rawWords[i]] = i
            }

            val capacityEstimate = 28_000
            val dispList = ArrayList<String>(capacityEstimate)
            val colList = ArrayList<String>(capacityEstimate)
            val rankList = ArrayList<Int>(capacityEstimate)
            val widList = ArrayList<Int>(capacityEstimate)
            val pnList = ArrayList<Boolean>(capacityEstimate)
            val personList = ArrayList<Boolean>(capacityEstimate)
            val bucketLists = Array(BUCKET_COUNT) { ArrayList<Int>() }
            val addedLower = HashSet<String>(capacityEstimate)

            fun addEntry(
                display: String,
                letters: String,
                rank: Int,
                wordId: Int,
                properNoun: Boolean,
                personName: Boolean = false,
            ) {
                val collapsed = SwipeGeometry.collapseLetters(letters)
                if (collapsed.length < 2) return
                val entryIndex = dispList.size
                dispList.add(display)
                colList.add(collapsed)
                rankList.add(rank)
                widList.add(wordId)
                pnList.add(properNoun)
                personList.add(personName)
                val bucketKey = (collapsed[0] - 'a') * 26 + (collapsed[collapsed.length - 1] - 'a')
                bucketLists[bucketKey].add(entryIndex)
            }

            for (spec in LexiconConstants.CONTRACTIONS) {
                val low = spec.display.lowercase(Locale.US)
                addedLower.add(low)
                addEntry(spec.display, spec.letters, spec.rank, wordToId[low] ?: wordToId[spec.letters] ?: -1, properNoun = false)
            }

            lexiconFilter.forEachIndexedWord(rawWords, wordToId, commonNames, HunspellDictionary.MAX_INDEX_LEN, includeLongLower = false) { word ->
                if (word.tier != LexiconWordTier.NO_SUGGEST && addedLower.add(word.lower)) {
                    addEntry(word.display, word.lower, word.rank, word.wordId,
                        properNoun = word.tier == LexiconWordTier.PROPER_NOUN, personName = word.person)
                }
            }

            val buckets = Array(BUCKET_COUNT) { b ->
                val list = bucketLists[b]
                if (list.isEmpty()) EMPTY_INT_ARRAY else list.toIntArray()
            }

            val standardLower = HashSet<String>(dispList.size)
            for (i in dispList.indices) {
                if (!personList[i]) {
                    standardLower.add(dispList[i].lowercase(Locale.US))
                }
            }

            return SwipeDecoder(
                displayWords = dispList.toTypedArray(),
                collapsedWords = colList.toTypedArray(),
                ranks = rankList.toIntArray(),
                wordIds = widList.toIntArray(),
                isProperNoun = pnList.toBooleanArray(),
                isPersonName = personList.toBooleanArray(),
                buckets = buckets,
                wordToId = wordToId,
                bigrams = bigrams,
                standardLowerWords = standardLower,
            )
        }

        private val EMPTY_INT_ARRAY = IntArray(0)
    }
}
