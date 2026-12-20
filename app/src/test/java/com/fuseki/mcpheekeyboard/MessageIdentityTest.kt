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
    fun appliedSendWithoutCapturedTextOrReadbackStartsANewMessage() {
        val ids = identity()
        val first = ids.currentId
        assertTrue(ids.onSendResult(applied = true, sentText = null, fieldTextAfter = null))
        assertNotEquals(first, ids.currentId)
        val second = ids.currentId
        assertTrue(ids.onSendResult(applied = true, sentText = "hi", fieldTextAfter = null))
        assertNotEquals(second, ids.currentId)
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
