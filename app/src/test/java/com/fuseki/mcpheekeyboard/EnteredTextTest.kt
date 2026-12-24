package com.fuseki.mcpheekeyboard

import android.view.KeyEvent
import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.telemetry.EnteredText
import com.fuseki.mcpheekeyboard.telemetry.FieldReading
import com.fuseki.mcpheekeyboard.telemetry.SessionEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** What the user entered in a session is told from what was there and from what the app wrote. */
class EnteredTextTest {

    private fun measured(text: String, startLength: Int? = 0) = SessionEntry(text, startLength, "measured")

    // Text that was there before the session.

    @Test
    fun aSessionInAnEmptyFieldEntersAllOfItsText() {
        val field = FakeField()
        field.type("see you soon")
        assertEquals(measured("see you soon"), field.end())
        assertEquals(emptyList<String>(), field.left)
    }

    @Test
    fun theEditorsOwnLineBreakBeforeTheFirstWordIsNotEntered() {
        // Empty this field reads "", with text in it "\ntext".
        val field = FakeField()
        fun typeFirst(letter: String) {
            field.commit(letter, seen = false)
            field.app("\n" + letter)
        }
        typeFirst("o")
        field.type("ne\ntwo")
        field.app("")
        assertEquals(listOf("\none\ntwo"), field.left)
        typeFirst("b")
        field.type("ye")
        assertEquals("a line break inside the text stays", measured("one\ntwo\nbye"), field.end())
    }

    @Test
    fun aSessionOnADraftEntersOnlyWhatItAdds() {
        val field = FakeField("see you")
        field.type(" soon")
        assertEquals(measured(" soon", startLength = 7), field.end())
    }

    @Test
    fun twoSessionsOnOneDraftEachKeepTheirOwnPart() {
        val field = FakeField()
        field.type("see you")
        assertEquals(measured("see you"), field.end())
        field.newSession()
        field.type(" soon")
        assertEquals(measured(" soon", startLength = 7), field.end())
        field.newSession()
        assertEquals("looking at the draft enters nothing", measured("", startLength = 12), field.end())
    }

    @Test
    fun typingInTheMiddleKeepsTheTextAroundItOut() {
        val field = FakeField("see you at noon")
        field.caretAt(7)
        field.type(" on Friday")
        assertEquals(measured(" on Friday", startLength = 15), field.end())
    }

    @Test
    fun aRepeatedLetterCountsWhereTheCaretPutIt() {
        val field = FakeField("a ball")
        field.caretAt(3)
        field.type("al")
        field.caretAt(8)
        field.type("s")
        assertEquals("a balalls", field.text)
        assertEquals(measured("al\ns", startLength = 6), field.end())
    }

    @Test
    fun twoPlacesOfOneDraftAreTwoLines() {
        val field = FakeField("one two three")
        field.caretAt(3)
        field.type(" and a half,")
        field.caretAt(field.text.length)
        field.type(" four")
        assertEquals(measured(" and a half,\n four", startLength = 13), field.end())
    }

    @Test
    fun aReplacedSelectionIsWhatWasTypedOverIt() {
        val field = FakeField("my cat sat")
        field.select(3, 6)
        field.type("car")
        assertEquals("my car sat", field.text)
        assertEquals("the letters both words share were typed too", measured("car", startLength = 10), field.end())
    }

    @Test
    fun textDeletedFromADraftIsNotEntered() {
        val field = FakeField("see you soon")
        field.backspace(5)
        assertEquals(measured("", startLength = 12), field.end())
        field.type(" later")
        assertEquals(measured(" later", startLength = 12), field.end())
    }

    @Test
    fun wordsTypedAndDeletedAgainAreNotEntered() {
        val field = FakeField()
        field.type("maybe not")
        field.backspace(4)
        assertEquals(measured("maybe"), field.end())
    }

    // Everything the keyboard can put in.

    @Test
    fun composedCorrectedPastedAndSwipedTextIsEntered() {
        val field = FakeField("Hi ")
        field.compose("teh")
        field.commit("the ")
        field.commit("quick ")
        field.paste("brown fox")
        assertEquals(measured("the quick brown fox", startLength = 3), field.end())
    }

    @Test
    fun aCorrectionElsewhereInOwnTextLosesNothing() {
        val field = FakeField()
        field.type("teh quick fox")
        field.correct("teh", "the")
        field.type(" ran")
        assertEquals(measured("the quick fox ran"), field.end())
    }

    @Test
    fun rewritingADraftIsNotSeparable() {
        val field = FakeField("the quick fox")
        field.correct("the quick fox", "a very quick fox jumps")
        assertEquals(SessionEntry(null, 13, "unknown:not_separable"), field.end())
    }

    @Test
    fun replacingADraftByOtherWordsIsSeparable() {
        val field = FakeField("the quick fox")
        field.correct("the quick fox", "hello")
        assertEquals(measured("hello", startLength = 13), field.end())
    }

    @Test
    fun aWordSwipedOverItselfIsEntered() {
        val field = FakeField("a cat sat")
        field.select(0, 5)
        field.commit("a")
        field.type(" dog")
        assertEquals("a dog sat", field.text)
        assertEquals(measured("a dog", startLength = 9), field.end())
    }

    @Test
    fun undoGivesADraftBackAsItWas() {
        val field = FakeField("the old draft")
        field.type(" and more")
        val whole = field.text
        field.select(0, whole.length)
        field.commit("")
        assertEquals("", field.text)
        field.commit(whole)
        assertEquals(measured(" and more", startLength = 13), field.end())
        assertEquals("clearing by the keyboard sends nothing", emptyList<String>(), field.left)
    }

    /** The keyboard was closed and opened again between Clear and its Undo, which lasts that long. */
    @Test
    fun theUndoOfAClearInALaterSessionEntersNothing() {
        val field = FakeField("a draft from yesterday")
        field.type(" and today")
        val whole = field.text
        field.correct(whole, "")
        assertEquals(measured("", startLength = 22), field.end())
        field.newSession()
        field.undoClear(whole)
        assertEquals("none of it was typed in this session", measured("", startLength = 0), field.end())
        field.type(" now")
        assertEquals(measured(" now", startLength = 0), field.end())
    }

    @Test
    fun theUndoOfAClearInItsOwnSessionGivesTheDraftBackAsItWas() {
        val field = FakeField("the old draft")
        field.type(" and more")
        val whole = field.text
        field.correct(whole, "")
        field.undoClear(whole)
        assertEquals(measured(" and more", startLength = 13), field.end())
    }

    /** The Spaces button writes the whole stretch from the first to the last gap it changes. */
    @Test
    fun wordsBetweenCleanedGapsStayWhatTheyWere() {
        val old = FakeField("a  secret  b")
        old.correct(" secret ", "secret")
        assertEquals("a secret b", old.text)
        assertEquals(measured("", startLength = 12), old.end())
        val many = FakeField("one  two  three  ")
        many.type("four  five")
        many.correct(" two  three  four ", "two three four")
        assertEquals("one two three four five", many.text)
        assertEquals(measured("four five", startLength = 17), many.end())
        val typed = FakeField()
        typed.type("one  two  three")
        typed.correct(" two ", "two")
        assertEquals(measured("one two three", startLength = 0), typed.end())
    }

    // Messages that leave through the app.

    @Test
    fun aMessageSentTogetherWithAPictureIsKept() {
        val field = FakeField()
        field.type("look at this")
        field.givePicture()
        field.app("")
        assertEquals(listOf("look at this"), field.left)
        assertEquals(measured("look at this"), field.end())
    }

    /** The app shows the picture in its text, over what was selected. */
    @Test
    fun aPictureInTheTextTakesOutNoMoreThanTheSelection() {
        val field = FakeField()
        field.type("look here please")
        field.select(5, 9)
        field.meter.onPicture()
        field.app("look \uFFFC please", seen = false)
        field.read()
        assertEquals(emptyList<String>(), field.left)
        field.app("")
        assertEquals(1, field.left.size)
    }

    @Test
    fun aMessageTheAppTakesIsKeptWithItsLastLetters() {
        val field = FakeField()
        field.type("see you soon")
        field.app("")
        field.type("ok")
        field.app("")
        assertEquals(listOf("see you soon", "ok"), field.left)
        assertEquals("ok", field.entered.lastMessage)
        assertEquals(measured("see you soon\nok"), field.end())
    }

    @Test
    fun theSameWordsSentTwiceAreTwoMessages() {
        val field = FakeField()
        repeat(2) {
            field.commit("ok")
            field.app("")
        }
        assertEquals(listOf("ok", "ok"), field.left)
        assertEquals(measured("ok\nok"), field.end())
    }

    @Test
    fun aDraftSentAsItWasIsAMessageButNotEntered() {
        val field = FakeField("written yesterday")
        field.app("")
        assertEquals(listOf("written yesterday"), field.left)
        assertEquals(measured("", startLength = 17), field.end())
    }

    @Test
    fun deletingEverythingByHandSendsNothing() {
        val field = FakeField()
        field.type("no")
        field.backspace(2)
        field.type("yes")
        field.select(0, 3)
        field.commit("")
        assertEquals("", field.text)
        assertEquals(emptyList<String>(), field.left)
        assertNull(field.entered.lastMessage)
        assertEquals(measured(""), field.end())
    }

    @Test
    fun oneBackspaceThatTakesAWholeMentionSendsNothing() {
        val field = FakeField("@somebody")
        field.meter.onDelete(1)
        field.app("")
        assertEquals(emptyList<String>(), field.left)
    }

    @Test
    fun anAppThatPutsItsOwnTextBackAfterSendingHasTakenTheMessage() {
        val field = FakeField("@bob ")
        field.type("thanks")
        field.app("@bob ")
        assertEquals(listOf("@bob thanks"), field.left)
        field.type("bye")
        field.app("Write a reply")
        assertEquals(listOf("@bob thanks", "@bob bye"), field.left)
        assertEquals(measured("thanks\nbye", startLength = 5), field.end())
    }

    @Test
    fun theNextMessageBegunBeforeTheReadingIsNotPartOfTheLastOne() {
        val field = FakeField()
        field.type("Hello there")
        field.app("", seen = false)
        field.commit("H", seen = false)
        field.commit("e")
        field.type("y")
        assertEquals(listOf("Hello there"), field.left)
        assertEquals(measured("Hello there\nHey"), field.end())
    }

    @Test
    fun lettersThatLeftBeforeAnyReadingMakeTheSessionUnknown() {
        val field = FakeField()
        field.type("see you so")
        field.commit("on", seen = false)
        field.app("")
        assertEquals("the last text seen is kept", listOf("see you so"), field.left)
        assertEquals(SessionEntry(null, 0, "unknown:last_edits_not_seen"), field.end())
    }

    /** The keyboard deletes and writes the whole word, the reading shows only the letters that differ. */
    @Test
    fun aMessageOfOneCorrectedWordIsKeptWhenTheAppTakesIt() {
        for ((typed, word) in listOf("yess " to "yes ", "helo " to "hello ", "teh " to "the ")) {
            val replaced = FakeField()
            replaced.type(typed)
            replaced.select(0, typed.length)
            replaced.commit(word)
            replaced.app("")
            assertEquals(listOf(word), replaced.left)
            assertEquals(measured(word), replaced.end())
            val rewritten = FakeField()
            rewritten.type(typed)
            rewritten.backspace(typed.length, seen = false)
            rewritten.commit(word)
            rewritten.app("", seen = false)
            rewritten.commit("no")
            assertEquals("the next message is begun before the reading", listOf(word), rewritten.left)
            assertEquals(measured("$word\nno"), rewritten.end())
        }
    }

    /** Enter works out the last word, and a chat then sends on the line break that follows at once. */
    @Test
    fun aMessageSentByEnterIsKeptWithTheWordEnterWrote() {
        fun sent(readBetween: Boolean, write: FakeField.() -> Unit) = FakeField().apply {
            type("a ")
            write()
            if (readBetween) read()
            commit("\n", seen = false)
            app("")
        }
        val composed: FakeField.() -> Unit = { compose("ride"); commit("wide", seen = false) }
        val typed: FakeField.() -> Unit = { type("ride"); backspace(4, seen = false); commit("wide", seen = false) }
        for (write in listOf(composed, typed)) {
            val field = sent(readBetween = true, write)
            assertEquals(listOf("a wide"), field.left)
            assertEquals(measured("a wide"), field.end())
            // Without the reading, taking the typed letters out could have emptied the field as well.
            assertEquals(emptyList<String>(), sent(readBetween = false, write).left)
        }
    }

    @Test
    fun aWordAnAppShowsLateIsNoMessage() {
        for ((typed, word) in listOf("yess" to "yes", "helo" to "hello", "teh" to "the", "no" to "")) {
            val field = FakeField()
            field.type(typed)
            field.readBefore {
                field.backspace(typed.length, seen = false)
                field.commit(word, seen = false)
            }
            field.read()
            assertEquals(emptyList<String>(), field.left)
            assertEquals(measured(word), field.end())
        }
    }

    /** In a slow app typing goes on during a read, which then shows the field without those letters. */
    @Test
    fun lettersTypedDuringTheLastReadBeforeSendMakeTheSessionUnknown() {
        fun typeOnDuringARead() = FakeField().apply {
            type("see you s")
            commit("o", seen = false)
            readDuring { commit("on", seen = false) }
        }
        val sent = typeOnDuringARead()
        sent.app("")
        assertEquals("the last text seen is kept", listOf("see you so"), sent.left)
        assertEquals(SessionEntry(null, 0, "unknown:last_edits_not_seen"), sent.end())
        val seen = typeOnDuringARead()
        seen.read()
        seen.app("")
        assertEquals(listOf("see you soon"), seen.left)
        assertEquals("the next read showed them", measured("see you soon"), seen.end())
    }

    @Test
    fun aDeletionSentDuringTheReadThatShowsAnEmptiedFieldDidNotEmptyIt() {
        val field = FakeField()
        field.type("see you soon")
        field.app("", seen = false)
        field.readDuring {
            field.commit("p", seen = false)
            field.backspace(seen = false)
        }
        assertEquals(listOf("see you soon"), field.left)
        field.type("ok")
        assertEquals(measured("see you soon\nok"), field.end())
        val cleared = FakeField()
        cleared.type("no")
        val asked = cleared.meter.mark
        cleared.select(0, 2)
        cleared.commit("", seen = false)
        cleared.read(asked)
        assertEquals("a deletion as large as the text explains it", emptyList<String>(), cleared.left)
        cleared.read()
        assertEquals(measured(""), cleared.end())
    }

    /** Until the app reports the word being composed, a write of it may have added all of its letters. */
    @Test
    fun aLetterDeletedFromAWordTheAppHasNotReportedYetIsNoMessage() {
        for ((typed, word) in listOf("te" to "t", "hello" to "hi", "no" to "")) {
            val field = FakeField()
            field.compose(typed)
            field.reportFromBeforeTheWord()
            field.readDuring { field.composeAs(word, seen = false) }
            field.read()
            assertEquals("$typed to $word", emptyList<String>(), field.left)
            assertEquals(measured(word), field.end())
        }
    }

    /** A letter typed twice and deleted again in a slow app: the deletion took nothing out that a read had shown. */
    @Test
    fun aMessageIsKeptWhenLettersWereDeletedBeforeTheAppShowedThem() {
        for ((shown, extra) in listOf("o" to "kkk", "ok" to "k")) {
            val field = FakeField()
            field.type(shown)
            field.readDuring { extra.forEach { field.commit(it.toString(), seen = false) } }
            field.backspace(field.text.length - 2, seen = false)
            field.read()
            field.app("")
            assertEquals(listOf("ok"), field.left)
            assertEquals(measured("ok"), field.end())
        }
        val deleted = FakeField()
        deleted.type("ok")
        deleted.readDuring { deleted.commit("k", seen = false) }
        deleted.readDuring { deleted.backspace(3, seen = false) }
        deleted.read()
        assertEquals("the rest went the same way", emptyList<String>(), deleted.left)
        assertEquals(measured(""), deleted.end())
    }

    @Test
    fun aPasteSentDuringAReadIsTheUsers() {
        val over = FakeField()
        over.type("a long text")
        over.select(0, 11)
        over.readDuring { over.paste("short", seen = false) }
        over.read()
        assertEquals("the clip took the text out", emptyList<String>(), over.left)
        assertEquals(measured("short"), over.end())
        val after = FakeField()
        after.type("see")
        after.commit(" ", seen = false)
        after.readDuring { after.paste("you soon", seen = false) }
        after.read()
        assertEquals("the read showed only what was typed before", measured("see you soon"), after.end())
    }

    @Test
    fun goingToTheEndOfTheTextBeforeSendingChangesNothing() {
        val field = FakeField()
        field.type("see you son")
        field.caretAt(10)
        field.type("o")
        field.meter.onKey(KeyEvent.KEYCODE_MOVE_END)
        field.caretAt(field.text.length)
        field.app("")
        assertEquals(listOf("see you soon"), field.left)
        assertEquals(measured("see you soon"), field.end())
    }

    @Test
    fun aMessageTheAppGivesBackIsStillTheUsers() {
        val field = FakeField()
        field.type("see you soon")
        field.app("")
        field.app("see you soon")
        assertEquals(measured("see you soon"), field.end())
    }

    // Text the app writes.

    @Test
    fun aDraftTheAppLoadsAfterTheStartIsNotEntered() {
        val field = FakeField()
        field.app("written yesterday")
        assertEquals(measured(""), field.end())
        field.type(" and today")
        assertEquals(measured(" and today"), field.end())
    }

    @Test
    fun aMentionTheAppCompletesIsNotEntered() {
        val field = FakeField()
        field.type("hi @er")
        field.app("hi @ernop ")
        field.type("look")
        assertEquals(measured("hi @er\nlook"), field.end())
    }

    @Test
    fun wordsTheAppChangesAreNotGuessed() {
        val rewritten = FakeField()
        rewritten.type("a cat sat")
        rewritten.app("a dog sat")
        assertEquals(SessionEntry(null, 0, "unknown:app_changed_text"), rewritten.end())
        val respelled = FakeField()
        respelled.type("helo you")
        respelled.app("hello you")
        assertEquals(SessionEntry(null, 0, "unknown:app_changed_text"), respelled.end())
    }

    @Test
    fun anAppThatRemovesWholeWordsLeavesTheRestEntered() {
        val field = FakeField()
        field.type("one two three ")
        field.app("one three ")
        assertEquals(measured("one three "), field.end())
        assertEquals(emptyList<String>(), field.left)
    }

    @Test
    fun moreTextThanTheKeyboardSentIsNotSeparable() {
        val field = FakeField()
        field.meter.onCommit("w")
        field.app("www.example.org")
        assertEquals(SessionEntry(null, 0, "unknown:not_separable"), field.end())
    }

    @Test
    fun aLetterTypedDuringAReadIsNotTakenForTextTheAppAddsNextToIt() {
        val field = FakeField()
        field.readDuring { field.commit("w", seen = false) }
        field.app("www.example.org")
        assertEquals(SessionEntry(null, 0, "unknown:not_separable"), field.end())
        val later = FakeField()
        later.readDuring { later.commit("w", seen = false) }
        later.read()
        later.app("www.example.org")
        assertEquals("seen before the app added to it", measured("w"), later.end())
    }

    @Test
    fun blanksAndInvisibleMarksOfTheAppAreNoDoubt() {
        val field = FakeField()
        field.meter.onCommit("a")
        field.app("\u200ba\n")
        field.type("b")
        assertEquals("measured", field.end().basis)
    }

    /** The user writes small letters, the draft and the app capitals, so the right answer is known. */
    @Test
    fun anyMixOfEditsSeparatesTheUsersLettersOrSaysItCannot() {
        val random = Random(11)
        var measured = 0
        val reasons = HashMap<String, Int>()
        repeat(4_000) { round ->
            val field = FakeField(listOf("", "OLD NOTES", "X Y").random(random))
            val slowApp = random.nextBoolean()
            val sent = ArrayList<String>()
            val steps = ArrayList<String>()
            repeat(random.nextInt(1, 14)) {
                val length = field.text.length
                when (random.nextInt(10)) {
                    0, 1 -> field.type(listOf("a", "ab ", " b", "ba").random(random))
                    2 -> field.commit(listOf("abba ", "ab", "bb a").random(random))
                    3 -> {
                        field.compose(listOf("a", "aab", "bab").random(random))
                        if (slowApp && random.nextBoolean()) {
                            field.reportFromBeforeTheWord()
                            val word = listOf("b", "aa", "baba", "babab").random(random)
                            if (random.nextBoolean()) field.composeAs(word) else field.readDuring { field.composeAs(word, seen = false) }
                        }
                    }
                    4 -> if (field.from > 0) field.backspace()
                    5 -> field.caretAt(random.nextInt(length + 1))
                    6 -> if (length > 0) random.nextInt(length).let { field.select(it, random.nextInt(it, length + 1)) }
                    7 -> if (!slowApp) field.appInserts(random.nextInt(length + 1), listOf("X", " YZ ", "X Y").random(random))
                    // Who took out a single letter cannot be told where one was typed and deleted during a read.
                    8 -> if (field.text.count { it.isLetter() } > if (slowApp) 1 else 0) {
                        // Of a message typed and sent during one read nothing can be known.
                        if (field.entered.text.isNullOrBlank()) field.readIfBehind()
                        sent += field.text
                        field.app("")
                    }
                    9 -> if (slowApp) field.readDuring {
                        if (field.from > 0 && random.nextBoolean()) field.backspace(seen = false) else field.commit("a", seen = false)
                    }
                }
                steps += field.text
            }
            field.readIfBehind()
            val entry = field.end()
            if (entry.text != null) assertEquals("round $round: $steps", sent, field.left)
            val truth = (sent + field.text).joinToString("").filter { it.isLowerCase() }
            entry.text?.let { assertEquals("round $round: $steps", truth, it.filterNot { ch -> ch.isWhitespace() }) }
            if (entry.basis == "measured") measured++ else reasons.merge(entry.basis, 1, Int::plus)
        }
        // Doubt is for an app that writes into one of the user's words, and for a letter typed over itself.
        assertEquals(setOf("unknown:app_changed_text", "unknown:last_edits_not_seen"), reasons.keys)
        assertTrue("$measured of 4000 measured, $reasons", measured > 3_500)
    }

    // What cannot be seen.

    @Test
    fun typingBeforeTheFirstReadingLeavesTheStartUnknown() {
        val meter = EditMeter()
        val entered = EnteredText(meter.mark)
        meter.onCommit("s")
        entered.observe(FieldReading("a drafts", 0, 8, 8, true, meter.mark, meter.mark))
        assertEquals(SessionEntry(null, null, "unknown:start_not_seen"), entered.end(meter.mark))
    }

    @Test
    fun aStartThatIsNotProvenWholeHasNoLength() {
        val field = FakeField("a very long text", whole = false)
        field.type(" more")
        assertEquals(measured(" more", startLength = null), field.end())
    }

    @Test
    fun aFieldThatCannotBeReadIsUnknownUnlessNothingWasSent() {
        val meter = EditMeter()
        val entered = EnteredText(meter.mark)
        assertEquals(measured("", startLength = null), entered.end(meter.mark))
        meter.onCommit("ls")
        assertEquals(SessionEntry(null, null, "unknown:field_not_readable"), entered.end(meter.mark))
    }

    @Test
    fun aWindowThatMovesAlongTheTextIsUnknown() {
        val field = FakeField("a very long text")
        field.type(" more")
        field.hideBefore(7)
        field.type(" text")
        assertEquals(SessionEntry(null, 16, "unknown:part_of_field"), field.end())
    }

    @Test
    fun editsNoReadingShowsAreUnknown() {
        val behind = FakeField()
        behind.type("see you")
        behind.commit(" soon", seen = false)
        assertFalse(behind.entered.isCurrent(behind.meter.mark))
        assertEquals(SessionEntry(null, 0, "unknown:last_edits_not_seen"), behind.end())
        behind.read()
        assertTrue(behind.entered.isCurrent(behind.meter.mark))
        assertEquals(measured("see you soon"), behind.end())

        val capped = FakeField("the first page of a document")
        repeat(3) {
            capped.meter.onCommit("x")
            capped.read()
        }
        assertEquals("typed where the app shows nothing", "unknown:last_edits_not_seen", capped.end().basis)
    }

    @Test
    fun editsThatChangeNothingAreNotMissed() {
        val erased = FakeField()
        erased.type("see")
        erased.commit("x", seen = false)
        erased.backspace()
        assertEquals(measured("see"), erased.end())
        val again = FakeField()
        again.type("see")
        again.select(0, 3)
        again.commit("see")
        assertEquals("the same word put in over itself", measured("see"), again.end())
        val picture = FakeField()
        picture.type("see")
        picture.paste("")
        assertEquals("a picture is no text", measured("see"), picture.end())
        val composed = FakeField()
        composed.commit("to ")
        composed.compose("w")
        composed.reportFromBeforeTheWord()
        val asked = composed.meter.mark
        composed.composeAs("wo", seen = false)
        composed.read(asked)
        composed.read()
        assertEquals("a write that could have added the whole word", measured("to wo"), composed.end())
    }

    @Test
    fun anAppThatAppliesEditsAfterAnsweringIsStillTheUsersText() {
        val field = FakeField()
        field.meter.onCommit("a")
        field.read()
        field.app("a")
        field.meter.onCommit("b")
        field.meter.onCommit("c")
        field.app("ab")
        field.app("abc")
        assertEquals(measured("abc"), field.end())
    }

    @Test
    fun aRefusedLetterDoesNotCoverWhatTheAppWritesLater() {
        val field = FakeField("full")
        repeat(4) {
            field.meter.onCommit("x")
            field.read()
        }
        field.read()
        field.app("full mail")
        field.backspace(1)
        assertEquals(measured("", startLength = 4), field.end())
    }
}
