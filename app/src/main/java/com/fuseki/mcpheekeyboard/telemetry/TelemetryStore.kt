package com.fuseki.mcpheekeyboard.telemetry

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlin.math.abs

data class TelemetryStats(
    val sessionCount: Long = 0L,
    val keyEventCount: Long = 0L,
    val correctionCount: Long = 0L,
    val uiEventCount: Long = 0L,
    val draftCommitCount: Long = 0L,
)

/**
 * Aggregated real per-layout typing statistics from local `mcphee_telemetry.db` (schema v3),
 * displayed live inside the Keyboard Chooser as Ernest switches between layouts.
 */
data class LayoutTelemetryStats(
    val designId: String,
    val sessions: Int = 0,
    val taps: Int = 0,
    val backspaces: Int = 0,
    val forwardDeletes: Int = 0,
    val swipes: Int = 0,
    val mergedTaps: Int = 0,
    val autoCorrects: Int = 0,
    val autoCorrectReverts: Int = 0,
    val suggestionsAccepted: Int = 0,
    val avgHoldMs: Int? = null,
    val lastUsedMs: Long = 0L,
) {
    val backspaceRatePct: Double?
        get() = if (taps > 0) (backspaces * 100.0) / taps else null

    val deleteTotalRatePct: Double?
        get() = if (taps > 0) ((backspaces + forwardDeletes) * 100.0) / taps else null

    val autoCorrectSurvivalPct: Double?
        get() = if (autoCorrects > 0) ((autoCorrects - autoCorrectReverts).coerceAtLeast(0) * 100.0) / autoCorrects else null
}

/**
 * Local-only SQLite diagnostic telemetry store (`mcphee_telemetry.db`, schema v3).
 *
 * Stores raw Layer-A interaction telemetry cleanly decoupled from durable user knowledge:
 * - `typing_sessions`: per-focus session metadata, full active keyboard configuration
 *   (`qwerty_design`, `height_preset`, `touch_adapt_mode`, `number_row`, `slide_enabled`,
 *   `auto_correct_enabled`, `auto_cap_enabled`, viewport size, orientation), and border-scrubbed final text
 * - `key_events`: full press/release timestamps, hold durations, touch down/up coordinates,
 *   rendered key box (`key_row`, `key_col`, `key_center_x/y`, `key_width/height_px`, `merged_chars`,
 *   `kb_width/height_px`), active physical geometry (`qwerty_design`, `height_preset`, `touch_adapt_mode`,
 *   `number_row`), per-word sequence, causal `operation_id`, and tap `survived` status
 * - `correction_events`: every auto-correct, suggestion accept, swipe, voice commit,
 *   fix, and revert/undo linked causally via `operation_id` and `target_operation_id`,
 *   stamped directly with active layout/config plus honest `outcome` and `error_code`
 * - `ui_events`: every button click, chip tap, drawer tab switch, and dismiss with
 *   active `qwerty_design`, exact shown state, and effect/non-effect
 * - `draft_commits`: border-scrubbed committed drafts per message send / clear / AI apply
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
                qwerty_design TEXT,
                touch_adapt_mode TEXT,
                number_row INTEGER,
                slide_enabled INTEGER,
                auto_correct_enabled INTEGER,
                auto_cap_enabled INTEGER,
                kb_width_px INTEGER,
                kb_height_px INTEGER,
                orientation TEXT,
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
                swipe_points_json TEXT,
                down_ts_ms INTEGER,
                up_ts_ms INTEGER,
                duration_ms INTEGER,
                down_x REAL,
                down_y REAL,
                up_x REAL,
                up_y REAL,
                qwerty_design TEXT,
                height_preset TEXT,
                touch_adapt_mode TEXT,
                number_row INTEGER,
                key_row INTEGER,
                key_col INTEGER,
                key_center_x REAL,
                key_center_y REAL,
                key_width_px REAL,
                key_height_px REAL,
                merged_chars TEXT,
                kb_width_px INTEGER,
                kb_height_px INTEGER,
                word_seq INTEGER,
                operation_id TEXT,
                survived INTEGER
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
                latency_ms INTEGER,
                operation_id TEXT,
                target_operation_id TEXT,
                modality TEXT DEFAULT 'android_ime',
                outcome TEXT DEFAULT 'applied',
                error_code TEXT,
                qwerty_design TEXT,
                height_preset TEXT,
                touch_adapt_mode TEXT,
                number_row INTEGER
            )
            """.trimIndent(),
        )
        createV2TablesAndIndexes(db)
        createV3Indexes(db)
        db.execSQL("CREATE INDEX idx_key_events_session_ts ON $TABLE_KEY_EVENTS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX idx_corr_events_session_ts ON $TABLE_CORRECTION_EVENTS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX idx_corr_events_kind ON $TABLE_CORRECTION_EVENTS(kind)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            addColumnIfMissing(db, TABLE_SESSIONS, "qwerty_design TEXT")
            addColumnIfMissing(db, TABLE_SESSIONS, "touch_adapt_mode TEXT")

            addColumnIfMissing(db, TABLE_KEY_EVENTS, "down_ts_ms INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "up_ts_ms INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "duration_ms INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "down_x REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "down_y REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "up_x REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "up_y REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "qwerty_design TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "height_preset TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "touch_adapt_mode TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "word_seq INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "operation_id TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "survived INTEGER")

            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "operation_id TEXT")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "target_operation_id TEXT")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "modality TEXT DEFAULT 'android_ime'")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "outcome TEXT DEFAULT 'applied'")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "error_code TEXT")

            createV2TablesAndIndexes(db)
        }
        if (oldVersion < 3) {
            addColumnIfMissing(db, TABLE_SESSIONS, "number_row INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "slide_enabled INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "auto_correct_enabled INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "auto_cap_enabled INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "kb_width_px INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "kb_height_px INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "orientation TEXT")

            addColumnIfMissing(db, TABLE_KEY_EVENTS, "number_row INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_row INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_col INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_center_x REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_center_y REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_width_px REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_height_px REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "merged_chars TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "kb_width_px INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "kb_height_px INTEGER")

            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "qwerty_design TEXT")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "height_preset TEXT")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "touch_adapt_mode TEXT")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "number_row INTEGER")

            addColumnIfMissing(db, TABLE_UI_EVENTS, "qwerty_design TEXT")

            createV3Indexes(db)
        }
    }

    private fun createV3Indexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_corr_events_design ON $TABLE_CORRECTION_EVENTS(qwerty_design, kind)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ui_events_design ON $TABLE_UI_EVENTS(qwerty_design, control_id)")
    }

    private fun createV2TablesAndIndexes(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_UI_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER,
                ts_ms INTEGER NOT NULL,
                control_id TEXT NOT NULL,
                action TEXT NOT NULL,
                drawer_mode TEXT,
                shown_summary TEXT,
                issue_count INTEGER,
                active_word TEXT,
                outcome TEXT NOT NULL,
                error_code TEXT,
                operation_id TEXT,
                target_operation_id TEXT,
                qwerty_design TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DRAFT_COMMITS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                ts_ms INTEGER NOT NULL,
                app_package TEXT,
                trigger TEXT NOT NULL,
                text TEXT NOT NULL,
                word_count INTEGER NOT NULL,
                issue_count INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_corr_events_op_id ON $TABLE_CORRECTION_EVENTS(operation_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_corr_events_target_op ON $TABLE_CORRECTION_EVENTS(target_operation_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ui_events_session_ts ON $TABLE_UI_EVENTS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_draft_commits_session_ts ON $TABLE_DRAFT_COMMITS(session_id, ts_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_key_events_geom ON $TABLE_KEY_EVENTS(qwerty_design, height_preset, id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_key_events_word_seq ON $TABLE_KEY_EVENTS(session_id, word_seq)")
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, columnDef: String) {
        val colName = columnDef.substringBefore(' ').trim()
        val existing = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) existing.add(cursor.getString(nameIdx))
            }
        }
        if (colName !in existing) {
            db.execSQL("ALTER TABLE $table ADD COLUMN $columnDef")
        }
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
        qwertyDesign: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
        slideEnabled: Boolean? = null,
        autoCorrectEnabled: Boolean? = null,
        autoCapEnabled: Boolean? = null,
        kbWidthPx: Int? = null,
        kbHeightPx: Int? = null,
        orientation: String? = null,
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
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
            if (touchAdaptMode != null) put("touch_adapt_mode", touchAdaptMode)
            if (numberRow != null) put("number_row", if (numberRow) 1 else 0)
            if (slideEnabled != null) put("slide_enabled", if (slideEnabled) 1 else 0)
            if (autoCorrectEnabled != null) put("auto_correct_enabled", if (autoCorrectEnabled) 1 else 0)
            if (autoCapEnabled != null) put("auto_cap_enabled", if (autoCapEnabled) 1 else 0)
            if (kbWidthPx != null && kbWidthPx > 0) put("kb_width_px", kbWidthPx)
            if (kbHeightPx != null && kbHeightPx > 0) put("kb_height_px", kbHeightPx)
            if (orientation != null) put("orientation", orientation)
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
        downTsMs: Long? = null,
        upTsMs: Long? = null,
        durationMs: Long? = null,
        downX: Float? = null,
        downY: Float? = null,
        upX: Float? = null,
        upY: Float? = null,
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
        keyRow: Int? = null,
        keyCol: Int? = null,
        keyCenterX: Float? = null,
        keyCenterY: Float? = null,
        keyWidthPx: Float? = null,
        keyHeightPx: Float? = null,
        mergedChars: String? = null,
        kbWidthPx: Int? = null,
        kbHeightPx: Int? = null,
        wordSeq: Int? = null,
        operationId: String? = null,
        survived: Int? = null,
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
            if (downTsMs != null) put("down_ts_ms", downTsMs)
            if (upTsMs != null) put("up_ts_ms", upTsMs)
            if (durationMs != null) put("duration_ms", durationMs)
            if (downX != null) put("down_x", downX)
            if (downY != null) put("down_y", downY)
            if (upX != null) put("up_x", upX)
            if (upY != null) put("up_y", upY)
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
            if (heightPreset != null) put("height_preset", heightPreset)
            if (touchAdaptMode != null) put("touch_adapt_mode", touchAdaptMode)
            if (numberRow != null) put("number_row", if (numberRow) 1 else 0)
            if (keyRow != null) put("key_row", keyRow)
            if (keyCol != null) put("key_col", keyCol)
            if (keyCenterX != null) put("key_center_x", keyCenterX)
            if (keyCenterY != null) put("key_center_y", keyCenterY)
            if (keyWidthPx != null) put("key_width_px", keyWidthPx)
            if (keyHeightPx != null) put("key_height_px", keyHeightPx)
            if (!mergedChars.isNullOrEmpty()) put("merged_chars", mergedChars)
            if (kbWidthPx != null && kbWidthPx > 0) put("kb_width_px", kbWidthPx)
            if (kbHeightPx != null && kbHeightPx > 0) put("kb_height_px", kbHeightPx)
            if (wordSeq != null) put("word_seq", wordSeq)
            if (operationId != null) put("operation_id", operationId)
            if (survived != null) put("survived", survived)
        }
        return writableDatabase.insertOrThrow(TABLE_KEY_EVENTS, null, values)
    }

    @Synchronized
    fun markWordKeyEventsOutcome(sessionId: Long, wordSeq: Int, survived: Boolean) {
        if (sessionId <= 0L || wordSeq <= 0) return
        val values = ContentValues().apply {
            put("survived", if (survived) 1 else 0)
        }
        writableDatabase.update(
            TABLE_KEY_EVENTS,
            values,
            "session_id = ? AND word_seq = ? AND event_type = 'tap'",
            arrayOf(sessionId.toString(), wordSeq.toString()),
        )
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
        operationId: String? = null,
        targetOperationId: String? = null,
        modality: String = "android_ime",
        outcome: String = "applied",
        errorCode: String? = null,
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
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
            if (operationId != null) put("operation_id", operationId)
            if (targetOperationId != null) put("target_operation_id", targetOperationId)
            put("modality", modality)
            put("outcome", outcome)
            if (errorCode != null) put("error_code", errorCode)
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
            if (heightPreset != null) put("height_preset", heightPreset)
            if (touchAdaptMode != null) put("touch_adapt_mode", touchAdaptMode)
            if (numberRow != null) put("number_row", if (numberRow) 1 else 0)
        }
        return writableDatabase.insertOrThrow(TABLE_CORRECTION_EVENTS, null, values)
    }

    @Synchronized
    fun insertUiEvent(
        sessionId: Long?,
        tsMs: Long,
        controlId: String,
        action: String,
        drawerMode: String?,
        shownSummary: String?,
        issueCount: Int?,
        activeWord: String?,
        outcome: String,
        errorCode: String?,
        operationId: String?,
        targetOperationId: String?,
        qwertyDesign: String? = null,
    ): Long {
        val values = ContentValues().apply {
            if (sessionId != null && sessionId > 0L) put("session_id", sessionId)
            put("ts_ms", tsMs)
            put("control_id", controlId)
            put("action", action)
            if (drawerMode != null) put("drawer_mode", drawerMode)
            if (shownSummary != null) put("shown_summary", shownSummary)
            if (issueCount != null) put("issue_count", issueCount)
            if (activeWord != null) put("active_word", activeWord)
            put("outcome", outcome)
            if (errorCode != null) put("error_code", errorCode)
            if (operationId != null) put("operation_id", operationId)
            if (targetOperationId != null) put("target_operation_id", targetOperationId)
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
        }
        return writableDatabase.insertOrThrow(TABLE_UI_EVENTS, null, values)
    }

    @Synchronized
    fun insertDraftCommit(
        sessionId: Long,
        tsMs: Long,
        appPackage: String?,
        trigger: String,
        text: String,
        wordCount: Int,
        issueCount: Int?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("ts_ms", tsMs)
            put("app_package", appPackage)
            put("trigger", trigger)
            put("text", text)
            put("word_count", wordCount)
            if (issueCount != null) put("issue_count", issueCount)
        }
        return writableDatabase.insertOrThrow(TABLE_DRAFT_COMMITS, null, values)
    }

    @Synchronized
    fun getStats(): TelemetryStats {
        val db = readableDatabase
        return TelemetryStats(
            sessionCount = DatabaseUtils.queryNumEntries(db, TABLE_SESSIONS),
            keyEventCount = DatabaseUtils.queryNumEntries(db, TABLE_KEY_EVENTS),
            correctionCount = DatabaseUtils.queryNumEntries(db, TABLE_CORRECTION_EVENTS),
            uiEventCount = DatabaseUtils.queryNumEntries(db, TABLE_UI_EVENTS),
            draftCommitCount = DatabaseUtils.queryNumEntries(db, TABLE_DRAFT_COMMITS),
        )
    }

    /**
     * Aggregates real per-layout usage, delete rates, auto-correct survival, and tap hold durations
     * directly from `key_events` and `correction_events` (ignoring untagged legacy rows).
     */
    @Synchronized
    fun queryLayoutTelemetryStats(): Map<String, LayoutTelemetryStats> {
        val db = readableDatabase
        val acc = LinkedHashMap<String, LayoutTelemetryStats>()

        db.rawQuery(
            """
            SELECT COALESCE(k.qwerty_design, s.qwerty_design) AS design_id,
                   COUNT(DISTINCT k.session_id),
                   SUM(CASE WHEN k.event_type = 'tap' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'backspace' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'forward_delete' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'swipe' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'tap' AND k.merged_chars IS NOT NULL AND length(k.merged_chars) > 0 THEN 1 ELSE 0 END),
                   AVG(CASE WHEN k.event_type = 'tap' AND k.duration_ms BETWEEN 10 AND 800 THEN k.duration_ms ELSE NULL END),
                   MAX(k.ts_ms)
            FROM $TABLE_KEY_EVENTS k
            LEFT JOIN $TABLE_SESSIONS s ON s.id = k.session_id
            WHERE COALESCE(k.qwerty_design, s.qwerty_design) IS NOT NULL
            GROUP BY design_id
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val avgHold = if (cursor.isNull(7)) null else cursor.getDouble(7).toInt()
                acc[id] = LayoutTelemetryStats(
                    designId = id,
                    sessions = cursor.getInt(1),
                    taps = cursor.getInt(2),
                    backspaces = cursor.getInt(3),
                    forwardDeletes = cursor.getInt(4),
                    swipes = cursor.getInt(5),
                    mergedTaps = cursor.getInt(6),
                    avgHoldMs = avgHold,
                    lastUsedMs = if (cursor.isNull(8)) 0L else cursor.getLong(8),
                )
            }
        }

        db.rawQuery(
            """
            SELECT COALESCE(c.qwerty_design, s.qwerty_design) AS design_id,
                   SUM(CASE WHEN c.kind = 'auto_correct' AND c.outcome = 'applied' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN c.kind = 'auto_correct_reverted' AND c.outcome = 'applied' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN c.kind = 'tap_suggestion_accepted' AND c.outcome = 'applied' THEN 1 ELSE 0 END)
            FROM $TABLE_CORRECTION_EVENTS c
            LEFT JOIN $TABLE_SESSIONS s ON s.id = c.session_id
            WHERE COALESCE(c.qwerty_design, s.qwerty_design) IS NOT NULL
            GROUP BY design_id
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                val prev = acc[id] ?: LayoutTelemetryStats(designId = id)
                acc[id] = prev.copy(
                    autoCorrects = cursor.getInt(1),
                    autoCorrectReverts = cursor.getInt(2),
                    suggestionsAccepted = cursor.getInt(3),
                )
            }
        }

        return acc
    }

    /**
     * Computes per-key touch bias and scatter from recent tap telemetry (`key_events`).
     *
     * When [qwertyDesign] and [heightPreset] are supplied, queries ONLY taps captured under
     * that exact physical layout geometry and skips taps known to have been backspaced/corrected
     * (`survived = 0`), preventing cross-layout contamination across QWERTY/Wide/Big-Space/Gboard-Gap.
     */
    @Synchronized
    fun computeTouchCalibration(
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
        maxRecentTaps: Int = 12_000,
    ): TouchCalibration.Profile {
        val db = readableDatabase
        val count = IntArray(26)
        val sumDx = DoubleArray(26)
        val sumDy = DoubleArray(26)
        val sumDxSq = DoubleArray(26)
        val sumDySq = DoubleArray(26)
        val outlierY = geometry.spacebarOutlierY

        val whereClauses = ArrayList<String>(8)
        val args = ArrayList<String>(4)
        whereClauses.add("event_type = 'tap'")
        whereClauses.add("length(key_label) = 1")
        whereClauses.add("canonical_x IS NOT NULL")
        whereClauses.add("canonical_y IS NOT NULL")
        whereClauses.add("(survived IS NULL OR survived = 1)")
        if (!qwertyDesign.isNullOrBlank()) {
            whereClauses.add("qwerty_design = ?")
            args.add(qwertyDesign)
        }
        if (!heightPreset.isNullOrBlank()) {
            whereClauses.add("height_preset = ?")
            args.add(heightPreset)
        }
        args.add(maxRecentTaps.toString())

        val sql = """
            SELECT lower(key_label), canonical_x, canonical_y
            FROM $TABLE_KEY_EVENTS
            WHERE ${whereClauses.joinToString(" AND ")}
            ORDER BY id DESC
            LIMIT ?
        """.trimIndent()

        db.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val label = cursor.getString(0) ?: continue
                if (label.length != 1) continue
                val ch = label[0]
                if (ch !in 'a'..'z') continue
                val cx = cursor.getFloat(1)
                val cy = cursor.getFloat(2)
                if (cy > outlierY) continue
                val idx = ch - 'a'
                val dx = cx - geometry.keyX(idx)
                val dy = cy - geometry.keyY(idx)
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
     * Trains a local-only [PersonalTypingModel] from border-scrubbed session drafts,
     * committed messages (`draft_commits`), and causally linked `correction_events`.
     */
    @Synchronized
    fun computePersonalTypingModel(
        isVerifiedWord: (String) -> Boolean,
        maxSessions: Int = 2_000,
        maxCorrections: Int = 5_000,
    ): PersonalTypingModel {
        val db = readableDatabase
        val builder = PersonalTypingModel.Builder(isVerifiedWord)

        // Read border-scrubbed committed drafts (covers multi-message chat sessions where
        // pressing Send clears the input box before onFinishInputView).
        db.rawQuery(
            """
            SELECT text
            FROM $TABLE_DRAFT_COMMITS
            WHERE length(text) > 0
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxSessions.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val clean = cursor.getString(0)
                if (!clean.isNullOrBlank()) {
                    builder.addSessionText(clean)
                }
            }
        }

        // Also include session-end final_text (already border-scrubbed at write time).
        db.rawQuery(
            """
            SELECT final_text
            FROM $TABLE_SESSIONS
            WHERE final_text IS NOT NULL AND length(final_text) > 0
            ORDER BY id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(maxSessions.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val clean = cursor.getString(0)
                if (!clean.isNullOrBlank()) {
                    builder.addSessionText(clean)
                }
            }
        }

        db.rawQuery(
            """
            SELECT kind, before_word, after_word, operation_id, target_operation_id, outcome
            FROM $TABLE_CORRECTION_EVENTS
            WHERE (before_word IS NOT NULL AND after_word IS NOT NULL)
               OR target_operation_id IS NOT NULL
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
                        operationId = cursor.getString(3),
                        targetOperationId = cursor.getString(4),
                        outcome = cursor.getString(5) ?: "applied",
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
        const val DB_VERSION = 3
        private const val TABLE_SESSIONS = "typing_sessions"
        private const val TABLE_KEY_EVENTS = "key_events"
        private const val TABLE_CORRECTION_EVENTS = "correction_events"
        private const val TABLE_UI_EVENTS = "ui_events"
        private const val TABLE_DRAFT_COMMITS = "draft_commits"
    }
}
