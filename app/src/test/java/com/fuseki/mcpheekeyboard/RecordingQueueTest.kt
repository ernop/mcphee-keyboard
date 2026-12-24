package com.fuseki.mcpheekeyboard

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteFullException
import com.fuseki.mcpheekeyboard.telemetry.RecordingProblem
import com.fuseki.mcpheekeyboard.telemetry.RecordingQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Writes that fail are counted and shown, never thrown at typing, and end with a mark in the recording. */
class RecordingQueueTest {

    /** One database file: rows are "session <id>" and "<id>: <what>". */
    private class Database {
        val rows = ArrayList<String>()
    }

    private var database = Database()
    private var generation = 0
    private var failure: Throwable? = null
    private var now = 1_000L
    private var sessions = 0
    private val gaps = ArrayList<RecordingProblem>()
    private val log = ArrayList<String>()

    /** The next write finds the file damaged while opening it: Android replaces it and throws nothing. */
    private var damagedOnOpen = false

    private fun put(row: String) {
        failure?.let { throw it }
        if (damagedOnOpen) replaceDatabase()
        damagedOnOpen = false
        database.rows += row
    }

    private fun replaceDatabase() {
        database = Database()
        generation++
    }

    private fun announcedDuring(block: () -> Unit): List<String> {
        val announced = ArrayList<String>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch { queue.problems.collect { announced += it.reason } }
        block()
        collector.cancel()
        return announced
    }

    private val queue = RecordingQueue<Int>(
        executor = { it.run() },
        databaseGeneration = { generation },
        nowMs = { now },
        log = { message, _ -> log += message },
        recordGap = { gap ->
            put("gap ${gap.lost}")
            gaps += gap
        },
    )

    private fun open(withheld: Boolean = false): Long = queue.open(withheld, supersede = { put("$it: superseded") }) {
        put("session ${sessions + 1}")
        ++sessions
    }

    private fun key(token: Long, label: String) = queue.inSession(token, "key") { put("$it: $label") }

    private fun close(token: Long) = queue.close(token) { put("$it: end") }

    @Test
    fun workingWritesAreRecordedInOrderAndNothingIsReported() {
        val first = open()
        key(first, "a")
        close(first)
        val second = open()
        key(second, "b")
        queue.write("ui") { put("setting") }
        close(second)
        assertEquals(listOf("session 1", "1: a", "1: end", "session 2", "2: b", "setting", "2: end"), database.rows)
        assertNull(queue.problem.value)
        assertEquals(emptyList<RecordingProblem>(), gaps)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aFullDiskIsReportedWithWhatWasLostAndLeavesAMarkOnceWritingWorksAgain() {
        val token = open()
        key(token, "a")
        failure = SQLiteFullException()
        key(token, "b")
        now = 5_000L
        key(token, "c")
        assertEquals(RecordingProblem("storage is full", sinceMs = 1_000L, lost = 2), queue.problem.value)
        failure = null
        key(token, "d")
        assertNull(queue.problem.value)
        assertEquals(listOf(RecordingProblem("storage is full", sinceMs = 1_000L, lost = 2)), gaps)
        close(token)
        assertEquals(listOf("session 1", "1: a", "1: d", "gap 2", "1: end"), database.rows)
    }

    @Test
    fun aSessionThatCouldNotStartIsRecordedFromTheMomentWritingWorks() {
        failure = IllegalStateException("Can't downgrade database")
        val token = open()
        key(token, "lost")
        assertEquals("IllegalStateException", queue.problem.value?.reason)
        assertEquals(2, queue.problem.value?.lost)
        failure = null
        key(token, "kept")
        close(token)
        assertEquals(listOf("session 1", "1: kept", "gap 2", "1: end"), database.rows)
    }

    @Test
    fun theProblemStaysWhileItsMarkCannotBeWritten() {
        var refusals = 1
        val tight = RecordingQueue<Int>(
            executor = { it.run() }, databaseGeneration = { 0 }, nowMs = { now }, log = { _, _ -> },
            recordGap = { if (refusals-- > 0) throw SQLiteFullException() },
        )
        tight.write("lost") { throw SQLiteFullException() }
        tight.write("fits") {}
        assertEquals(1, tight.problem.value?.lost)
        tight.write("fits") {}
        assertNull(tight.problem.value)
    }

    @Test
    fun aWriteForASessionThatIsOverIsDroppedAndIsNoFailure() {
        val first = open()
        close(first)
        val second = open()
        assertNotEquals(first, second)
        key(first, "late")
        key(0L, "none")
        close(first)
        key(second, "b")
        assertEquals(listOf("session 1", "1: end", "session 2", "2: b"), database.rows)
        assertNull(queue.problem.value)
        assertTrue(log.all { it.startsWith("TELEMETRY_DROPPED_SESSION_MISMATCH") })
        assertEquals("the late write and the second close", 2, log.size)
    }

    @Test
    fun anOpenSessionIsEndedByTheNextOne() {
        open()
        val second = open()
        key(second, "b")
        assertEquals(listOf("session 1", "1: superseded", "session 2", "2: b"), database.rows)
    }

    @Test
    fun aSessionWithWithheldContentIsItsRowAlone() {
        val code = open(withheld = true)
        key(code, "1")
        queue.inSession(code, "draft") { put("$it: 123456") }
        close(code)
        key(open(), "a")
        assertEquals(listOf("session 1", "1: end", "session 2", "2: a"), database.rows)
        assertNull(queue.problem.value)
        assertEquals(listOf("key", "draft").map { "TELEMETRY_DROPPED_CONTENT_WITHHELD what=$it" }, log)
    }

    @Test
    fun rowsAfterADamagedDatabaseBelongToASessionOfTheNewFile() {
        val token = open()
        key(token, "a")
        val damaged = database
        failure = SQLiteDatabaseCorruptException()
        key(token, "b")
        assertEquals("the database is damaged", queue.problem.value?.reason)
        failure = null
        replaceDatabase()
        key(token, "c")
        close(token)
        assertEquals(listOf("session 1", "1: a"), damaged.rows)
        assertEquals(listOf("session 2", "2: c", "gap 1", "2: end"), database.rows)
    }

    @Test
    fun damageFoundWhileTheFileIsOpenedIsAnnouncedAndTheSessionIsWrittenOnce() {
        damagedOnOpen = true
        val announced = announcedDuring {
            val token = open()
            key(token, "a")
            close(token)
        }
        assertEquals(listOf("the database is damaged"), announced)
        assertEquals(listOf("session 1", "gap 0", "1: a", "1: end"), database.rows)
        assertNull(queue.problem.value)
    }

    @Test
    fun damageFoundByAReadIsAnnouncedAndTheSessionGoesOnInTheNewFile() {
        val token = open()
        key(token, "a")
        replaceDatabase()
        val announced = announcedDuring {
            key(token, "b")
            key(token, "c")
        }
        assertEquals(listOf("the database is damaged"), announced)
        assertEquals(listOf("session 2", "2: b", "gap 0", "2: c"), database.rows)
        assertNull(queue.problem.value)
    }

    @Test
    fun everyNewProblemIsAnnouncedOnceEvenWhenItIsOverAtOnce() {
        val announced = announcedDuring {
            val token = open()
            failure = SQLiteFullException()
            repeat(3) { key(token, "x") }
            failure = SQLiteDatabaseCorruptException()
            key(token, "y")
            failure = null
            key(token, "z")
            failure = SQLiteFullException()
            key(token, "x")
        }
        assertEquals(listOf("storage is full", "the database is damaged", "storage is full"), announced)
    }

    @Test
    fun aThrowingWriteNeverReachesTheCallerAndTheNextOneRuns() {
        val executor = Executors.newSingleThreadExecutor()
        val ran = ArrayList<String>()
        val real = RecordingQueue<Int>(executor, { 0 }, { 0L }, { _, _ -> }, {})
        real.write("fails") { throw OutOfMemoryError("test") }
        val done = CountDownLatch(1)
        real.write("runs") {
            ran += "runs"
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        executor.shutdown()
        assertEquals(listOf("runs"), ran)
    }
}
