package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After a correction or a swipe one Backspace takes it back, and the row offers other readings, Keep and Prefer.
 * All of that is about one word and ends with it.
 */
class LastWordStateWiringTest {

    @Test
    fun oneFunctionForgetsAllThatIsOfferedForTheLastWord() {
        val body = ServiceSource.function("forgetLastWord")
        for (state in listOf("lastSwipeState", "lastAutoCorrectState", "lastRevertedAutoCorrect", "suppressedReSuggest")) {
            assertTrue(state, "$state = null" in body)
        }
    }

    /** Else the next Backspace deletes a whole word or takes back an older correction, and Keep saves a word long gone. */
    @Test
    fun whateverChangesTheFieldInAnotherWayForgetsTheLastWord() {
        val changes = listOf(
            // Typed, picked from a popup, pasted: once the text was put in.
            "onTextPutIn",
            "onSwipeGesture", "commitVoiceDictation", "onInsertPhrase", "onPersonalSnippetClicked", "onPhraseShortcutClicked",
            "onActiveSuggestionClicked", "onNextWordClicked", "onCrossSpaceMergeClicked", "onCapitalizeActiveWord",
            "tryCommitPunctuationWithAutoSpaceRetract", "handleBoundaryCommit", "handleForwardDelete", "handleWordDelete",
            // Fix All, Spaces, Convert caps and AI.
            "applyFullRewrite", "applyAiPreview",
            "clearFieldTransientStateAfterWipe", "onEditCommand",
            // The caret moves, the keyboard goes away, another field.
            "prepareForCaretMove", "onJumpWordEnd", "onFinishInputView", "onStartInput",
        )
        assertEquals(emptyList<String>(), changes.filter { "forgetLastWord()" !in ServiceSource.function(it) })
        for (name in listOf("onKeyPress", "onKeyLongPressCommit")) {
            assertTrue(name, "typeText(ic, " in ServiceSource.function(name))
        }
        for (name in listOf("putInAsTouched", "putInWord", "pasteClipContent")) {
            assertTrue(name, "commitTextWithUndoClear(ic, " in ServiceSource.function(name))
        }
        assertTrue("also(::onTextPutIn)" in ServiceSource.function("commitTextWithUndoClear"))
        assertTrue("a letter in the span that the editor shows", "if (composed) {\n            onTextPutIn(" in ServiceSource.function("putInWord"))
    }

    /** The caret can move away, and an app can change its text, without a key. */
    @Test
    fun keepAndPreferGoOnceTheFieldShowsAnotherWordAtTheCaret() {
        assertTrue("forgetRevertedWordUnlessAt(before, after)" in ServiceSource.function("updateActiveSuggestionsFromText"))
        assertTrue("also after a touch in the field", "forgetRevertedWordUnlessAt(effectiveBefore, effectiveAfter)" in ServiceSource.function("runSuggestionRefresh"))
        assertTrue("TypingShadow.matchesLiveText(back.word, textBefore, textAfter" in ServiceSource.function("forgetRevertedWordUnlessAt"))
    }

    /** A tap on the typed letters puts them back in front of the Space, so the word they are about is not at the caret. */
    @Test
    fun keepAndPreferStayWhenTheWordWasPutBackInFrontOfItsSpace() {
        assertTrue(", back.end))" in ServiceSource.function("forgetRevertedWordUnlessAt"))
        val revert = ServiceSource.function("revertAutoCorrectState")
        assertTrue("val end = if (keepsEnd) state.trailingText else \"\"" in revert)
        assertTrue("RevertedAutoCorrect(state.originalWord, state.correctedWord, end)" in revert)
    }

    /** An edit without an id of its own, such as Spaces, is not named by the correction before it. */
    @Test
    fun theUndoRowNamesTheEditThatIsUndone() {
        val body = ServiceSource.function("onEditCommand")
        assertTrue(Regex("""lastAutoCorrectState != null -> lastAutoCorrectState\?\.operationId\n\s*else -> editSession\.operationId""").containsMatchIn(body))
    }
}
