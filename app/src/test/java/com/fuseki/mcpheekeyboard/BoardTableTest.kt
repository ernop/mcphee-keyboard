package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.BoardReading
import com.fuseki.mcpheekeyboard.telemetry.BoardTable
import com.fuseki.mcpheekeyboard.telemetry.TelemetrySchema
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The database itself does not run here: `scripts/test_telemetry_schema.py` puts rows into the table. */
class BoardTableTest {
    @Test
    fun aNewInstallationAndAnUpgradeGetTheTable() {
        assertTrue(BoardTable.CREATE in TelemetrySchema.create)
        assertEquals(listOf(12), TelemetrySchema.steps.filter { BoardTable.CREATE in it.statements }.map { it.version })
    }

    /** What a reader has: the geometry id of a press leads to a file that gives the board of that geometry id again. */
    @Test
    fun theFileOfARowIsTheBoardThatThePressesWereMadeOn() {
        for (board in TestBoards.all) {
            val (geometryId, usedAt, file) = BoardTable.row(board, usedAtMs = 5L)
            assertEquals(5L, usedAt)
            assertEquals(KeyboardLayout.geometryId(PrefsStore.QwertyDesign.of(board)), geometryId)
            val read = (BoardFile.read(file as String) as BoardReading.Good).board
            assertEquals(board, read)
            assertEquals(geometryId, read.geometryId)
        }
    }

    /** The service hands over the id of the layout alone; the row has to be written before the first press on the board. */
    @Test
    fun everySessionOnABoardKeepsItsFileFirst() {
        val begin = ServiceSource.main.resolve("telemetry/TelemetryRepository.kt").readText().substringAfter("fun beginSession(").substringBefore("SessionRows(sessionId)")
        val order = listOf("findByIdOrNull(qwertyDesign)?.board", "queue.open(", "if (board != null && contentWithheld == null) store.keepBoard(board, startedAtMs)", "store.startSession(")
        assertEquals(order, order.sortedBy { begin.indexOf(it) })
        for (step in order) assertTrue(step, step in begin)
    }
}
