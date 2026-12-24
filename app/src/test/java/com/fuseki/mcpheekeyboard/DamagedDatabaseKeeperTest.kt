package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A damaged recording is renamed with its log; nothing is deleted. */
class DamagedDatabaseKeeperTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun database(vararg parts: Pair<String, String>): File {
        for ((suffix, content) in parts) folder.root.resolve("telemetry.db$suffix").writeText(content)
        return folder.root.resolve("telemetry.db")
    }

    private fun files() = folder.root.listFiles()!!.associate { it.name to it.readText() }.toSortedMap()

    @Test
    fun theFileAndItsLogAreKeptUnderOneNameAndTheOldNameIsFree() {
        val file = database("" to "rows", "-wal" to "newest rows", "-shm" to "index")
        val keeper = DamagedDatabaseKeeper { 1234L }
        keeper.setAside(file)
        assertEquals(
            mapOf(
                "telemetry.damaged-1234.db" to "rows",
                "telemetry.damaged-1234.db-shm" to "index",
                "telemetry.damaged-1234.db-wal" to "newest rows",
            ),
            files(),
        )
        assertFalse(file.exists())
        assertEquals(1, keeper.generation)
        assertEquals(listOf("telemetry.damaged-1234.db"), DamagedDatabaseKeeper.kept(file).map { it.name })
    }

    @Test
    fun aSecondDamagedFileNeverReplacesTheFirst() {
        var now = 1_000L
        val keeper = DamagedDatabaseKeeper { now }
        keeper.setAside(database("" to "first"))
        now = 2_000L
        keeper.setAside(database("" to "second", "-wal" to "log"))
        val file = database("" to "in use")
        assertEquals(2, keeper.generation)
        assertEquals(listOf("first", "second"), DamagedDatabaseKeeper.kept(file).map { it.readText() })
        assertEquals("in use", file.readText())
    }

    @Test
    fun aHealthyDatabaseHasNothingKept() {
        assertEquals(emptyList<File>(), DamagedDatabaseKeeper.kept(database("" to "rows", "-wal" to "log")))
    }

    @Test
    fun aFileThatCannotBeSetAsideIsAFailureAndStays() {
        val file = database("" to "rows")
        folder.root.resolve("telemetry.damaged-5.db").mkdir()
        folder.root.resolve("telemetry.damaged-5.db").resolve("occupied").writeText("x")
        val keeper = DamagedDatabaseKeeper { 5L }
        assertTrue(runCatching { keeper.setAside(file) }.isFailure)
        assertEquals("rows", file.readText())
        assertEquals(0, keeper.generation)
    }
}
