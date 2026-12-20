package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.MessageIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageIdentityTest {

    private fun identity(): MessageIdentity {
        var n = 0
        return MessageIdentity { "msg_${++n}" }
    }

    @Test
    fun rejectedSendKeepsTheSameMessage() {
        val ids = identity()
        val first = ids.currentId
        assertFalse(ids.onSendResult(applied = false, sentText = "see you soon", fieldTextAfter = null))
        assertEquals(first, ids.currentId)
        assertFalse(ids.awaitingFieldChange)
    }

    @Test
    fun appliedSendThatClearsTheFieldStartsANewMessage() {
        val ids = identity()
        val first = ids.currentId
        assertTrue(ids.onSendResult(applied = true, sentText = "see you soon", fieldTextAfter = ""))
        assertNotEquals(first, ids.currentId)
        // The identical words typed again and sent are a separate message.
        val second = ids.currentId
        assertTrue(ids.onSendResult(applied = true, sentText = "see you soon", fieldTextAfter = ""))
        assertNotEquals(second, ids.currentId)
    }

    @Test
    fun appliedSendThatKeepsItsTextStaysOneMessageUntilTheFieldChanges() {
        val ids = identity()
        val first = ids.currentId
        assertFalse(ids.onSendResult(applied = true, sentText = "weather tomorrow", fieldTextAfter = "weather tomorrow "))
        assertEquals(first, ids.currentId)
        assertTrue(ids.awaitingFieldChange)
        // Cursor moves over the same text, or unreadable text, prove nothing.
        assertFalse(ids.onFieldTextObserved("weather tomorrow"))
        assertFalse(ids.onFieldTextObserved(null))
        assertEquals(first, ids.currentId)
        // The app clears the field later (asynchronous send) or the user edits the query.
        assertTrue(ids.onFieldTextObserved(""))
        assertNotEquals(first, ids.currentId)
        assertFalse(ids.awaitingFieldChange)
    }

    @Test
    fun appliedSendWithoutCapturedTextStartsANewMessage() {
        val ids = identity()
        val first = ids.currentId
        assertTrue(ids.onSendResult(applied = true, sentText = null, fieldTextAfter = null))
        assertNotEquals(first, ids.currentId)
    }

    @Test
    fun aLaterSendWithNoCapturedTextKeepsTheEarlierPendingSend() {
        val ids = identity()
        val first = ids.currentId
        assertFalse(ids.onSendResult(applied = true, sentText = "see you soon", fieldTextAfter = null))
        // Retry where the pre-send read also failed: no evidence, so the pending send stands.
        assertFalse(ids.onSendResult(applied = true, sentText = null, fieldTextAfter = null))
        assertEquals(first, ids.currentId)
        assertTrue(ids.awaitingFieldChange)
        // Session close still sees the unchanged draft: it belongs to the same message.
        assertFalse(ids.onFieldTextObserved("see you soon"))
        assertEquals(first, ids.currentId)
    }

    @Test
    fun unreadableFieldAfterSendKeepsTheMessagePendingUntilTextIsSeen() {
        val ids = identity()
        val first = ids.currentId
        // The read-back right after the send failed: no proof the text left the field.
        assertFalse(ids.onSendResult(applied = true, sentText = "see you soon", fieldTextAfter = null))
        assertEquals(first, ids.currentId)
        assertTrue(ids.awaitingFieldChange)
        // A later read shows the same draft still there (e.g. at session close): same message.
        assertFalse(ids.onFieldTextObserved("see you soon"))
        assertEquals(first, ids.currentId)
        // New text at the next send is a new message.
        assertTrue(ids.onFieldTextObserved("next message"))
        assertNotEquals(first, ids.currentId)
    }

    @Test
    fun startNewClearsARetainedSend() {
        val ids = identity()
        ids.onSendResult(applied = true, sentText = "query", fieldTextAfter = "query")
        assertTrue(ids.awaitingFieldChange)
        ids.startNew()
        assertFalse(ids.awaitingFieldChange)
    }
}
