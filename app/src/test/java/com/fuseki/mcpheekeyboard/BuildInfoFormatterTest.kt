package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class BuildInfoFormatterTest {

    @Test
    fun formatsRelativeAgesAcrossUnitsAndFutureClockSkew() {
        assertEquals("0s ago", BuildInfoFormatter.formatRelativeAge(0L))
        assertEquals("45s ago", BuildInfoFormatter.formatRelativeAge(45_000L))
        assertEquals("1m 0s ago", BuildInfoFormatter.formatRelativeAge(60_000L))
        assertEquals("12m 34s ago", BuildInfoFormatter.formatRelativeAge((12 * 60 + 34) * 1000L))
        assertEquals("3h 5m ago", BuildInfoFormatter.formatRelativeAge((3 * 3600 + 5 * 60 + 19) * 1000L))
        assertEquals("2d 4h ago", BuildInfoFormatter.formatRelativeAge((2 * 86_400 + 4 * 3600 + 59) * 1000L))
        assertEquals("in the future (5s)", BuildInfoFormatter.formatRelativeAge(-5_000L))
    }

    @Test
    fun formatsTwoOrThreeLineBannerInFixedTimezone() {
        val buildMs = 1_765_440_000_000L // 2025-12-11 08:00:00 UTC
        val installMs = buildMs + 125_000L // 2025-12-11 08:02:05 UTC
        val nowMs = installMs + 3_720_000L // 1h 2m after install, 1h 4m after build
        val utcZone = ZoneId.of("UTC")

        val withInstall = BuildInfoFormatter.formatBanner(
            versionName = "0.2.0",
            buildNumber = 14,
            gitRef = "abcdef1",
            buildTimeEpochMs = buildMs,
            installTimeEpochMs = installMs,
            nowEpochMs = nowMs,
            zoneId = utcZone,
        )
        assertEquals(
            "v0.2.0 · build #14 (abcdef1)\n" +
                "Built: 2025-12-11 08:00:00 UTC (1h 4m ago)\n" +
                "Installed: 2025-12-11 08:02:05 UTC (1h 2m ago)",
            withInstall,
        )

        val withoutInstall = BuildInfoFormatter.formatBanner(
            versionName = "0.2.0",
            buildNumber = 14,
            gitRef = "abcdef1",
            buildTimeEpochMs = buildMs,
            installTimeEpochMs = null,
            nowEpochMs = buildMs + 10_000L,
            zoneId = utcZone,
        )
        assertEquals(
            "v0.2.0 · build #14 (abcdef1)\n" +
                "Built: 2025-12-11 08:00:00 UTC (10s ago)",
            withoutInstall,
        )
    }

    @Test
    fun populatesGradleBuildConfigMetadata() {
        assertTrue("Expected positive versionCode", BuildConfig.VERSION_CODE > 0)
        assertTrue("Expected non-blank versionName", BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue("Expected positive BUILD_TIME_EPOCH_MS", BuildConfig.BUILD_TIME_EPOCH_MS > 0L)
        assertTrue("Expected non-blank GIT_REF", BuildConfig.GIT_REF.isNotBlank())
    }
}
