package com.fuseki.mcpheekeyboard

import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner.ReplacementOutcome
import com.fuseki.mcpheekeyboard.ui.EnterKeyAction
import com.fuseki.mcpheekeyboard.ui.EnterKeyAction.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class EnterKeyActionTest {
    private val text = EditorInfo.TYPE_CLASS_TEXT
    private val multiLine = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE

    @Test
    fun aSingleLineFieldWithAnActionRunsIt() {
        for (action in listOf(EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT)) {
            assertEquals(EnterKeyAction.EDITOR_ACTION, EnterKeyAction.of(action, text))
        }
    }

    @Test
    fun searchGoNextAndPreviousRunEvenInAMultiLineField() {
        for (action in listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS)) {
            assertEquals(EnterKeyAction.EDITOR_ACTION, EnterKeyAction.of(action, multiLine))
        }
        assertEquals("Send in a multi-line field types a new line", EnterKeyAction.NEWLINE, EnterKeyAction.of(EditorInfo.IME_ACTION_SEND, multiLine))
    }

    @Test
    fun noEnterActionSendsAKeyEventOnOneLineAndANewLineOnSeveral() {
        val send = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertEquals(EnterKeyAction.KEY_EVENT, EnterKeyAction.of(send, text))
        assertEquals(EnterKeyAction.NEWLINE, EnterKeyAction.of(send, multiLine))
        assertEquals(EnterKeyAction.NEWLINE, EnterKeyAction.of(EditorInfo.IME_ACTION_UNSPECIFIED, text))
        assertEquals(EnterKeyAction.NEWLINE, EnterKeyAction.of(EditorInfo.IME_ACTION_NONE, multiLine))
    }

    @Test
    fun onlyANewLineIsTypedWithACorrection() {
        assertEquals("\n", EnterKeyAction.NEWLINE.textAfterCorrection)
        assertEquals("", EnterKeyAction.EDITOR_ACTION.textAfterCorrection)
        assertEquals("", EnterKeyAction.KEY_EVENT.textAfterCorrection)
    }

    @Test
    fun aCorrectionThatLeftUnexpectedTextHoldsEveryEnterAction() {
        for (action in EnterKeyAction.entries) {
            assertEquals("$action after a mismatch", Step.HOLD, action.stepAfter(ReplacementOutcome.MISMATCH))
        }
    }

    @Test
    fun aNewLineTypedWithTheCorrectionIsNotTypedAgain() {
        for (outcome in listOf(ReplacementOutcome.APPLIED, ReplacementOutcome.UNREADABLE, ReplacementOutcome.AMBIGUOUS)) {
            assertEquals(Step.TYPED_WITH_CORRECTION, EnterKeyAction.NEWLINE.stepAfter(outcome))
            assertEquals("a send follows the correction", Step.RUN, EnterKeyAction.EDITOR_ACTION.stepAfter(outcome))
            assertEquals(Step.RUN, EnterKeyAction.KEY_EVENT.stepAfter(outcome))
        }
    }

    @Test
    fun anUncorrectedWordOrAnEditThatChangedNothingLeavesEnterAsPlanned() {
        for (action in EnterKeyAction.entries) {
            for (outcome in listOf(null, ReplacementOutcome.NO_OP, ReplacementOutcome.EDITOR_REJECTED)) {
                assertEquals("$action after $outcome", Step.RUN, action.stepAfter(outcome))
            }
        }
    }
}
