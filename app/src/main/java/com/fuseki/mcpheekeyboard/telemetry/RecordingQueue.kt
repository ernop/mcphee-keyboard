package com.fuseki.mcpheekeyboard.telemetry

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteFullException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/** Recording has a problem since [sinceMs]: [lost] writes failed so far, and [reason] is the latest cause. */
data class RecordingProblem(val reason: String, val sinceMs: Long, val lost: Int) {

    /** For the keyboard's strip. A damaged database has been set aside by the time this is shown. */
    val notice: String
        get() = if (reason == DAMAGED) {
            "The typing record was damaged; a new one is in use"
        } else {
            "Typing is not recorded: $reason"
        }

    companion object {
        const val DAMAGED = "the database is damaged"

        fun reasonFor(failure: Throwable): String = when (failure) {
            is SQLiteFullException -> "storage is full"
            is SQLiteDatabaseCorruptException -> DAMAGED
            else -> failure.javaClass.simpleName
        }
    }
}

/**
 * Runs the recording's writes one after another on [executor], keeps each in the session it belongs
 * to, and knows when they fail. A failed write never reaches the caller: typing goes on.
 *
 * A session's row is written by the first of its writes that succeeds, so a session that could not
 * start is recorded from the moment writing works again. [R] holds what the session's later rows
 * refer to, all of it in one database file. A session whose content is withheld is its row alone.
 */
internal class RecordingQueue<R : Any>(
    private val executor: Executor,
    /** Changes when a damaged database file was replaced by a new one. */
    private val databaseGeneration: () -> Int,
    private val nowMs: () -> Long,
    private val log: (String, Throwable?) -> Unit,
    /** Writes into the recording itself that a part of it is missing. */
    private val recordGap: (RecordingProblem) -> Unit,
) {
    private inner class Session(val token: Long, val withheld: Boolean, val insert: () -> R) {
        private var rows: R? = null
        private var generation = 0

        fun rows(): R = rows?.takeIf { generation == databaseGeneration() } ?: insert().also {
            rows = it
            // Read after the insert: a file found damaged while it is opened is replaced before the row is written.
            generation = databaseGeneration()
        }
    }

    private val tokens = AtomicLong()

    // Owned by [executor].
    private var session: Session? = null

    /** The database file in use when damage was last reported. */
    private var reportedGeneration = databaseGeneration()

    private val currentProblem = MutableStateFlow<RecordingProblem?>(null)
    private val startedProblems = MutableSharedFlow<RecordingProblem>(extraBufferCapacity = 16)

    /** Null while recording works. */
    val problem: StateFlow<RecordingProblem?> = currentProblem.asStateFlow()

    /** Each time recording stops working, or goes on failing for another reason. */
    val problems: SharedFlow<RecordingProblem> = startedProblems.asSharedFlow()

    /** Starts the session whose row [insert] writes; [supersede] ends one that is still open. */
    fun open(withheld: Boolean, supersede: (R) -> Unit, insert: () -> R): Long {
        val token = tokens.incrementAndGet()
        executor.execute {
            session?.let { previous -> attempt("session_superseded") { supersede(previous.rows()) } }
            val next = Session(token, withheld, insert)
            session = next
            attempt("session_start") { next.rows() }
        }
        return token
    }

    /** Runs [write] unless session [token] is over or its content withheld; 0 is no session. */
    fun inSession(token: Long, what: String, write: (R) -> Unit) {
        if (token == 0L) return
        executor.execute {
            val open = session?.takeIf { it.token == token }
            when {
                open == null -> log("TELEMETRY_DROPPED_SESSION_MISMATCH what=$what", null)
                open.withheld -> log("TELEMETRY_DROPPED_CONTENT_WITHHELD what=$what", null)
                else -> attempt(what) { write(open.rows()) }
            }
        }
    }

    /** Runs [end], after which the session takes no more writes. */
    fun close(token: Long, end: (R) -> Unit) {
        executor.execute {
            val open = session?.takeIf { it.token == token }
            if (open == null) {
                log("TELEMETRY_DROPPED_SESSION_MISMATCH what=session_end", null)
            } else {
                attempt("session_end") { end(open.rows()) }
                session = null
            }
        }
    }

    /** Runs a write that belongs to no session. */
    fun write(what: String, write: () -> Unit) {
        executor.execute { attempt(what, write) }
    }

    private fun attempt(what: String, write: () -> Unit) {
        val failure = runCatching(write).exceptionOrNull()
        if (failure != null) log("TELEMETRY_WRITE_FAILED what=$what err=${failure.javaClass.simpleName}", failure)
        // No write fails when the damage is found by a read or while the file is opened.
        val replaced = databaseGeneration() != reportedGeneration
        val reason = if (failure != null) RecordingProblem.reasonFor(failure) else RecordingProblem.DAMAGED.takeIf { replaced }
        if (reason != null) report(reason, lost = if (failure != null) 1 else 0)
        val problem = currentProblem.value
        if (failure == null && problem != null && runCatching { recordGap(problem) }.isSuccess) currentProblem.value = null
    }

    private fun report(reason: String, lost: Int) {
        if (reason == RecordingProblem.DAMAGED) reportedGeneration = databaseGeneration()
        val before = currentProblem.value
        val now = RecordingProblem(reason, sinceMs = before?.sinceMs ?: nowMs(), lost = (before?.lost ?: 0) + lost)
        currentProblem.value = now
        if (now.reason != before?.reason) startedProblems.tryEmit(now)
    }
}
