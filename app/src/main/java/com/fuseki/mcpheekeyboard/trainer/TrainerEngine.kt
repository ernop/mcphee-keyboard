package com.fuseki.mcpheekeyboard.trainer

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.telemetry.TrainingKeyStatRecord
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Pure-Kotlin drill generator, privateImeOptions validator, miss-cause classifier, and scorecard
 * engine for the in-app Keyboard Trainer (`KeyboardTrainerActivity`).
 */
object TrainerEngine {

    enum class DrillMode(val id: String, val label: String, val description: String) {
        QUICK_CHECK("quick_check", "Quick Check", "25 balanced words (~60s)"),
        COLLISION_LAB("collision_lab", "Collision Lab", "Layout-specific merged-key collisions"),
        SENTENCE_RUN("sentence_run", "Sentences", "Short sentences for flow & context"),
        CONTROL_DRILL("control_drill", "Controls", "Caps, apostrophes, and punctuation"),
        AB_TRIAL("ab_trial", "A/B Trial", "Counterbalanced A/H1 -> B/H2 -> B/H1 -> A/H2"),
    }

    enum class MissCause(val code: String, val label: String) {
        EXACT("exact", "Exact"),
        WRONG_KEY("wrong_key", "Wrong key"),
        DECODER_RANKING("decoder_ranking", "Decoder rank"),
        MISSING_VOCAB("missing_vocab", "Missing vocab"),
        CONTROL_SLIP("control_slip", "Control slip"),
    }

    data class PrivateImeSpec(
        val runId: String,
        val design: PrefsStore.QwertyDesign,
        val freezeCalibration: Boolean,
    )

    data class CollisionGroup(
        val signature: String,
        val words: List<String>,
    )

    data class CollisionLabResult(
        val hasMergedCollisions: Boolean,
        val groups: List<CollisionGroup>,
    )

    data class DrillItem(
        val blockIndex: Int,
        val blockLabel: String,
        val itemIndex: Int,
        val design: PrefsStore.QwertyDesign,
        val target: String,
        val hint: String = "",
        val submitOnSpace: Boolean = true,
    )

    data class DrillPlan(
        val mode: DrillMode,
        val layoutA: PrefsStore.QwertyDesign,
        val layoutB: PrefsStore.QwertyDesign?,
        val seed: Long,
        val freezeCalibration: Boolean,
        val items: List<DrillItem>,
        val note: String = "",
    )

    data class ItemOutcome(
        val item: DrillItem,
        val typedText: String,
        val rawTyped: String,
        val top1Candidate: String?,
        val offeredCandidates: List<String>,
        val matchedExact: Boolean,
        val top1Matched: Boolean,
        val chipRescued: Boolean,
        val cause: MissCause,
        val rawTaps: Int,
        val expectedTaps: Int,
        val backspaceTaps: Int,
        val backspaceRepeats: Int,
        val durationMs: Long,
        val touchedKeyLabels: List<String> = emptyList(),
    )

    data class LayoutScore(
        val design: PrefsStore.QwertyDesign,
        val geometryId: String,
        val itemCount: Int,
        val exactCount: Int,
        val top1Count: Int,
        val chipRescueCount: Int,
        val netWpm: Double,
        val rawKeyAccPct: Double,
        val decoderTop1Pct: Double,
        val finalWordAccPct: Double,
        val chipRescuePct: Double,
        val backspaceTaps: Int,
        val backspaceRepeats: Int,
        val causeCounts: Map<MissCause, Int>,
    )

    data class RunScorecard(
        val overall: LayoutScore,
        val layoutAScore: LayoutScore,
        val layoutBScore: LayoutScore?,
        val keyStats: List<TrainingKeyStatRecord>,
    )

    private const val OPT_KEY_DRILL = "mcphee.drill"
    private const val OPT_KEY_LAYOUT = "layout"
    private const val OPT_KEY_FREEZE = "freeze"
    private val RUN_ID_RE = Regex("^[A-Za-z0-9_-]{4,64}$")

    fun formatPrivateImeOptions(
        runId: String,
        design: PrefsStore.QwertyDesign,
        freezeCalibration: Boolean,
    ): String {
        require(RUN_ID_RE.matches(runId)) { "Invalid drill runId: $runId" }
        val freezeVal = if (freezeCalibration) "1" else "0"
        return "$OPT_KEY_DRILL=$runId;$OPT_KEY_LAYOUT=${design.id};$OPT_KEY_FREEZE=$freezeVal"
    }

    /**
     * Parses `privateImeOptions` ONLY when the calling editor belongs to our own app package
     * ([callerPackage] == [ownPackage]). Foreign apps can never override layout or calibration.
     */
    fun parsePrivateImeOptions(
        raw: String?,
        callerPackage: String?,
        ownPackage: String,
    ): PrivateImeSpec? {
        if (raw.isNullOrBlank() || callerPackage.isNullOrBlank() || callerPackage != ownPackage) {
            return null
        }
        val kv = HashMap<String, String>(4)
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0 || eq >= part.lastIndex) continue
            val k = part.substring(0, eq).trim()
            val v = part.substring(eq + 1).trim()
            kv[k] = v
        }
        val runId = kv[OPT_KEY_DRILL]?.takeIf { RUN_ID_RE.matches(it) } ?: return null
        val design = PrefsStore.QwertyDesign.findByIdOrNull(kv[OPT_KEY_LAYOUT]) ?: return null
        val freeze = kv[OPT_KEY_FREEZE] == "1"
        return PrivateImeSpec(runId = runId, design = design, freezeCalibration = freeze)
    }

    /** Maps every lowercase ASCII letter `a..z` to its physical primary key code on [design]. */
    fun charToPrimaryKeyMap(design: PrefsStore.QwertyDesign): CharArray {
        val map = CharArray(26) { ('a'.code + it).toChar() }
        val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
        for (row in rows) {
            for (key in row) {
                val primary = key.primaryLetter ?: continue
                for (ch in key.representedLetters()) {
                    if (ch in 'a'..'z') {
                        map[ch - 'a'] = primary
                    }
                }
            }
        }
        return map
    }

    fun physicalSignature(word: String, primaryMap: CharArray): String {
        val sb = StringBuilder(word.length)
        for (ch in word) {
            val low = ch.lowercaseChar()
            if (low in 'a'..'z') {
                sb.append(primaryMap[low - 'a'])
            }
        }
        return sb.toString()
    }

    /**
     * Dynamically derives true merged-key collisions for [design] by indexing the top lexicon words
     * by physical key signature. On 26-key layouts without merged keys, returns adjacent-key
     * confusable pairs and sets `hasMergedCollisions = false`.
     */
    fun findLayoutCollisions(
        design: PrefsStore.QwertyDesign,
        lexiconLines: Sequence<String>,
        maxVocabWords: Int = 5_000,
        maxGroups: Int = 24,
    ): CollisionLabResult {
        val geom = KeyboardLayout.computeKeyGeometry(design)
        if (!geom.hasMergedKeys) {
            val adjacent = ADJACENT_QWERTY_CONFUSABLES.take(maxGroups).map { pair ->
                CollisionGroup(signature = pair.first, words = listOf(pair.first, pair.second))
            }
            return CollisionLabResult(hasMergedCollisions = false, groups = adjacent)
        }
        val primaryMap = charToPrimaryKeyMap(design)
        val buckets = LinkedHashMap<String, MutableList<Pair<String, Double>>>()
        var rank = 0
        for (rawLine in lexiconLines) {
            if (rank >= maxVocabWords) break
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            val word = (if (tab > 0) line.substring(0, tab) else line).lowercase()
            if (word.length !in 3..8 || !word.all { it in 'a'..'z' }) continue
            rank++
            // Weight prefers high-frequency colliding pairs so Collision Lab tests real everyday ambiguities.
            val weight = 1.0 / (rank + 20.0)
            val sig = physicalSignature(word, primaryMap)
            buckets.getOrPut(sig) { ArrayList(3) }.add(word to weight)
        }
        val scored = buckets.entries
            .filter { it.value.size >= 2 }
            .map { (sig, list) ->
                val topWords = list.sortedByDescending { it.second }.take(3)
                // Score rewards a strong runner-up (true ambiguity, not 1000:1 trivia).
                val runnerUpWeight = topWords[1].second
                val sumWeight = topWords.sumOf { it.second }
                Triple(sig, topWords.map { it.first }, runnerUpWeight * 4.0 + sumWeight)
            }
            .sortedByDescending { it.third }
            .take(maxGroups)
            .map { CollisionGroup(signature = it.first, words = it.second) }

        return CollisionLabResult(hasMergedCollisions = true, groups = scored)
    }

    fun buildDrillPlan(
        mode: DrillMode,
        layoutA: PrefsStore.QwertyDesign,
        layoutB: PrefsStore.QwertyDesign? = null,
        seed: Long = System.currentTimeMillis(),
        lexiconLines: Sequence<String> = emptySequence(),
    ): DrillPlan {
        val rng = Random(seed)
        return when (mode) {
            DrillMode.QUICK_CHECK -> {
                val picked = QUICK_CHECK_WORDS.shuffled(rng).take(25)
                val items = picked.mapIndexed { i, w ->
                    DrillItem(
                        blockIndex = 0,
                        blockLabel = layoutA.shortLabel,
                        itemIndex = i,
                        design = layoutA,
                        target = w,
                        hint = "Tap and press Space",
                    )
                }
                DrillPlan(mode, layoutA, null, seed, freezeCalibration = false, items = items)
            }
            DrillMode.COLLISION_LAB -> {
                val lab = findLayoutCollisions(layoutA, lexiconLines)
                val items = ArrayList<DrillItem>(24)
                val groups = lab.groups.shuffled(rng)
                var idx = 0
                for (g in groups) {
                    if (items.size >= 24) break
                    // Prompt the runner-up first (hardest case), then the primary word.
                    val ordered = if (g.words.size >= 2) listOf(g.words[1], g.words[0]) else g.words
                    for (w in ordered) {
                        if (items.size >= 24) break
                        val peers = g.words.filter { it != w }.joinToString(", ")
                        val label = if (lab.hasMergedCollisions) "Collides with: $peers" else "Near key pair: $peers"
                        items.add(
                            DrillItem(
                                blockIndex = 0,
                                blockLabel = layoutA.shortLabel,
                                itemIndex = idx++,
                                design = layoutA,
                                target = w,
                                hint = label,
                            ),
                        )
                    }
                }
                val note = if (lab.hasMergedCollisions) {
                    "Derived ${lab.groups.size} merged-key collision groups from ${layoutA.shortLabel}"
                } else {
                    "${layoutA.shortLabel} has 26 separate letter keys (no merged collisions); drilling adjacent confusables"
                }
                DrillPlan(mode, layoutA, null, seed, freezeCalibration = false, items = items, note = note)
            }
            DrillMode.SENTENCE_RUN -> {
                val sentences = SENTENCE_PROMPTS.shuffled(rng).take(6)
                val items = sentences.mapIndexed { i, s ->
                    DrillItem(
                        blockIndex = 0,
                        blockLabel = layoutA.shortLabel,
                        itemIndex = i,
                        design = layoutA,
                        target = s,
                        hint = "Type sentence and press Enter",
                        submitOnSpace = false,
                    )
                }
                DrillPlan(mode, layoutA, null, seed, freezeCalibration = false, items = items)
            }
            DrillMode.CONTROL_DRILL -> {
                val controls = CONTROL_PROMPTS.shuffled(rng).take(18)
                val items = controls.mapIndexed { i, (target, hint) ->
                    DrillItem(
                        blockIndex = 0,
                        blockLabel = layoutA.shortLabel,
                        itemIndex = i,
                        design = layoutA,
                        target = target,
                        hint = hint,
                    )
                }
                DrillPlan(mode, layoutA, null, seed, freezeCalibration = false, items = items)
            }
            DrillMode.AB_TRIAL -> {
                val b = layoutB?.takeIf { it != layoutA }
                    ?: PrefsStore.QwertyDesign.entries.first { it != layoutA }
                val (h1, h2) = buildMatchedWordHalves(rng, countPerHalf = 12)
                val blocks = listOf(
                    Triple(0, layoutA, h1),
                    Triple(1, b, h2),
                    Triple(2, b, h1),
                    Triple(3, layoutA, h2),
                )
                val items = ArrayList<DrillItem>(48)
                var globalIdx = 0
                for ((blockIdx, design, words) in blocks) {
                    val halfTag = if (blockIdx == 0 || blockIdx == 2) "H1" else "H2"
                    val label = "Block ${blockIdx + 1}/4 \u00b7 ${design.chipCode} ($halfTag)"
                    for (w in words) {
                        items.add(
                            DrillItem(
                                blockIndex = blockIdx,
                                blockLabel = label,
                                itemIndex = globalIdx++,
                                design = design,
                                target = w,
                                hint = "Calibration frozen for fair A/B trial",
                            ),
                        )
                    }
                }
                DrillPlan(
                    mode = mode,
                    layoutA = layoutA,
                    layoutB = b,
                    seed = seed,
                    freezeCalibration = true,
                    items = items,
                    note = "Counterbalanced A/H1 -> B/H2 -> B/H1 -> A/H2 with frozen calibration",
                )
            }
        }
    }

    /**
     * Splits a balanced pool into two difficulty-matched halves (`H1`, `H2`) by pairing words of
     * equal length so A and B face matched character lengths and difficulty.
     */
    internal fun buildMatchedWordHalves(rng: Random, countPerHalf: Int): Pair<List<String>, List<String>> {
        val byLen = QUICK_CHECK_WORDS.groupBy { it.length }.toSortedMap()
        val h1 = ArrayList<String>(countPerHalf)
        val h2 = ArrayList<String>(countPerHalf)
        val pairs = ArrayList<Pair<String, String>>()
        for ((_, group) in byLen) {
            val shuffled = group.shuffled(rng)
            var i = 0
            while (i + 1 < shuffled.size) {
                pairs.add(shuffled[i] to shuffled[i + 1])
                i += 2
            }
        }
        for ((a, b) in pairs.shuffled(rng).take(countPerHalf)) {
            if (rng.nextBoolean()) {
                h1.add(a)
                h2.add(b)
            } else {
                h1.add(b)
                h2.add(a)
            }
        }
        return h1 to h2
    }

    fun classifyOutcome(
        design: PrefsStore.QwertyDesign,
        target: String,
        typedText: String,
        rawTyped: String,
        top1Candidate: String?,
        offeredCandidates: List<String>,
        isVerifiedWord: (String) -> Boolean,
    ): MissCause {
        val cleanTarget = target.trim()
        val cleanTyped = typedText.trim()
        if (cleanTyped == cleanTarget) return MissCause.EXACT

        val targetLetters = cleanTarget.filter { it.isLetter() }.lowercase()
        val typedLetters = cleanTyped.filter { it.isLetter() }.lowercase()
        if (targetLetters.isNotEmpty() && targetLetters == typedLetters) {
            return MissCause.CONTROL_SLIP
        }

        val targetLower = cleanTarget.lowercase()
        val isSingleAsciiWord = targetLower.all { it in 'a'..'z' }
        if (isSingleAsciiWord && !isVerifiedWord(targetLower)) {
            return MissCause.MISSING_VOCAB
        }

        if (isSingleAsciiWord) {
            val primaryMap = charToPrimaryKeyMap(design)
            val targetSig = physicalSignature(targetLower, primaryMap)
            val rawSig = physicalSignature(rawTyped.ifBlank { cleanTyped }, primaryMap)
            val offeredLower = offeredCandidates.map { it.lowercase() }
            if (
                (rawSig.isNotEmpty() && rawSig == targetSig) ||
                targetLower in offeredLower ||
                (top1Candidate != null && top1Candidate.equals(cleanTyped, ignoreCase = true) && rawSig == targetSig)
            ) {
                return MissCause.DECODER_RANKING
            }
        }
        return MissCause.WRONG_KEY
    }

    fun computeScorecard(
        runId: String,
        plan: DrillPlan,
        outcomes: List<ItemOutcome>,
    ): RunScorecard {
        fun scoreFor(design: PrefsStore.QwertyDesign, subset: List<ItemOutcome>): LayoutScore {
            val n = subset.size
            val exact = subset.count { it.matchedExact }
            val top1 = subset.count { it.top1Matched }
            val rescued = subset.count { it.chipRescued }
            val bkspTaps = subset.sumOf { it.backspaceTaps }
            val bkspRepeats = subset.sumOf { it.backspaceRepeats }
            val totalDurationMs = subset.sumOf { it.durationMs.coerceAtLeast(100L) }
            val correctChars = subset.filter { it.matchedExact }.sumOf { it.item.target.length + 1 }
            val minutes = max(totalDurationMs / 60_000.0, 1.0 / 60.0)
            val netWpm = (correctChars / 5.0) / minutes
            val totalRawTaps = subset.sumOf { it.rawTaps.coerceAtLeast(it.expectedTaps) }
            val expectedTaps = subset.sumOf { it.expectedTaps }
            val rawKeyAccPct = if (totalRawTaps > 0) {
                ((expectedTaps.toDouble() - bkspTaps.toDouble()).coerceAtLeast(0.0) * 100.0 / totalRawTaps)
                    .coerceIn(0.0, 100.0)
            } else {
                0.0
            }
            val finalAccPct = if (n > 0) exact * 100.0 / n else 0.0
            val top1Pct = if (n > 0) top1 * 100.0 / n else 0.0
            val rescuePct = if (n > 0) rescued * 100.0 / n else 0.0
            val causes = MissCause.entries.associateWith { c -> subset.count { it.cause == c } }
            return LayoutScore(
                design = design,
                geometryId = KeyboardLayout.geometryId(design),
                itemCount = n,
                exactCount = exact,
                top1Count = top1,
                chipRescueCount = rescued,
                netWpm = round1(netWpm),
                rawKeyAccPct = round1(rawKeyAccPct),
                decoderTop1Pct = round1(top1Pct),
                finalWordAccPct = round1(finalAccPct),
                chipRescuePct = round1(rescuePct),
                backspaceTaps = bkspTaps,
                backspaceRepeats = bkspRepeats,
                causeCounts = causes,
            )
        }

        val aItems = outcomes.filter { it.item.design == plan.layoutA }
        val bItems = plan.layoutB?.let { b -> outcomes.filter { it.item.design == b } }.orEmpty()
        val overall = scoreFor(plan.layoutA, outcomes)
        val scoreA = scoreFor(plan.layoutA, aItems)
        val scoreB = plan.layoutB?.let { b -> scoreFor(b, bItems) }

        val keyAcc = LinkedHashMap<Pair<PrefsStore.QwertyDesign, String>, IntArray>()
        for (o in outcomes) {
            val labels = o.touchedKeyLabels
            for (lbl in labels) {
                val arr = keyAcc.getOrPut(o.item.design to lbl) { IntArray(3) }
                arr[0]++
                if (!o.matchedExact) arr[1]++
                if (o.backspaceTaps > 0) arr[2]++
            }
        }
        val keyStats = keyAcc.entries
            .map { (k, arr) ->
                TrainingKeyStatRecord(
                    runId = runId,
                    layoutId = k.first.id,
                    geometryId = KeyboardLayout.geometryId(k.first),
                    keyLabel = k.second,
                    taps = arr[0],
                    misses = arr[1],
                    backspaces = arr[2],
                )
            }
            .sortedWith(compareByDescending<TrainingKeyStatRecord> { it.misses }.thenByDescending { it.backspaces }.thenByDescending { it.taps })

        return RunScorecard(
            overall = overall,
            layoutAScore = scoreA,
            layoutBScore = scoreB,
            keyStats = keyStats,
        )
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0

    private val QUICK_CHECK_WORDS = listOf(
        "the", "and", "for", "you", "not", "but", "all", "can", "had", "her",
        "was", "one", "our", "out", "day", "get", "has", "him", "his", "how",
        "time", "year", "work", "back", "good", "make", "know", "take", "into", "just",
        "look", "only", "come", "over", "also", "like", "then", "them", "when", "what",
        "about", "would", "there", "their", "which", "could", "other", "after", "first", "think",
        "where", "right", "still", "house", "world", "great", "small", "found", "quick", "exact",
        "people", "should", "around", "before", "little", "change", "number", "really", "always", "friend",
        "because", "through", "another", "between", "thought", "without", "nothing", "morning", "weather", "project",
        "keyboard", "question", "together", "remember", "possible", "computer", "language", "document", "personal", "schedule",
    )

    private val ADJACENT_QWERTY_CONFUSABLES = listOf(
        "form" to "from",
        "quite" to "quiet",
        "trial" to "trail",
        "angel" to "angle",
        "dairy" to "diary",
        "there" to "three",
        "word" to "work",
        "food" to "good",
        "home" to "hone",
        "band" to "hand",
        "best" to "rest",
        "test" to "text",
        "plan" to "play",
        "part" to "past",
        "live" to "love",
        "mind" to "kind",
    )

    private val SENTENCE_PROMPTS = listOf(
        "The quick note should be ready before noon.",
        "Please send the updated schedule when you get home.",
        "I heard the train arrive near the south bridge.",
        "We should compare both keyboards on real prose.",
        "Write a short draft and check the punctuation.",
        "Tomorrow morning looks clear for the long drive.",
        "Keep the layout simple and easy to read.",
        "Let me know if anything looks out of place.",
    )

    private val CONTROL_PROMPTS = listOf(
        "don't" to "Apostrophe contraction",
        "it's" to "Apostrophe contraction",
        "you're" to "Apostrophe contraction",
        "can't" to "Apostrophe contraction",
        "we'll" to "Apostrophe contraction",
        "I'm" to "Capital I + apostrophe",
        "Hello," to "Shift + trailing comma",
        "Wait." to "Shift + trailing period",
        "Ready?" to "Shift + question mark",
        "Monday," to "Proper noun + comma",
        "Friday." to "Proper noun + period",
        "Why?" to "Shift + question mark",
        "SpaceX" to "Mixed-case proper noun",
        "Yes," to "Short word + comma",
        "No." to "Short word + period",
        "Really?" to "Shift + question mark",
        "didn't" to "Longer contraction",
        "that's" to "Apostrophe contraction",
        "won't" to "Apostrophe contraction",
        "O'Brien" to "Capital + apostrophe proper noun",
    )
}
