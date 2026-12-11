package com.fuseki.mcpheekeyboard.swipe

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
 */
class SwipeDecoder private constructor(
    private val displayWords: Array<String>,
    private val collapsedWords: Array<String>,
    private val ranks: IntArray,
    private val wordIds: IntArray,
    private val templateLens: FloatArray,
    private val templatesXY: FloatArray,
    private val buckets: Array<IntArray>,
    private val wordToId: HashMap<String, Int>,
    private val bigrams: SwipeBigramTable,
) {

    private class CustomEntry(
        val display: String,
        val collapsed: String,
        val bucketKey: Int,
        val rank: Int,
        val wordId: Int,
        val templateLen: Float,
        val templateXY: FloatArray,
    )

    private class CustomOverlay(
        val entries: Array<CustomEntry>,
        val bucketEntries: Array<Array<CustomEntry>?>,
    ) {
        companion object {
            val EMPTY = CustomOverlay(emptyArray(), arrayOfNulls(BUCKET_COUNT))
        }
    }

    @Volatile
    private var customOverlay: CustomOverlay = CustomOverlay.EMPTY

    val wordCount: Int
        get() = displayWords.size

    val bigramCount: Int
        get() = bigrams.size

    val customWordCount: Int
        get() = customOverlay.entries.size

    fun updateCustomWords(words: Collection<String>) {
        val list = ArrayList<CustomEntry>(words.size)
        val bucketLists = arrayOfNulls<ArrayList<CustomEntry>>(BUCKET_COUNT)
        val seen = HashSet<String>(words.size)

        for (raw in words) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.any { it.isWhitespace() || it.isDigit() }) continue
            val collapsed = SwipeGeometry.collapseLetters(trimmed)
            if (collapsed.length < 2) continue
            if (!seen.add(trimmed.lowercase(Locale.US))) continue

            val xs = FloatArray(collapsed.length)
            val ys = FloatArray(collapsed.length)
            for (i in collapsed.indices) {
                val idx = collapsed[i] - 'a'
                xs[i] = SwipeGeometry.keyX(idx)
                ys[i] = SwipeGeometry.keyY(idx)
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
                rank = CUSTOM_WORD_RANK,
                wordId = wordToId[lettersOnly] ?: -1,
                templateLen = tLen,
                templateXY = tXY,
            )
            list.add(entry)
            var b = bucketLists[bucketKey]
            if (b == null) {
                b = ArrayList(2)
                bucketLists[bucketKey] = b
            }
            b.add(entry)
        }

        val frozenBuckets = arrayOfNulls<Array<CustomEntry>>(BUCKET_COUNT)
        for (i in 0 until BUCKET_COUNT) {
            val b = bucketLists[i]
            if (b != null) {
                frozenBuckets[i] = b.toTypedArray()
            }
        }
        customOverlay = CustomOverlay(list.toTypedArray(), frozenBuckets)
    }

    fun decode(
        points: List<SwipePoint>,
        previousWord: String? = null,
        maxResults: Int = 5,
    ): List<SwipeCandidate> {
        if (points.size < 2 || maxResults <= 0) return emptyList()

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

        val startKeys = SwipeGeometry.nearestKeyIndices(sx, sy, ENDPOINT_RADIUS, ENDPOINT_TOP_K)
        val endKeys = SwipeGeometry.nearestKeyIndices(ex, ey, ENDPOINT_RADIUS, ENDPOINT_TOP_K)

        val stage1Pool = ArrayList<Stage1Hit>(96)
        val maxTemplateLen = userLen * 2.4f + 1.2f
        val minTemplateLen = userLen * 0.42f
        val overlay = customOverlay

        for (sk in startKeys) {
            val sd = hypot(SwipeGeometry.keyX(sk) - sx, SwipeGeometry.keyY(sk) - sy)
            val rowBase = sk * 26
            for (ek in endKeys) {
                val ed = hypot(SwipeGeometry.keyX(ek) - ex, SwipeGeometry.keyY(ek) - ey)
                val endDist = sd + ed
                val bucketKey = rowBase + ek

                val baseIndices = buckets[bucketKey]
                for (entryIdx in baseIndices) {
                    val tLen = templateLens[entryIdx]
                    if (tLen < minTemplateLen || tLen > maxTemplateLen) continue
                    val loc = meanLocationDistance(uXY, templatesXY, entryIdx * STRIDE)
                    val lpen = abs(userLen - tLen) / max(max(userLen, tLen), 1.0f)
                    val uni = ln((ranks[entryIdx] + 2).toDouble()).toFloat()
                    val s1 = loc + 0.55f * endDist + 0.65f * lpen + 0.06f * uni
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
                        val uni = ln((entry.rank + 2).toDouble()).toFloat()
                        val s1 = loc + 0.55f * endDist + 0.65f * lpen + 0.06f * uni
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

        val prevId = previousWord?.let { wordToId[it.lowercase(Locale.US)] } ?: -1
        val limit = min(stage1Pool.size, STAGE1_TOP_N)
        val tShape = FloatArray(SAMPLE_COUNT * 2)
        var prevDp = FloatArray(SAMPLE_COUNT)
        var curDp = FloatArray(SAMPLE_COUNT)
        val scored = ArrayList<SwipeCandidate>(limit)

        for (k in 0 until limit) {
            val hit = stage1Pool[k]
            val custom = hit.customEntry
            val display: String
            val collapsed: String
            val rank: Int
            val wid: Int
            val tmplArr: FloatArray
            val tmplOffset: Int

            if (custom != null) {
                display = custom.display
                collapsed = custom.collapsed
                rank = custom.rank
                wid = custom.wordId
                tmplArr = custom.templateXY
                tmplOffset = 0
            } else {
                val idx = hit.baseIdx
                display = displayWords[idx]
                collapsed = collapsedWords[idx]
                rank = ranks[idx]
                wid = wordIds[idx]
                tmplArr = templatesXY
                tmplOffset = idx * STRIDE
            }

            SwipeGeometry.normalizeShape(tmplArr, tmplOffset, tShape)
            val shape = meanShapeDistance(uShape, tShape)

            // Monotonic key-hit alignment DP: O(collapsed.length * SAMPLE_COUNT)
            val m = collapsed.length
            prevDp.fill(INF_DIST)
            val k0 = collapsed[0] - 'a'
            val kx0 = SwipeGeometry.keyX(k0)
            val ky0 = SwipeGeometry.keyY(k0)
            for (t in 0 until 3) {
                val d = hypot(kx0 - uXY[t * 2], ky0 - uXY[t * 2 + 1])
                prevDp[t] = d + 0.35f * d * d
            }
            for (j in 1 until m) {
                val kj = collapsed[j] - 'a'
                val kx = SwipeGeometry.keyX(kj)
                val ky = SwipeGeometry.keyY(kj)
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

            val turnPen = computeTurnPenalty(userTurnsXY, collapsed)
            val uni = ln((rank + 2).toDouble()).toFloat()
            val bgBonus = if (prevId >= 0 && wid >= 0) {
                val q = bigrams.lookupHalfBits(prevId, wid)
                if (q > 0) max(0f, (12.0f - q * 0.5f) * 0.085f) else 0f
            } else {
                0f
            }

            val finalScore =
                1.0f * hit.loc +
                    1.5f * shape +
                    0.85f * align +
                    0.45f * turnPen +
                    0.55f * hit.endDist +
                    0.85f * hit.lpen +
                    0.075f * uni -
                    bgBonus

            scored.add(SwipeCandidate(word = display, score = finalScore))
        }

        scored.sortWith { a, b -> a.score.compareTo(b.score) }
        val deduped = ArrayList<SwipeCandidate>(min(maxResults, scored.size))
        val seenLower = HashSet<String>(maxResults * 2)
        for (cand in scored) {
            if (seenLower.add(cand.word.lowercase(Locale.US))) {
                deduped.add(cand)
                if (deduped.size >= maxResults) break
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

    private fun computeTurnPenalty(userTurnsXY: FloatArray, collapsed: String): Float {
        val turnCount = userTurnsXY.size / 2
        if (turnCount == 0) return 0f
        var sumMin = 0f
        for (t in 0 until turnCount) {
            val tx = userTurnsXY[t * 2]
            val ty = userTurnsXY[t * 2 + 1]
            var best = Float.POSITIVE_INFINITY
            for (j in collapsed.indices) {
                val k = collapsed[j] - 'a'
                val d = hypot(tx - SwipeGeometry.keyX(k), ty - SwipeGeometry.keyY(k))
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

    companion object {
        private const val SAMPLE_COUNT = SwipeGeometry.SAMPLE_COUNT
        private const val STRIDE = SAMPLE_COUNT * 2
        private const val BUCKET_COUNT = 26 * 26
        private const val MIN_SWIPE_PATH_LEN = 0.45f
        private const val ENDPOINT_RADIUS = 1.65f
        private const val ENDPOINT_TOP_K = 5
        private const val STAGE1_TOP_N = 80
        private const val CUSTOM_WORD_RANK = 350
        private const val TURN_COS_THRESHOLD = 0.72f
        private const val INF_DIST = 1e9f
        private val EMPTY_FLOAT_ARRAY = FloatArray(0)

        private val ALLOW_LEN2 = hashSetOf(
            "of", "to", "in", "is", "on", "by", "it", "or", "be", "at",
            "as", "an", "we", "us", "if", "my", "do", "no", "he", "up",
            "so", "am", "me", "go", "oh", "ok", "hi", "ad", "ah", "eh",
            "ex", "ha", "id", "ox", "pi", "uh", "um", "ya", "yo", "tv",
            "pm", "mr", "ms", "dr", "vs",
        )

        private val ALLOW_VOWELLESS = hashSetOf("mrs", "hmm", "nth", "shh", "psst")

        private data class ContractionSpec(val display: String, val letters: String, val rank: Int)

        private val CONTRACTIONS = listOf(
            ContractionSpec("don't", "dont", 90),
            ContractionSpec("I'm", "im", 110),
            ContractionSpec("it's", "its", 140),
            ContractionSpec("can't", "cant", 180),
            ContractionSpec("that's", "thats", 210),
            ContractionSpec("didn't", "didnt", 230),
            ContractionSpec("you're", "youre", 250),
            ContractionSpec("won't", "wont", 320),
            ContractionSpec("I've", "ive", 330),
            ContractionSpec("doesn't", "doesnt", 350),
            ContractionSpec("isn't", "isnt", 370),
            ContractionSpec("there's", "theres", 390),
            ContractionSpec("they're", "theyre", 420),
            ContractionSpec("we're", "were", 450),
            ContractionSpec("wasn't", "wasnt", 460),
            ContractionSpec("couldn't", "couldnt", 470),
            ContractionSpec("wouldn't", "wouldnt", 480),
            ContractionSpec("let's", "lets", 500),
            ContractionSpec("I'll", "ill", 520),
            ContractionSpec("what's", "whats", 540),
            ContractionSpec("shouldn't", "shouldnt", 560),
            ContractionSpec("haven't", "havent", 580),
            ContractionSpec("aren't", "arent", 600),
            ContractionSpec("I'd", "id", 620),
            ContractionSpec("he's", "hes", 640),
            ContractionSpec("she's", "shes", 660),
            ContractionSpec("we've", "weve", 700),
            ContractionSpec("you've", "youve", 720),
            ContractionSpec("we'll", "well", 750),
            ContractionSpec("you'll", "youll", 760),
            ContractionSpec("they've", "theyve", 780),
            ContractionSpec("hasn't", "hasnt", 800),
            ContractionSpec("hadn't", "hadnt", 820),
            ContractionSpec("weren't", "werent", 840),
            ContractionSpec("who's", "whos", 860),
        )

        private val SKIP_STRIPPED = hashSetOf(
            "dont", "im", "didnt", "youre", "ive", "doesnt", "isnt", "theres",
            "theyre", "wasnt", "couldnt", "wouldnt", "shouldnt", "havent", "arent",
            "whats", "weve", "youve", "youll", "theyve", "hasnt", "hadnt",
            "werent", "whos", "thats", "hes", "shes",
        )

        fun fromAssets(en30kText: String, bigramsText: String): SwipeDecoder {
            val rawWords = ArrayList<String>(30_000)
            val wordToId = HashMap<String, Int>(45_000)
            run {
                val len = en30kText.length
                var pos = 0
                var id = 0
                while (pos < len) {
                    var lineEnd = en30kText.indexOf('\n', pos)
                    if (lineEnd < 0) lineEnd = len
                    var end = lineEnd
                    if (end > pos && en30kText[end - 1] == '\r') end--
                    if (end > pos) {
                        val word = en30kText.substring(pos, end).trim()
                        if (word.isNotEmpty()) {
                            rawWords.add(word)
                            wordToId[word] = id
                            id++
                        }
                    }
                    pos = lineEnd + 1
                }
            }

            val capacityEstimate = 29_000
            val dispList = ArrayList<String>(capacityEstimate)
            val colList = ArrayList<String>(capacityEstimate)
            val rankList = ArrayList<Int>(capacityEstimate)
            val widList = ArrayList<Int>(capacityEstimate)
            val lenList = ArrayList<Float>(capacityEstimate)
            val flatCoords = ArrayList<FloatArray>(capacityEstimate)
            val bucketLists = Array(BUCKET_COUNT) { ArrayList<Int>() }

            fun addEntry(display: String, letters: String, rank: Int, wordId: Int) {
                val collapsed = SwipeGeometry.collapseLetters(letters)
                if (collapsed.length < 2) return
                val xs = FloatArray(collapsed.length)
                val ys = FloatArray(collapsed.length)
                for (i in collapsed.indices) {
                    val idx = collapsed[i] - 'a'
                    xs[i] = SwipeGeometry.keyX(idx)
                    ys[i] = SwipeGeometry.keyY(idx)
                }
                val tLen = SwipeGeometry.pathLength(xs, ys, collapsed.length)
                val resampled = FloatArray(STRIDE)
                SwipeGeometry.resamplePolyline(xs, ys, collapsed.length, resampled)

                val entryIndex = dispList.size
                dispList.add(display)
                colList.add(collapsed)
                rankList.add(rank)
                widList.add(wordId)
                lenList.add(tLen)
                flatCoords.add(resampled)
                val bucketKey = (collapsed[0] - 'a') * 26 + (collapsed[collapsed.length - 1] - 'a')
                bucketLists[bucketKey].add(entryIndex)
            }

            for (spec in CONTRACTIONS) {
                addEntry(spec.display, spec.letters, spec.rank, wordToId[spec.letters] ?: -1)
            }

            for (i in rawWords.indices) {
                val w = rawWords[i]
                if (w.length < 2) continue
                if (w.length == 2 && !ALLOW_LEN2.contains(w)) continue
                if (w.length >= 3 && !hasVowel(w) && !ALLOW_VOWELLESS.contains(w)) continue
                if (SKIP_STRIPPED.contains(w)) continue
                addEntry(w, w, i, i)
            }

            val total = dispList.size
            val templatesXY = FloatArray(total * STRIDE)
            for (i in 0 until total) {
                flatCoords[i].copyInto(templatesXY, destinationOffset = i * STRIDE)
            }

            val buckets = Array(BUCKET_COUNT) { b ->
                val list = bucketLists[b]
                if (list.isEmpty()) EMPTY_INT_ARRAY else list.toIntArray()
            }

            val bigrams = SwipeBigramTable.parse(bigramsText)
            return SwipeDecoder(
                displayWords = dispList.toTypedArray(),
                collapsedWords = colList.toTypedArray(),
                ranks = rankList.toIntArray(),
                wordIds = widList.toIntArray(),
                templateLens = lenList.toFloatArray(),
                templatesXY = templatesXY,
                buckets = buckets,
                wordToId = wordToId,
                bigrams = bigrams,
            )
        }

        private fun hasVowel(word: String): Boolean {
            for (c in word) {
                if (c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y') {
                    return true
                }
            }
            return false
        }

        private val EMPTY_INT_ARRAY = IntArray(0)
    }
}
