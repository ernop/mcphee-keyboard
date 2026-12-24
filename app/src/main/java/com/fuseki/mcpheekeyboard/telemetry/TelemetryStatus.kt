package com.fuseki.mcpheekeyboard.telemetry

import java.io.File

/**
 * Settings' lines about the recording: whether it works, what it holds ([stats] is null when that
 * could not be read), and which damaged databases were set aside.
 */
fun telemetryStatusText(
    enabled: Boolean,
    stats: TelemetryStats?,
    problem: RecordingProblem?,
    damagedDatabases: List<File>,
    formatTime: (Long) -> String,
): String {
    val held = when {
        !enabled -> "Telemetry: paused"
        stats == null -> "Telemetry: failed to read local stats"
        else -> "Telemetry: ${stats.sessionCount} sess \u00b7 ${stats.keyEventCount} keys \u00b7 " +
            "${stats.correctionCount} corr \u00b7 ${stats.feedbackImpressionCount} imp \u00b7 ${stats.messageRevisionCount} rev"
    }
    val failing = problem?.takeIf { enabled }
        ?.let { "Not recorded since ${formatTime(it.sinceMs)}: ${it.reason} \u00b7 ${it.lost} entries lost" }
    val damaged = damagedDatabases.map { "Damaged database kept: ${it.name} (${it.length() / 1024} KB)" }
    return (listOfNotNull(held, failing) + damaged).joinToString("\n")
}
