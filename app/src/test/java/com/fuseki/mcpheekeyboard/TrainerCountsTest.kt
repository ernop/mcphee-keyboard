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
import org.junit.Assert.assertFalse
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
        private var beforeCaret = ""
        private var afterCaret = ""
        private val text get() = beforeCaret + afterCaret
        private var nowMs = 50_000L

        /** Time in which nothing is pressed, beyond the 200 ms between presses. */
        fun pause(ms: Long) = apply { nowMs += ms }

        /** The caret is moved to where the text begins with [start]. */
        fun caretAfter(start: String) = apply {
            assertTrue(text.startsWith(start))
            afterCaret = text.removePrefix(start)
            beforeCaret = start
        }

        private fun press(keyCode: Int, typed: String = "", repeatIndex: Int = 0) {
            nowMs += 200L
            input.onKey(TrainerLiveBridge.KeyInput("tr_test", design.id, keyCode, typed, repeatIndex, nowMs), text, beforeCaret.length)
        }

        private fun word(raw: String, read: String, now: String, offered: List<String>, tapMs: Long?) =
            input.onWord(TrainerLiveBridge.FinishedWord("tr_test", design.id, raw, read, now, offered, tapMs), text, beforeCaret.length)

        fun type(letters: String) = apply {
            for (c in letters) {
                press(if (c == ' ') KeyCode.SPACE else c.code, c.toString())
                beforeCaret += c
            }
        }

        fun shift() = apply { press(KeyCode.SHIFT) }

        fun enter() = apply { press(KeyCode.ENTER) }

        fun backspace(times: Int = 1, held: Boolean = false) = apply {
            repeat(times) { i ->
                press(KeyCode.DELETE, repeatIndex = if (held) i else 0)
                beforeCaret = beforeCaret.dropLast(1)
            }
        }

        /** [key] finishes the word typed last, which the decoder reads as [word]. */
        fun decoded(raw: String, word: String, key: Char = ' ', offered: List<String> = listOf(word)) = apply {
            press(if (key == ' ') KeyCode.SPACE else key.code, key.toString())
            word(raw, word, word, offered, null)
            beforeCaret = beforeCaret.removeSuffix(raw) + word + key
        }

        /** Enter finishes the word typed last, which the decoder reads as [word]. */
        fun decodedAtEnter(raw: String, word: String) = apply {
            press(KeyCode.ENTER)
            word(raw, word, word, listOf(word), null)
            beforeCaret = beforeCaret.removeSuffix(raw) + word
        }

        /** Space after [raw], which the field does not hold as a word of its own. */
        fun decodedPart(raw: String) = apply {
            press(KeyCode.SPACE, " ")
            word(raw, raw, raw, listOf(raw), null)
            beforeCaret += " "
        }

        /** A tapped suggestion replaces [raw], of which Space alone would have made [spaceWord]. */
        fun tapped(raw: String, suggestion: String, spaceWord: String = raw) = apply {
            nowMs += 200L
            word(raw, spaceWord, suggestion, listOf(suggestion), nowMs)
            beforeCaret = beforeCaret.removeSuffix(raw) + suggestion + " "
        }

        /** A tapped chip puts [to] in place of [from], where the text has it last, or first. */
        fun replaced(from: String, to: String, first: Boolean = false) = apply {
            nowMs += 200L
            val at = if (first) text.indexOf(from) else text.lastIndexOf(from)
            val after = text.replaceRange(at, at + from.length, to)
            input.onEditTap(nowMs, text)
            if (at < beforeCaret.length) beforeCaret = after.removeSuffix(afterCaret) else afterCaret = after.removePrefix(beforeCaret)
        }

        /** A swipe over the keys writes [word]. */
        fun swiped(word: String) = apply {
            press(0)
            word("", word, word, listOf(word), null)
            beforeCaret += word
        }

        /** The tapped Capitalize chip changes [raw], which Space alone would have left. */
        fun capitalTapped(raw: String, word: String) = apply {
            nowMs += 200L
            word(raw, raw, word, listOf(word), nowMs)
            beforeCaret = beforeCaret.removeSuffix(raw) + word
        }

        /** A tapped prediction writes the whole [word]. */
        fun predicted(word: String) = tapped("", word)

        /** Backspace right after a correction puts the typed word back, without the Space. */
        fun reverted(from: String, to: String) = apply {
            press(KeyCode.DELETE)
            beforeCaret = beforeCaret.removeSuffix("$from ") + to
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
    fun aWordThatEnterReadsCountsLikeOneThatSpaceReads() {
        val design = QwertyDesign.COMPACT_16_ASTRA
        fun sentence() = Field("I can hear", design).word("I").word("can").type("heae")
        for (read in listOf("hear", "year")) {
            val space = sentence().decoded("heae", read).done()
            val enter = sentence().decodedAtEnter("heae", read).done()
            assertEquals(space.typedText, enter.typedText)
            assertEquals(space.cause, enter.cause)
            val withoutTheSpace = space.counts.copy(characterPresses = space.counts.characterPresses - 1)
            assertEquals(withoutTheSpace, enter.counts)
        }
        // A word Enter ends without a reading, as builds before this one did, stands as it was typed.
        val unread = sentence().enter().done().counts
        assertEquals(listOf(2, 3, 2), listOf(unread.wordsRight, unread.wordsDecoded, unread.wordsDecodedRight))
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

        val asTyped = Field("brb").type("brb").tapped("brb", "brb", spaceWord = "bro").done().counts
        assertEquals("the tap kept what was typed", listOf(0, 1), listOf(asTyped.wordsDecodedRight, asTyped.fixesTapped))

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
        // A chip that adds letters to a word that was read fixes it; while the word is typed it completes it.
        assertEquals(listOf(1, 1, 0), Field("two cats").word("two").word("cat").replaced("cat", "cats").readFixedCompleted())
        assertEquals(listOf(1, 0, 1), Field("two cats").word("two").type("cat").replaced("cat", "cats").readFixedCompleted())
        // A right word that a chip spoils was read right.
        val spoiled = sentence().replaced("it", "in").done().counts
        assertEquals(listOf(1, 2, 0), listOf(spoiled.wordsRight, spoiled.wordsDecodedRight, spoiled.fixesTapped))
    }

    /** Words the decoder read right, tapped fixes and tapped completions of an item whose words all end up right. */
    private fun Field.readFixedCompleted(): List<Int> = done().counts.let {
        assertEquals(it.words, it.wordsRight)
        listOf(it.wordsDecodedRight, it.fixesTapped, it.completionsTapped)
    }

    /** [raw] and Space, of which the decoder makes [read]. */
    private fun Field.word(raw: String, read: String = raw) = type(raw).decoded(raw, read)

    @Test
    fun aChipOverSeveralWordsFixesOnlyTheOnesItChanges() {
        val design = QwertyDesign.COMPACT_16_ASTRA
        fun sentence() = Field("I wonder if you hear", design).word("I").word("wonder").word("if", "of").word("you").word("heae", "year")
        for ((from, to) in listOf("of" to "if", "of you" to "if you", "wonder of you" to "wonder if you")) {
            assertEquals("$from -> $to", listOf(3, 2, 0), sentence().replaced(from, to).replaced("year", "hear").readFixedCompleted())
        }
        assertEquals("one tap for all", listOf(3, 2, 0), sentence().replaced("of you year", "if you hear").readFixedCompleted())

        val rewritten = Field("I want to see him today").word("I").word("wanna").word("see").word("hin").word("today")
        assertEquals("see was right", listOf(3, 3, 0), rewritten.replaced("wanna see hin", "want to see him").readFixedCompleted())

        val twoPlaces = Field("in the middle of the road").word("inthe").type("mi").tapped("mi", "middle").word("of").word("the").word("roda")
            .replaced("inthe middle of the roda", "in the middle of the road")
        assertEquals("the words between are as they were", listOf(2, 3, 1), twoPlaces.readFixedCompleted())

        val punctuated = Field("hear it, now", design).word("hear").type("ir").decoded("ir", "ir", key = ',').type(" ").word("now")
        assertEquals(listOf(2, 1, 0), punctuated.replaced("ir,", "it,").readFixedCompleted())
    }

    @Test
    fun aChipCanSplitJoinDropOrInsertWords() {
        val split = Field("I hear a lot of it").word("I").word("hear").word("alot").word("of").word("it")
        assertEquals("a and lot are fixed", listOf(4, 2, 0), split.replaced("alot of", "a lot of").readFixedCompleted())
        val splitWhileTyped = Field("a lot of").type("alot").replaced("alot", "a lot").decoded("lot", "lot").word("of")
        assertEquals("Space ends lot, which was typed as alot", listOf(1, 2, 0), splitWhileTyped.readFixedCompleted())
        val splitTwice = Field("could not").word("cant").replaced("cant", "can not").replaced("can not", "could not")
        assertEquals(listOf(0, 2, 0), splitTwice.readFixedCompleted())
        val spoiledBySplit = Field("today is today").word("today").word("is").word("toady").replaced("today", "to day", first = true).done().counts
        assertEquals("three words were typed, two of them right", listOf(3, 2), listOf(spoiledBySplit.wordsDecoded, spoiledBySplit.wordsDecodedRight))
        val splitBySpace = Field("a lot of").word("alot", "a lot").word("of")
        assertEquals("Space alone gives both words", listOf(3, 0, 0), splitBySpace.readFixedCompleted())
        // The joined "to" is not the "to" typed before it.
        val joined = Field("so it is to go into").type("si").tapped("si", "so").word("it").word("is")
            .type("ti").tapped("ti", "to").word("go").word("in").type("to")
        assertEquals("so, to and into are fixed", listOf(3, 3, 0), joined.replaced("in to", "into").readFixedCompleted())
        val doubled = Field("the cat").word("the").word("the").word("cat")
        assertEquals(listOf(2, 0, 0), doubled.replaced("the the", "the").readFixedCompleted())
        val inserted = Field("go to him").word("go").word("him")
        assertEquals("nothing of it was typed", listOf(2, 0, 1), inserted.replaced("go him", "go to him").readFixedCompleted())
        val insertedWhileTyping = Field("go to him to").word("go").word("him").type("to").replaced("go him", "go to him").decoded("to", "to")
        assertEquals("the to being typed is read by Space", listOf(3, 0, 1), insertedWhileTyping.readFixedCompleted())
        val insertedAndFixed = Field("go to him and talk").word("go").word("him").word("to").word("talk")
            .replaced("go him", "go to him").replaced("him to talk", "him and talk")
        assertEquals("the second to is fixed", listOf(3, 1, 1), insertedAndFixed.readFixedCompleted())
    }

    @Test
    fun aChipChangesTheWordItIsTappedFor() {
        val design = QwertyDesign.COMPACT_16_ASTRA
        val equalWords = Field("hear this year", design).type("heaf").tapped("heaf", "year").word("this").word("year")
        assertEquals("the first year", listOf(2, 1, 0), equalWords.replaced("year", "hear", first = true).readFixedCompleted())
        // While the next word is typed, whether or not it is the same as the changed one.
        val typing = Field("hear year", design).word("heae", "year").type("year").replaced("year", "hear", first = true).decoded("year", "year")
        assertEquals(listOf(1, 1, 0), typing.readFixedCompleted())
        val typed = Field("year hear", design).word("year").type("year").replaced("year", "hear").decoded("hear", "hear")
        assertEquals("the word being typed", listOf(1, 1, 0), typed.readFixedCompleted())
        val typedInFront = Field("I do hear it today").word("I").word("hear").word("it").word("noe", "now")
            .caretAfter("I ").type("do").replaced("now", "today").decoded("do", "do")
        assertEquals("a word typed in the middle", listOf(4, 1, 0), typedInFront.readFixedCompleted())
        val firstOfTwo = Field("Good is good").word("good").word("is").type("giod").tapped("giod", "good")
            .caretAfter("good").capitalTapped("good", "Good")
        assertEquals("the caret is in the first good", listOf(1, 2, 0), firstOfTwo.readFixedCompleted())
        // A wrong tap that repeats another word of the prompt fixes nothing and spoils no reading.
        val repeated = Field("the dog sat").word("the").type("dig").tapped("dig", "the").word("sat").done().counts
        assertEquals(listOf(2, 2, 0), listOf(repeated.wordsRight, repeated.wordsDecodedRight, repeated.fixesTapped))
    }

    @Test
    fun aSwipedWordAndItsAlternativeAreAReadingAndAFix() {
        fun swipe() = Field("hear", QwertyDesign.COMPACT_16_ASTRA)
        val fixed = swipe().swiped("year").replaced("year", "hear").decoded("hear", "hear").done().counts
        assertEquals(listOf(1, 0, 1), listOf(fixed.wordsRight, fixed.wordsDecodedRight, fixed.fixesTapped))
        val longer = Field("heard").swiped("hear").replaced("hear", "heard").decoded("heard", "heard")
        assertEquals("the whole word was swiped", listOf(0, 1, 0), longer.readFixedCompleted())
        val right = swipe().swiped("hear").decoded("hear", "hear").done().counts
        assertEquals(listOf(1, 1, 0), listOf(right.wordsRight, right.wordsDecodedRight, right.fixesTapped))
        // The typed word before it is the same as the one swiped.
        val afterEqual = Field("year hear", QwertyDesign.COMPACT_16_ASTRA).word("year").swiped("year").replaced("year", "hear")
        assertEquals(listOf(1, 1, 0), afterEqual.decoded("hear", "hear").readFixedCompleted())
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
    fun aMarkOnItsOwnIsNoWord() {
        val out = Field("help.").type("hello.").caretAfter("hello").tapped("hello", "help").done()
        assertEquals("help .", out.typedText)
        assertEquals(listOf(1, 0, 1, 0), out.counts.let { listOf(it.wordsDecoded, it.wordsDecodedRight, it.fixesTapped, it.completionsTapped) })
    }

    @Test
    fun theReadingIsKeptForAOneWordItemOnly() {
        fun read(out: ItemOutcome) = out.decoderWord to out.offeredCandidates
        assertEquals("year" to listOf("year", "hear"), read(Field("hear").type("heae").decoded("heae", "year", offered = listOf("year", "hear")).done()))
        assertEquals("Space made two words", "can not" to listOf("can not"), read(Field("cannot").word("canot", "can not").done()))
        assertEquals("nothing was typed", null to listOf("hear"), read(Field("hear").predicted("hear").done()))
        assertEquals("a sentence", null to emptyList<String>(), read(Field("the cat").word("the").done()))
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
        // The typed word is back the same way after another key and Backspace, or when Enter ends the text.
        val slipped = Field("ask brb now").word("ask").word("brb", "bro").reverted("bro", "brb").type("n").backspace()
        assertEquals(listOf(2, 0, 0), slipped.decoded("brb", "brb").word("now").readFixedCompleted())
        assertEquals(listOf(1, 0, 0), Field("ask brb").word("ask").word("brb", "bro").reverted("bro", "brb").enter().readFixedCompleted())
        // A reading of a part is none of the word, and one of a word that is gone is none at all.
        val hyphen = Field("we should go").type("we-should").decodedPart("should").word("go").done().counts
        assertEquals(listOf(1, 2, 1), listOf(hyphen.wordsRight, hyphen.wordsDecoded, hyphen.wordsDecodedRight))
        assertEquals(listOf(1, 0, 0), Field("hear").decodedPart("because").type("hear").done().counts.let { listOf(it.wordsDecodedRight, it.fixesTapped, it.completionsTapped) })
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

    /** The list of earlier runs says why such a run stands there without its figures. */
    @Test
    fun aRunFromBeforeTheCountsIsKnownAsSuch() {
        val outcomes = listOf(Field("hear").type("hear ").done())
        val plan = TrainerEngine.DrillPlan(DrillMode.QUICK_CHECK, QwertyDesign.QWERTY_CLASSIC, null, 7L, false, outcomes.map { it.item })
        val counted = TrainerEngine.runRecord("tr_test1", plan, outcomes, startedAtMs = 1L)
        assertFalse(TrainerEngine.isFromBeforeCounts(counted))
        assertTrue(TrainerEngine.isFromBeforeCounts(counted.copy(summaryJson = null)))
        val leftAtOnce = TrainerEngine.runRecord("tr_test1", plan, emptyList(), startedAtMs = 1L)
        assertFalse("no item was done", TrainerEngine.isFromBeforeCounts(leftAtOnce))
        val list = ServiceSource.main.resolve("trainer/KeyboardTrainerActivity.kt").readText()
            .substringAfter("private fun renderHistory(").substringBefore("\n    }\n")
        assertTrue("if (TrainerEngine.isFromBeforeCounts(r)) append(" in list)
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
        // Every tap or swipe that writes or changes words. applySpanEdit serves the backward, issue and synonym
        // chips, applyFullRewrite the panel's changes to the whole text.
        val edit = Regex("""\b(replace\w+Verified|commitPlannedReplacement|commitText)\(""")
        for (
            handler in listOf(
                "onSwipeGesture", "onActiveSuggestionClicked", "onCapitalizeActiveWord", "onSwipeAlternativeClicked",
                "onNextWordClicked", "onCrossSpaceMergeClicked", "applySpanEdit", "applyFullRewrite",
            )
        ) {
            val body = body(handler)
            val report = Regex("""publishTrainer(Word|EditTap)\(""").find(body)?.range?.first ?: -1
            assertTrue("$handler reports before it edits", report in 0 until edit.find(body)!!.range.first)
        }
    }
}
