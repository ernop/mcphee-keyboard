package com.fuseki.mcpheekeyboard.telemetry

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class TelemetryStats(
    val sessionCount: Long = 0L,
    val keyEventCount: Long = 0L,
    val correctionCount: Long = 0L,
)

/**
 * Local-only SQLite store (`mcphee_telemetry.db`) capturing typing sessions, touch/swipe trajectories,
 * offered suggestions, and user correction/undo/ignore outcomes for offline evaluation and tuning.
 */
class TelemetryStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        // Avoid per-keystroke flash fsync stalls while remaining app-crash-safe under WAL.
        db.rawQuery("PRAGMA synchronous = NORMAL", null).use { cursor ->
            while (cursor.moveToNext()) {
                // Drain PRAGMA result row.
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_SESSIONS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                started_at_ms INTEGER NOT NULL,
                ended_at_ms INTEGER,
                app_package TEXT,
                field_id INTEGER NOT NULL DEFAULT 0,
                input_type INTEGER NOT NULL DEFAULT 0,
                profile TEXT NOT NULL,
                version_code INTEGER NOT NULL,
                git_ref TEXT NOT NULL,
                height_preset TEXT NOT NULL,
                final_text TEXT,
                final_issue_count INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_KEY_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                ts_ms INTEGER NOT NULL,
                event_type TEXT NOT NULL,
                key_code INTEGER NOT NULL,
                key_label TEXT,
                canonical_x REAL,
                canonical_y REAL,
                shift_mode TEXT,
                layout TEXT,
                active_word_before TEXT,
                prev_word TEXT,
                suggestions_json TEXT,
                swipe_points_json TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_CORRECTION_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                ts_ms INTEGER NOT NULL,
                kind TEXT NOT NULL,
                before_word TEXT,
                after_word TEXT,
                context_before TEXT,
                context_after TEXT,
                offered_json TEXT,
                chosen_rank INTEGER,
                latency_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_key_events_session_ts ON $TABLE_KEY_EVENTS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX idx_corr_events_session_ts ON $TABLE_CORRECTION_EVENTS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX idx_corr_events_kind ON $TABLE_CORRECTION_EVENTS(kind)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial schema v1.
    }

    @Synchronized
    fun startSession(
        startedAtMs: Long,
        appPackage: String?,
        fieldId: Int,
        inputType: Int,
        profile: String,
        versionCode: Int,
        gitRef: String,
        heightPreset: String,
    ): Long {
        val values = ContentValues().apply {
            put("started_at_ms", startedAtMs)
            put("app_package", appPackage)
            put("field_id", fieldId)
            put("input_type", inputType)
            put("profile", profile)
            put("version_code", versionCode)
            put("git_ref", gitRef)
            put("height_preset", heightPreset)
        }
        return writableDatabase.insertOrThrow(TABLE_SESSIONS, null, values)
    }

    @Synchronized
    fun endSession(
        sessionId: Long,
        endedAtMs: Long,
        finalText: String?,
        finalIssueCount: Int?,
    ) {
        if (sessionId <= 0L) return
        val values = ContentValues().apply {
            put("ended_at_ms", endedAtMs)
            if (finalText != null) put("final_text", finalText)
            if (finalIssueCount != null) put("final_issue_count", finalIssueCount)
        }
        writableDatabase.update(TABLE_SESSIONS, values, "id = ?", arrayOf(sessionId.toString()))
    }

    @Synchronized
    fun insertKeyEvent(
        sessionId: Long,
        tsMs: Long,
        eventType: String,
        keyCode: Int,
        keyLabel: String?,
        canonicalX: Float?,
        canonicalY: Float?,
        shiftMode: String?,
        layout: String?,
        activeWordBefore: String?,
        prevWord: String?,
        suggestionsJson: String?,
        swipePointsJson: String?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("ts_ms", tsMs)
            put("event_type", eventType)
            put("key_code", keyCode)
            put("key_label", keyLabel)
            if (canonicalX != null) put("canonical_x", canonicalX)
            if (canonicalY != null) put("canonical_y", canonicalY)
            put("shift_mode", shiftMode)
            put("layout", layout)
            put("active_word_before", activeWordBefore)
            put("prev_word", prevWord)
            put("suggestions_json", suggestionsJson)
            put("swipe_points_json", swipePointsJson)
        }
        return writableDatabase.insertOrThrow(TABLE_KEY_EVENTS, null, values)
    }

    @Synchronized
    fun insertCorrectionEvent(
        sessionId: Long,
        tsMs: Long,
        kind: String,
        beforeWord: String?,
        afterWord: String?,
        contextBefore: String?,
        contextAfter: String?,
        offeredJson: String?,
        chosenRank: Int?,
        latencyMs: Long?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("ts_ms", tsMs)
            put("kind", kind)
            put("before_word", beforeWord)
            put("after_word", afterWord)
            put("context_before", contextBefore)
            put("context_after", contextAfter)
            put("offered_json", offeredJson)
            if (chosenRank != null) put("chosen_rank", chosenRank)
            if (latencyMs != null) put("latency_ms", latencyMs)
        }
        return writableDatabase.insertOrThrow(TABLE_CORRECTION_EVENTS, null, values)
    }

    @Synchronized
    fun getStats(): TelemetryStats {
        val db = readableDatabase
        return TelemetryStats(
            sessionCount = DatabaseUtils.queryNumEntries(db, TABLE_SESSIONS),
            keyEventCount = DatabaseUtils.queryNumEntries(db, TABLE_KEY_EVENTS),
            correctionCount = DatabaseUtils.queryNumEntries(db, TABLE_CORRECTION_EVENTS),
        )
    }

    @Synchronized
    fun checkpoint() {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
            while (cursor.moveToNext()) {
                // Drain checkpoint cursor so SQLite completes WAL truncation cleanly.
            }
        }
    }

    companion object {
        const val DB_NAME = "mcphee_telemetry.db"
        private const val DB_VERSION = 1
        private const val TABLE_SESSIONS = "typing_sessions"
        private const val TABLE_KEY_EVENTS = "key_events"
        private const val TABLE_CORRECTION_EVENTS = "correction_events"
    }
}
