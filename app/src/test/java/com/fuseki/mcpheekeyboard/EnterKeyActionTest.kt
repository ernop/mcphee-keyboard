package com.fuseki.mcpheekeyboard

import android.view.inputmethod.EditorInfo
import com.fuseki.mcpheekeyboard.ui.EnterKeyAction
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
}
