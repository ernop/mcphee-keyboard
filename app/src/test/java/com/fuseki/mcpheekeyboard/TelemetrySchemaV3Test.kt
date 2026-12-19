package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySchemaV3Test {

    @Test
    fun telemetrySchemaVersionIsV3() {
        assertEquals(3, TelemetryStore.DB_VERSION)
    }

    @Test
    fun keyTapMetricsPreservesRenderedBoxAndMergedKeyMetadata() {
        val m = KeyboardView.KeyTapMetrics(
            downTsMs = 1000L,
            upTsMs = 1072L,
            durationMs = 72L,
            downX = 112.5f,
            downY = 240.0f,
            upX = 113.0f,
            upY = 239.0f,
            keyRow = 0,
            keyCol = 0,
            keyCenterX = 100.0f,
            keyCenterY = 245.0f,
            keyWidthPx = 120.0f,
            keyHeightPx = 150.0f,
            mergedChars = "qw",
            kbWidthPx = 1080,
            kbHeightPx = 740,
        )
        assertEquals(72L, m.durationMs)
        assertEquals(0, m.keyRow)
        assertEquals(0, m.keyCol)
        assertEquals("qw", m.mergedChars)
        assertEquals(1080, m.kbWidthPx)
        assertEquals(740, m.kbHeightPx)

        // Default constructor params stay null for backward-compatible callers.
        val minimal = KeyboardView.KeyTapMetrics(
            downTsMs = 10L,
            upTsMs = 50L,
            durationMs = 40L,
            downX = 1f,
            downY = 2f,
            upX = 1f,
            upY = 2f,
        )
        assertNull(minimal.keyRow)
        assertNull(minimal.mergedChars)
        assertNull(minimal.kbWidthPx)
    }

    @Test
    fun allNineDesignsProvideComplete26LetterGeometryForTelemetry() {
        for (design in PrefsStore.QwertyDesign.entries) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            for (ch in 'a'..'z') {
                val idx = ch - 'a'
                val x = geom.keyX(idx)
                val y = geom.keyY(idx)
                assertTrue("${design.id} '$ch' x=$x out of bounds", x in 0.0f..12.0f)
                assertTrue("${design.id} '$ch' y=$y out of bounds", y in 0.0f..6.0f)
            }
            val rows = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)
            val spaceKeys = rows.flatten().filter { it.code == com.fuseki.mcpheekeyboard.ui.KeyCode.SPACE }
            assertNotNull(spaceKeys.firstOrNull())
            if (design == PrefsStore.QwertyDesign.R4_KALQ) {
                assertEquals("R4 KALQ should expose dual split Space keys", 2, spaceKeys.size)
            } else {
                assertEquals("${design.id} should expose 1 Space key", 1, spaceKeys.size)
            }
        }
    }

    @Test
    fun calibrationStatusFormattingHandlesPercentSignsInDesignLabels() {
        val readyProfile = com.fuseki.mcpheekeyboard.ui.TouchCalibration.Profile(
            totalSamples = 1234,
            calibratedKeys = 24,
            dx = FloatArray(26),
            dy = FloatArray(26),
            sd = FloatArray(26) { 0.25f },
            sampleCounts = IntArray(26) { 50 },
        )
        for (design in PrefsStore.QwertyDesign.entries) {
            val status = SettingsActivity.formatCalibrationStatus(
                design = design,
                adaptMode = PrefsStore.TouchAdaptMode.VISIBLE,
                profile = readyProfile,
            )
            assertTrue("Missing label for ${design.id}: $status", status.contains(design.label))
            assertTrue("Missing formatted sample count for ${design.id}: $status", status.contains("1,234"))
        }
    }
}
