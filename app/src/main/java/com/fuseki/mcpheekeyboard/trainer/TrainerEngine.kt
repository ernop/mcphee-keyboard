package com.fuseki.mcpheekeyboard.trainer

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.telemetry.TrainingKeyStatRecord
import com.fuseki.mcpheekeyboard.telemetry.TrainingResultRecord
import com.fuseki.mcpheekeyboard.telemetry.TrainingRunRecord
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
        SKIPPED("skipped", "Skipped"),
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

    data class LetterPress(
        /** The key's primary letter, the same for every letter a merged key can type. */
        val key: Char,
        /** Whether this was the key the target needed next, given the text already in the field. */
        val needed: Boolean,
    )

    /**
     * The raw counts of one item or, added up, of every item on one layout. Each figure the trainer
     * shows is computed from them, and they are stored with the run so that other definitions can be
     * computed later. A figure is null when nothing it is based on was recorded.
     */
    @Serializable
    data class DrillCounts(
        /** Words in the targets, and how many of them are in the final text. */
        val words: Int = 0,
        val wordsRight: Int = 0,
        /**
         * Words the decoder had to read, which are those typed to the end, and how many of them Space
         * alone gives as the target has them, whatever was tapped or taken back after that.
         */
        val wordsDecoded: Int = 0,
        val wordsDecodedRight: Int = 0,
        /** Right words that a tapped suggestion put in place of what Space alone gives. */
        val fixesTapped: Int = 0,
        /** Words of which only the beginning or nothing was typed and a tapped suggestion added the rest. */
        val completionsTapped: Int = 0,
        /** Characters of the final text, and the time from an item's first press to its last. */
        val characters: Int = 0,
        val typingMs: Long = 0L,
        val characterPresses: Int = 0,
        val letterPresses: Int = 0,
        val letterPressesRight: Int = 0,
        val backspaceTaps: Int = 0,
        val backspaceRepeats: Int = 0,
        /** Edit distance between target and final text, and the longer of the two lengths. */
        val wrongCharacters: Int = 0,
        val comparedCharacters: Int = 0,
    ) {
        val wordsPerMinute: Double?
            get() = if (typingMs > 0L) characters / 5.0 / (typingMs / 60_000.0) else null
        val errorRatePct: Double? get() = pct(wrongCharacters, comparedCharacters)
        val rightLetterKeyPct: Double? get() = pct(letterPressesRight, letterPresses)
        val rightWordPct: Double? get() = pct(wordsRight, words)
        val decoderRightPct: Double? get() = pct(wordsDecodedRight, wordsDecoded)
        val fixesTappedPct: Double? get() = pct(fixesTapped, words)

        private fun pct(part: Int, whole: Int): Double? = if (whole > 0) part * 100.0 / whole else null

        operator fun plus(o: DrillCounts) = DrillCounts(
            words = words + o.words,
            wordsRight = wordsRight + o.wordsRight,
            wordsDecoded = wordsDecoded + o.wordsDecoded,
            wordsDecodedRight = wordsDecodedRight + o.wordsDecodedRight,
            fixesTapped = fixesTapped + o.fixesTapped,
            completionsTapped = completionsTapped + o.completionsTapped,
            characters = characters + o.characters,
            typingMs = typingMs + o.typingMs,
            characterPresses = characterPresses + o.characterPresses,
            letterPresses = letterPresses + o.letterPresses,
            letterPressesRight = letterPressesRight + o.letterPressesRight,
            backspaceTaps = backspaceTaps + o.backspaceTaps,
            backspaceRepeats = backspaceRepeats + o.backspaceRepeats,
            wrongCharacters = wrongCharacters + o.wrongCharacters,
            comparedCharacters = comparedCharacters + o.comparedCharacters,
        )
    }

    data class ItemOutcome(
        val item: DrillItem,
        val typedText: String,
        val cause: MissCause,
        val counts: DrillCounts,
        val letterPresses: List<LetterPress>,
        /** The keys of the letters deleted with Backspace, by tap or hold. */
        val deletedKeys: List<Char>,
        /** What Space alone gives and what was offered for a one-word item; none for a sentence. */
        val decoderWord: String?,
        val offeredCandidates: List<String>,
    ) {
        val matchedExact: Boolean get() = cause == MissCause.EXACT
    }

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

    /** Collects what is done on the keyboard while one prompt is shown. */
    class ItemInput(private val item: DrillItem) {
        private val keyOf = charToPrimaryKeyMap(item.design)
        private val targetKeys = physicalSignature(item.target, keyOf)
        private val letterPresses = ArrayList<LetterPress>()
        private val deletedKeys = ArrayList<Char>()
        /** Every typed word as the decoder first read it, with what stands there now. */
        private val finishedWords = ArrayList<TrainerLiveBridge.FinishedWord>()
        private var typedSinceWord = false
        private var characterPresses = 0
        private var backspaceTaps = 0
        private var backspaceRepeats = 0
        private var firstInputMs: Long? = null
        private var lastInputMs = 0L

        /** [textBeforeCaret] is the field's text before this press changes it. */
        fun onKey(key: TrainerLiveBridge.KeyInput, textBeforeCaret: String) {
            // A Space before any text belongs to the item before, which a tapped suggestion ended.
            if (key.text == " " && textBeforeCaret.isBlank()) return
            onInputAt(key.downMs)
            if (key.keyCode == KeyCode.DELETE) {
                if (key.repeatIndex > 0) backspaceRepeats++ else backspaceTaps++
                physicalSignature(textBeforeCaret.takeLast(1), keyOf).forEach(deletedKeys::add)
            }
            if (key.keyCode == 0 || key.text.any { it.isLetterOrDigit() }) typedSinceWord = true
            if (key.text.isEmpty()) return
            characterPresses++
            val before = physicalSignature(textBeforeCaret, keyOf)
            for (pressed in physicalSignature(key.text, keyOf)) {
                val needed = errorsSoFar(before + pressed, targetKeys) == errorsSoFar(before, targetKeys)
                letterPresses.add(LetterPress(pressed, needed))
            }
        }

        fun onWord(word: TrainerLiveBridge.FinishedWord) {
            word.suggestionTapMs?.let(::onInputAt)
            // With nothing typed since the last word, it is that word again and no new reading.
            val last = finishedWords.lastOrNull()?.takeIf { !typedSinceWord && word.rawTyped.isNotEmpty() }
            when (word.rawTyped) {
                last?.committedText -> change(finishedWords.lastIndex, word.committedText, word.suggestionTapMs ?: last.suggestionTapMs)
                // Backspace took the correction or the tapped suggestion back.
                last?.rawTyped -> change(finishedWords.lastIndex, word.committedText, word.suggestionTapMs)
                else -> addWord(word)
            }
        }

        fun onReplacement(change: TrainerLiveBridge.ReplacedWord) {
            onInputAt(change.tapMs)
            val i = finishedWords.indexOfLast { it.committedText == change.from }
            if (i >= 0) {
                change(i, change.to, change.tapMs)
            } else {
                // A swiped word, of which the decoder's reading is what the swipe wrote.
                addWord(
                    TrainerLiveBridge.FinishedWord(
                        change.runId, change.layoutId, change.from, change.from, change.to, emptyList(), change.tapMs,
                    ),
                )
            }
        }

        private fun addWord(word: TrainerLiveBridge.FinishedWord) {
            finishedWords.add(word)
            typedSinceWord = false
        }

        private fun change(i: Int, committedText: String, tapMs: Long?) {
            finishedWords[i] = finishedWords[i].copy(committedText = committedText, suggestionTapMs = tapMs)
        }

        private fun onInputAt(ms: Long) {
            if (firstInputMs == null) firstInputMs = ms
            lastInputMs = maxOf(lastInputMs, ms)
        }

        /** [typedText] is the final text without the Space that submitted it; empty when skipped. */
        fun outcome(typedText: String, isVerifiedWord: (String) -> Boolean): ItemOutcome {
            val targetWords = item.target.split(' ')
            val typedWords = typedText.split(' ').filter { it.isNotEmpty() }
            // How each word was finished; null for a word no decoding touched, which stands as typed.
            // Of equal words, the one finished last is the last in the text.
            val unmatched = finishedWords.flatMap { end -> end.committedText.split(' ').map { it to end } }.toMutableList()
            val finished = typedWords.asReversed().map { w ->
                unmatched.indexOfLast { it.first == bare(w) }.takeIf { it >= 0 }?.let { unmatched.removeAt(it).second }
            }.asReversed()
            val completed = finished.map { it != null && it.suggestionTapMs != null && isBeginning(it.rawTyped, it.committedText) }
            val decoded = typedWords.indices.filterNot { completed[it] }
            val bareTargets = targetWords.map(::bare)
            /** How word [i] was finished, if another word stands there now than the decoder read. */
            fun changed(i: Int) = finished[i]?.takeIf { it.decoderWord != it.committedText }
            val typingMs = firstInputMs?.let { lastInputMs - it } ?: 0L
            return ItemOutcome(
                item = item,
                typedText = typedText,
                cause = causeOf(typedText, targetWords, typedWords, finished, isVerifiedWord),
                counts = DrillCounts(
                    words = targetWords.size,
                    wordsRight = countIn(targetWords, typedWords),
                    wordsDecoded = decoded.size,
                    wordsDecodedRight = countIn(bareTargets, decoded.map { changed(it)?.decoderWord ?: bare(typedWords[it]) }),
                    fixesTapped = countIn(bareTargets, decoded.filter { changed(it)?.suggestionTapMs != null }.map { bare(typedWords[it]) }),
                    completionsTapped = completed.count { it },
                    // Text that no timed press or tap produced has no speed.
                    characters = if (typingMs > 0L) typedText.length else 0,
                    typingMs = typingMs,
                    characterPresses = characterPresses,
                    letterPresses = letterPresses.size,
                    letterPressesRight = letterPresses.count { it.needed },
                    backspaceTaps = backspaceTaps,
                    backspaceRepeats = backspaceRepeats,
                    wrongCharacters = editDistance(typedText, item.target),
                    comparedCharacters = maxOf(typedText.length, item.target.length),
                ),
                letterPresses = letterPresses.toList(),
                deletedKeys = deletedKeys.toList(),
                decoderWord = finished.singleOrNull()?.decoderWord,
                offeredCandidates = finished.singleOrNull()?.offeredCandidates.orEmpty(),
            )
        }

        /** The first cause in [MissCause] order that explains any wrong word of the item. */
        private fun causeOf(
            typedText: String,
            targetWords: List<String>,
            typedWords: List<String>,
            finished: List<TrainerLiveBridge.FinishedWord?>,
            isVerifiedWord: (String) -> Boolean,
        ): MissCause {
            val raw = typedWords.zip(finished) { word, end -> end?.rawTyped ?: word }
            fun cause(target: String, typed: String, rawTyped: String, offered: List<String>) =
                classifyOutcome(item.design, target, typed, rawTyped, offered, isVerifiedWord)
            val whole = cause(item.target, typedText, raw.joinToString(" "), emptyList())
            // The whole texts settle most cases, and are all there is to compare when words do not pair up.
            if (whole != MissCause.WRONG_KEY || targetWords.size != typedWords.size) return whole
            return targetWords.indices
                .filter { targetWords[it] != typedWords[it] }
                .minOf { cause(targetWords[it], typedWords[it], raw[it], finished[it]?.offeredCandidates.orEmpty()) }
        }

        private fun isBeginning(typed: String, word: String): Boolean {
            val typedKeys = physicalSignature(typed, keyOf)
            val wordKeys = physicalSignature(word, keyOf)
            return typedKeys.length < wordKeys.length && wordKeys.startsWith(typedKeys)
        }
    }

    fun classifyOutcome(
        design: PrefsStore.QwertyDesign,
        target: String,
        typedText: String,
        rawTyped: String,
        offeredCandidates: List<String>,
        isVerifiedWord: (String) -> Boolean,
    ): MissCause {
        if (typedText == target) return MissCause.EXACT
        if (typedText.isEmpty()) return MissCause.SKIPPED
        val targetWord = bare(target).lowercase()
        if (targetWord.filter { it.isLetter() } == typedText.filter { it.isLetter() }.lowercase()) {
            return MissCause.CONTROL_SLIP
        }
        if (' ' !in targetWord && !isVerifiedWord(targetWord)) return MissCause.MISSING_VOCAB
        val keyOf = charToPrimaryKeyMap(design)
        val rightKeys = physicalSignature(rawTyped, keyOf) == physicalSignature(target, keyOf)
        val offered = offeredCandidates.any { it.equals(targetWord, ignoreCase = true) }
        return if (rightKeys || offered) MissCause.DECODER_RANKING else MissCause.WRONG_KEY
    }

    /** [word] without the punctuation around it, as the decoder sees it. */
    private fun bare(word: String): String = word.trim { !it.isLetterOrDigit() }

    /** How many of [wanted] are in [present], each of which counts once. */
    private fun countIn(wanted: List<String>, present: List<String>): Int {
        val left = present.toMutableList()
        return wanted.count(left::remove)
    }

    /** Edit distances from [typed] to every beginning of [target], from the empty one to all of it. */
    private fun distancesToBeginnings(typed: String, target: String): IntArray {
        var row = IntArray(target.length + 1) { it }
        for (i in 1..typed.length) {
            val next = IntArray(target.length + 1)
            next[0] = i
            for (j in 1..target.length) {
                val replaced = row[j - 1] + if (typed[i - 1] == target[j - 1]) 0 else 1
                next[j] = minOf(replaced, row[j] + 1, next[j - 1] + 1)
            }
            row = next
        }
        return row
    }

    internal fun editDistance(typed: String, target: String): Int = distancesToBeginnings(typed, target).last()

    /** The fewest errors with which [typed] can be read as a beginning of [target]. */
    private fun errorsSoFar(typed: String, target: String): Int = distancesToBeginnings(typed, target).min()

    /** The counts of each layout of [plan], by layout id, in the order A, B. */
    fun countsByLayout(plan: DrillPlan, outcomes: List<ItemOutcome>): Map<String, DrillCounts> =
        listOfNotNull(plan.layoutA, plan.layoutB).associate { design ->
            design.id to outcomes.filter { it.item.design == design }.map { it.counts }.fold(DrillCounts(), DrillCounts::plus)
        }

    fun runRecord(
        runId: String,
        plan: DrillPlan,
        outcomes: List<ItemOutcome>,
        startedAtMs: Long,
        endedAtMs: Long? = null,
    ): TrainingRunRecord {
        val counts = countsByLayout(plan, outcomes)
        // Two layouts have no speed or accuracy in common; the summary keeps the counts of both.
        val only = counts.values.singleOrNull()
        return TrainingRunRecord(
            runId = runId,
            startedAtMs = startedAtMs,
            endedAtMs = endedAtMs,
            mode = plan.mode.id,
            layoutA = plan.layoutA.id,
            geometryA = KeyboardLayout.geometryId(plan.layoutA),
            layoutB = plan.layoutB?.id,
            geometryB = plan.layoutB?.let { KeyboardLayout.geometryId(it) },
            seed = plan.seed,
            itemCount = plan.items.size,
            completedCount = outcomes.size,
            netWpm = only?.wordsPerMinute,
            rawKeyAccPct = only?.rightLetterKeyPct,
            decoderTop1Pct = only?.decoderRightPct,
            finalWordAccPct = only?.rightWordPct,
            chipRescuePct = only?.fixesTappedPct,
            backspaceTaps = counts.values.sumOf { it.backspaceTaps },
            backspaceRepeats = counts.values.sumOf { it.backspaceRepeats },
            summaryJson = if (outcomes.isEmpty()) null else countsJson.encodeToString(counts),
        )
    }

    /** The counts [runRecord] stored, by layout id; null for a run without them. */
    fun storedCounts(run: TrainingRunRecord): Map<String, DrillCounts>? =
        run.summaryJson?.let { countsJson.decodeFromString<Map<String, DrillCounts>>(it) }

    /** Zeros are written out, so that a count of zero cannot be taken for one that was not kept. */
    private val countsJson = Json { encodeDefaults = true }

    fun resultRecord(runId: String, outcome: ItemOutcome, tsMs: Long): TrainingResultRecord {
        val item = outcome.item
        val counts = outcome.counts
        return TrainingResultRecord(
            runId = runId,
            blockIndex = item.blockIndex,
            itemIndex = item.itemIndex,
            layoutId = item.design.id,
            geometryId = KeyboardLayout.geometryId(item.design),
            targetText = item.target,
            typedText = outcome.typedText,
            top1Candidate = outcome.decoderWord,
            offeredJson = outcome.offeredCandidates.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            matchedExact = outcome.matchedExact,
            top1Matched = counts.wordsDecodedRight == counts.words,
            chipRescued = counts.fixesTapped > 0,
            causeCode = outcome.cause.code,
            rawTaps = counts.characterPresses,
            letterPresses = counts.letterPresses,
            letterPressesRight = counts.letterPressesRight,
            backspaceTaps = counts.backspaceTaps,
            backspaceRepeats = counts.backspaceRepeats,
            durationMs = counts.typingMs,
            tsMs = tsMs,
        )
    }

    /** Presses, wrong presses and deletions of every letter key used, the most error-prone first. */
    fun keyStats(runId: String, outcomes: List<ItemOutcome>): List<TrainingKeyStatRecord> =
        outcomes.groupBy { it.item.design }.flatMap { (design, done) ->
            val letters = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design).flatten()
                .filter { it.isLetterKey }.associate { it.primaryLetter to it.representedLetters() }
            val presses = done.flatMap { it.letterPresses }
            val deleted = done.flatMap { it.deletedKeys }
            (presses.map { it.key } + deleted).distinct().map { key ->
                TrainingKeyStatRecord(
                    runId = runId,
                    layoutId = design.id,
                    geometryId = KeyboardLayout.geometryId(design),
                    keyLabel = letters.getValue(key),
                    taps = presses.count { it.key == key },
                    misses = presses.count { it.key == key && !it.needed },
                    backspaces = deleted.count { it == key },
                )
            }
        }.sortedWith(compareByDescending<TrainingKeyStatRecord> { it.misses }.thenByDescending { it.backspaces }.thenByDescending { it.taps })

    /** The keys of [stats] with an error, by layout id: the same letters can be on another key of layout B. */
    fun keysWithErrors(stats: List<TrainingKeyStatRecord>): Map<String, List<TrainingKeyStatRecord>> =
        stats.filter { it.misses > 0 || it.backspaces > 0 }.groupBy { it.layoutId }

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
