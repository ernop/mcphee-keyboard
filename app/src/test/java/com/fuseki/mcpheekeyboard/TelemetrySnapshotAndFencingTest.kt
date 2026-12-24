package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.SnapshotExportResult
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository.UiEventSessionResolution
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStats
import com.fuseki.mcpheekeyboard.telemetry.TelemetrySchema
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySnapshotAndFencingTest {

    @Test
    fun streamHeaderCarriesEveryFieldThePullScriptVerifies() {
        val line = TelemetryStore.formatSnapshotOkLine(
            SnapshotExportResult(
                requestId = "abcdef0123456789",
                sizeBytes = 4096L,
                sha256Hex = "a".repeat(64),
                userVersion = TelemetrySchema.VERSION,
                stats = TelemetryStats(sessionCount = 3L, keyEventCount = 40L),
                staleFilesRemoved = 1,
            ),
        )
        // Same field order as OK_HEADER in scripts/test_snapshot_stream.py.
        assertEquals(
            "SNAPSHOT_OK request_id=abcdef0123456789 " +
                "v=${TelemetrySchema.VERSION} sessions=3 keys=40 bytes=4096 sha256=${"a".repeat(64)} stale_removed=1",
            line,
        )
        // The header is one ASCII line ahead of the binary snapshot bytes.
        assertTrue(line.none { it == '\n' || it.code > 0x7f })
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
