package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.TypedLanguageInbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.nio.file.AccessDeniedException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class TypedLanguageInboxTest {
    @get:Rule val folder = TemporaryFolder()

    private val older = "a".repeat(24)
    private val newer = "b".repeat(24)

    /** As the provider does: the file is opened under the lock and written after. */
    private fun TypedLanguageInbox.send(requestId: String, text: String) =
        store(requestId) { file -> FileOutputStream(file) }.use { it.write(text.toByteArray()) }

    @Test
    fun anImportWhosePayloadALaterSendReplacedIsRefusedEvenWhenItsCallComesLast() {
        val inbox = TypedLanguageInbox(folder.root)
        inbox.send(older, "older")
        inbox.send(newer, "newer")
        assertEquals("newer", inbox.take(newer) { String(it) })
        // The older pull's import call, still on its way when the newer one ran.
        assertNull(inbox.take(older) { error("an older payload must not be applied") })
        assertTrue(folder.root.listFiles().isNullOrEmpty())
    }

    @Test
    fun eachPayloadIsAppliedOnce() {
        val inbox = TypedLanguageInbox(folder.root)
        inbox.send(older, "older")
        assertEquals("older", inbox.take(older) { String(it) })
        assertNull(inbox.take(older) { error("applied twice") })
    }

    @Test
    fun aSendWaitsForAnImportUnderWay() {
        val inbox = TypedLanguageInbox(folder.root)
        inbox.send(older, "older")
        val applying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val order = mutableListOf<String>()
        val importing = thread {
            inbox.take(older) {
                applying.countDown()
                finish.await()
                synchronized(order) { order += "older applied" }
            }
        }
        applying.await()
        val sending = thread {
            inbox.send(newer, "newer")
            synchronized(order) { order += "newer stored" }
        }
        // The send reaches the lock and stops there until the import ends.
        while (sending.state != Thread.State.BLOCKED && sending.state != Thread.State.TERMINATED) Thread.onSpinWait()
        assertEquals(Thread.State.BLOCKED, sending.state)
        finish.countDown()
        importing.join()
        sending.join()
        assertEquals(listOf("older applied", "newer stored"), order)
        assertEquals("newer", inbox.take(newer) { String(it) })
    }

    @Test
    fun aPayloadThatCannotBeRemovedStopsTheNextSendAndItsOwnImport() {
        val inbox = TypedLanguageInbox(folder.root)
        inbox.send(older, "older")
        assertTrue(folder.root.setWritable(false))
        try {
            var opened = false
            assertTrue(runCatching { inbox.store(newer) { opened = true } }.exceptionOrNull() is AccessDeniedException)
            assertFalse(opened)
            var applied = false
            assertTrue(runCatching { inbox.take(older) { applied = true } }.exceptionOrNull() is AccessDeniedException)
            assertFalse(applied)
        } finally {
            folder.root.setWritable(true)
        }
        assertEquals("older", inbox.take(older) { String(it) })
    }

    @Test
    fun aFolderThatCannotBeListedStopsASend() {
        val notAFolder = folder.newFile("cache")
        var opened = false
        assertTrue(runCatching { TypedLanguageInbox(notAFolder).store(newer) { opened = true } }.exceptionOrNull()
            is IllegalStateException)
        assertFalse(opened)
    }

    @Test
    fun aRequestIdIsTwentyFourHexDigits() {
        val inbox = TypedLanguageInbox(folder.root)
        for (bad in listOf(null, "../x", "A".repeat(24), "a".repeat(23))) {
            assertTrue(runCatching { inbox.take(bad) { } }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
