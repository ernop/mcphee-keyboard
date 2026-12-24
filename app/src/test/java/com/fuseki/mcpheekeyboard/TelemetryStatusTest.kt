package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.RecordingProblem
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStats
import com.fuseki.mcpheekeyboard.telemetry.telemetryStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A recording that stopped says so in Settings and on the keyboard. */
class TelemetryStatusTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val stats = TelemetryStats(sessionCount = 2, keyEventCount = 30, correctionCount = 4)
    private val problem = RecordingProblem("storage is full", sinceMs = 5L, lost = 37)

    private fun status(
        enabled: Boolean = true,
        stats: TelemetryStats? = this.stats,
        problem: RecordingProblem? = null,
        damaged: List<File> = emptyList(),
    ) = telemetryStatusText(enabled, stats, problem, damaged) { "time $it" }

    private val counts = "Telemetry: 2 sess \u00b7 30 keys \u00b7 4 corr \u00b7 0 imp \u00b7 0 rev"

    @Test
    fun aWorkingRecordingShowsItsCountsOnly() {
        assertEquals(counts, status())
    }

    @Test
    fun aFailingRecordingShowsSinceWhenWhyAndHowMuchIsLost() {
        assertEquals("$counts\nNot recorded since time 5: storage is full \u00b7 37 entries lost", status(problem = problem))
        assertEquals(
            "Telemetry: failed to read local stats\nNot recorded since time 5: storage is full \u00b7 37 entries lost",
            status(stats = null, problem = problem),
        )
    }

    @Test
    fun aPausedRecordingIsNoFailure() {
        assertEquals("Telemetry: paused", status(enabled = false, problem = problem))
    }

    @Test
    fun aDamagedDatabaseStaysVisibleAfterRecordingWentOn() {
        val kept = folder.newFile("telemetry.damaged-7.db").apply { writeBytes(ByteArray(3 * 1024)) }
        assertEquals("$counts\nDamaged database kept: telemetry.damaged-7.db (3 KB)", status(damaged = listOf(kept)))
    }

    @Test
    fun theStripStatesWhatHappened() {
        assertEquals("Typing is not recorded: storage is full", problem.notice)
        val damaged = RecordingProblem(
            RecordingProblem.reasonFor(android.database.sqlite.SQLiteDatabaseCorruptException()), sinceMs = 5L, lost = 1,
        )
        assertEquals("The typing record was damaged; a new one is in use", damaged.notice)
    }

    @Test
    fun theKeyboardShowsAProblemWhenItStartsAndWheneverItOpens() {
        assertTrue("problems.collect { showRecordingProblem(it) }" in ServiceSource.function("startUnlockedServices"))
        assertTrue("problem?.value?.let(::showRecordingProblem)" in ServiceSource.function("onStartInputView"))
    }
}
