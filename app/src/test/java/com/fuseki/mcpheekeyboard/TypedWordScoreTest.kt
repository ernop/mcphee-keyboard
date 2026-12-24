package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageImport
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
 * before it: the words outside the bundled dictionaries are scored, not skipped. Each word is typed at
 * its keys' centers after the true previous word. `scripts/score-typed-words.py` writes the input
 * (private text; keep it outside git), runs this and prints the table.
 */
class TypedWordScoreTest {

    @Serializable
    private data class Word(val previous: String?, val word: String, val group: String)

    @Serializable
    private data class Input(
        val layouts: List<String>,
        /** Each phone text as the runs of words the keyboard wrote in it. */
        val phoneTextsBefore: List<List<String>>,
        val importBefore: String,
        val contactsBefore: List<String>,
        val words: List<Word>,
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

    @Test
    fun scoreEveryTypedWord() {
        val path = System.getenv("MCPHEE_TYPED_WORDS")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_TYPED_WORDS not set: scoring skipped", path != null)
        val input = Json.decodeFromString<Input>(File(path!!).readText())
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
