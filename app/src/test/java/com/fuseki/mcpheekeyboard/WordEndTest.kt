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

    private fun rules(policy: FieldPolicy, autoCorrects: Boolean = true, contentWithheld: Boolean = policy.contentWithheld != null) = WordRules(
        autoCorrects = autoCorrects, autoCapitalizes = true, policy = policy, contentWithheld = contentWithheld,
        isDrill = false, profile = "standard", forms = PersonalFormIndex.EMPTY,
    )

    private fun assertMayChange(space: Boolean, enter: Boolean, rules: WordRules) {
        for (typed in listOf(" ", ".", ",", "!", "?", ";", ":")) assertEquals("'$typed' in $rules", space, WordEnd.Typed(typed).mayChangeWords(rules))
        for (kind in Enter.entries) assertEquals("$kind in $rules", enter, kind.mayChangeWords(rules))
    }

    private fun assertMayChange(space: Boolean, enter: Boolean, policy: FieldPolicy) {
        assertMayChange(space, enter, rules(policy))
        assertMayChange(space = false, enter = false, rules(policy, autoCorrects = false))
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

    @Test
    fun enterLeavesAddressesAndPrivateTextAsTyped() {
        val addresses = listOf(
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
        for (variation in addresses) {
            assertMayChange(space = true, enter = false, policy(text or variation))
            assertMayChange(space = false, enter = false, policy(text or variation, honor = true))
        }
        assertMayChange(space = true, enter = false, policy(text, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        // An ordinary field into which a private clip was pasted.
        assertMayChange(space = true, enter = false, rules(policy(text), contentWithheld = true))
        val noWords = listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME,
        )
        for (type in noWords) assertMayChange(space = false, enter = false, policy(type))
        assertMayChange(space = false, enter = false, policy(text, unlocked = false))
        assertMayChange(space = false, enter = false, FieldPolicy.fromEditorInfo(null))
    }

    private val suggester by lazy {
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
    }

    /** What Space and Enter may do to [word] before the caret on [board], when [stream] holds what was typed here. */
    private fun assertMayChangeWord(enter: Boolean, word: String, board: KeyGeometry, stream: TapStreamBuffer.() -> Unit) {
        suggester.updateLayoutGeometry(board)
        val presses = TapStreamBuffer().apply(stream).pressesOf(word)
        val undecided = suggester.isUndecidedWord(word, presses)
        assertTrue(word, space.mayChangeWord(presses, undecided))
        for (kind in Enter.entries) assertEquals("$kind after $word", enter, kind.mayChangeWord(presses, undecided))
    }

    private fun TapStreamBuffer.type(letters: String) = letters.forEach { recordChar(it, SwipePoint(0f, 0f)) }

    @Test
    fun enterLeavesAWordWithNoLetterTypedHere() {
        val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        for (board in listOf(SwipeGeometry.DEFAULT_GEOMETRY, astra)) {
            assertMayChangeWord(enter = true, "tradgic", board) { type("tradgic") }
            assertMayChangeWord(enter = true, "tradgic", board) { type("c") }
            assertMayChangeWord(enter = true, "tradgic", board) { putWhole("tradgi"); type("c") }
            // Picked from the strip, swiped or dictated, also over the same letters typed.
            assertMayChangeWord(enter = false, "tradgic", board) { type("tradgic"); putWhole("tradgic") }
            // Pasted, there from before, or filled in by the app while "tr" was being typed.
            assertMayChangeWord(enter = false, "tradgic", board) { }
            assertMayChangeWord(enter = false, "tradgic", board) { type("tr") }
        }
        // `you` on Astra: letters that only name keys are worked out, also when their presses are forgotten.
        assertMayChangeWord(enter = true, "hoh", astra) { type("hoh"); clear() }
        assertMayChangeWord(enter = false, "hoh", SwipeGeometry.DEFAULT_GEOMETRY) { type("hoh"); clear() }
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
            assertTrue("written", kind.actsAfter(change(" wide")))
            assertTrue("refused: the typed word stands", kind.actsAfter(change(" ride", deleted = false, committed = false)))
            assertTrue("shown late: both edits reach the editor before Enter does", kind.actsAfter(change(" ride")))
            assertTrue("cannot be read", kind.actsAfter(change(null)))
            assertFalse("deleted, then refused", kind.actsAfter(change("is a ", committed = false)))
            assertFalse("deleted, not written yet", kind.actsAfter(change("is a ")))
            assertFalse("partly written", kind.actsAfter(change("a wi")))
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
    fun anEditMadeInOneStepExpectsNoCaretWithinIt() {
        // Space goes in with the word: a caret just before it is the user's.
        val undo = TextEditPlanner.postEditAnchor(
            preCaret = 9, deletedBefore = 4, insertedText = space.written("don't"), lastReportedCaret = 9,
            inFlight = emptySet(), expectedPrecedingText = "don't ", nowMs = 1_000L, echoGraceMs = 600L,
        )!!
        assertEquals(null, undo.onSelectionUpdate(10, 10, nowMs = 1_010L))
    }
}
