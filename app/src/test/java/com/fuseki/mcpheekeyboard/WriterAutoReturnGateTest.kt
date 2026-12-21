package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.writing.WriterAutoReturnGate
import com.fuseki.mcpheekeyboard.writing.WriterDraftSession
import com.fuseki.mcpheekeyboard.writing.WriterHandoff
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriterAutoReturnGateTest {
    private val own = "com.fuseki.mcpheekeyboard"
    private val mail = "com.example.mail"

    private fun pending(pkg: String = mail, field: Int = 7) =
        WriterHandoff.PendingReturn(pkg, field, "", "draft", WriterDraftSession.Entry(), returnedAtMs = 1L)

    @Test fun theDraftsFieldTakesItBackWhenItIsTheFirstEditorAnotherAppStarts() {
        val gate = WriterAutoReturnGate()
        val p = pending()
        // Writer's own editor, then a window-focus start without an editor, as before a recorded video-app return.
        assertFalse(gate.onInputStart(p, own, -1, isEditor = true, ownApp = true, session = 1))
        assertFalse(gate.onInputStart(p, mail, 0, isEditor = false, ownApp = false, session = 2))
        assertFalse(gate.onInputStart(p, mail, 7, isEditor = true, ownApp = false, session = 3))
        assertTrue(gate.allows(p, 3))
        // A restart of the same editor keeps its session.
        assertFalse(gate.onInputStart(p, mail, 7, isEditor = true, ownApp = false, session = 3))
        assertTrue(gate.allows(p, 3))
    }

    @Test fun anotherEditorFirstEndsTheAutomaticReturnEvenWhenTheIdAndAppMatchLater() {
        val gate = WriterAutoReturnGate()
        val p = pending(field = -1)
        assertTrue(gate.onInputStart(p, mail, 12, isEditor = true, ownApp = false, session = 1))
        assertFalse(gate.allows(p, 1))
        assertFalse(gate.onInputStart(p, mail, -1, isEditor = true, ownApp = false, session = 2))
        assertFalse(gate.allows(p, 2))
    }

    @Test fun aLaterSessionOfTheSameFieldIdIsAnotherEditor() {
        val gate = WriterAutoReturnGate()
        val p = pending()
        assertFalse(gate.onInputStart(p, mail, 7, isEditor = true, ownApp = false, session = 1))
        assertTrue(gate.onInputStart(p, mail, 7, isEditor = true, ownApp = false, session = 2))
        assertFalse(gate.allows(p, 1))
        assertFalse(gate.allows(p, 2))
    }

    @Test fun aNewSendBackStartsOverAndTheOlderDraftNeverPasses() {
        val gate = WriterAutoReturnGate()
        val older = pending()
        assertTrue(gate.onInputStart(older, "com.example.chat", 3, isEditor = true, ownApp = false, session = 1))
        val newer = pending(pkg = "com.example.chat", field = 3)
        assertFalse(gate.onInputStart(newer, own, -1, isEditor = true, ownApp = true, session = 2))
        assertFalse(gate.onInputStart(newer, "com.example.chat", 3, isEditor = true, ownApp = false, session = 3))
        assertTrue(gate.allows(newer, 3))
        assertFalse(gate.allows(older, 3))
    }

    @Test fun aStartBeforeSendBackClaimsNothing() {
        val gate = WriterAutoReturnGate()
        assertFalse(gate.onInputStart(null, mail, 7, isEditor = true, ownApp = false, session = 1))
        val p = pending()
        assertFalse(gate.allows(p, 1))
        assertFalse(gate.onInputStart(p, mail, 7, isEditor = true, ownApp = false, session = 2))
        assertTrue(gate.allows(p, 2))
    }
}
