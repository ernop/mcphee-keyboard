package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.telemetry.DevicePostureTracker
import com.fuseki.mcpheekeyboard.telemetry.TapSurvivalTracker
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TelemetrySchemaV3Test {

    @Test
    fun telemetrySchemaVersionIsV7AndVacuumVersionCheckWorks() {
        assertEquals(7, TelemetryStore.DB_VERSION)
        assertTrue(TelemetryStore.supportsVacuumInto("3.42.0"))
        assertTrue(TelemetryStore.supportsVacuumInto("3.27.0"))
        assertTrue(TelemetryStore.supportsVacuumInto("4.0.1"))
        assertFalse(TelemetryStore.supportsVacuumInto("3.26.9"))
        assertFalse(TelemetryStore.supportsVacuumInto("3.22.0"))
    }

    @Test
    fun keyTapMetricsPreservesFullV4PhysicalContactAndBoxMetadata() {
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
            eventMonoMs = 1072L,
            gestureId = "g_abc_1",
            pointerId = 2,
            repeatIndex = 0,
            rolloverRelease = true,
            touchAngleRad = -0.35f,
            touchMajorPx = 54.0f,
            touchMinorPx = 41.5f,
            touchPressure = 0.72f,
            adaptedActive = true,
            layerBefore = "QWERTY",
            geometryId = KeyboardLayout.geometryId(PrefsStore.QwertyDesign.C3_COMB_3),
        )
        assertEquals(72L, m.durationMs)
        assertEquals(0, m.keyRow)
        assertEquals(0, m.keyCol)
        assertEquals("qw", m.mergedChars)
        assertEquals(1080, m.kbWidthPx)
        assertEquals(740, m.kbHeightPx)
        assertEquals("g_abc_1", m.gestureId)
        assertEquals(2, m.pointerId)
        assertTrue(m.rolloverRelease)
        assertTrue(m.adaptedActive)
        assertEquals("QWERTY", m.layerBefore)
        assertEquals(KeyboardLayout.geometryId(PrefsStore.QwertyDesign.C3_COMB_3), m.geometryId)
        assertEquals(-0.35f, m.touchAngleRad!!, 1e-4f)
        assertEquals(54.0f, m.touchMajorPx!!, 1e-4f)

        // Default constructor params stay null/false for backward-compatible callers.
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
        // A press off the letter layout has no layout revision.
        assertNull(minimal.geometryId)
        assertNull(minimal.mergedChars)
        assertNull(minimal.kbWidthPx)
        assertNull(minimal.touchAngleRad)
        assertFalse(minimal.rolloverRelease)
        assertEquals(0, minimal.repeatIndex)
    }

    @Test
    fun tapSurvivalTrackerNeverResurrectsBackspacedTapsAndKeepsAccuratePrefixCompletions() {
        val tracker = TapSurvivalTracker()
        val tH = tracker.recordCharTap('h', "h")
        val tE = tracker.recordCharTap('e', "e")
        val tL = tracker.recordCharTap('l', "l")
        val tX = tracker.recordCharTap('x', "x")

        // Single backspace deletes ONLY 'x'; earlier taps stay alive.
        val deleted = tracker.onSingleBackspace()
        assertEquals(tX, deleted)
        val tL2 = tracker.recordCharTap('l', "l")
        val tO = tracker.recordCharTap('o', "o")

        // Finalizing unchanged keeps ONLY surviving tokens (never includes deleted tX!).
        val kept = tracker.onWordCommittedUnchanged()
        assertEquals(listOf(tH, tE, tL, tL2, tO), kept)
        assertFalse("Deleted tap token must never be resurrected", tX in kept)
        assertEquals(0, tracker.activeTokenCount())

        // Prefix completion (`th` -> `thought`) marks accurate prefix taps as kept (not failed!).
        val pT = tracker.recordCharTap('t', "t")
        val pH = tracker.recordCharTap('h', "h")
        val prefixRes = tracker.onWordFinalized(typedWord = "th", finalWord = "thought", isAutoCorrect = false)
        assertEquals(listOf(pT, pH), prefixRes.keptTokens)
        assertTrue(prefixRes.failedTokens.isEmpty())

        // Typo auto-correct (`teh` -> `the`) conservatively marks replaced taps as failed.
        val a1 = tracker.recordCharTap('t', "t")
        val a2 = tracker.recordCharTap('e', "e")
        val a3 = tracker.recordCharTap('h', "h")
        val autoRes = tracker.onWordFinalized(typedWord = "teh", finalWord = "the", isAutoCorrect = true)
        assertTrue(autoRes.keptTokens.isEmpty())
        assertEquals(listOf(a1, a2, a3), autoRes.failedTokens)
    }

    @Test
    fun devicePostureTrackerComputesAccuratePitchAndRollDegrees() {
        // Flat face-up on table: gravity = (0, 0, +9.81) -> pitch 0, roll 0
        val flat = DevicePostureTracker.computeTiltDegrees(0f, 0f, 9.81f)!!
        assertEquals(0f, flat.first, 0.2f)
        assertEquals(0f, flat.second, 0.2f)

        // Held upright vertical: gravity = (0, +9.81, 0) -> pitch +90, roll 0
        val upright = DevicePostureTracker.computeTiltDegrees(0f, 9.81f, 0f)!!
        assertEquals(90f, upright.first, 0.2f)
        assertEquals(0f, upright.second, 0.2f)

        // Tilted 45 deg forward: gravity = (0, 6.94, 6.94) -> pitch +45
        val tilt45 = DevicePostureTracker.computeTiltDegrees(0f, 6.94f, 6.94f)!!
        assertEquals(45f, tilt45.first, 0.5f)
        assertEquals(0f, tilt45.second, 0.5f)

        // Rolled 45 deg right: gravity = (+6.94, 0, +6.94) -> roll +45
        val rolled = DevicePostureTracker.computeTiltDegrees(6.94f, 0f, 6.94f)!!
        assertTrue("Expected positive roll ~45deg, got ${rolled.second}", abs(rolled.second - 45f) < 0.5f)

        // Degenerate/NaN readings fail closed to null.
        assertNull(DevicePostureTracker.computeTiltDegrees(0f, 0f, 0f))
        assertNull(DevicePostureTracker.computeTiltDegrees(Float.NaN, 0f, 9.8f))
    }

    @Test
    fun touchCalibrationProfilePreservesGeometryKeyIsolation() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C3_COMB_3)
        for (ch in listOf('e', 't', 'a', 'o', 'n')) {
            val idx = ch - 'a'
            repeat(15) { samples.add(Triple(ch, geom.keyX(idx) + 0.08f, geom.keyY(idx))) }
        }
        val profile = TouchCalibration.buildFromSamples(
            samples = samples,
            geometry = geom,
            geometryKey = "c3_comb_3:normal",
        )
        assertTrue(profile.isReady)
        assertEquals("c3_comb_3:normal", profile.geometryKey)
    }

    @Test
    fun swipeDecoderAdaptsTemplatesToNonClassicSwipeLayouts() {
        val decoder = SwipeDecoder.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
        )
        for (design in listOf(PrefsStore.QwertyDesign.R2_MERGED_QWERTY, PrefsStore.QwertyDesign.C3_COMB_3)) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            decoder.updateLayoutGeometry(geom)
            // Synthesize a clean glide along this layout's actual coordinates for "world"
            val word = "world"
            val pts = word.map { ch ->
                val idx = ch - 'a'
                SwipePoint(geom.keyX(idx), geom.keyY(idx))
            }
            val cands = decoder.decode(pts, maxResults = 5).map { it.word.lowercase() }
            assertTrue("Expected 'world' in top-5 on ${design.id}, got $cands", "world" in cands)
        }
    }

    @Test
    fun allDesignsProvideComplete26LetterGeometryForTelemetry() {
        assertEquals(41, PrefsStore.QwertyDesign.entries.size)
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
        val readyProfile = TouchCalibration.Profile(
            totalSamples = 1234,
            calibratedKeys = 24,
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
