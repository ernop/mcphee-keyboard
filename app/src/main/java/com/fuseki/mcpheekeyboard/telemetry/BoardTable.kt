package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.FreeBoard

/**
 * `boards`, new in schema v12: the file of every board without rows that was typed on, once for each geometry (`geometry_id` in
 * `key_events`). With it a later reader can draw the board and rebuild what was typed, although the file on the phone may have
 * been changed or removed since. The row is written when a session begins on the board.
 * - `first_used_at_ms`: when the first session on it began
 * - `file`: the board as [BoardFile.write] writes it. A file that differs only in `id`, `name` or `code` has the same geometry
 *   and adds no row; the id that a session was recorded under is its `qwerty_design`
 */
internal object BoardTable {
    const val NAME = "boards"

    val CREATE = """
        CREATE TABLE IF NOT EXISTS $NAME (
            geometry_id TEXT PRIMARY KEY,
            first_used_at_ms INTEGER NOT NULL,
            file TEXT NOT NULL
        )
    """.trimIndent()

    const val KEEP = "INSERT OR IGNORE INTO $NAME (geometry_id, first_used_at_ms, file) VALUES (?, ?, ?)"

    /** What [version] of the database adds. */
    fun step(version: Int): TelemetrySchema.Step = TelemetrySchema.Step(version = version, statements = listOf(CREATE))

    /** The values for [KEEP]. */
    fun row(board: FreeBoard, usedAtMs: Long): Array<Any> = arrayOf(board.geometryId, usedAtMs, BoardFile.write(board))
}
