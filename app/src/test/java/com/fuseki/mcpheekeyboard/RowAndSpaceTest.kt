package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The row of suggestions says beforehand what Space will write: the word that takes the place of the letters stands
 * first and is marked, with the letters beside it, and where the letters stay nothing is marked.
 */
class RowAndSpaceTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private val tap by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText, TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
        )
    }

    private val words by lazy { TestLexiconAssets.en30kText.lineSequence().filter { word -> word.length in 2..9 && word.all { it in 'a'..'z' } }.toList() }

    /** Words of the list, and what becomes of them with a letter doubled, missed, swapped or beside its key, or without the Space behind them. */
    private val strings by lazy {
        words.indices.step(words.size / 60).flatMap { i ->
            val word = words[i]
            val at = i % (word.length - 1)
            val beside = classic.nearest(word[at])
            listOf(
                word, word.take(at + 1) + word.drop(at), word.removeRange(at, at + 1), word.take(at) + word[at + 1] + word[at] + word.drop(at + 2),
                word.replaceRange(at, at + 1, "$beside"), word + words[i / 7], word.replaceFirstChar { it.uppercaseChar() },
            )
        }.distinct()
    }

    private fun KeyGeometry.nearest(letter: Char): Char = ('a'..'z').filter { it != letter }.minBy { ch ->
        val dx = keyX(ch - 'a') - keyX(letter - 'a')
        val dy = keyY(ch - 'a') - keyY(letter - 'a')
        dx * dx + dy * dy
    }

    private fun List<TapStreamBuffer.Entry>.text() = joinToString("") { it.ch.toString() }

    private fun decide(presses: List<TapStreamBuffer.Entry>, textBefore: String = "", kept: Boolean = false, mayChange: Boolean = true): WordDecision =
        tap.decide(presses.text(), textBefore, presses = presses, kept = kept, mayChange = mayChange)

    private fun WordDecision.marked(): List<TapSuggestion> = row.filter { it.autoCommit }

    @Test
    fun theRowMarksTheWordThatSpaceWritesAndNothingElse() {
        for (board in listOf(classic, astra)) {
            tap.updateLayoutGeometry(board)
            var changed = 0
            for (string in strings) {
                val presses = typedOn(board, string)
                val shown = decide(presses, "one ")
                // Space that is faster than the row works it out by itself.
                val written = decide(presses, "one ").written
                assertEquals(string, written, shown.marked().singleOrNull()?.word ?: presses.text())
                assertEquals("$string: marked only where the letters go", written != presses.text(), shown.marked().isNotEmpty())
                if (shown.marked().isNotEmpty()) {
                    changed++
                    assertTrue("$string: it stands first", shown.row.first().autoCommit)
                }
            }
            assertTrue("$changed of ${strings.size} are changed: both kinds are tried", minOf(changed, strings.size - changed) > strings.size / 20)
        }
        tap.updateLayoutGeometry(classic)
    }

    /** One tap keeps them. Letters that only name keys are nothing to keep. */
    @Test
    fun theLettersStandBesideTheWordThatTakesTheirPlace() {
        for (string in strings) {
            val row = decide(typedOn(classic, string)).row
            if (row.firstOrNull()?.autoCommit != true) continue
            assertEquals(string, row[1].word)
            assertEquals(TapSuggestion.Kind.LITERAL, row[1].kind)
            assertTrue("$string: they take no other word's place", row.size <= TapWordSuggester.ROW_WORDS + 1)
            assertEquals("$string: each word once", row.size, row.map { it.word }.toSet().size)
        }
        tap.updateLayoutGeometry(astra)
        val row = decide(typedOn(astra, "year")).row
        assertEquals("year", row.first().word)
        assertFalse("${row.map { it.word }}", typedOn(astra, "year").text() in row.map { it.word })
        val spelled = decide(typedOn(astra, "teh", picked = setOf(1, 2))).row
        assertTrue("letters picked from a popup are letters: ${spelled.map { it.word }}", spelled.none { it.autoCommit } || spelled[1].word == "teh")
        tap.updateLayoutGeometry(classic)
    }

    /** Every other chip of the row is plain or tinted, so a filled one means one thing. */
    @Test
    fun onlyTheMarkedWordIsDrawnFilled() {
        val row = drawnRow()
        assertTrue("val isWritten = sug.autoCommit\n" in row)
        assertEquals(
            listOf("if (isWritten) accentColor else btnSurface,"),
            Regex("""bgColor = (.*\baccentColor\b.*)""").findAll(row).map { it.groupValues[1] }.toList(),
        )
    }

    /** Once the word has changed, the letters stand where it was offered, with the sign of Undo, beside at most two next words. */
    @Test
    fun theTypedLettersAreOfferedBesideTheNextWords() {
        val after = drawnRow().substringAfter("listener?.onOpenSynonymsForWord(selectedWordForSynonyms)")
        val chip = after.substringAfter("if (originalWord != null) {").substringBefore("listener?.onOriginalWordClicked()")
        for (part in listOf("label = \"\\u21b6 \$originalWord\",", "bgColor = btnSurface,", "strokeColor = keyBorderColor,")) assertTrue(part, part in chip)
        assertTrue("nextWordPredictions.take(if (originalWord == null) 3 else 2)" in after.substringAfter(chip))
    }

    private fun drawnRow(): String = ServiceSource.main.resolve("ui/UnifiedToolAreaView.kt").readText()
        .substringAfter("fun bindLower(").substringBefore("placeLowerChips(lowerChipScroll.width)")

    /** With corrections switched off, inside a word, and for a word that was taken back. */
    @Test
    fun nothingIsMarkedWhereTheLettersStay() {
        for (string in strings) {
            val presses = typedOn(classic, string)
            val inEffect = decide(presses)
            for (stays in listOf(decide(presses, mayChange = false), decide(presses, kept = true))) {
                assertEquals(string, stays.written)
                assertEquals(string, emptyList<TapSuggestion>(), stays.marked())
            }
            val off = decide(presses, mayChange = false).row.map { it.word }
            if (inEffect.marked().isEmpty()) {
                assertEquals("the order is the same", off, inEffect.row.map { it.word })
            } else {
                assertEquals("$string: the likeliest word stays the first to tap", inEffect.row.first().word, off.first())
            }
        }
    }

    /** The row asks from the text kept while typing, a Space that finds none reads the field. */
    @Test
    fun theTextKeptWhileTypingAndTheTextOfTheFieldGiveTheSameQuestion() {
        val rnd = Random(7)
        val noForms = PersonalFormIndex.EMPTY
        repeat(20) {
            var field = ""
            val shadow = TypingShadow().apply { syncFrom(field) }
            repeat(60) {
                val next = words[rnd.nextInt(500)] + listOf(" ", " ", " ", ", ", ". ", " (", " 12 ", "\n")[rnd.nextInt(8)]
                for (ch in next) {
                    field += ch
                    shadow.type(ch.toString())
                    if (rnd.nextInt(12) == 0) {
                        field = field.dropLast(1)
                        shadow.deleteLast()
                    }
                    if (!shadow.isSettled(noForms)) shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
                    val read = field.takeLast(TypingShadow.TAIL_CHARS)
                    val word = TapWordSuggester.extractActiveWord(read, "", noForms) ?: continue
                    assertEquals(word.word, shadow.activeWord(noForms))
                    assertEquals(
                        "before the word after <$field>",
                        PersonalTypingModel.contextOf(read.dropLast(word.charsBeforeCursor)),
                        PersonalTypingModel.contextOf(shadow.textBeforeActiveWord(noForms)),
                    )
                }
            }
        }
    }
}
