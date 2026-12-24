package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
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
        val boards: List<Board>,
        val words: List<Words>,
        /** What the learned model reads, oldest first; a group knows the first ones. */
        val keys: List<Key>,
        val writes: List<Write>,
        val texts: List<Text>,
        val corrections: List<Correction>,
        /** Answer with every candidate and the parts of its score. */
        val candidates: Boolean,
        /** Also measure how long each answer takes. */
        val times: Boolean,
    )

    /** The keys of one layout as one build painted them (eval/layout-geometry.json). */
    @Serializable
    private class Board(
        val keys: Map<String, List<Float>>,
        val mergedGroups: Map<String, String>,
        val spaceBelowX: Map<String, List<Float>>,
        val maxLetterRowY: Float,
        val rowWidth: Float,
        /** The letter a tap types, for every letter from a to z. */
        val tapLetters: String,
    ) {
        fun geometry(): KeyGeometry {
            val letters = 'a'..'z'
            return KeyGeometry(
                keyX = letters.map { keys.getValue("$it")[0] }.toFloatArray(),
                keyY = letters.map { keys.getValue("$it")[1] }.toFloatArray(),
                mergedGroups = letters.map { mergedGroups["$it"].orEmpty() }.toTypedArray(),
                maxLetterRowY = maxLetterRowY,
                rowWidth = rowWidth,
                spaceBelowX = letters.flatMap { spaceBelowX["$it"] ?: listOf(Float.NaN, Float.NaN) }.toFloatArray(),
                tapLetters = tapLetters.toCharArray(),
            )
        }
    }

    /** The words and names known at some time. */
    @Serializable
    private class Words(
        val words: List<String>,
        val contacts: List<String>,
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
    )

    @Serializable
    private class KeyPresses(
        val ch: String,
        val count: Int,
        val sumDx: Double,
        val sumDy: Double,
        val sumDxSq: Double,
        val sumDySq: Double,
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
        val letterPresses: List<KeyPresses>,
        val spacePresses: SpacePresses,
        val typed: List<Typed>,
    )

    /** What TapStreamBuffer.pressesOf gives for a letter: its place, when that is known, and how it got there. */
    @Serializable
    private class Held(val x: Float?, val y: Float?, val chosen: Boolean, val whole: Boolean)

    /** A word at the moment of Space, as KeyboardService.handleBoundaryCommit hands it to the check. */
    @Serializable
    private class Typed(
        val id: Int,
        val word: String,
        /** The last characters before the caret, the word included. */
        val before: String,
        val boundary: String,
        val previous: String?,
        /** The keyboard had not kept the previous word and read it from the text. */
        val previousFromText: Boolean,
        /** The point of each press while the word was typed without a break; a press without one is null. */
        val trace: List<List<Float>?>?,
        val held: List<Held>,
        val context: String,
        val takenBack: List<String>,
        val automaticCapitals: Boolean,
        val profile: String,
    )

    @Serializable
    private class Weighed(
        val word: String,
        val kind: String,
        val score: Float?,
        val language: Float?,
        val touch: Float?,
        val other: Float?,
        val rank: Int?,
        val sameKeys: Boolean,
        val known: Boolean,
        val personName: Boolean,
        val curated: Boolean,
        val mayCommit: Boolean,
        val tier: Int?,
        val place: Int?,
    )

    @Serializable
    private class Answer(
        val id: Int,
        /** What stands in front of the boundary after Space. */
        val written: String,
        /** The typed letters are a word the keyboard knew. */
        val known: Boolean,
        /** The words the check weighed, best first; null when it did not need to. */
        val weighed: List<String>?,
        /** The suggestions shown while the word stood there, before Space. */
        val row: List<String>,
        val previous: String?,
        /** Where each letter's key is taken to be pressed, from a to z. */
        val centers: List<List<Float>>? = null,
        val candidates: List<Weighed>? = null,
        /** What the decision at Space and the row of suggestions took, in microseconds. */
        val times: List<Float>? = null,
    )

    @Test
    fun answerForEveryRecordedWord() {
        val path = System.getenv("MCPHEE_SPACE_REPLAY")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_SPACE_REPLAY not set: replay skipped", path != null)
        val lines = answer(File(path!!).readLines(), keyboards = 8) { _, answers -> answers.map { Json.encodeToString(it) } }
        File("$path.answers").writeText(lines.flatten().joinToString("\n", postfix = "\n"))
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
            my glimmerbox is here thebcat blk -> my glimmerbox is here thebcat bulk
            the glimmerbox was red -> the glimmerbox was red
            imimmqqdoa my qqaa -> imimmqqdoa my qqaa
            one fell -> one fell
            thebcat blk zorblst wobblefisg -> the cat block zorblst wobblefisg
            sone sone teh teh is s is s -> some done the teh is a is s
            imimmqqdoa it is qqaa -> glimmerbox it is qqaa
            doaqs qqaa -> boxes qqaa
            zorblst wobblefisg -> zorblat wobblefish
            doaqs qqaa a yqaq to yqaq yqaq to yqaq -> foxes Wexa a year to hear year to year
            dadq dadq too to too -> babe fade top to too
            my Dqian -> my Brian
            My Dqian -> My Began
            one -> one
            """.trimIndent(),
            fields.joinToString("\n") { words ->
                "${words.joinToString(" ") { it.first.word }} -> ${words.joinToString(" ") { it.second.written }}"
            },
        )
        // All presses on this layout before the fifth field were to the right of their keys, so the keys have moved.
        val middleOfE = fields.map { it.first().second.centers!!['e' - 'a'][0] }
        assertTrue("$middleOfE", middleOfE[4] > middleOfE[0])
        // The candidates tell why Space writes what it writes.
        for ((typed, answer) in fields.flatten().filter { (typed, answer) -> answer.written != typed.word && typed.word != "s" }) {
            assertEquals(answer.written, answer.candidates!!.single { it.place == 0 }.word)
        }
    }

    /** What [form] makes of each group in [lines] and its answers, with as many [keyboards] at work at once. */
    private fun <T> answer(lines: List<String>, keyboards: Int, form: (Group, List<Answer>) -> T): List<T> {
        HarperGrammarBridge.ensureLoaded()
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
        val answers = askAll(keyboards).let { first -> if (recording.times) askAll(threads = 1) else first }
        check(HarperGrammarBridge.scoringFailure == null) { "GRAMMAR_SCORING_FAILED ${HarperGrammarBridge.scoringFailure}" }
        return answers
    }

    private class Keyboard(private val recording: Recording, private val geometries: List<KeyGeometry>) {
        private val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        private var forms = PersonalKnowledgeSnapshot().formIndex

        /** What the app reads when a field opens: TelemetryStore.computePersonalTypingModel and computeTouchCalibration. */
        fun learn(group: Group) {
            fun byKey(words: List<String>) = words.associateBy { it.lowercase(Locale.US) }
            val saved = recording.words[group.words]
            suggester.updateUserLists(saved.words, emptyList(), saved.contacts)
            forms = PersonalKnowledgeSnapshot(customWords = byKey(saved.words), contactNames = byKey(saved.contacts)).formIndex
            suggester.updatePersonalFormIndex(forms)
            val calibration = TouchCalibration.buildProfile(
                group.letterPresses.map {
                    TouchCalibration.RawKeyAggregate(it.ch.single(), it.count, it.sumDx, it.sumDy, it.sumDxSq, it.sumDySq)
                },
            ).copy(spaceReach = group.spacePresses.let { TouchCalibration.buildSpaceReach(it.count, it.sumX, it.sumXSq) })
            suggester.updateLayoutGeometry(geometries[group.board], calibration)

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
                    ),
                )
            }
            suggester.updatePersonalModel(builder.build())
        }

        fun space(typed: Typed): Answer {
            val shadow = TypingShadow()
            val textPrevious = shadow.syncFrom(typed.before)
            val word = typed.word
            // A saved form with punctuation can make the app see more than these letters.
            check(shadow.activeWord(forms)?.endsWith(word) == true) { "REPLAY_WORD_NOT_AT_CARET id=${typed.id}" }
            val previous = if (typed.previousFromText) textPrevious else typed.previous
            val trace = typed.trace?.map { p -> p?.let { SwipePoint(it[0], it[1]) } }
            val presses = typed.held.mapIndexed { i, p ->
                val point = if (p.x != null && p.y != null) SwipePoint(p.x, p.y) else null
                TapStreamBuffer.Entry(word[i], point, isSpace = false, chosen = p.chosen, whole = p.whole)
            }
            val takenBack = typed.takenBack.toSet()
            val context = TapWordSuggester.extractContextWords(typed.context).filterTo(HashSet(), suggester::isKnownWord)
            val prefix = shadow.textBeforeActiveWord(forms)
            fun atSpace() = if (suggester.needsBoundaryAutoCorrectCheck(word, typed.profile, takenBack, presses = presses)) {
                suggester.suggestForBoundary(
                    rawWord = word, previousWord = previous, tapPoints = trace, profile = typed.profile,
                    sessionReverted = takenBack, recentContextWords = context, maxResults = 4,
                    leadingCapsAreAutomatic = typed.automaticCapitals, prefixClause = prefix,
                    grammarScorer = HarperGrammarBridge::scoreCandidatesIfLoaded, presses = presses, boundary = typed.boundary,
                )
            } else {
                null
            }
            fun shown() = suggester.suggest(
                rawWord = word, previousWord = previous,
                tapPoints = trace ?: presses.map { it.point }.takeIf { null !in it }, profile = typed.profile,
                sessionReverted = takenBack, recentContextWords = context, maxResults = 4,
                leadingCapsAreAutomatic = typed.automaticCapitals, presses = presses,
            )
            val weighed = atSpace()
            val row = shown()
            val candidates = if (!recording.candidates) null else suggester.weighForBoundary(
                rawWord = word, previousWord = previous, tapPoints = trace, profile = typed.profile,
                sessionReverted = takenBack, recentContextWords = context, leadingCapsAreAutomatic = typed.automaticCapitals,
                prefixClause = prefix, grammarScorer = HarperGrammarBridge::scoreCandidatesIfLoaded,
                presses = presses, boundary = typed.boundary,
            )
            return Answer(
                id = typed.id,
                written = (weighed ?: row).firstOrNull { it.autoCommit }?.word ?: word,
                known = suggester.isKnownWord(word),
                weighed = weighed?.map { it.word },
                row = row.map { it.word },
                previous = previous,
                centers = candidates?.let { ('a'..'z').map { ch -> suggester.calibratedKeyCenterForTest(ch).let { listOf(it.x, it.y) } } },
                candidates = candidates?.map {
                    Weighed(
                        word = it.word, kind = it.kind.name, score = it.score, language = it.languageBits, touch = it.touchBits,
                        other = it.otherBits, rank = it.rank, sameKeys = it.sameKeys, known = it.isKnown, personName = it.isPersonName,
                        curated = it.isCurated, mayCommit = it.mayCommit, tier = it.tier, place = it.place,
                    )
                },
                times = if (recording.times) listOf(microseconds { atSpace() }, microseconds { shown() }) else null,
            )
        }

        /** The shortest of three runs: what the code takes, without what else the computer did in between. */
        private inline fun microseconds(run: () -> Unit): Float = (1..3).minOf { measureNanoTime { run() } } / 1000f
    }
}
