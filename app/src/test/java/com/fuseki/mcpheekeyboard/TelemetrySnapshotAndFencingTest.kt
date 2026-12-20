package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.SnapshotExportResult
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository.UiEventSessionResolution
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStats
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySnapshotAndFencingTest {

    @Test
    fun everySnapshotFileExceptTheCurrentRequestIsALeftover() {
        val current = TelemetryStore.snapshotFileNameForRequest("abcdef0123456789")
        val leftovers = TelemetryStore.leftoverSnapshotFileNames(
            existingNames = listOf(
                "telemetry_snapshot_old11111111.db",
                current,
                "$current.tmp",
                "telemetry_snapshot_old22222222.db.tmp",
            ),
            currentFileName = current,
        )
        assertEquals(
            listOf("$current.tmp", "telemetry_snapshot_old11111111.db", "telemetry_snapshot_old22222222.db.tmp"),
            leftovers,
        )
        assertTrue(TelemetryStore.leftoverSnapshotFileNames(listOf(current), current).isEmpty())
        assertTrue(TelemetryStore.leftoverSnapshotFileNames(emptyList(), current).isEmpty())
    }

    @Test
    fun okStatusLineCarriesEveryFieldThePullScriptVerifies() {
        val line = TelemetryStore.formatSnapshotOkLine(
            SnapshotExportResult(
                filePath = "/data/x.db",
                relativePath = "telemetry_snapshots/telemetry_snapshot_abcdef0123456789.db",
                requestId = "abcdef0123456789",
                sizeBytes = 4096L,
                sha256Hex = "a".repeat(64),
                userVersion = TelemetryStore.DB_VERSION,
                stats = TelemetryStats(sessionCount = 3L, keyEventCount = 40L),
                leftoverFilesRemoved = 2,
            ),
        )
        assertEquals(
            "SNAPSHOT_OK request_id=abcdef0123456789 " +
                "file=telemetry_snapshots/telemetry_snapshot_abcdef0123456789.db " +
                "v=${TelemetryStore.DB_VERSION} sessions=3 keys=40 bytes=4096 sha256=${"a".repeat(64)} leftovers_removed=2",
            line,
        )
        // The pull script finds the line inside `Result: Bundle[{result=...}]` by excluding braces.
        assertTrue(line.none { it == '{' || it == '}' })
    }

    @Test
    fun sessionlessUiEventsStoreMetadataOnly() {
        val sessionless = TelemetryRepository.fenceUiEventFields(
            resolution = UiEventSessionResolution.Sessionless,
            messageId = "msg_1",
            proseSummary = "teh->the",
            settingSummary = null,
            activeWord = "teh",
        )
        assertNull(sessionless.sessionId)
        assertNull(sessionless.messageId)
        assertNull("field words need an open session", sessionless.summary)
        assertNull(sessionless.activeWord)

        val sessionlessSetting = TelemetryRepository.fenceUiEventFields(
            resolution = UiEventSessionResolution.Sessionless,
            messageId = "msg_1",
            proseSummary = null,
            settingSummary = "c10",
            activeWord = null,
        )
        assertEquals("c10", sessionlessSetting.summary)

        val active = TelemetryRepository.fenceUiEventFields(
            resolution = UiEventSessionResolution.Active(sessionId = 9L),
            messageId = "msg_1",
            proseSummary = "teh->the",
            settingSummary = null,
            activeWord = "teh",
        )
        assertEquals(9L, active.sessionId)
        assertEquals("msg_1", active.messageId)
        assertEquals("teh->the", active.summary)
        assertEquals("teh", active.activeWord)
    }
}
