package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Scores the app's Space check on every word the user typed on the phone after a cutoff, given only what
 * was known when the text it stands in was begun. Words outside the bundled dictionaries are scored, not
 * skipped. Supports both streaming per-text key-center replay (`MCPHEE_TYPED_WORDS`) and optional real
 * recorded tap-coordinate + sentence-context replay (`MCPHEE_REAL_TAPS`, e.g. from
 * `eval/data/space-labels/truth.jsonl` and `latest.db`).
 */
class TypedWordScoreTest {

    @Serializable
    private data class Word(val previous: String?, val word: String, val group: String)

    /** The words of one text, and what was learned since the text on the line before. */
    @Serializable
    private data class PhoneText(
        /** Each text finished since then, as the runs of words the keyboard wrote in it. */
        val phoneTexts: List<List<String>>,
        /** What an import from the computer would have sent by then; null when it is still the same. */
        val typedLanguage: String?,
        val contacts: List<String>,
        val words: List<Word>,
    )

    @Serializable
    private data class TapXY(val x: Float, val y: Float)

    @Serializable
    private data class RealTapCase(
        val layout: String,
        val rawWord: String,
        val previous: String? = null,
        val prefixClause: String = "",
        val suffixClause: String = "",
        val accepted: List<String>,
        val kind: String,
        val taps: List<TapXY>? = null,
    )

    @Serializable
    private data class RealTapInput(
        val phoneTextsBefore: List<List<String>>,
        val importBefore: String,
        val contactsBefore: List<String>,
        val realTaps: List<RealTapCase>,
    )

    @Serializable
    private data class Score(
        val layout: String,
        val knowledge: String,
        val group: String,
        val words: Int,
        val space: Int,
        val offered: Int,
    )

    private enum class Knowledge(val id: String) {
        BUNDLED("bundled"),
        WORDS("words"),
        WORDS_PHONE("words+phone"),
        WORDS_PHONE_MAIL("words+phone+mail"),
    }

    @Serializable
    private data class RealTapScore(
        val mode: String,
        val bucket: String,
        val total: Int,
        val withCoords: Int,
        val spaceRight: Int,
        val offeredRight: Int,
        val apostropheCases: Int = 0,
        val apostropheOffered: Int = 0,
        val apostropheSpace: Int = 0,
        val misses: List<String> = emptyList(),
    )

    @Test
    fun scoreEveryTypedWord() {
        val path = System.getenv("MCPHEE_TYPED_WORDS")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_TYPED_WORDS not set: scoring skipped", path != null)
        val pool = Executors.newFixedThreadPool(8)
        val scores = try {
            File(path!!).useLines { lines ->
                val input = lines.iterator()
                val boards = Json.decodeFromString<List<String>>(input.next())
                    .flatMap { layout -> Knowledge.entries.map { Board(layout, it) } }
                val phoneTexts = ArrayList<List<String>>()
                var import = TypedLanguageImport(emptyList(), TypedCounts.EMPTY)
                for (line in input) {
                    val text = Json.decodeFromString<PhoneText>(line)
                    phoneTexts += text.phoneTexts
                    text.typedLanguage?.let { import = TypedLanguageImport.parse(it) }
                    val known = import
                    pool.invokeAll(boards.map { board ->
                        Callable {
                            board.learn(known, text.contacts, phoneTexts)
                            board.type(text.words)
                        }
                    }).forEach { it.get() }
                }
                boards.flatMap { it.scores() }
            }
        } finally {
            pool.shutdown()
        }
        val json = Json { encodeDefaults = true }
        File("$path.scores").writeText(json.encodeToString(scores))
        val realPath = System.getenv("MCPHEE_REAL_TAPS")?.takeIf { it.isNotBlank() }
        if (realPath != null && File(realPath).isFile) {
            val realInput = Json.decodeFromString<RealTapInput>(File(realPath).readText())
            val realScores = scoreRealTaps(realInput)
            File("$path.realtaps").writeText(json.encodeToString(realScores))
        }
    }

    private fun scoreRealTaps(input: RealTapInput): List<RealTapScore> {
        val import = TypedLanguageImport.parse(input.importBefore)
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        suggester.updateUserLists(import.words, emptyList(), input.contactsBefore)
        val builder = PersonalTypingModel.Builder(suggester::isVerifiedWord)
        input.phoneTextsBefore.forEachIndexed { i, runs ->
            for (run in runs) builder.addTypedText(run, sessionId = i + 1L)
        }
        builder.addTypedElsewhere(import.counts)
        suggester.updatePersonalModel(builder.build())

        data class Acc(
            var total: Int = 0,
            var withCoords: Int = 0,
            var spaceRight: Int = 0,
            var offeredRight: Int = 0,
            var apostCases: Int = 0,
            var apostOffered: Int = 0,
            var apostSpace: Int = 0,
            val misses: ArrayList<String> = ArrayList(),
        )
        val buckets = LinkedHashMap<String, Acc>()
        fun acc(name: String) = buckets.getOrPut(name) { Acc() }
        val geomCache = HashMap<PrefsStore.QwertyDesign, com.fuseki.mcpheekeyboard.swipe.KeyGeometry>()

        for (c in input.realTaps) {
            if (c.accepted.isEmpty()) continue
            val design = PrefsStore.QwertyDesign.fromId(c.layout)
            val geom = geomCache.getOrPut(design) { KeyboardLayout.computeKeyGeometry(design) }
            suggester.updateLayoutGeometry(geom)
            val taps = c.taps?.takeIf { it.size == c.rawWord.length }?.map { SwipePoint(it.x, it.y) }
            val textBefore = c.prefixClause.ifBlank { c.previous.orEmpty() }
            val res = suggester.suggestForBoundary(
                rawWord = c.rawWord,
                textBefore = textBefore,
                presses = if (taps != null) pressesAt(c.rawWord, taps) else emptyList(),
            )
            val committed = res.firstOrNull()?.takeIf { it.autoCommit }?.word ?: c.rawWord
            val acceptedLow = c.accepted.map { it.lowercase(Locale.US) }.toSet()
            val okSpace = committed.lowercase(Locale.US) in acceptedLow
            val okOffered = okSpace || res.any { it.word.lowercase(Locale.US) in acceptedLow }
            val hasApostTarget = c.accepted.any { '\'' in it }
            val offeredApost = res.any { '\'' in it.word }
            val spaceApost = '\'' in committed

            val layoutGroup = if (geom.hasMergedKeys) "merged" else "classic"
            for (bName in listOf("all", layoutGroup, "kind:${c.kind}")) {
                val a = acc(bName)
                a.total++
                if (taps != null) a.withCoords++
                if (okSpace) a.spaceRight++
                if (okOffered) a.offeredRight++
                if (hasApostTarget) {
                    a.apostCases++
                    if (offeredApost) a.apostOffered++
                    if (spaceApost && okSpace) a.apostSpace++
                }
                if (!okSpace && bName == "all" && a.misses.size < 40) {
                    a.misses.add("${c.kind}[$layoutGroup] ${c.rawWord}->${committed} (want=${c.accepted.joinToString("/")}, offered=${res.map { it.word }.joinToString(",")})")
                }
            }
        }
        return buckets.map { (bName, a) ->
            RealTapScore(
                mode = "decide",
                bucket = bName,
                total = a.total,
                withCoords = a.withCoords,
                spaceRight = a.spaceRight,
                offeredRight = a.offeredRight,
                apostropheCases = a.apostCases,
                apostropheOffered = a.apostOffered,
                apostropheSpace = a.apostSpace,
                misses = a.misses,
            )
        }
    }

    /** One layout with one kind of knowledge, used from the first text to the last. */
    private class Board(private val layout: String, private val knowledge: Knowledge) {
        private val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        private val design = PrefsStore.QwertyDesign.entries.single { it.id == layout }
        private val geom = KeyboardLayout.computeKeyGeometry(design).also(suggester::updateLayoutGeometry)

        /** The letter each key prints, which a press on any of its letters types. */
        private val primary = CharArray(26) { 'a' + it }.also { primary ->
            for (row in KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)) {
                for (key in row) {
                    val typed = key.primaryLetter ?: continue
                    for (ch in key.representedLetters()) if (ch in 'a'..'z') primary[ch - 'a'] = typed
                }
            }
        }

        /** Whether Space leaves a word after a previous one, and whether it is left or offered. */
        private val judged = HashMap<Pair<String?, String>, Pair<Boolean, Boolean>>()

        /** By word group: words, words Space leaves, words left or offered. */
        private val counts = LinkedHashMap<String, IntArray>()

        fun learn(import: TypedLanguageImport, contacts: List<String>, phoneTexts: List<List<String>>) {
            if (knowledge == Knowledge.BUNDLED) return
            judged.clear()
            suggester.updateUserLists(import.words, emptyList(), contacts)
            if (knowledge == Knowledge.WORDS) return
            val builder = PersonalTypingModel.Builder(suggester::isVerifiedWord)
            phoneTexts.forEachIndexed { i, runs ->
                for (run in runs) builder.addTypedText(run, sessionId = i + 1L)
            }
            if (knowledge == Knowledge.WORDS_PHONE_MAIL) builder.addTypedElsewhere(import.counts)
            suggester.updatePersonalModel(builder.build())
        }

        fun type(words: List<Word>) {
            for (w in words) {
                val (left, shown) = judged.getOrPut(w.previous to w.word) { judge(w) }
                val count = counts.getOrPut(w.group) { IntArray(3) }
                count[0]++
                if (left) count[1]++
                if (shown) count[2]++
            }
        }

        private fun judge(w: Word): Pair<Boolean, Boolean> {
            val raw = String(CharArray(w.word.length) { primary[w.word[it] - 'a'] })
            val taps = w.word.map { ch -> SwipePoint(geom.keyX(ch - 'a'), geom.keyY(ch - 'a')) }
            val offered = suggester.suggestForBoundary(raw, textBefore = w.previous.orEmpty(), presses = pressesAt(raw, taps))
            val committed = offered.firstOrNull()?.takeIf { it.autoCommit }?.word ?: raw
            val left = committed.lowercase(Locale.US) == w.word
            return left to (left || offered.any { it.word.lowercase(Locale.US) == w.word })
        }

        fun scores(): List<Score> = counts.map { (group, n) -> Score(layout, knowledge.id, group, n[0], n[1], n[2]) }
    }
}
