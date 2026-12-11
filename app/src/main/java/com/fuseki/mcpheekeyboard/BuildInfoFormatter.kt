package com.fuseki.mcpheekeyboard

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Formats version, git build number, build/install timestamps, and elapsed durations for SettingsActivity. */
object BuildInfoFormatter {

    private val timestampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.US)

    fun formatRelativeAge(elapsedMs: Long): String =
        if (elapsedMs < 0L) {
            "in the future (${formatDuration(-elapsedMs)})"
        } else {
            "${formatDuration(elapsedMs)} ago"
        }

    fun formatTimestamp(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).format(timestampFormatter)

    fun formatBanner(
        versionName: String,
        buildNumber: Int,
        gitRef: String,
        buildTimeEpochMs: Long,
        installTimeEpochMs: Long?,
        nowEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        append("v").append(versionName)
            .append(" · build #").append(buildNumber)
            .append(" (").append(gitRef).append(")")
        append("\nBuilt: ")
            .append(formatTimestamp(buildTimeEpochMs, zoneId))
            .append(" (").append(formatRelativeAge(nowEpochMs - buildTimeEpochMs)).append(")")
        if (installTimeEpochMs != null && installTimeEpochMs > 0L) {
            append("\nInstalled: ")
                .append(formatTimestamp(installTimeEpochMs, zoneId))
                .append(" (").append(formatRelativeAge(nowEpochMs - installTimeEpochMs)).append(")")
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000L
        return when {
            totalSec < 60L -> "${totalSec}s"
            totalSec < 3600L -> "${totalSec / 60L}m ${totalSec % 60L}s"
            totalSec < 86_400L -> "${totalSec / 3600L}h ${(totalSec % 3600L) / 60L}m"
            else -> "${totalSec / 86_400L}d ${(totalSec % 86_400L) / 3600L}h"
        }
    }
}
