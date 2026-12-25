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
 * Scores the app's Space check on every word the user typed on the phone after a cutoff, given only what
 * was known when the text it stands in was begun. Words outside the bundled dictionaries are scored, not
 * skipped. Each word is typed at its keys' centers after the true previous word.
 * `scripts/score-typed-words.py` writes the input (private text; keep it outside git), runs this and
 * prints the table. The input's first line holds the layouts, every other line one [PhoneText].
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
        File("$path.scores").writeText(Json.encodeToString(scores))
    }

    /** One layout with one kind of knowledge, used from the first text to the last. */
    private class Board(private val layout: String, private val knowledge: Knowledge) {
        private val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
            webListText = TestLexiconAssets.webListText,
            oneLetterWordsText = TestLexiconAssets.oneLetterWordsText,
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
