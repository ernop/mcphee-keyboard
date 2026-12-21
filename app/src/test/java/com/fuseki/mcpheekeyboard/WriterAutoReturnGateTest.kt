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

    private fun WriterAutoReturnGate.start(
        p: WriterHandoff.PendingReturn?,
        pkg: String,
        field: Int,
        isEditor: Boolean = true,
        sameEditor: Boolean = false,
    ) = onInputStart(p, pkg, field, isEditor = isEditor, ownApp = pkg == own, sameEditor = sameEditor)

    @Test fun theDraftsFieldTakesItBackWhenItIsTheFirstEditorAnotherAppStarts() {
        val gate = WriterAutoReturnGate()
        val p = pending()
        // Writer's own editor, then a window-focus start without an editor, as before a recorded video-app return.
        assertFalse(gate.start(p, own, -1))
        assertFalse(gate.start(p, mail, 0, isEditor = false))
        assertFalse(gate.start(p, mail, 7))
        assertTrue(gate.allows(p))
        // A restart of the same editor stays its session.
        assertFalse(gate.start(p, mail, 7, sameEditor = true))
        assertTrue(gate.allows(p))
    }

    @Test fun anotherEditorFirstEndsTheAutomaticReturnEvenWhenTheIdAndAppMatchLater() {
        val gate = WriterAutoReturnGate()
        val p = pending(field = -1)
        assertTrue(gate.start(p, mail, 12))
        assertFalse(gate.allows(p))
        assertFalse(gate.start(p, mail, -1))
        assertFalse(gate.allows(p))
    }

    @Test fun aLaterSessionOfTheSameFieldIdIsAnotherEditor() {
        val gate = WriterAutoReturnGate()
        val p = pending()
        assertFalse(gate.start(p, mail, 7))
        assertTrue(gate.start(p, mail, 7))
        assertFalse(gate.allows(p))
    }

    @Test fun anyLaterStartEndsTheClaimSoARecreatedKeyboardCannotStartItOver() {
        val gate = WriterAutoReturnGate()
        val p = pending()
        assertFalse(gate.start(p, mail, 7))
        assertTrue(gate.allows(p))
        // A recreated keyboard service's first start is never a restart of the editor before it.
        assertFalse(gate.start(p, mail, 0, isEditor = false))
        assertFalse(gate.allows(p))
        assertTrue(gate.start(p, mail, 7))
        assertFalse(gate.allows(p))
    }

    @Test fun aNewSendBackStartsOverAndTheOlderDraftNeverPasses() {
        val gate = WriterAutoReturnGate()
        val older = pending()
        assertTrue(gate.start(older, "com.example.chat", 3))
        val newer = pending(pkg = "com.example.chat", field = 3)
        assertFalse(gate.start(newer, own, -1))
        assertFalse(gate.start(newer, "com.example.chat", 3))
        assertTrue(gate.allows(newer))
        assertFalse(gate.allows(older))
    }

    @Test fun aStartBeforeSendBackClaimsNothing() {
        val gate = WriterAutoReturnGate()
        assertFalse(gate.start(null, mail, 7))
        val p = pending()
        assertFalse(gate.allows(p))
        assertFalse(gate.start(p, mail, 7))
        assertTrue(gate.allows(p))
    }
}
