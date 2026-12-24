package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.PrefsStore.QwertyDesign
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine.DrillItem
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine.DrillMode
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine.ItemOutcome
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine.MissCause
import com.fuseki.mcpheekeyboard.trainer.TrainerLiveBridge
import com.fuseki.mcpheekeyboard.ui.KeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the trainer counts in an item, and the figures it computes from the counts. */
class TrainerCountsTest {

    /** The practice field with the presses made in it, reported the way the service reports them. */
    private class Field(target: String, private val design: QwertyDesign = QwertyDesign.QWERTY_CLASSIC) {
        val item = DrillItem(0, "Block", 0, design, target, submitOnSpace = ' ' !in target)
        private val input = TrainerEngine.ItemInput(item)
        private var text = ""
        private var nowMs = 50_000L

        /** Time in which nothing is pressed, beyond the 200 ms between presses. */
        fun pause(ms: Long) = apply { nowMs += ms }

        private fun press(keyCode: Int, typed: String = "", repeatIndex: Int = 0) {
            nowMs += 200L
            input.onKey(TrainerLiveBridge.KeyInput("tr_test", design.id, keyCode, typed, repeatIndex, nowMs), text)
        }

        fun type(letters: String) = apply {
            for (c in letters) {
                press(if (c == ' ') KeyCode.SPACE else c.code, c.toString())
                text += c
            }
        }

        fun shift() = apply { press(KeyCode.SHIFT) }

        fun enter() = apply { press(KeyCode.ENTER) }

        fun backspace(times: Int = 1, held: Boolean = false) = apply {
            repeat(times) { i ->
                press(KeyCode.DELETE, repeatIndex = if (held) i else 0)
                text = text.dropLast(1)
            }
        }

        /** [key] finishes the word typed last, which the decoder reads as [word]. */
        fun decoded(raw: String, word: String, key: Char = ' ', offered: List<String> = listOf(word)) = apply {
            press(if (key == ' ') KeyCode.SPACE else key.code, key.toString())
            input.onWord(TrainerLiveBridge.FinishedWord("tr_test", design.id, raw, word, word, offered, null))
            text = text.removeSuffix(raw) + word + key
        }

        /** A tapped suggestion replaces [raw], of which Space alone would have made [spaceWord]. */
        fun tapped(raw: String, suggestion: String, spaceWord: String = raw) = apply {
            nowMs += 200L
            val offered = listOf(suggestion)
            input.onWord(TrainerLiveBridge.FinishedWord("tr_test", design.id, raw, spaceWord, suggestion, offered, nowMs))
            text = text.removeSuffix(raw) + suggestion + " "
        }

        /** A tapped chip puts [to] in place of [from], the last word of the text or an earlier one. */
        fun replaced(from: String, to: String) = apply {
            nowMs += 200L
            input.onReplacement(TrainerLiveBridge.ReplacedWord("tr_test", design.id, from, to, nowMs))
            text = text.substringBeforeLast(from) + to + text.substringAfterLast(from)
        }

        /** A swipe over the keys writes [word]. */
        fun swiped(word: String) = apply {
            press(0)
            text += word
        }

        /** The tapped Capitalize chip changes [raw], which Space alone would have left. */
        fun capitalTapped(raw: String, word: String) = apply {
            nowMs += 200L
            input.onWord(TrainerLiveBridge.FinishedWord("tr_test", design.id, raw, raw, word, listOf(word), nowMs))
            text = text.removeSuffix(raw) + word
        }

        /** A tapped prediction writes the whole [word]. */
        fun predicted(word: String) = tapped("", word)

        /** Backspace right after a correction puts the typed word back, without the Space. */
        fun reverted(from: String, to: String) = apply {
            press(KeyCode.DELETE)
            text = text.removeSuffix("$from ") + to
        }

        fun done(): ItemOutcome = input.outcome(text.trim()) { true }

        fun skipped(): ItemOutcome = input.outcome("") { true }
    }

    @Test
    fun aBackspaceIsNotAWrongLetterKey() {
        // One wrong key, noticed after two more letters: j, then e and a on the right keys.
        val slip = Field("hear").type("jea").backspace(3).type("hear ").done().counts
        assertEquals(7, slip.letterPresses)
        assertEquals(6, slip.letterPressesRight)
        assertEquals(3, slip.backspaceTaps)
        assertEquals(0.0, slip.errorRatePct!!, 0.0)

        // Only right keys, deleted and typed again: no wrong key at all.
        val secondThoughts = Field("hear").type("hea").backspace(3).type("hear ").done().counts
        assertEquals(100.0, secondThoughts.rightLetterKeyPct!!, 0.0)

        // A wrong key left in the text counts the same as one that was deleted.
        val left = Field("hear").type("jear ").done()
        assertEquals(75.0, left.counts.rightLetterKeyPct!!, 0.0)
        assertEquals(25.0, left.counts.errorRatePct!!, 0.0)
        assertEquals(MissCause.WRONG_KEY, left.cause)
    }

    @Test
    fun onlyTheKeyTheTargetNeedsNextIsRight() {
        fun right(target: String, typed: String) = Field(target).type(typed).done().counts.letterPressesRight
        assertEquals("an extra letter", 4, right("hear", "hhear"))
        assertEquals("the letter after a missing one", 2, right("good", "god"))
        // A wrong letter that the target needs later is still the wrong key now.
        assertEquals("r for h", 3, right("hear", "rear"))
        // Punctuation, digits, Shift and Space are not letter keys.
        val hello = Field("Hello,").shift().type("Hello, ").done().counts
        assertEquals(5, hello.letterPresses)
        assertEquals(5, hello.letterPressesRight)
        assertEquals(7, hello.characterPresses)
    }

    @Test
    fun allLettersOfAMergedKeyAreTheSameKey() {
        val astra = Field("hear", QwertyDesign.COMPACT_16_ASTRA).type("heae").decoded("heae", "hear").done()
        assertEquals(100.0, astra.counts.rightLetterKeyPct!!, 0.0)
        assertEquals(MissCause.EXACT, astra.cause)
        val qwerty = Field("hear").type("heae ").done()
        assertEquals(3, qwerty.counts.letterPressesRight)
    }

    @Test
    fun everyWordOfASentenceIsCounted() {
        val out = Field("The note is ready.")
            .type("The").decoded("The", "The")
            .type("mote").decoded("mote", "note")
            .type("iz").backspace().type("s").decoded("is", "is")
            .type("ready").decoded("ready", "ready", key = '.')
            .enter()
            .done()
        assertEquals("The note is ready.", out.typedText)
        val c = out.counts
        assertEquals("3 + 4 + 3 + 5 letters", 15, c.letterPresses)
        assertEquals("m for n, z for s", 13, c.letterPressesRight)
        assertEquals("the letters, 3 Spaces and the period", 19, c.characterPresses)
        assertEquals(1, c.backspaceTaps)
        assertEquals(4, c.words)
        assertEquals(4, c.wordsRight)
        assertEquals("Space alone corrected the second word", 100.0, c.decoderRightPct!!, 0.0)
        assertEquals(0.0, c.errorRatePct!!, 0.0)
    }

    @Test
    fun aSentenceMissIsNotCalledAWrongKeyWhenTheDecoderChoseTheWord() {
        val design = QwertyDesign.COMPACT_16_ASTRA
        val out = Field("I hear it", design)
            .type("I").decoded("I", "I")
            .type("heae").decoded("heae", "year", offered = listOf("year", "hear"))
            .type("it").enter()
            .done()
        assertEquals("I year it", out.typedText)
        assertEquals(MissCause.DECODER_RANKING, out.cause)
        assertEquals(2, out.counts.wordsRight)
        assertEquals(2, out.counts.wordsDecodedRight)
        // The same sentence with a wrong key that the decoder repaired is still the decoder's miss.
        val repaired = Field("I hear it", design)
            .type("I").decoded("I", "I")
            .type("heae").decoded("heae", "year", offered = listOf("year", "hear"))
            .type("ig").decoded("ig", "it")
            .done()
        assertEquals(MissCause.DECODER_RANKING, repaired.cause)
        // A missing Space leaves the letters right: no key and no word was wrong.
        assertEquals(MissCause.CONTROL_SLIP, Field("I hear it", design).type("Ihear it").enter().done().cause)
    }

    @Test
    fun speedIsTheFinalTextOverTheTimeFromFirstToLastPress() {
        // 4 characters in 4 gaps of 200 ms; reading the prompt first takes no typing time.
        val c = Field("hear").pause(9_000L).type("hear ").done().counts
        assertEquals(4, c.characters)
        assertEquals(800L, c.typingMs)
        assertEquals(60.0, c.wordsPerMinute!!, 1e-9)
        // Deleted letters cost time and add no characters.
        assertEquals(1_200L, Field("hear").type("hex").backspace().type("ar ").done().counts.typingMs)
        // A pause between presses counts; a tapped suggestion ends the time like a key.
        val tapped = Field("because").type("bec").pause(1_000L).tapped("bec", "because").done().counts
        assertEquals(1_600L, tapped.typingMs)
        assertEquals(7, tapped.characters)
        // Without two inputs there is no time, so no speed is claimed.
        assertNull(Field("hear").skipped().counts.wordsPerMinute)
    }

    @Test
    fun aSpaceLeftOverFromTheItemBeforeDoesNotStartTheTime() {
        val c = Field("hear").type(" ").pause(5_000L).type("hear ").done().counts
        assertEquals(800L, c.typingMs)
        assertEquals(5, c.characterPresses)
    }

    @Test
    fun aTappedSuggestionIsAFixOnlyWhenSpaceAloneGivesAnotherWord() {
        // The first suggestion counts too: Space would have left "heae".
        val fix = Field("hear", QwertyDesign.COMPACT_16_ASTRA).type("heae").tapped("heae", "hear").done().counts
        assertEquals(1, fix.fixesTapped)
        assertEquals(0, fix.wordsDecodedRight)
        assertEquals(1, fix.wordsRight)

        val same = Field("hear", QwertyDesign.COMPACT_16_ASTRA).type("heae").tapped("heae", "hear", spaceWord = "hear").done().counts
        assertEquals("the tap changed nothing", 0, same.fixesTapped)
        assertEquals(1, same.wordsDecodedRight)

        val completion = Field("because").type("bec").tapped("bec", "because").done().counts
        assertEquals(0, completion.fixesTapped)
        assertEquals(1, completion.completionsTapped)
        assertNull("the decoder had no whole word to read", completion.decoderRightPct)

        val wrongTap = Field("hear", QwertyDesign.COMPACT_16_ASTRA).type("heae").tapped("heae", "year", spaceWord = "hear").done().counts
        assertEquals(0, wrongTap.fixesTapped)
        assertEquals(0, wrongTap.wordsRight)
        assertEquals("the decoder had it right", 1, wrongTap.wordsDecodedRight)
    }

    @Test
    fun eachOfTwoEqualWordsIsCountedByItself() {
        fun counts(typeThem: (Field) -> Field) = typeThem(Field("the cat saw the dog")).done().counts.let {
            listOf(it.wordsRight, it.wordsDecoded, it.wordsDecodedRight, it.fixesTapped, it.completionsTapped)
        }
        fun Field.word(w: String) = type(w).decoded(w, w)
        val firstFixed = counts { it.type("thr").tapped("thr", "the").word("cat").word("saw").word("the").word("dog") }
        assertEquals(listOf(5, 5, 4, 1, 0), firstFixed)
        val secondFixed = counts { it.word("the").word("cat").word("saw").type("thr").tapped("thr", "the").word("dog") }
        assertEquals(listOf(5, 5, 4, 1, 0), secondFixed)
        val firstCompleted = counts { it.type("th").tapped("th", "the").word("cat").word("saw").word("the").word("dog") }
        assertEquals(listOf(5, 4, 4, 0, 1), firstCompleted)
        val typed = counts { it.word("the").word("cat").word("saw").word("the").word("dog") }
        assertEquals(listOf(5, 5, 5, 0, 0), typed)
    }

    @Test
    fun aChipThatReplacesAFinishedWordIsATappedFix() {
        val design = QwertyDesign.COMPACT_16_ASTRA
        fun sentence() = Field("I hear it", design)
            .type("I").decoded("I", "I")
            .type("heae").decoded("heae", "year")
            .type("it").decoded("it", "it")
        val out = sentence().replaced("year", "hear").done()
        assertEquals(3, out.counts.wordsRight)
        assertEquals("Space alone gave year", 2, out.counts.wordsDecodedRight)
        assertEquals(1, out.counts.fixesTapped)
        assertEquals("the tap is an input like any other", sentence().done().counts.typingMs + 200L, out.counts.typingMs)
        // A second tap that brings the first reading back leaves nothing fixed.
        val undone = sentence().replaced("year", "hear").replaced("hear", "year").done().counts
        assertEquals(listOf(2, 2, 0), listOf(undone.wordsRight, undone.wordsDecodedRight, undone.fixesTapped))
        // A right word that a chip spoils was read right.
        val spoiled = sentence().replaced("it", "in").done().counts
        assertEquals(listOf(1, 2, 0), listOf(spoiled.wordsRight, spoiled.wordsDecodedRight, spoiled.fixesTapped))
    }

    @Test
    fun aSwipedWordAndItsAlternativeAreAReadingAndAFix() {
        fun swipe() = Field("hear", QwertyDesign.COMPACT_16_ASTRA)
        val fixed = swipe().swiped("year").replaced("year", "hear").decoded("hear", "hear").done().counts
        assertEquals(listOf(1, 0, 1), listOf(fixed.wordsRight, fixed.wordsDecodedRight, fixed.fixesTapped))
        val right = swipe().swiped("hear").decoded("hear", "hear").done().counts
        assertEquals(listOf(1, 1, 0), listOf(right.wordsRight, right.wordsDecodedRight, right.fixesTapped))
    }

    @Test
    fun aPredictedWordWasNotReadByTheDecoder() {
        val c = Field("I hear it now").type("I").decoded("I", "I").predicted("hear").predicted("it").type("now").decoded("now", "now").done().counts
        assertEquals(4, c.wordsRight)
        assertEquals(2, c.wordsDecoded)
        assertEquals(2, c.wordsDecodedRight)
        assertEquals(2, c.completionsTapped)
        assertEquals(0, c.fixesTapped)
    }

    @Test
    fun aWordEndedAgainKeepsItsFirstReading() {
        // Backspace takes a correction back, and Space then leaves the word as typed.
        val reverted = Field("ask brb now").type("ask").decoded("ask", "ask")
            .type("brb").decoded("brb", "bro").reverted("bro", "brb").decoded("brb", "brb")
            .type("now").decoded("now", "now")
            .done().counts
        assertEquals(3, reverted.wordsRight)
        assertEquals("Space alone gave bro", 2, reverted.wordsDecodedRight)
        assertEquals("no suggestion was tapped", 0, reverted.fixesTapped)
        // The key after a tapped capital ends the word that the tap made.
        val capital = Field("Monday,").type("monday").capitalTapped("monday", "Monday").decoded("Monday", "Monday", key = ',').done().counts
        assertEquals(listOf(1, 0, 1), listOf(capital.wordsRight, capital.wordsDecodedRight, capital.fixesTapped))
        // Letters typed anew are read anew, also when they are the same as in the word before.
        val again = Field("brb").type("brx").decoded("brx", "bro").backspace(4).type("brb").decoded("brb", "brb").done()
        assertEquals("brb", again.typedText)
        assertEquals(1, again.counts.wordsDecodedRight)
        val twice = Field("year hear", QwertyDesign.COMPACT_16_ASTRA)
            .type("heae").decoded("heae", "year").type("heae").decoded("heae", "hear")
            .done().counts
        assertEquals(2, twice.wordsDecodedRight)
        // Deleting letters makes another word of it.
        val shortened = Field("he").type("hear").decoded("hear", "hear").backspace(3).decoded("he", "he").done().counts
        assertEquals(1, shortened.wordsDecodedRight)
    }

    @Test
    fun theErrorRateIsTheEditDistanceOverTheLongerText() {
        assertEquals(0, TrainerEngine.editDistance("hear", "hear"))
        assertEquals("replaced", 1, TrainerEngine.editDistance("tear", "hear"))
        assertEquals("missing", 1, TrainerEngine.editDistance("har", "hear"))
        assertEquals("swapped", 2, TrainerEngine.editDistance("haer", "hear"))
        assertEquals("empty", 4, TrainerEngine.editDistance("", "hear"))
        val extra = Field("hear").type("heear ").done().counts
        assertEquals("one extra letter in five", 20.0, extra.errorRatePct!!, 0.0)
        val skipped = Field("hear").type("he").skipped()
        assertEquals(100.0, skipped.counts.errorRatePct!!, 0.0)
        assertEquals(MissCause.SKIPPED, skipped.cause)
    }

    @Test
    fun aRunOnTwoLayoutsStoresTheCountsOfEachAndNoCommonFigure() {
        val a = QwertyDesign.COMPACT_16_ASTRA
        val b = QwertyDesign.COMPACT_15_SPLIT_R
        val outcomes = listOf(
            Field("hear", a).type("hear ").done(),
            Field("year", b).type("tear").backspace(4, held = true).type("year ").done(),
        )
        val plan = TrainerEngine.DrillPlan(DrillMode.AB_TRIAL, a, b, 7L, freezeCalibration = true, items = outcomes.map { it.item })
        val run = TrainerEngine.runRecord("tr_test1", plan, outcomes, startedAtMs = 1L, endedAtMs = 2L)
        assertNull(run.netWpm)
        assertNull(run.rawKeyAccPct)
        assertEquals(1, run.backspaceTaps)
        assertEquals(3, run.backspaceRepeats)
        val stored = TrainerEngine.storedCounts(run)!!
        assertEquals(listOf(a.id, b.id), stored.keys.toList())
        assertEquals(outcomes[0].counts, stored[a.id])
        assertEquals(outcomes[1].counts, stored[b.id])
        assertTrue("a count of zero is written out", "\"backspaceTaps\":0" in run.summaryJson!!)
    }

    @Test
    fun aRunOnOneLayoutStoresTheFiguresOfItsCounts() {
        val outcomes = listOf(
            Field("hear").type("hear ").done(),
            Field("year").type("tear ").done(),
        )
        val plan = TrainerEngine.DrillPlan(DrillMode.QUICK_CHECK, QwertyDesign.QWERTY_CLASSIC, null, 7L, false, outcomes.map { it.item })
        val run = TrainerEngine.runRecord("tr_test1", plan, outcomes, startedAtMs = 1L)
        assertEquals("8 characters in 1.6 s", 60.0, run.netWpm!!, 1e-9)
        assertEquals(87.5, run.rawKeyAccPct!!, 0.0)
        assertEquals(50.0, run.finalWordAccPct!!, 0.0)
        assertEquals(50.0, run.decoderTop1Pct!!, 0.0)
        assertEquals(0.0, run.chipRescuePct!!, 0.0)
        assertEquals(2, run.completedCount)
        assertNull("not finished", run.endedAtMs)
        val started = TrainerEngine.runRecord("tr_test1", plan, emptyList(), startedAtMs = 1L)
        assertNull("nothing counted yet", started.summaryJson)
        assertNull(started.netWpm)

        val result = TrainerEngine.resultRecord("tr_test1", outcomes[1], tsMs = 3L)
        assertEquals(5, result.rawTaps)
        assertEquals(4, result.letterPresses)
        assertEquals(3, result.letterPressesRight)
        assertEquals(800L, result.durationMs)
        assertEquals("wrong_key", result.causeCode)
    }

    @Test
    fun keyStatsChargeAWrongPressToTheKeyThatWasPressed() {
        val outcomes = listOf(
            Field("hear").type("jea").backspace(3).type("hear ").done(),
            Field("jar").type("jar ").done(),
        )
        val stats = TrainerEngine.keyStats("tr_test1", outcomes).associateBy { it.keyLabel }
        assertEquals("j", TrainerEngine.keyStats("tr_test1", outcomes).first().keyLabel)
        assertEquals(listOf(2, 1, 1), stats.getValue("j").let { listOf(it.taps, it.misses, it.backspaces) })
        // The other keys of the missed word were right, and only the deleted letters are charged.
        assertEquals(listOf(3, 0, 1), stats.getValue("a").let { listOf(it.taps, it.misses, it.backspaces) })
        assertEquals(listOf(1, 0, 0), stats.getValue("h").let { listOf(it.taps, it.misses, it.backspaces) })
        val merged = TrainerEngine.keyStats("tr_test1", listOf(Field("hear", QwertyDesign.COMPACT_16_ASTRA).type("Heae ").done()))
        assertEquals(setOf("yuh", "qwer", "aczx"), merged.map { it.keyLabel }.toSet())
    }

    @Test
    fun everyLetterOfEveryLayoutHasItsKeyInTheStats() {
        val pangram = "the quick brown fox jumps over the lazy dog"
        for (design in QwertyDesign.entries) {
            val stats = TrainerEngine.keyStats("tr_test1", listOf(Field(pangram, design).type(pangram).done()))
            assertEquals(design.id, ('a'..'z').toSet(), stats.flatMap { it.keyLabel.toList() }.toSet())
            assertEquals(design.id, 35, stats.sumOf { it.taps })
            assertEquals(design.id, 0, stats.sumOf { it.misses })
        }
    }

    @Test
    fun keysWithErrorsAreListedByLayout() {
        val a = QwertyDesign.COMPACT_16_ASTRA
        val b = QwertyDesign.QWERTY_CLASSIC
        val stats = TrainerEngine.keyStats(
            "tr_test1",
            listOf(
                Field("hear", a).type("tear ").done(),
                Field("year", b).type("tear").backspace(4).type("year ").done(),
                Field("jar", b).type("jar ").done(),
            ),
        )
        val errors = TrainerEngine.keysWithErrors(stats)
        assertEquals(setOf(a.id, b.id), errors.keys)
        assertEquals(1, errors.getValue(a.id).size)
        assertEquals(listOf("t", "e", "a", "r").toSet(), errors.getValue(b.id).map { it.keyLabel }.toSet())
        assertEquals("the wrong key comes first", "t", errors.getValue(b.id).first().keyLabel)
        // A run without an error lists nothing.
        assertTrue(TrainerEngine.keysWithErrors(TrainerEngine.keyStats("tr_test1", listOf(Field("jar").type("jar ").done()))).isEmpty())
    }

    @Test
    fun theServiceReportsEveryPressAndTapBeforeItChangesTheField() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val service = File(root, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        fun body(function: String) = service.substringAfter(" fun $function(").substringBefore("\n    }\n")
        for (handler in listOf("onKeyPress", "onKeyLongPressCommit", "onSwipeGesture")) {
            val body = body(handler)
            val report = body.indexOf("publishTrainerKey(")
            val firstUse = Regex("""\bic\b|\(ic,""").findAll(body).map { it.range.first }.first { it > body.indexOf("val ic") + 8 }
            assertTrue("$handler reports before it edits", report in 0 until firstUse)
        }
        // Every tap that writes or changes a word; applySpanEdit serves the backward, issue and synonym chips.
        val edit = Regex("""\b(replace\w+Verified|commitPlannedReplacement|commitText)\(""")
        for (
            handler in listOf(
                "onActiveSuggestionClicked", "onCapitalizeActiveWord", "onSwipeAlternativeClicked",
                "onNextWordClicked", "onCrossSpaceMergeClicked", "applySpanEdit",
            )
        ) {
            val body = body(handler)
            val report = Regex("""publishTrainer(Word|Replacement)\(""").find(body)?.range?.first ?: -1
            assertTrue("$handler reports before it edits", report in 0 until edit.find(body)!!.range.first)
        }
    }
}
