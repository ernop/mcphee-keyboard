package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
import com.fuseki.mcpheekeyboard.suggest.Evidence
import com.fuseki.mcpheekeyboard.suggest.KeptWords
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.ODDS_ESTIMATE_NAMES
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.RuleVerdict
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.suggest.WordQuestion
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.suggest.joinsLetter
import com.fuseki.mcpheekeyboard.suggest.lettersOf
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.system.measureNanoTime

/**
 * Asks the app's Space check about words as they were typed on the phone, with the recorded presses
 * and only what the keyboard knew then. `scripts/replay-space.py` writes the input (private text; keep
 * it outside git), runs this and judges the answers. The input's first line is a [Recording], every
 * other line a [Group] of words typed with the same knowledge.
 */
class SpaceReplayTest {

    @Serializable
    private class Recording(
        val boards: List<RecordedBoard>,
        /** For each layout and keyboard height, every press that says where its letter is pressed, oldest first. */
        val pressed: List<List<RecordedPress>>,
        val words: List<Words>,
        /** What the learned model reads, oldest first; a group knows the first ones. */
        val keys: List<Key>,
        val writes: List<Write>,
        val texts: List<Text>,
        val corrections: List<Correction>,
        /** The numbers of the rule, as in its file; null for those of the app. */
        val rule: JsonObject?,
        /** Answer with every word that could be meant and its evidence. */
        val candidates: Boolean,
        /** Also measure how long each answer takes. */
        val times: Boolean,
    )

    /** The words and names known at some time. */
    @Serializable
    private class Words(
        val words: List<String>,
        val contacts: List<String>,
        val ignored: List<String>,
        /** What an import from the computer would have sent by then, or null for none. */
        val typedLanguage: String?,
    ) {
        val counts: TypedCounts by lazy { typedLanguage?.let { TypedLanguageImport.parse(it).counts } ?: TypedCounts.EMPTY }
    }

    /** A press, or another change of the field, with the word before the caret as recorded with it. */
    @Serializable
    private class Key(val session: Long, val type: String, val label: String?, val word: String?)

    /** A word that a correction wrote. */
    @Serializable
    private class Write(val session: Long, val word: String)

    @Serializable
    private class Text(
        val session: Long,
        val source: PersonalTypingModel.TextSource,
        val message: String?,
        val inputType: Int?,
        val autoCap: Boolean?,
        val design: String?,
        val text: String,
    )

    @Serializable
    private class Correction(
        val kind: String,
        val before: String?,
        val after: String?,
        val operation: String?,
        val target: String?,
        val outcome: String,
        val offered: String?,
        val rank: Int?,
        val ts: Long,
        val session: Long,
    )

    @Serializable
    private class SpacePresses(val count: Int, val sumX: Double, val sumXSq: Double)

    @Serializable
    private class Tapped(val letters: String, val onMergedKeys: String)

    @Serializable
    private class Group(
        val board: Int,
        val words: Int,
        val keys: Int,
        val writes: Int,
        val texts: Int,
        val corrections: Int,
        /** By layout, the letters tapped on it so far. */
        val tapped: Map<String, Tapped>,
        /** When the keyboard last read its records, in milliseconds. */
        val readAt: Long,
        /** Its layout and height in [Recording.pressed], and how many of the presses there it knows. */
        val pressedOn: Int,
        val letterPresses: Int,
        val spacePresses: SpacePresses,
        val typed: List<Typed>,
    )

    /** What TapStreamBuffer.pressesOf gives for a letter: its place, when that is known, and how it got there. */
    @Serializable
    private class Held(val x: Float?, val y: Float?, val chosen: Boolean, val whole: Boolean, val typed: Boolean)

    /** A word at the moment of Space, as KeyboardService.handleBoundaryCommit hands it to the check. */
    @Serializable
    private class Typed(
        val id: Int,
        val word: String,
        /** The last characters before the caret, the word included. */
        val before: String,
        /** The word that was meant, for the fit of the rule; null where nothing is fitted. */
        val meant: String?,
        val held: List<Held>,
        val context: String,
        val takenBack: List<String>,
        val automaticCapitals: Boolean,
        val profile: String,
    )

    @Serializable
    private class Answer(
        val id: Int,
        /** What stands in front of the boundary after Space, when Space works it out from the field. */
        val written: String,
        /** What the row of suggestions, worked out from the typing, marks as the word that Space will write. */
        val marked: String?,
        /** What stands on the screen after each letter when they are read with the whole word; null where one has no place and is not certain. */
        val read: List<String>?,
        /** What Space writes in place of the last of these. */
        val writtenAsRead: String?,
        /** The typed letters are a word the keyboard knew. */
        val known: Boolean,
        /** The suggestions shown while the word stood there, before Space. */
        val row: List<String>,
        /** How the rule decided; none where it was not asked. */
        val verdict: RuleVerdict?,
        /** The word before it in the sentence. */
        val previous: String,
        /** Where each letter's key is taken to be pressed, from a to z. */
        val centers: List<List<Float>>? = null,
        /** The words that could be meant, the typed letters first; none where these stand whatever else fits. */
        val candidates: List<String>? = null,
        /** The same with the last of [read] on the screen, and that first; missing where it is the typed letters. */
        val candidatesAsRead: List<String>? = null,
        /** Where [EvidenceFile] has the numbers of the first of them all, these behind those. */
        var evidenceAt: Int? = null,
        /** What the odds of the meant word are made of. */
        val estimates: List<Float>? = null,
        /** What the decision at Space and the row of suggestions took, in microseconds, and then the reading of each letter. */
        val times: List<Float>? = null,
    ) {
        @Transient
        var readings: List<WordReading> = emptyList()

        @Transient
        var readingsAsRead: List<WordReading> = emptyList()

        @Transient
        lateinit var keys: MeantWordRule.Keys
    }

    /** The first line of the answers: what the evidence of a candidate in [EvidenceFile] and the estimates say, in their order. */
    @Serializable
    private class Columns(val evidence: List<Evidence>, val estimates: List<String>)

    /**
     * The numbers of every candidate, as floats: too many to keep until the end, or to write as text. For the letters on one screen first
     * the evidence of one candidate after another, then their leads.
     */
    private class EvidenceFile(file: File) : Closeable {
        private val out = file.outputStream().buffered()
        private var candidates = 0

        /** Returns the place of the first one, counted in candidates. */
        @Synchronized
        fun add(vararg screens: List<WordReading>): Int {
            val first = candidates
            for (readings in screens) {
                val bytes = ByteBuffer.allocate(readings.sumOf { it.evidence.size + 1 } * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
                for (reading in readings) reading.evidence.forEach(bytes::putFloat)
                for (reading in readings) bytes.putFloat(reading.lead)
                out.write(bytes.array())
                candidates += readings.size
            }
            return first
        }

        override fun close() = out.close()
    }

    @Test
    fun answerForEveryRecordedWord() {
        val path = System.getenv("MCPHEE_SPACE_REPLAY")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_SPACE_REPLAY not set: replay skipped", path != null)
        val lines = EvidenceFile(File("$path.evidence")).use { evidence ->
            answer(File(path!!).readLines(), keyboards = 8) { _, answers ->
                answers.map { Json.encodeToString(it.apply { evidenceAt = evidence.add(readings, readingsAsRead) }) }
            }
        }
        val columns = Json.encodeToString(Columns(Evidence.entries, ODDS_ESTIMATE_NAMES))
        File("$path.answers").writeText((listOf(columns) + lines.flatten()).joinToString("\n", postfix = "\n"))
    }

    /**
     * Two days of a made-up phone: `two_made_up_days` in scripts/test_replay_space.py says what is typed there and
     * why, and makes the file. Each line has the words of one field, then what Space makes of them.
     */
    @Test
    fun aMadeUpRecordingIsAnsweredWithWhatTheKeyboardKnewThen() {
        val lines = checkNotNull(javaClass.getResource("/space-replay.jsonl")).readText().trim().lines()
        val fields = answer(lines, keyboards = 1) { group, answers -> group.typed zip answers }.sortedBy { it.first().second.id }
        assertEquals(
            """
            my glimmerbox is here inbthe blk -> my glimmerbox is here in the blk
            the glimmerbox was red -> the glimmerbox was red
            imimmqqdoa my qqaa -> glimmering my reach
            one fell -> one fell
            inbthe blk zorblst wobblefisg -> in the block zorblst wobblefisg
            sone sone teh teh is housr is housr -> some done the teh is house is house
            imimmqqdoa it is qqaa -> glimmerbox it is reach
            doaqs qqaa -> boxes reach
            zorblst wobblefisg housr -> zorblat wobblefish housr
            doaqs qqaa a yqaq to yqaq yqaq to yqaq -> foxes Wexa a year to hear year to year
            iomd iomd too to too -> gold golf top to too
            my Dqian -> my Brian
            My Dqian -> My Began
            one -> one
            """.trimIndent(),
            fields.joinToString("\n") { words ->
                "${words.joinToString(" ") { it.first.word }} -> ${words.joinToString(" ") { it.second.written }}"
            },
        )
        for ((typed, answer) in fields.flatten()) assertEquals("the row marks it", answer.written, answer.marked ?: typed.word)
        // The same with the letters read while they are typed: what stood there before Space, and what it made of that.
        assertEquals(
            """
            my glimmerbox is here inbthe blk -> my glimmerbox is here in the blk
            the glimmerbox was red -> the glimmerbox was red
            imillerfoc my reac -> glimmering my reach
            one fell -> one fell
            inbthe blo zorblat wobblefisg -> in the block zorblst wobblefisg
            some done teh teh is house is house -> some done the teh is house is house
            glimmerbox it is reac -> glimmerbox it is reach
            boxes reac -> boxes reach
            zorblat wobblefish housr -> zorblat wobblefish housr
            foxes reac a year to hear year to year -> foxes Wexa a year to hear year to year
            gold gold top to too -> gold gold top to too
            my Began -> my Brian
            My Began -> My Began
            one -> one
            """.trimIndent(),
            fields.joinToString("\n") { words ->
                "${words.joinToString(" ") { it.second.read?.last() ?: "?" }} -> ${words.joinToString(" ") { it.second.writtenAsRead ?: "?" }}"
            },
        )
        // All presses on this layout before the fifth field were to the right of their keys, so the keys have moved.
        val middleOfE = fields.map { it.first().second.centers!!['e' - 'a'][0] }
        assertTrue("$middleOfE", middleOfE[4] > middleOfE[0])
        // The evidence says why Space writes what it writes: the fit of the rule rests on that.
        val rule = TestLexiconAssets.meantWordRule
        val decided = fields.flatten().flatMap { (_, answer) ->
            listOf(Triple(answer, answer.readings, answer.written), Triple(answer, answer.readingsAsRead, answer.writtenAsRead)).filter { it.second.isNotEmpty() }
        }
        for ((answer, readings, written) in decided) {
            val numbers = readings.map { reading -> reading.evidence.zip(rule.weights(answer.keys)) { evidence, weight -> evidence * weight }.sum() }
            val other = readings.indices.drop(1).maxByOrNull { numbers[it] - abs(readings[it].lead) }
            val changes = other != null && numbers[other] - readings[other].lead > numbers[0] - readings[0].lead
            assertEquals(written, readings[if (changes) other!! else 0].word)
        }
        for ((typed, answer) in fields.flatten()) if (answer.readingsAsRead.isNotEmpty()) {
            assertTrue("what stands on the screen comes first", answer.read!!.last().equals(answer.candidatesAsRead!!.first(), ignoreCase = true))
            assertTrue("and the letters typed are among them", typed.word in answer.candidatesAsRead)
        }
    }

    /**
     * A board without rows, whose file is all that the recording has of it: `a_made_up_day` in scripts/test_free_boards.py says
     * what is typed there and why, and makes the file.
     */
    @Test
    fun wordsTypedOnABoardWithoutRowsAreAnsweredFromItsFile() {
        val lines = checkNotNull(javaClass.getResource("/free-board-replay.jsonl")).readText().trim().lines()
        val written = answer(lines, keyboards = 1) { _, answers -> answers }.flatten().sortedBy { it.id }.map { it.written }
        assertEquals("the dog saw the glass", written.dropLast(2).joinToString(" "))
        val (closeToSpace, farFromSpace) = written.takeLast(2)
        assertEquals("in the", closeToSpace)
        assertEquals("the same letters", "intthe", farFromSpace.replace(" ", ""))
    }

    /** What [form] makes of each group in [lines] and its answers, with as many [keyboards] at work at once. */
    private fun <T> answer(lines: List<String>, keyboards: Int, form: (Group, List<Answer>) -> T): List<T> {
        val recording = Json.decodeFromString<Recording>(lines.first())
        val geometries = recording.boards.map { it.geometry() }
        val ofThread = ThreadLocal.withInitial { Keyboard(recording, geometries) }
        fun askAll(threads: Int): List<T> {
            val pool = Executors.newFixedThreadPool(threads)
            return try {
                pool.invokeAll(
                    lines.drop(1).map { line ->
                        Callable {
                            val group = Json.decodeFromString<Group>(line)
                            ofThread.get().run {
                                learn(group)
                                form(group, group.typed.map { space(it) })
                            }
                        }
                    },
                ).map { it.get() }
            } finally {
                pool.shutdown()
            }
        }
        // Times count only alone on one thread, with the code compiled by the first round.
        return askAll(keyboards).let { first -> if (recording.times) askAll(threads = 1) else first }
    }

    private class Keyboard(private val recording: Recording, private val geometries: List<KeyGeometry>) {
        private val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = recording.rule?.let { MeantWordRule.parse(it.toString()) } ?: TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
            webListText = TestLexiconAssets.webListText,
            oneLetterWordsText = TestLexiconAssets.oneLetterWordsText,
        )
        private var forms = PersonalKnowledgeSnapshot().formIndex

        /** What the app reads from its records: TelemetryStore.computePersonalTypingModel and computeTouchCalibration. */
        fun learn(group: Group) {
            fun byKey(words: List<String>) = words.associateBy { it.lowercase(Locale.US) }
            val saved = recording.words[group.words]
            suggester.updateUserLists(saved.words, saved.ignored, saved.contacts)
            forms = PersonalKnowledgeSnapshot(customWords = byKey(saved.words), contactNames = byKey(saved.contacts)).formIndex
            val aims = recording.pressed[group.pressedOn].subList(0, group.letterPresses).learnedAt(group.readAt, geometries[group.board])
            val spaceReach = group.spacePresses.let { TouchCalibration.buildSpaceReach(it.count, it.sumX, it.sumXSq) }
            suggester.updateLayoutGeometry(geometries[group.board], TouchCalibration.Profile(aims.aims(), aims.presses, spaceReach = spaceReach))

            val boards = group.tapped.mapValues { (_, t) ->
                PersonalTypingModel.TappedLetters(t.letters.toSet(), t.onMergedKeys.toSet())
            }
            val builder = PersonalTypingModel.Builder(suggester::isVerifiedWord)
            builder.addTypedElsewhere(saved.counts)
            for (k in recording.keys.subList(0, group.keys)) builder.addKeyEvent(k.session, k.type, k.label, k.word)
            for (w in recording.writes.subList(0, group.writes)) builder.addWrite(w.session, w.word)
            for (t in recording.texts.subList(0, group.texts)) {
                builder.addSessionText(
                    t.text, sessionId = t.session, source = t.source, messageId = t.message,
                    fieldCaps = PersonalTypingModel.FieldCaps.of(t.inputType, t.autoCap), board = boards[t.design.orEmpty()],
                )
            }
            for (c in recording.corrections.subList(0, group.corrections)) {
                builder.addCorrection(
                    PersonalTypingModel.CorrectionSample(
                        kind = c.kind, beforeWord = c.before, afterWord = c.after, operationId = c.operation,
                        targetOperationId = c.target, outcome = c.outcome, offeredJson = c.offered, chosenRank = c.rank, tsMs = c.ts,
                        sessionId = c.session,
                    ),
                )
            }
            suggester.updatePersonalModel(builder.build())
        }

        fun space(typed: Typed): Answer {
            val word = typed.word
            val presses = typed.held.mapIndexed { i, p ->
                val point = if (p.x != null && p.y != null) SwipePoint(p.x, p.y) else null
                TapStreamBuffer.Entry(word[i], point, isSpace = false, chosen = p.chosen, whole = p.whole, typed = p.typed)
            }
            // As FieldTyping.tookBack: letters that only name keys do not stay unless they spell a word.
            val keptWords = KeptWords().apply {
                for (kept in typed.takenBack) {
                    val known = if (lettersOf(kept) == lettersOf(word)) presses else emptyList()
                    if (!suggester.isUndecidedWord(kept, known, lettersFollow = false) || suggester.isKnownWord(kept)) add(kept)
                }
            }
            // As typed with the letters left as touched, or the first presses with the letters [read] for them on the screen.
            fun questionAfter(textBefore: String, read: String? = null) = WordQuestion(
                word = read ?: word, previous = PersonalTypingModel.contextOf(textBefore), isLetterHere = joinsLetter(textBefore),
                presses = (read ?: word).mapIndexed { i, ch -> presses[i].copy(ch = ch, wasRead = read != null) },
                mayChange = true, lettersFollow = read != null,
                kept = (read ?: word) in keptWords, automaticCapitals = typed.automaticCapitals, expandsShorthands = true, profile = typed.profile,
                forms = forms,
            )
            val seen = TapWordSuggester.extractContextWords(typed.context).filterTo(HashSet(), suggester::isKnownWord)

            // The row asks from what the keyboard keeps of the text while it is typed.
            val shadow = TypingShadow().apply { syncFrom(typed.before) }
            // A saved form with punctuation can make the app see more than these letters.
            check(shadow.activeWord(forms)?.endsWith(word) == true) { "REPLAY_WORD_NOT_AT_CARET id=${typed.id}" }
            val shownQuestion = questionAfter(shadow.textBeforeActiveWord(forms))
            fun shown() = suggester.decide(shownQuestion, seen).row
            val row = shown()

            // A Space that is faster than the row asks by itself, here from the text in the field.
            val live = checkNotNull(TapWordSuggester.extractActiveWord(typed.before, "", forms))
            val textBefore = typed.before.dropLast(live.charsBeforeCursor)
            val question = questionAfter(textBefore)
            val readings = if (recording.candidates) ArrayList<WordReading>() else null
            val decision = suggester.decide(question, seen, readings = readings)

            // The same word with its letters read while it is typed.
            val read = ArrayList<String>()
            val readTimes = word.map { key ->
                val asked = questionAfter(textBefore, read.lastOrNull().orEmpty() + key)
                measureNanoTime { read += suggester.read(asked, keptWords) ?: asked.word } / 1000f
            }
            val isRead = word.indices.all { presses[it].isReadable || !word[it].isLetter() }
            // With the letters touched on the screen the question is the one above.
            val isOther = isRead && read.last() != word
            val weighedAsRead = if (recording.candidates && isOther) ArrayList<WordReading>() else null
            val decisionAsRead = if (isOther) suggester.decide(questionAfter(textBefore, read.last()), seen, readings = weighedAsRead) else decision
            // The rule weighs the letters touched first, also where others stand on the screen.
            val readingsAsRead = weighedAsRead?.sortedBy { it.word != decisionAsRead.verdict?.letters }
            return Answer(
                id = typed.id,
                written = decision.written,
                marked = row.firstOrNull { it.autoCommit }?.word,
                read = read.takeIf { isRead },
                writtenAsRead = decisionAsRead.written.takeIf { isRead },
                known = suggester.isKnownWord(word),
                row = row.map { it.word },
                verdict = decision.verdict,
                previous = question.previous,
                centers = readings?.let { ('a'..'z').map { ch -> suggester.calibratedKeyCenterForTest(ch).let { listOf(it.x, it.y) } } },
                candidates = readings?.map { it.word },
                candidatesAsRead = readingsAsRead?.map { it.word },
                estimates = typed.meant?.let { suggester.oddsEstimates(it, textBefore).toList() },
                times = if (recording.times) listOf(microseconds { suggester.decide(question, seen) }, microseconds { shown() }) + readTimes else null,
            ).apply {
                this.readings = readings.orEmpty()
                this.readingsAsRead = readingsAsRead.orEmpty()
                keys = MeantWordRule.Keys.of(suggester.activeLayoutGeometryForTest())
            }
        }

        /** The shortest of three runs: what the code takes, without what else the computer did in between. */
        private inline fun microseconds(run: () -> Unit): Float = (1..3).minOf { measureNanoTime { run() } } / 1000f
    }
}
