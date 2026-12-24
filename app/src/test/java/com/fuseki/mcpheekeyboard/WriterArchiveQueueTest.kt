package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.writing.WriterArchiveQueue
import com.fuseki.mcpheekeyboard.writing.WriterDraftSession
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

class WriterArchiveQueueTest {
    /** Stands in for the archive's save: updates the row when it exists, else inserts one. */
    private class FakeArchive {
        val rows = mutableMapOf<Long, String>()
        var inserts = 0
        private var next = 1L

        @Synchronized
        fun save(existingId: Long?, body: String): Long {
            if (existingId != null && rows.containsKey(existingId)) {
                rows[existingId] = body
                return existingId
            }
            inserts++
            val id = next++
            rows[id] = body
            return id
        }
    }

    private val io: ExecutorCoroutineDispatcher = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
    private val queue = WriterArchiveQueue(io)
    private val archive = FakeArchive()

    private val told = Collections.synchronizedList(mutableListOf<String>())

    private fun save(entry: WriterDraftSession.Entry, write: (Long?) -> Long?) = queue.save(entry, { told += it }, write)

    @After fun closePool() = io.close()

    @Test fun savesQueuedBeforeTheFirstFinishesMakeOneEntryWithTheLatestText() = runBlocking {
        val entry = WriterDraftSession.Entry()
        val firstRunning = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val idsSeen = Collections.synchronizedList(mutableListOf<Long?>())
        val first = save(entry) { id ->
            idsSeen += id
            firstRunning.countDown()
            releaseFirst.await()
            archive.save(id, "first")
        }
        firstRunning.await()
        val second = save(entry) { id -> idsSeen += id; archive.save(id, "second") }
        val third = save(entry) { id -> idsSeen += id; archive.save(id, "third") }
        releaseFirst.countDown()
        assertEquals(1L, first.await())
        assertEquals(1L, second.await())
        assertEquals(1L, third.await())
        assertEquals(listOf<Long?>(null, 1L, 1L), idsSeen.toList())
        assertEquals(1, archive.inserts)
        assertEquals("third", archive.rows[1L])
        assertEquals(1L, entry.id)
    }

    @Test fun aSaveFinishesAfterTheScreenThatAskedForItCloses() = runBlocking {
        val release = CountDownLatch(1)
        val earlierRunning = CountDownLatch(1)
        val earlier = save(WriterDraftSession.Entry()) { id ->
            earlierRunning.countDown()
            release.await()
            archive.save(id, "earlier draft")
        }
        // The earlier save runs off the asking thread.
        earlierRunning.await()
        val entry = WriterDraftSession.Entry()
        val last = save(entry) { id -> archive.save(id, "final text") }
        val screen = CoroutineScope(Job())
        screen.launch { last.await() }
        screen.cancel()
        release.countDown()
        assertEquals(1L, earlier.await())
        assertEquals(2L, last.await())
        assertEquals("final text", archive.rows[2L])
        assertEquals(2L, entry.id)
    }

    @Test fun eachDraftGetsItsOwnEntryAndASkippedSaveRecordsNothing() = runBlocking {
        val a = WriterDraftSession.Entry()
        val b = WriterDraftSession.Entry()
        val asking = Thread.currentThread()
        var saving: Thread? = null
        assertNull(save(a) { saving = Thread.currentThread(); null }.await())
        assertNotSame(asking, saving)
        assertNull(a.id)
        save(a) { id -> archive.save(id, "draft A") }
        assertEquals(2L, save(b) { id -> archive.save(id, "draft B") }.await())
        assertEquals(1L, a.id)
        assertEquals(2, archive.inserts)
    }

    /** As with full storage: it is told, whoever waits gets an answer, and the keyboard's process goes on. */
    @Test fun aSaveTheStorageRefusesIsToldAndEndsNothingElse() = runBlocking {
        val entry = WriterDraftSession.Entry()
        val refused = save(entry) { throw IOException("write failed") }
        assertNull(withTimeout(3_000L) { refused.await() })
        assertNull(entry.id)
        assertEquals(7L, save(entry) { 7L }.await())
        assertEquals(listOf("IOException"), told.toList())
    }
}
