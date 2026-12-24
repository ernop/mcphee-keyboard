package com.fuseki.mcpheekeyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.mcphee.WordEnd.Enter
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Space, marks and Enter differ in ending a word. */
class WordEndTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val severalLines = text or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val space = WordEnd.Typed(" ")

    @Test
    fun theFieldSaysWhatEnterDoes() {
        val always = listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS)
        val onOneLine = listOf(EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE)
        for (action in always + onOneLine) {
            assertEquals("$action", Enter.ACTION, Enter.of(action, text))
            assertEquals("$action", Enter.KEY, Enter.of(action or EditorInfo.IME_FLAG_NO_ENTER_ACTION, text))
            assertEquals("$action", Enter.LINE_BREAK, Enter.of(action or EditorInfo.IME_FLAG_NO_ENTER_ACTION, severalLines))
        }
        // Issue 13: a Search box that takes several lines searches; a message breaks the line.
        for (action in always) assertEquals("$action", Enter.ACTION, Enter.of(action, severalLines))
        for (action in onOneLine) assertEquals("$action", Enter.LINE_BREAK, Enter.of(action, severalLines))
        for (action in listOf(EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED)) {
            for (type in listOf(text, severalLines)) assertEquals("$action", Enter.LINE_BREAK, Enter.of(action, type))
        }
    }

    private fun policy(inputType: Int, imeOptions: Int = 0, honor: Boolean = false, unlocked: Boolean = true) =
        FieldPolicy.fromEditorInfo(
            EditorInfo().also {
                it.inputType = inputType
                it.imeOptions = imeOptions
            },
            honorAppNoSuggestions = honor,
            isUserUnlocked = unlocked,
        )

    private val tapped = listOf(TapStreamBuffer.Entry('e', SwipePoint(0f, 0f), isSpace = false))

    private fun rules(policy: FieldPolicy, autoCorrects: Boolean = true, contentWithheld: Boolean = policy.contentWithheld != null) = WordRules(
        autoCorrects = autoCorrects, autoCapitalizes = true, policy = policy, contentWithheld = contentWithheld,
        isDrill = false, profile = "standard", forms = PersonalFormIndex.EMPTY,
    )

    /** What Space and the marks, and what Enter may do to a word typed here; [undecided] when its letters may only name keys. */
    private fun assertMayChange(space: Boolean, enter: Boolean, rules: WordRules, undecided: Boolean = false) {
        for (typed in listOf(" ", ".", ",", "!", "?", ";", ":")) {
            assertEquals("'$typed' in $rules", space, WordEnd.Typed(typed).mayChangeWord(rules, tapped, undecided))
        }
        for (kind in Enter.entries) assertEquals("$kind in $rules", enter, kind.mayChangeWord(rules, tapped, undecided))
    }

    private fun assertMayChange(space: Boolean, enter: Boolean, policy: FieldPolicy, undecided: Boolean = false) {
        assertMayChange(space, enter, rules(policy), undecided)
        assertMayChange(space = false, enter = false, rules(policy, autoCorrects = false), undecided)
        assertEquals("Space may where the policy says so", policy.disabledReason == null, space)
    }

    @Test
    fun enterChangesWordsWhereSpaceDoes() {
        val words = listOf(
            text, severalLines,
            text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            text or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            text or InputType.TYPE_TEXT_VARIATION_FILTER,
            text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )
        for (type in words) assertMayChange(space = true, enter = true, policy(type))
        assertMayChange(space = false, enter = false, policy(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, honor = true))
    }

    /** Except letters that only name keys: those are no word yet, wherever they are typed. */
    @Test
    fun enterLeavesAddressesAndPrivateTextAsTyped() {
        val addresses = listOf(
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        ).map { text or it }
        for (type in addresses) {
            assertMayChange(space = true, enter = false, policy(type))
            assertMayChange(space = true, enter = true, policy(type), undecided = true)
        }
        val private = policy(text, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertMayChange(space = true, enter = false, private)
        assertMayChange(space = true, enter = true, private, undecided = true)
        // An ordinary field into which a private clip was pasted.
        assertMayChange(space = true, enter = false, rules(policy(text), contentWithheld = true))
        val noWords = listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME,
        ).map(::policy) + addresses.map { policy(it, honor = true) } + policy(text, unlocked = false) + FieldPolicy.fromEditorInfo(null)
        for (policy in noWords) for (undecided in listOf(false, true)) assertMayChange(space = false, enter = false, policy, undecided)
    }

    private val suggester by lazy {
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
    }

    /** What Space and Enter may do to [word] before the caret on [board], when [stream] holds what was typed here. */
    private fun assertMayChangeWord(enter: Boolean, word: String, board: KeyGeometry, stream: TapStreamBuffer.() -> Unit) {
        suggester.updateLayoutGeometry(board)
        val presses = TapStreamBuffer().apply(stream).pressesOf(word)
        val undecided = suggester.isUndecidedWord(word, presses)
        assertTrue(word, space.mayChangeWord(rules(FieldPolicy.DEFAULT), presses, undecided))
        for (kind in Enter.entries) {
            assertEquals("$kind after $word", enter, kind.mayChangeWord(rules(FieldPolicy.DEFAULT), presses, undecided))
        }
    }

    private fun TapStreamBuffer.type(letters: String) = letters.forEach { recordChar(it, SwipePoint(0f, 0f)) }

    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    /** Also where every letter is one that a tap types on a board with several letters on a key, as in `dad`. */
    @Test
    fun enterLeavesAWordWithNoLetterTypedHere() {
        for (board in listOf(classic, astra)) for (word in listOf("tradgic", "dad")) {
            assertMayChangeWord(enter = true, word, board) { type(word) }
            assertMayChangeWord(enter = true, word, board) { type(word.takeLast(1)) }
            assertMayChangeWord(enter = true, word, board) { putWhole(word.dropLast(1)); type(word.takeLast(1)) }
            // Picked from the strip, swiped, dictated or put in from a phrase, also over the same letters typed.
            assertMayChangeWord(enter = false, word, board) { type(word); putWhole(word) }
            // Pasted, there from before, or filled in by the app while its first letters were being typed.
            assertMayChangeWord(enter = false, word, board) { }
            assertMayChangeWord(enter = false, word, board) { type(word.dropLast(1)) }
        }
    }

    /** Typed here is typed here, whatever the keyboard forgets of the touches: Space corrects each of these. */
    @Test
    fun enterStillKnowsAWordTypedHere() {
        for (board in listOf(classic, astra)) {
            // The view starts again in the same field, or the app reports a caret nobody expected.
            assertMayChangeWord(enter = true, "tradgic", board) { type("tradgic"); clear() }
            assertMayChangeWord(enter = true, "tradgic", board) { type("tradgic"); clear(); resumeWord("tradgic"); clear() }
            // A pick, a slide or a dictation that the app refused.
            assertMayChangeWord(enter = true, "tradgic", board) { type("tradgic"); putWhole("tragic") }
            // No position is known for a letter that the finger slid to from the key beside it.
            assertMayChangeWord(enter = true, "i", board) { recordChar('i', null) }
            // The field was left with the word unfinished, and typing goes on in it.
            assertMayChangeWord(enter = true, "tradgic", board) {
                enterField("chat"); type("tradgic"); enterField("search"); enterField("chat")
            }
            assertMayChangeWord(enter = false, "tradgic", board) { enterField("chat"); type("tradgic"); enterField("search") }
        }
    }

    /** The word that [end] ends between [textBefore] and [textAfter], when [stream] holds what was typed here. */
    private fun ended(end: WordEnd, textBefore: String, textAfter: String, stream: TapStreamBuffer.() -> Unit): Pair<String, Int>? {
        val presses = TapStreamBuffer().apply(stream)
        val found = TapWordSuggester.extractActiveWord(textBefore, textAfter) ?: return null
        val before = presses.pressesOf(found.word, found.charsBeforeCursor).take(found.charsBeforeCursor)
        return end.wordBefore(found, before)?.let { it.word to it.charsAfterCursor }
    }

    /** "wotd" typed directly in front of "next" is a word of its own once Space parts the two. */
    @Test
    fun aWordTypedInFrontOfAnotherOneIsEndedToo() {
        val breaks = listOf(space, WordEnd.Typed(","), Enter.LINE_BREAK)
        for (end in breaks) {
            assertEquals("wotd" to 0, ended(end, "the wotd", "next one") { type("wotd") })
            // The app reports the caret after a letter before the field is read again, and once it was.
            assertEquals("wotd" to 0, ended(end, "the wotd", "next one") { type("wotd"); clear() })
            assertEquals("wotd" to 0, ended(end, "the wotd", "next one") { type("wo"); clear(); resumeWord("wonext", 2); type("td"); clear() })
            assertEquals("the end of the text", "wotd" to 0, ended(end, "the wotd", "") { type("wotd") })
        }
        assertEquals("what was there goes on as it was", "next" to 0, ended(space, "the next", "") { })
        for (end in listOf(Enter.ACTION, Enter.KEY)) {
            assertEquals("sending parts nothing", null, ended(end, "the wotd", "next one") { type("wotd") })
            assertEquals("wotd" to 0, ended(end, "the wotd", "") { type("wotd") })
        }
    }

    /** `better|Please`: a swiped, pasted or older word that Space parts keeps both halves. */
    @Test
    fun aWordThatWasNotTypedHereIsPartedAsItStands() {
        assertEquals(null, ended(space, "see tradgic", "word") { })
        assertEquals(null, ended(space, "see tradgic", "word") { putWhole("tradgicword") })
        assertEquals(null, ended(space, "see tradgic", "word") { putWhole("tradgic") })
        assertEquals("only its end was typed", null, ended(space, "see tradgic", "word") { putWhole("tradg"); type("ic") })
    }

    @Test
    fun onlyEnterActsOnTheWordAfterItIsWritten() {
        assertEquals("wide ", space.written("wide"))
        assertEquals("wide.", WordEnd.Typed(".").written("wide"))
        for (kind in Enter.entries) {
            assertEquals("wide", kind.written("wide"))
            assertEquals("\n", kind.boundary)
        }
        assertEquals("what is sent is gone", listOf(Enter.LINE_BREAK), Enter.entries.filter { it.canBeTakenBack })
        assertTrue(space.canBeTakenBack)
        assertEquals("a second line break could send", listOf(space), (Enter.entries + space).filter { it.canBeWrittenAgain })
    }

    /** What the editor makes of "ride" written over by "wide", when it then [shows] this before the caret. */
    private fun change(shows: String?, deleted: Boolean = true, committed: Boolean = true) =
        TextEditPlanner.classifyReplacementReadback(
            deletedOk = deleted,
            committedOk = committed,
            readBefore = shows,
            readAfter = null,
            caretAfter = null,
            expect = TextEditPlanner.ReplacementExpectation(
                precedingText = null, deletedBefore = "ride", deletedAfter = "", inserted = "wide",
                followingText = null, followingIsFieldEnd = false, caretBefore = null,
            ),
        )

    @Test
    fun enterNeverActsOnHalfAWord() {
        for (kind in Enter.entries) {
            /** Whether Enter acts where the field showed [first] right after the change and shows [then] now. */
            fun acts(first: String?, then: String? = first, deleted: Boolean = true, committed: Boolean = true) =
                kind.actsAfter(change(first, deleted, committed), "ride", "wide") { length -> then?.takeLast(length) }
            assertTrue("written", acts(" wide"))
            assertTrue("refused: the typed word stands", acts(" ride", deleted = false, committed = false))
            assertTrue("shown late: both edits reach the editor before Enter does", acts(" ride"))
            assertFalse("deleted, then refused", acts("is a ", committed = false))
            assertFalse("deleted, not written yet", acts("is a "))
            assertFalse("partly written", acts("a wi"))
            // Nothing was read back right after the change, so what the field shows now decides, also after a refusal.
            for (committed in listOf(true, false)) {
                assertTrue("no answer at all: the app begins its input anew", acts(null, committed = committed))
                for (whole in listOf("a wide", "a Wide", "a ride")) assertTrue(whole, acts(null, then = whole, committed = committed))
                for (half in listOf("is a ", "a wi", "")) assertFalse(half, acts(null, then = half, committed = committed))
            }
        }
    }

    /** "dont" at [caret] becomes "don't", and then a line break goes in after it. */
    private fun undoAfterLineBreak(caret: Int, lastReported: Int) = TextEditPlanner.postEditAnchor(
        preCaret = caret,
        deletedBefore = "dont".length,
        insertedText = "don't\n",
        insertedFirst = Enter.LINE_BREAK.written("don't"),
        lastReportedCaret = lastReported,
        inFlight = emptySet(),
        expectedPrecedingText = "don't\n",
        nowMs = 1_000L,
        echoGraceMs = 600L,
    )!!

    @Test
    fun theUndoOfALineBreakOutlastsTheReportOfTheWordBeforeIt() {
        val undo = undoAfterLineBreak(caret = 9, lastReported = 9)
        val afterWord = undo.onSelectionUpdate(10, 10, nowMs = 1_010L)
        val afterBreak = afterWord?.onSelectionUpdate(11, 11, nowMs = 1_020L)
        assertTrue("the editor reports the word, then the line break", afterBreak != null && afterBreak.settled)
        assertTrue(afterBreak!!.verifyAtExecution(liveCaret = 11, textBeforeCursor = "well don't\n", nowMs = 60_000L))
        assertFalse("before the line break is in", undo.verifyAtExecution(liveCaret = 10, textBeforeCursor = "well don't", nowMs = 1_010L))
        // Once the line break is reported, a caret after the word is the user's.
        assertEquals(null, afterBreak.onSelectionUpdate(10, 10, nowMs = 1_030L))
        assertEquals("somewhere else", null, undo.onSelectionUpdate(3, 3, nowMs = 1_010L))
    }

    @Test
    fun theReportBetweenAWordAndItsSpaceIsTheEditsOwn() {
        // The word and the Space go in by two calls; a caret anywhere else in the word is the user's.
        val undo = TextEditPlanner.postEditAnchor(
            preCaret = 9, deletedBefore = 4, insertedText = space.written("don't"), lastReportedCaret = 9,
            inFlight = emptySet(), expectedPrecedingText = "don't ", nowMs = 1_000L, echoGraceMs = 600L,
        )!!
        val afterWord = undo.onSelectionUpdate(10, 10, nowMs = 1_010L)
        assertTrue(afterWord != null && !afterWord.settled)
        assertFalse("before the Space is in", undo.verifyAtExecution(liveCaret = 10, textBeforeCursor = "well don't", nowMs = 1_010L))
        val afterSpace = afterWord!!.onSelectionUpdate(11, 11, nowMs = 1_020L)
        assertTrue(afterSpace != null && afterSpace.settled)
        assertEquals("the user's, once the edit is done", null, afterSpace!!.onSelectionUpdate(10, 10, nowMs = 1_030L))
        assertEquals("within the word", null, undo.onSelectionUpdate(8, 8, nowMs = 1_010L))
    }
}
