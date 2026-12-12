package com.fuseki.mcpheekeyboard.telemetry

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlin.math.abs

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

    /**
     * Computes per-key touch bias and scatter from recent tap telemetry (`key_events`),
     * filtering Spacebar-band drag outliers and gross wrong-key slips.
     */
    @Synchronized
    fun computeTouchCalibration(maxRecentTaps: Int = 12_000): TouchCalibration.Profile {
        val db = readableDatabase
        val count = IntArray(26)
        val sumDx = DoubleArray(26)
        val sumDy = DoubleArray(26)
        val sumDxSq = DoubleArray(26)
        val sumDySq = DoubleArray(26)

        db.rawQuery(
            """
            SELECT lower(key_label), canonical_x, canonical_y
            FROM $TABLE_KEY_EVENTS
            WHERE event_type = 'tap'
              AND length(key_label) = 1
              AND canonical_x IS NOT NULL
              AND canonical_y IS NOT NULL
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxRecentTaps.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val label = cursor.getString(0) ?: continue
                if (label.length != 1) continue
                val ch = label[0]
                if (ch !in 'a'..'z') continue
                val cx = cursor.getFloat(1)
                val cy = cursor.getFloat(2)
                if (cy > TouchCalibration.SPACEBAR_OUTLIER_Y) continue
                val idx = ch - 'a'
                val dx = cx - SwipeGeometry.keyX(idx)
                val dy = cy - SwipeGeometry.keyY(idx)
                if (abs(dx) > TouchCalibration.MAX_CLEAN_ABS_DX || abs(dy) > TouchCalibration.MAX_CLEAN_ABS_DY) continue
                count[idx]++
                sumDx[idx] += dx.toDouble()
                sumDy[idx] += dy.toDouble()
                sumDxSq[idx] += dx.toDouble() * dx.toDouble()
                sumDySq[idx] += dy.toDouble() * dy.toDouble()
            }
        }

        val aggregates = ArrayList<TouchCalibration.RawKeyAggregate>(26)
        for (i in 0 until 26) {
            if (count[i] > 0) {
                aggregates.add(
                    TouchCalibration.RawKeyAggregate(
                        ch = ('a'.code + i).toChar(),
                        count = count[i],
                        sumDx = sumDx[i],
                        sumDy = sumDy[i],
                        sumDxSq = sumDxSq[i],
                        sumDySq = sumDySq[i],
                    ),
                )
            }
        }
        return TouchCalibration.buildProfile(aggregates)
    }

    /**
     * Trains a local-only [PersonalTypingModel] (personal unigrams, bigrams, 26x26 character
     * confusion matrix, and verified non-reverted typo pairs) from recent typing history.
     */
    @Synchronized
    fun computePersonalTypingModel(
        isVerifiedWord: (String) -> Boolean,
        maxSessions: Int = 2_000,
        maxCorrections: Int = 5_000,
    ): PersonalTypingModel {
        val db = readableDatabase
        val builder = PersonalTypingModel.Builder(isVerifiedWord)

        db.rawQuery(
            """
            SELECT app_package, final_text
            FROM $TABLE_SESSIONS
            WHERE final_text IS NOT NULL AND length(final_text) > 0
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxSessions.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val pkg = cursor.getString(0)
                val raw = cursor.getString(1)
                val effective = TextEditPlanner.effectiveFieldText(raw, pkg)
                if (effective.isNotEmpty()) {
                    builder.addSessionText(effective)
                }
            }
        }

        db.rawQuery(
            """
            SELECT kind, before_word, after_word
            FROM $TABLE_CORRECTION_EVENTS
            WHERE before_word IS NOT NULL AND after_word IS NOT NULL
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxCorrections.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                builder.addCorrection(
                    PersonalTypingModel.CorrectionSample(
                        kind = cursor.getString(0) ?: continue,
                        beforeWord = cursor.getString(1),
                        afterWord = cursor.getString(2),
                    ),
                )
            }
        }

        return builder.build()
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
