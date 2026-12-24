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
         * Words that Space alone gives for what was typed to the end or swiped, and how many of them are
         * right, whatever was tapped or taken back after that.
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

    /** What was typed or swiped and what Space alone gives for it; not [whole] if a tap added the rest. */
    private class Reading(val typed: String, val decoderWord: String, val offered: List<String>, val whole: Boolean)

    private fun asTyped(text: String, whole: Boolean = true) = Reading(text, text, emptyList(), whole)

    /** A word in the field and the readings it came from. Words that an edit split share theirs. */
    private class FieldWord(val text: String, val history: List<Reading>, val tapped: Boolean, val typedIn: Boolean) {
        /** Typing in a word makes it another one, until the letters that were read are back. */
        val readings: List<Reading> get() = if (typedIn) history.filter { it.whole && it.typed == text } else history
    }

    private enum class Input { KEY, WORD, TAP }

    /**
     * Collects what is done on the keyboard while one prompt is shown. Each report comes with the field's
     * text and caret before its edit, and the text of the next report shows what that edit did.
     */
    class ItemInput(private val item: DrillItem) {
        private val keyOf = charToPrimaryKeyMap(item.design)
        private val targetKeys = physicalSignature(item.target, keyOf)
        private val letterPresses = ArrayList<LetterPress>()
        private val deletedKeys = ArrayList<Char>()
        private var words = emptyList<FieldWord>()
        private var lastInput = Input.KEY
        private var characterPresses = 0
        private var backspaceTaps = 0
        private var backspaceRepeats = 0
        private var firstInputMs: Long? = null
        private var lastInputMs = 0L

        fun onKey(key: TrainerLiveBridge.KeyInput, text: String, caret: Int) {
            val textBeforeCaret = text.take(caret)
            // A Space before any text belongs to the item before, which a tapped suggestion ended.
            if (key.text == " " && textBeforeCaret.isBlank()) return
            onInput(Input.KEY, key.downMs, text)
            if (key.keyCode == KeyCode.DELETE) {
                if (key.repeatIndex > 0) backspaceRepeats++ else backspaceTaps++
                physicalSignature(textBeforeCaret.takeLast(1), keyOf).forEach(deletedKeys::add)
            }
            if (key.text.isEmpty()) return
            characterPresses++
            val before = physicalSignature(textBeforeCaret, keyOf)
            for (pressed in physicalSignature(key.text, keyOf)) {
                val needed = errorsSoFar(before + pressed, targetKeys) == errorsSoFar(before, targetKeys)
                letterPresses.add(LetterPress(pressed, needed))
            }
        }

        fun onWord(word: TrainerLiveBridge.FinishedWord, text: String, caret: Int) {
            val tapped = word.suggestionTapMs != null
            onInput(if (tapped) Input.TAP else Input.WORD, word.suggestionTapMs, text)
            val before = bareWords(text.take(caret)).size
            val typed = words.getOrNull(before - 1)?.takeIf { word.rawTyped.isNotEmpty() && it.text == bare(word.rawTyped) }
            // The decoder may have read a part of the word only, such as what follows a hyphen.
            if (typed == null && word.rawTyped.isNotEmpty()) return
            // A word that is finished again was read before, unless the decoder changes it now.
            val again = typed?.takeIf { it.readings.isNotEmpty() && (tapped || word.committedText == word.rawTyped) }
            val whole = !tapped || !isBeginning(word.rawTyped, word.committedText)
            val readings = again?.readings
                ?: listOf(Reading(bare(word.rawTyped.ifEmpty { word.decoderWord }), word.decoderWord, word.offeredCandidates, whole))
            val written = bareWords(word.committedText).map { FieldWord(it, readings, tapped || again?.tapped == true, typedIn = false) }
            words = words.take(if (typed == null) before else before - 1) + written + words.drop(before)
        }

        /** A tap that changes the text other than by finishing the word at the caret. */
        fun onEditTap(tapMs: Long, text: String) = onInput(Input.TAP, tapMs, text)

        private fun onInput(input: Input, atMs: Long?, text: String) {
            readField(text)
            lastInput = input
            if (atMs == null) return
            if (firstInputMs == null) firstInputMs = atMs
            lastInputMs = maxOf(lastInputMs, atMs)
        }

        /** Brings [words] up to [text]. Where they differ, the last input changed the field. */
        private fun readField(text: String) {
            words = aligned(words, bareWords(text))
        }

        /** The words [to]: those that were there before as they are in [from], the others as the last input wrote them. */
        private fun aligned(from: List<FieldWord>, to: List<String>): List<FieldWord> {
            val start = from.zip(to).takeWhile { (old, new) -> old.text == new }.size
            val end = from.drop(start).asReversed().zip(to.drop(start).asReversed()).takeWhile { (old, new) -> old.text == new }.size
            val old = from.subList(start, from.size - end)
            val new = to.subList(start, to.size - end)
            // One tap can change several places. The nearest word that both have is between two of them.
            val between = old.indices.flatMap { i -> new.indices.map { j -> i to j } }
                .filter { (i, j) -> old[i].text == new[j] }
                .minByOrNull { (i, j) -> i + j }
            val changed = if (between == null || old.size == new.size) {
                edited(old, new)
            } else {
                between.let { (i, j) -> edited(old.take(i), new.take(j)) + aligned(old.drop(i), new.drop(j)) }
            }
            return from.take(start) + changed + from.takeLast(end)
        }

        /** The words [to] that the last input put in place of [from]. */
        private fun edited(from: List<FieldWord>, to: List<String>): List<FieldWord> {
            if (from.size == to.size && from.size > 1) {
                return from.zip(to).flatMap { (old, new) -> if (old.text == new) listOf(old) else edited(listOf(old), listOf(new)) }
            }
            // A tap can also change a word before it is read, or insert one.
            fun unread(text: String) = asTyped(text, whole = !isBeginning(from.joinToString(" ") { it.text }, to.joinToString(" ")))
            val readings = when (lastInput) {
                Input.KEY -> from.flatMap { it.history }
                Input.WORD -> from.flatMap { it.readings }
                Input.TAP -> from.flatMap { old -> old.readings.ifEmpty { listOf(unread(old.text)) } }.ifEmpty { listOf(unread("")) }
            }
            return to.map { FieldWord(it, readings.distinct(), tapped = lastInput == Input.TAP, typedIn = lastInput == Input.KEY) }
        }

        /** [typedText] is the final text without the Space that submitted it; empty when skipped. */
        fun outcome(typedText: String, isVerifiedWord: (String) -> Boolean): ItemOutcome {
            readField(typedText)
            val targetWords = item.target.split(' ')
            val typedWords = wordsOf(typedText)
            // A word that no key ended stands as it was typed.
            val readings = words.map { word -> word.readings.ifEmpty { listOf(asTyped(word.text)) } }
            val decoded = spaceGives(readings.flatten().distinct())
            val bareTargets = targetWords.map(::bare)
            val (asGiven, changed) = words.indices.partition { words[it].text in spaceGives(readings[it]) }
            val left = bareTargets.toMutableList().apply { asGiven.forEach { remove(words[it].text) } }
            // Right words for which Space alone gives another: the decoder did not get these targets right.
            val corrected = changed.filter { left.remove(words[it].text) }
            val decoderTargets = bareTargets.toMutableList().apply { corrected.forEach { remove(words[it].text) } }
            val typingMs = firstInputMs?.let { lastInputMs - it } ?: 0L
            val only = words.flatMap { it.readings }.distinct().singleOrNull().takeIf { targetWords.size == 1 }
            return ItemOutcome(
                item = item,
                typedText = typedText,
                cause = causeOf(typedText, targetWords, typedWords, readings, isVerifiedWord),
                counts = DrillCounts(
                    words = targetWords.size,
                    wordsRight = countIn(targetWords, typedWords),
                    wordsDecoded = decoded.size,
                    wordsDecodedRight = countIn(decoderTargets, decoded),
                    fixesTapped = corrected.count { i -> words[i].tapped && readings[i].any { it.whole } },
                    completionsTapped = words.indices.count { i -> words[i].text.isNotEmpty() && readings[i].none { it.whole } },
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
                decoderWord = only?.decoderWord?.ifEmpty { null },
                offeredCandidates = only?.offered.orEmpty(),
            )
        }

        private fun spaceGives(readings: List<Reading>): List<String> =
            readings.filter { it.whole }.flatMap { bareWords(it.decoderWord) }

        /** The first cause in [MissCause] order that explains any wrong word of the item. */
        private fun causeOf(
            typedText: String,
            targetWords: List<String>,
            typedWords: List<String>,
            readings: List<List<Reading>>,
            isVerifiedWord: (String) -> Boolean,
        ): MissCause {
            fun cause(target: String, typed: String, read: List<Reading>, offered: List<String>) =
                classifyOutcome(item.design, target, typed, read.joinToString(" ") { it.typed }, offered, isVerifiedWord)
            val whole = cause(item.target, typedText, readings.flatten().distinct(), emptyList())
            // The whole texts settle most cases, and are all there is to compare when words do not pair up.
            if (whole != MissCause.WRONG_KEY || targetWords.size != typedWords.size) return whole
            return targetWords.indices
                .filter { targetWords[it] != typedWords[it] }
                .minOf { i -> cause(targetWords[i], typedWords[i], readings[i], readings[i].flatMap { it.offered }) }
        }

        private fun isBeginning(typed: String, word: String): Boolean {
            if (typed.isEmpty()) return true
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

    private fun wordsOf(text: String): List<String> = text.split(' ').filter { it.isNotEmpty() }

    private fun bareWords(text: String): List<String> = wordsOf(text).map(::bare)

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

    /** Items were done, and no counts kept: the figures of such a run counted something else than those of today. */
    fun isFromBeforeCounts(run: TrainingRunRecord): Boolean = run.completedCount > 0 && run.summaryJson == null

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
