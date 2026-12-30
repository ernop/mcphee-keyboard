package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.LetterInputOrigin
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The letter that the recording holds for each tap ("meant_letter"), whatever becomes of the word it typed a letter of. */
class MeantLettersTest {
    private val rules = WordRules(
        autoCorrects = true, autoCapitalizes = true, FieldPolicy.DEFAULT, contentWithheld = false, isDrill = false,
        lettersFollow = true, profile = "standard", forms = PersonalFormIndex.EMPTY,
    )

    /** A field that is typed into, with the caret at [caret], as the service reports it. Taps are numbered from 1. */
    private inner class Field(var text: String = "", var caret: Int = text.length) {
        private val stored = HashMap<Int, Char?>()
        private var taps = 0
        private val typing = FieldTyping({ stored.putAll(it) }) { null }

        init {
            typing.startField("a field", textLeft = null)
            read()
        }

        private fun put(added: String) {
            text = text.replaceRange(caret, caret, added)
            caret += added.length
        }

        private fun delete(before: Int, after: Int) {
            text = text.removeRange(caret - before, caret + after)
            caret -= before
        }

        private val before get() = text.take(caret)
        private val after get() = text.drop(caret)
        private val word get() = checkNotNull(TapWordSuggester.extractActiveWord(before, after, PersonalFormIndex.EMPTY))

        private fun word(): String = before.takeLastWhile(TapWordSuggester::isWordChar)

        fun tap(letters: String) = apply {
            for (letter in letters) {
                typing.typed("$letter", place = null, tap = ++taps)
                put("$letter")
            }
        }

        /** The same keys, but after each of them the word before the caret stands there with the letters of [shown] so far. */
        fun tapRead(letters: String, shown: String) = apply {
            val before = word().length
            for ((i, letter) in letters.withIndex()) {
                tap("$letter")
                val read = shown.take(before + i + 1)
                delete(read.length, 0)
                put(read)
                typing.shows(read)
            }
        }

        fun pickFromPopup(letter: Char) = apply {
            typing.typed("$letter", place = null, origin = LetterInputOrigin.POPUP)
            put("$letter")
        }

        /** Space, a mark or Enter after a word that stays as typed. */
        fun end(key: String = " ") = apply {
            typing.typed(key, place = null)
            typing.stays()
            put(key)
        }

        /** The same key where [written] takes the place of the word; [seen] is whether the field shows it then. */
        fun endAs(written: String, key: String = " ", seen: Boolean = true) = apply {
            val typed = word.word
            typing.typed(key, place = null)
            delete(typed.length, 0)
            put(written + key)
            if (seen) typing.becomes(typed, written)
        }

        /** The word that the row is about is replaced by a tap in it. */
        fun pick(chosen: String, end: String = " ") = apply {
            val there = checkNotNull(typing.wordAt(before, after, PersonalFormIndex.EMPTY))
            typing.tapped(chosen, end, there.charsAfterCursor)
            delete(there.charsBeforeCursor, there.charsAfterCursor)
            put(chosen + end)
            typing.becomes(there.word, chosen)
        }

        /** Backspace right after [written] and [end] took the place of [typed], or a tap on the typed letters, which leaves the [end]. */
        fun takeBack(typed: String, written: String, end: String = " ", keepsEnd: Boolean = false) = apply {
            delete(written.length + end.length, 0)
            put(if (keepsEnd) typed + end else typed)
            typing.tookBack(typed, written, rules, atCaret = !keepsEnd)
            read()
        }

        fun backspace(times: Int = 1) = apply {
            repeat(times) {
                delete(1, 0)
                typing.deletedBeforeCaret()
            }
        }

        fun deleteWord(before: Int, after: Int = 0) = apply {
            delete(before, after)
            typing.deletedAround(before, after)
        }

        /** The caret is put behind the first place where the field reads [shown]. */
        fun moveBehind(shown: String, read: Boolean = true) = apply {
            typing.caretMoved()
            caret = text.indexOf(shown).also { check(it >= 0) } + shown.length
            if (read) read()
        }

        fun moveToEnd() = moveBehind(text)

        fun read() = apply { typing.wordAt(before, after, PersonalFormIndex.EMPTY) }

        /** A fix from the panel, and with [undone] the Undo after it. */
        fun fix(wrong: String, right: String, undone: Boolean = false) = apply {
            val at = text.indexOf(wrong)
            val plan = checkNotNull(TextEditPlanner.planReplacement(text, caret, caret, at, at + wrong.length, wrong, right)).undoRecord
            text = plan.expectedAfterText
            typing.rewritten(plan.wordsPutIn)
            typing.becomes(plan.wordsTakenOut, plan.wordsPutIn)
            if (undone) {
                text = plan.textBefore
                typing.becomes(plan.wordsPutIn, plan.wordsTakenOut)
            }
        }

        fun putIn(added: String) = apply {
            typing.putIn(added)
            put(added)
        }

        fun sessionOpens() = apply {
            typing.startSession()
            stored.clear()
            taps = 0
        }

        /** The stored letters in the order of the taps, with a dot where nothing is known. */
        val meant: String get() = (1..taps).joinToString("") { (stored[it] ?: '.').toString() }
    }

    @Test
    fun aWordThatStaysAsTypedGivesItsOwnLetters() {
        for (key in listOf(" ", ",", ".", "\n")) assertEquals(key, "the", Field().tap("the").end(key).meant)
        assertEquals("capitals say nothing about the letter", "the", Field().tap("The").end().meant)
        assertEquals("an apostrophe is no letter", "don.t", Field().tap("don't").end().meant)
    }

    @Test
    fun whereAnotherWordWasWrittenItsLettersAreTakenOneByOne() {
        for (key in listOf(" ", ",", "\n")) assertEquals(key, "the", Field().tap("teh").endAs("the", key).meant)
        assertEquals("the apostrophe was not typed", "dont", Field().tap("dont").endAs("don't").meant)
        assertEquals("the apostrophe goes", "it.s", Field().tap("it's").endAs("its").meant)
        assertEquals("another number of letters", "..", Field().tap("th").endAs("thought").meant)
        assertEquals("two words", "....", Field().tap("alot").endAs("a lot").meant)
    }

    /** The app may have refused the change, or show something else. */
    @Test
    fun aChangeThatTheFieldDoesNotShowTellsNothing() {
        assertEquals("...", Field().tap("teh").endAs("the", seen = false).meant)
    }

    @Test
    fun aWordThatWasTakenBackGivesTheTypedLetters() {
        val typed = Field().tap("teh").endAs("the").takeBack("teh", "the")
        assertEquals("teh", typed.meant)
        assertEquals("the word goes on", "tehran", typed.tap("ran").end().meant)
        val stays = Field().tap("teh").endAs("the").takeBack("teh", "the", keepsEnd = true)
        assertEquals("teh", stays.meant)
        assertEquals("tehok", stays.tap("ok").end().meant)
        assertEquals("also after another number of letters", "th", Field().tap("th").endAs("thought").takeBack("th", "thought").meant)
        // Two letters are deleted then, and typed anew.
        assertEquals("t..he", Field().tap("teh").endAs("the").takeBack("teh", "the").backspace(2).tap("he").end().meant)
    }

    /** The screen shows the word that fits all presses, whichever keys were hit. That word was meant, unless it is changed. */
    @Test
    fun theLettersReadWhileTypingAreTheOnesMeant() {
        fun home() = Field("at ").tapRead("gomr", "home")
        assertEquals("the word is not finished", "....", home().meant)
        for (key in listOf(" ", ",", "\n")) assertEquals(key, "home", home().end(key).meant)
        assertEquals("the letters before the caret change with the last one", "home", Field().tapRead("go", "go").tapRead("mr", "home").end().meant)
        assertEquals("Space writes another word", "hone", home().endAs("hone").meant)
        assertEquals("that is taken back to what stood there", "home", home().endAs("hone").takeBack("home", "hone").meant)
        assertEquals("the letters touched are picked", "gomr", home().pick("gomr").meant)
        assertEquals("another word is picked", "gone", home().pick("gone").meant)
        assertEquals("back over the Space, and on from there", "hom.es", home().end().backspace(2).tapRead("es", "homes").end().meant)
        assertEquals("the caret comes back to it", "homely", home().end().moveBehind("home").tapRead("ly", "homely").moveToEnd().meant)
        assertEquals("only the last letters were typed here", "ly", Field("home").tapRead("lu", "homely").end().meant)
    }

    @Test
    fun aPickedWordGivesItsLetters() {
        assertEquals("the", Field().tap("teh").pick("the").meant)
        assertEquals("the typed letters themselves", "teh", Field().tap("teh").pick("teh").meant)
        assertEquals("a completion", "..", Field().tap("th").pick("those").meant)
        assertEquals("taken back", "th", Field().tap("th").pick("those").takeBack("th", "those").meant)
        assertEquals("in front of a Space that is there", "the", Field("a  day", 2).tap("teh").pick("the", end = "").meant)
    }

    /** Typed directly in front of another word it is one of its own, also for the row, whether or not the app has reported the caret. */
    @Test
    fun aWordPickedInFrontOfAnotherOneGivesItsLetters() {
        for (reported in listOf(false, true)) {
            fun picked() = Field("one text", 4).tap("dah").also { if (reported) it.moveBehind("one dah") }.pick("bay")
            assertEquals("reported: $reported", "bay", picked().meant)
            assertEquals("taken back", "dah", picked().takeBack("dah", "bay").meant)
            assertEquals("back over the Space, and on from there", "bays", picked().backspace().tap("s").end().meant)
        }
        assertEquals("the word behind it was typed too", "textbay", Field().tap("text").end().moveBehind("").tap("dah").pick("bay").meant)
        assertEquals("inside a word all of it is replaced", "bay", Field().tap("dah").moveBehind("da").pick("bay").meant)
    }

    @Test
    fun aWordThatIsPickedAgainGivesItsNewLetters() {
        val field = Field().tap("tge").endAs("the").tap("cat").end()
        assertEquals("thecat", field.meant)
        assertEquals("tiecat", field.moveBehind("th").pick("tie", end = "").meant)
        assertEquals("...cat", field.moveBehind("ti").pick("those", end = "").meant)
    }

    @Test
    fun aWordChangedByHandGivesItsNewLettersToTheTapsThatAreLeft() {
        // Back over the Space, and on from there.
        assertEquals("th.e", Field().tap("thr").end().backspace(2).tap("e").end().meant)
        assertEquals("over two characters", "th.e", Field().tap("thr").end(",").end().backspace(3).tap("e").end().meant)
        // The caret is put into the word, and the word is finished as soon as it leaves again.
        val field = Field().tap("thr").endAs("the").tap("cat").end()
        field.moveBehind("th").tap("i")
        assertEquals("nothing is known of a letter in a word that is being changed", "thecat.", field.meant)
        field.moveToEnd()
        assertEquals("thecati", field.meant)
        assertEquals("deleted", "t.ecat.a", field.moveBehind("thi").backspace(2).tap("a").moveToEnd().meant)
        // The field was not read before the letters were typed.
        val fast = Field().tap("wrk").end().moveBehind("w", read = false).tap("o")
        assertEquals("wrko", fast.read().moveToEnd().meant)
    }

    @Test
    fun aWordTypedWhereSomethingFollowsEndsWhenTheCaretLeavesIt() {
        assertEquals("very", Field("a  day", 2).tap("very").moveToEnd().meant)
        assertEquals("nothing follows", "....", Field("a ").tap("very").moveBehind("a").meant)
        assertEquals("the end comes later", "very", Field("a ").tap("ve").moveBehind("a").moveToEnd().tap("ry").end().meant)
    }

    /** What was typed so far may be anything: the field may be sent as it stands, cleared or left for good. */
    @Test
    fun aFieldThatIsClosedInMidWordLeavesItsLettersUnknown() {
        assertEquals("the..", Field().tap("the").end().tap("ca").meant)
        assertEquals("the..", Field().tap("the").end().tap("ca").sessionOpensElsewhere().meant)
    }

    /** The field is left: nothing that happens in the next one is about its words. */
    private fun Field.sessionOpensElsewhere() = apply { moveBehind("") }

    /** The numbers of the taps begin again, and those of the session before can no longer be told apart from them. */
    @Test
    fun anotherSessionOfTheRecordingForgetsTheTapsBefore() {
        val field = Field().tap("tge").end().sessionOpens().backspace(2).tap("x").end()
        assertEquals("x", field.meant)
        assertEquals("xthe", field.tap("the").end().meant)
        assertEquals("xt.e", field.moveBehind("th").backspace().moveToEnd().meant)
    }

    @Test
    fun aDeletedWordLeavesItsTapsUnknown() {
        assertEquals("...the", Field().tap("thr").end().deleteWord(4).tap("the").end().meant)
        val another = Field().tap("another").end().moveBehind("an")
        assertEquals("the part behind the caret", "an.....", another.deleteWord(before = 0, after = 5).meant)
        assertEquals("the part before it", ".......", another.deleteWord(before = 2).meant)
        assertEquals("the word before", "one...", Field().tap("one").end().tap("two").end().deleteWord(4).meant)
        assertEquals("the word before again", "......", Field().tap("one").end().tap("two").end().deleteWord(4).deleteWord(4).meant)
    }

    @Test
    fun aFixFromThePanelGivesTheNewLetters() {
        val field = Field().tap("teh").end().tap("cat").end()
        assertEquals("thecat", field.fix("teh", "the").meant)
        assertEquals("tehcat", Field().tap("teh").end().tap("cat").end().fix("teh", "the", undone = true).meant)
        assertEquals("by a part of the word", "thecat", Field().tap("teh").end().tap("cat").end().fix("eh", "he").meant)
        assertEquals("a mark stands behind it", "thecat", Field().tap("teh").end(",").end().tap("cat").end().fix("teh", "the").meant)
        assertEquals("a longer text is about its words, not about the presses", "tehcat", Field().tap("teh").end().tap("cat").end().fix("teh cat", "the dog").meant)
    }

    /** Else the letters of one could go to the taps of the other. */
    @Test
    fun ofTwoWordsThatReadTheSameNothingNewIsTold() {
        val field = Field().tap("form").end().tap("form").end()
        assertEquals("formform", field.moveBehind("form").pick("from", end = "").meant)
        assertEquals("the one just typed is known", "formfrom", Field().tap("form").end().tap("form").pick("from").meant)
    }

    @Test
    fun lettersThatNoTapTypedKeepTheirPlaceInTheWord() {
        assertEquals("ork", Field().pickFromPopup('w').tap("orj").endAs("work").meant)
        assertEquals("behind a word put in", "s", Field().putIn("word").read().tap("s").end().meant)
        assertEquals("in front of letters that were there", "un", Field("a seen ", 2).tap("un").moveToEnd().meant)
    }

    /**
     * Whatever is typed, deleted and changed: a tap whose letter is in the text is stored with the letter that stands in its
     * place, or stood there before, or with none. It is the one that stands there as soon as the key that ends a word comes
     * after letters that were typed since the caret came there.
     */
    @Test
    fun whatIsStoredIsWhatStandsInTheText() {
        val random = Random(4)
        var ended = 0
        repeat(400) {
            /** Each character with the tap that typed it. */
            val shown = ArrayList<Pair<Char, Int?>>()
            val stood = HashMap<Int, HashSet<Char>>()
            val stored = HashMap<Int, Char?>()
            val typing = FieldTyping({ stored.putAll(it) }) { null }
            var caret = 0
            var taps = 0
            /** The last tap before the caret came to where it is. */
            var before = 0
            fun text(from: Int, to: Int) = shown.subList(from, to).joinToString("") { it.first.toString() }
            fun read() = typing.wordAt(text(0, caret), text(caret, shown.size), PersonalFormIndex.EMPTY)
            fun word() = shown.subList(0, caret).takeLastWhile { it.first != ' ' }
            fun tap(letter: Char) {
                typing.typed("$letter", place = null, tap = ++taps)
                shown.add(caret++, letter to taps)
                stood[taps] = hashSetOf(letter)
            }
            /** The keyboard reads the letters typed since the caret came here, and shows others for some of them. */
            fun follow() {
                val letters = word()
                for ((back, shownAs) in letters.asReversed().withIndex()) {
                    val tap = shownAs.second ?: return
                    if (tap <= before) break
                    if (random.nextInt(3) > 0) continue
                    val letter = 'a' + random.nextInt(26)
                    shown[caret - 1 - back] = letter to tap
                    stood.getValue(tap).add(letter)
                }
                typing.shows(text(caret - letters.size, caret))
            }
            fun endWord() {
                for ((letter, tap) in word()) if (tap != null && tap > before) {
                    assertEquals(letter, stored[tap])
                    ended++
                }
                shown.add(caret++, ' ' to null)
            }
            typing.startField("a field", textLeft = null)
            read()
            repeat(120) {
                val word = word()
                when (random.nextInt(20)) {
                    in 0..11 -> {
                        tap('a' + random.nextInt(26))
                        if (random.nextBoolean()) follow()
                    }
                    12, 13 -> {
                        typing.typed(" ", place = null)
                        typing.stays()
                        endWord()
                    }
                    14 -> if (word.isNotEmpty() && (caret == shown.size || shown[caret].first == ' ')) {
                        val typed = text(caret - word.size, caret)
                        val written = String(CharArray(word.size) { 'a' + random.nextInt(26) })
                        read()
                        typing.typed(" ", place = null)
                        typing.becomes(typed, written)
                        for ((i, letter) in written.withIndex()) {
                            val at = caret - word.size + i
                            val tap = shown[at].second
                            shown[at] = letter to tap
                            stood[tap]?.add(letter)
                        }
                        // Of a word that was there before it may not be known which one it is.
                        if (word.all { (_, tap) -> tap != null && tap > before }) endWord() else shown.add(caret++, ' ' to null)
                    }
                    15, 16 -> if (caret > 0) {
                        val (_, tap) = shown.removeAt(--caret)
                        typing.deletedBeforeCaret()
                        if (tap != null && tap > before) assertEquals(null, stored[tap])
                    }
                    17 -> if (caret < shown.size) {
                        shown.removeAt(caret)
                        typing.deletedAfterCaret()
                    }
                    18 -> {
                        typing.caretMoved()
                        before = taps
                        caret = random.nextInt(shown.size + 1)
                        // The keyboard reads the field then, but a fast letter can come before that.
                        if (random.nextBoolean()) tap('q')
                        read()
                    }
                    else -> read()
                }
                for ((_, tap) in shown) {
                    val meant = stored[tap ?: continue] ?: continue
                    assertTrue("tap $tap in ${text(0, shown.size)}", meant in stood.getValue(tap))
                }
            }
        }
        assertTrue("$ended", ended > 5_000)
    }
}
