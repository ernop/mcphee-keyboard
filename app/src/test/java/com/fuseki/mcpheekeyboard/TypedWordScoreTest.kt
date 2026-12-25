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
 * Scores the app's Space check on every word the user typed after a cutoff, given only what was known
 * before it: the words outside the bundled dictionaries are scored, not skipped. Supports both
 * synthetic key-center replay (`words`) and real recorded tap-coordinate + sentence-context replay
 * (`realTaps`, e.g. from `eval/data/space-labels/truth.jsonl` and `latest.db`).
 * `scripts/score-typed-words.py` writes the input (private text; keep it outside git), runs this
 * and prints the tables.
 */
class TypedWordScoreTest {

    @Serializable
    private data class Word(val previous: String?, val word: String, val group: String)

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
    private data class Input(
        val layouts: List<String>,
        /** Each phone text as the runs of words the keyboard wrote in it. */
        val phoneTextsBefore: List<List<String>>,
        val importBefore: String,
        val contactsBefore: List<String>,
        val words: List<Word>,
        val realTaps: List<RealTapCase> = emptyList(),
        val useGrammar: Boolean = false,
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
        val input = Json.decodeFromString<Input>(File(path!!).readText())
        if (input.useGrammar) {
            HarperGrammarBridge.ensureLoaded()
        }
        val import = TypedLanguageImport.parse(input.importBefore)
        val tasks = input.layouts.flatMap { layout ->
            listOf(
                Triple("bundled", null, null),
                Triple("words", import.words, null),
                Triple("words+phone", import.words, TypedCounts.EMPTY),
                Triple("words+phone+mail", import.words, import.counts),
            ).map { (name, words, counts) ->
                Callable { score(input, layout, name, words, counts) }
            }
        }
        val pool = Executors.newFixedThreadPool(8)
        val scores = try {
            pool.invokeAll(tasks).flatMap { it.get() }
        } finally {
            pool.shutdown()
        }
        File("$path.scores").writeText(Json.encodeToString(scores))
        if (input.realTaps.isNotEmpty()) {
            val realScores = scoreRealTaps(input, import)
            File("$path.realtaps").writeText(Json.encodeToString(realScores))
        }
    }

    private fun scoreRealTaps(input: Input, import: TypedLanguageImport): List<RealTapScore> {
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        suggester.updateUserLists(import.words, emptyList(), input.contactsBefore)
        val builder = PersonalTypingModel.Builder(suggester::isVerifiedWord)
        input.phoneTextsBefore.forEachIndexed { i, runs ->
            for (run in runs) builder.addTypedText(run, sessionId = i + 1L)
        }
        builder.addTypedElsewhere(import.counts)
        suggester.updatePersonalModel(builder.build())

        val modes = if (input.useGrammar) listOf("no_grammar" to false, "with_grammar" to true) else listOf("no_grammar" to false)
        val out = ArrayList<RealTapScore>()
        val geomCache = HashMap<PrefsStore.QwertyDesign, com.fuseki.mcpheekeyboard.swipe.KeyGeometry>()
        for ((modeName, useGram) in modes) {
            val scorer: ((String, String, List<String>) -> FloatArray?)? =
                if (useGram) HarperGrammarBridge::scoreCandidatesIfLoaded else null
            // Aggregate by kind + merged-vs-classic + all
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

            for (c in input.realTaps) {
                if (c.accepted.isEmpty()) continue
                val design = PrefsStore.QwertyDesign.fromId(c.layout)
                val geom = geomCache.getOrPut(design) { KeyboardLayout.computeKeyGeometry(design) }
                suggester.updateLayoutGeometry(geom)
                val taps = c.taps?.takeIf { it.size == c.rawWord.length }?.map { SwipePoint(it.x, it.y) }
                val res = suggester.suggestForBoundary(
                    rawWord = c.rawWord,
                    previousWord = c.previous,
                    tapPoints = taps,
                    prefixClause = c.prefixClause.takeIf { it.isNotBlank() },
                    suffixClause = c.suffixClause.takeIf { it.isNotBlank() },
                    grammarScorer = scorer,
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
            for ((bName, a) in buckets) {
                out.add(
                    RealTapScore(
                        mode = modeName,
                        bucket = bName,
                        total = a.total,
                        withCoords = a.withCoords,
                        spaceRight = a.spaceRight,
                        offeredRight = a.offeredRight,
                        apostropheCases = a.apostCases,
                        apostropheOffered = a.apostOffered,
                        apostropheSpace = a.apostSpace,
                        misses = a.misses,
                    ),
                )
            }
        }
        return out
    }

    private fun score(
        input: Input,
        layout: String,
        knowledge: String,
        customWords: List<String>?,
        typedElsewhere: TypedCounts?,
    ): List<Score> {
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        if (customWords != null) suggester.updateUserLists(customWords, emptyList(), input.contactsBefore)
        if (typedElsewhere != null) {
            val builder = PersonalTypingModel.Builder(suggester::isVerifiedWord)
            input.phoneTextsBefore.forEachIndexed { i, runs ->
                for (run in runs) builder.addTypedText(run, sessionId = i + 1L)
            }
            builder.addTypedElsewhere(typedElsewhere)
            suggester.updatePersonalModel(builder.build())
        }
        val design = PrefsStore.QwertyDesign.entries.single { it.id == layout }
        val geom = KeyboardLayout.computeKeyGeometry(design)
        suggester.updateLayoutGeometry(geom)
        val primary = CharArray(26) { 'a' + it }
        for (row in KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)) {
            for (key in row) {
                val typed = key.primaryLetter ?: continue
                for (ch in key.representedLetters()) if (ch in 'a'..'z') primary[ch - 'a'] = typed
            }
        }
        val results = HashMap<Pair<String?, String>, Pair<Boolean, Boolean>>()
        return input.words.groupBy { it.group }.map { (group, words) ->
            var space = 0
            var offered = 0
            for (w in words) {
                val (left, shown) = results.getOrPut(w.previous to w.word) {
                    val raw = String(CharArray(w.word.length) { primary[w.word[it] - 'a'] })
                    val taps = w.word.map { ch -> SwipePoint(geom.keyX(ch - 'a'), geom.keyY(ch - 'a')) }
                    val res = suggester.suggestForBoundary(raw, previousWord = w.previous, tapPoints = taps)
                    val committed = res.firstOrNull()?.takeIf { it.autoCommit }?.word ?: raw
                    val space = committed.lowercase(Locale.US) == w.word
                    space to (space || res.any { it.word.lowercase(Locale.US) == w.word })
                }
                if (left) space++
                if (shown) offered++
            }
            Score(layout, knowledge, group, words.size, space, offered)
        }
    }
}
