package com.fuseki.mcpheekeyboard.telemetry

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.abs

data class TelemetryStats(
    val sessionCount: Long = 0L,
    val keyEventCount: Long = 0L,
    val correctionCount: Long = 0L,
    val uiEventCount: Long = 0L,
    val draftCommitCount: Long = 0L,
    val feedbackImpressionCount: Long = 0L,
    val messageRevisionCount: Long = 0L,
)

data class SnapshotExportResult(
    val requestId: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val userVersion: Int,
    val stats: TelemetryStats,
    /** Snapshot files left by an export that died mid-way, removed before this one. */
    val staleFilesRemoved: Int = 0,
)

data class CheckpointResult(
    val busy: Int,
    val logFrames: Int,
    val checkpointedFrames: Int,
) {
    /**
     * True iff SQLite reported zero busy readers AND either the database is not in WAL mode
     * (`logFrames == -1 && checkpointedFrames == -1`) or every WAL frame was checkpointed
     * (`logFrames >= 0 && checkpointedFrames == logFrames`).
     */
    val isComplete: Boolean
        get() = busy == 0 && (
            (logFrames == -1 && checkpointedFrames == -1) ||
                (logFrames >= 0 && checkpointedFrames == logFrames)
            )
}

/**
 * Aggregated real per-layout typing statistics from local `mcphee_telemetry.db` (schema v4),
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
 * One Trainer run. The figures are those of [layoutA] and null for a run on two layouts, which have
 * none in common; [summaryJson] holds the raw counts of every layout, by layout id
 * (`TrainerEngine.DrillCounts`). Runs without it are from builds that computed the figures otherwise.
 */
data class TrainingRunRecord(
    val runId: String,
    val startedAtMs: Long,
    /** Null while the run goes on, and for one that was left. */
    val endedAtMs: Long? = null,
    val mode: String,
    val layoutA: String,
    val geometryA: String,
    val layoutB: String? = null,
    val geometryB: String? = null,
    val seed: Long,
    val itemCount: Int,
    val completedCount: Int = 0,
    /** Characters of the final texts / 5 per minute, each item from its first press to its last. */
    val netWpm: Double? = null,
    /** Letter presses on the key the target needed next. */
    val rawKeyAccPct: Double? = null,
    /** Words typed to the end that Space alone turns into the target. */
    val decoderTop1Pct: Double? = null,
    /** Words of the targets that are in the final texts. */
    val finalWordAccPct: Double? = null,
    /** Words of the targets that are right because a suggestion was tapped. */
    val chipRescuePct: Double? = null,
    val backspaceTaps: Int = 0,
    val backspaceRepeats: Int = 0,
    val summaryJson: String? = null,
)

data class TrainingResultRecord(
    val runId: String,
    val blockIndex: Int = 0,
    val itemIndex: Int,
    val layoutId: String,
    val geometryId: String,
    val targetText: String,
    val typedText: String,
    val top1Candidate: String? = null,
    val offeredJson: String? = null,
    val matchedExact: Boolean,
    val top1Matched: Boolean,
    val chipRescued: Boolean = false,
    val causeCode: String? = null,
    /** Presses that typed a character: letters, punctuation and Space. */
    val rawTaps: Int = 0,
    val letterPresses: Int,
    /** Letter presses on the key the target needed next. */
    val letterPressesRight: Int,
    val backspaceTaps: Int = 0,
    val backspaceRepeats: Int = 0,
    /** From the item's first press to its last. */
    val durationMs: Long = 0L,
    val tsMs: Long,
)

data class TrainingKeyStatRecord(
    val runId: String,
    val layoutId: String,
    val geometryId: String,
    /** The letters on the key. */
    val keyLabel: String,
    val taps: Int,
    /** Taps on this key where the target needed another one. */
    val misses: Int,
    /** Letters of this key deleted with Backspace. */
    val backspaces: Int,
)

/**
 * Local-only SQLite diagnostic telemetry store (`mcphee_telemetry.db`, schema v9).
 *
 * Stores raw Layer-A interaction telemetry cleanly decoupled from durable user knowledge:
 * - `typing_sessions`: per-focus/per-config session metadata, stable `message_id`, full active
 *   keyboard configuration (layout, height, number row, touch adaptation, calibration readiness,
 *   haptics, slide, autocorrect, autocap, viewport, orientation, phone tilt), open/close reasons,
 *   border-scrubbed final text, and the `schema_version` it was recorded under (NULL before v6),
 *   which says what that session could record (e.g. `press_cancel` rows need 6)
 * - `key_events`: full press/release timestamps (`event_mono_ms`, `down_ts_ms`, `up_ts_ms`,
 *   `duration_ms`), touch coordinates, contact ellipse (`touch_angle_rad`, `touch_major_px`,
 *   `touch_minor_px`, `touch_pressure`), `pointer_id`, `gesture_id`, `repeat_index`,
 *   `rollover_release`, active phone tilt (`pitch_deg`, `roll_deg`, `rotation_deg`), rendered key
 *   box (`key_row`, `key_col`, `key_center_x/y`, `key_width/height_px`, `merged_chars`,
 *   `kb_width/height_px`), `adapted_active`, `layer_before`, `tap_token`, `word_seq`, causal
 *   `operation_id`, and non-resurrectable tap `survived` status. `press_cancel` rows are presses
 *   that typed nothing: `cancel_reason` says why, `key_code` is the key it would have typed (0 for
 *   a slide trace), `up_*` is where and when it was cancelled (NULL position when the event lacked
 *   that pointer), and `cancel_target_code` is the key under that point (NULL when none).
 *   `geometry_id` names the painted letter-layout revision the press's canonical coordinates and key
 *   box belong to (`KeyboardLayout.geometryId`; NULL off the letter layout and before v7).
 *   `key_code`, `key_label` and the key box name the key a press ended on; `down_x/y` is where the finger
 *   went down. `key_changed` is 1 when that was on another key and the finger slid onto this one, 0 when it
 *   was on this key, NULL on a slide trace and before v9. A changed press has no canonical position
 * - `correction_events`: every auto-correct, suggestion accept, swipe, voice commit, McPhee fix,
 *   and revert/undo linked causally via `operation_id` and `target_operation_id` with monotonic
 *   timing, real `latency_ms`, active layout/config, and verified `outcome` / `error_code`
 * - `ui_events`: every button click, chip tap, drawer tab switch, and dismiss with monotonic timing
 * - `draft_commits`: border-scrubbed committed drafts per send / clear / session close, with the
 *   `message_id` the text belongs to and, for `enter_send`, the editor action `outcome`
 *   (`applied` / `editor_rejected`; NULL for triggers that are not editor actions)
 * - `feedback_impressions`: confirmed rendered UI feedback state (visible vs clipped lower/upper
 *   chips, exact compute and render latency, visible dwell duration, and resolution outcome)
 * - `message_revisions`: confirmed border-scrubbed textarea snapshots across message progression,
 *   caret/selection offsets, issue count, and shadow-buffer divergence detection
 * - `voice_dictations`: how long each dictation listened and how many words it gave, without the
 *   words ([VoiceDictationTable])
 */
class TelemetryStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val ownPackage: String = context.packageName

    /**
     * SQL condition: the session in [alias] is ordinary typing in another app. Before v8 every
     * session was migrated to organic, this app's own playground included, so the recorded
     * package tells those apart; a session with no recorded package stays organic.
     */
    private fun organicSession(alias: String): String =
        "(COALESCE($alias.session_origin, '$SESSION_ORIGIN_ORGANIC') = '$SESSION_ORIGIN_ORGANIC'" +
            " AND COALESCE($alias.app_package, '') != '$ownPackage')"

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
                final_issue_count INTEGER,
                message_id TEXT,
                haptics_enabled INTEGER,
                calibration_ready INTEGER,
                calibration_samples INTEGER,
                pitch_deg REAL,
                roll_deg REAL,
                rotation_deg INTEGER,
                open_reason TEXT,
                close_reason TEXT,
                schema_version INTEGER,
                session_origin TEXT NOT NULL DEFAULT 'organic',
                training_run_id TEXT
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
                survived INTEGER,
                event_mono_ms INTEGER,
                gesture_id TEXT,
                pointer_id INTEGER,
                repeat_index INTEGER,
                rollover_release INTEGER,
                touch_angle_rad REAL,
                touch_major_px REAL,
                touch_minor_px REAL,
                touch_pressure REAL,
                pitch_deg REAL,
                roll_deg REAL,
                rotation_deg INTEGER,
                adapted_active INTEGER,
                layer_before TEXT,
                tap_token INTEGER,
                cancel_reason TEXT,
                cancel_target_code INTEGER,
                geometry_id TEXT,
                key_changed INTEGER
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
                number_row INTEGER,
                event_mono_ms INTEGER,
                message_id TEXT
            )
            """.trimIndent(),
        )
        createV2TablesAndIndexes(db)
        createV3Indexes(db)
        createV4TablesAndIndexes(db)
        createV7Indexes(db)
        createV8TablesAndIndexes(db)
        db.execSQL(VoiceDictationTable.CREATE)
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
        if (oldVersion < 4) {
            addColumnIfMissing(db, TABLE_SESSIONS, "message_id TEXT")
            addColumnIfMissing(db, TABLE_SESSIONS, "haptics_enabled INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "calibration_ready INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "calibration_samples INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "pitch_deg REAL")
            addColumnIfMissing(db, TABLE_SESSIONS, "roll_deg REAL")
            addColumnIfMissing(db, TABLE_SESSIONS, "rotation_deg INTEGER")
            addColumnIfMissing(db, TABLE_SESSIONS, "open_reason TEXT")
            addColumnIfMissing(db, TABLE_SESSIONS, "close_reason TEXT")

            addColumnIfMissing(db, TABLE_KEY_EVENTS, "event_mono_ms INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "gesture_id TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "pointer_id INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "repeat_index INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "rollover_release INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "touch_angle_rad REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "touch_major_px REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "touch_minor_px REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "touch_pressure REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "pitch_deg REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "roll_deg REAL")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "rotation_deg INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "adapted_active INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "layer_before TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "tap_token INTEGER")

            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "event_mono_ms INTEGER")
            addColumnIfMissing(db, TABLE_CORRECTION_EVENTS, "message_id TEXT")

            addColumnIfMissing(db, TABLE_UI_EVENTS, "event_mono_ms INTEGER")
            addColumnIfMissing(db, TABLE_UI_EVENTS, "message_id TEXT")

            createV4TablesAndIndexes(db)
        }
        if (oldVersion < 5) {
            addColumnIfMissing(db, TABLE_DRAFT_COMMITS, "message_id TEXT")
            addColumnIfMissing(db, TABLE_DRAFT_COMMITS, "outcome TEXT")
        }
        if (oldVersion < 6) {
            addColumnIfMissing(db, TABLE_SESSIONS, "schema_version INTEGER")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "cancel_reason TEXT")
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "cancel_target_code INTEGER")
        }
        if (oldVersion < 7) {
            // Earlier rows stay NULL: which revision of their design they were pressed on is not recorded.
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "geometry_id TEXT")
            createV7Indexes(db)
        }
        if (oldVersion < 8) {
            addColumnIfMissing(db, TABLE_SESSIONS, "session_origin TEXT NOT NULL DEFAULT 'organic'")
            addColumnIfMissing(db, TABLE_SESSIONS, "training_run_id TEXT")
            createV8TablesAndIndexes(db)
        }
        if (oldVersion < 9) {
            // Earlier rows stay NULL: whether the finger slid from another key was not recorded.
            addColumnIfMissing(db, TABLE_KEY_EVENTS, "key_changed INTEGER")
            addColumnIfMissing(db, TABLE_TRAINING_RESULTS, "letter_presses INTEGER")
            addColumnIfMissing(db, TABLE_TRAINING_RESULTS, "letter_presses_right INTEGER")
        }
        if (oldVersion < 9) db.execSQL(VoiceDictationTable.CREATE)
    }

    private fun createV7Indexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_key_events_geometry_id ON $TABLE_KEY_EVENTS(geometry_id, height_preset, event_type)")
    }

    private fun createV8TablesAndIndexes(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LAYOUT_LINEAGE (
                recorded_design TEXT PRIMARY KEY,
                current_layout_id TEXT,
                disposition TEXT NOT NULL CHECK(disposition IN ('renamed', 'retired'))
            )
            """.trimIndent(),
        )
        for (entry in PrefsStore.LayoutLineage.allEntries()) {
            val values = ContentValues().apply {
                put("recorded_design", entry.recordedDesign)
                if (entry.currentLayoutId != null) put("current_layout_id", entry.currentLayoutId)
                else putNull("current_layout_id")
                put("disposition", entry.disposition)
            }
            db.insertWithOnConflict(TABLE_LAYOUT_LINEAGE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRAINING_RUNS (
                run_id TEXT PRIMARY KEY,
                started_at_ms INTEGER NOT NULL,
                ended_at_ms INTEGER,
                mode TEXT NOT NULL,
                layout_a TEXT NOT NULL,
                geometry_a TEXT NOT NULL,
                layout_b TEXT,
                geometry_b TEXT,
                seed INTEGER NOT NULL,
                item_count INTEGER NOT NULL,
                completed_count INTEGER NOT NULL DEFAULT 0,
                net_wpm REAL,
                raw_key_acc_pct REAL,
                decoder_top1_pct REAL,
                final_word_acc_pct REAL,
                chip_rescue_pct REAL,
                backspace_taps INTEGER NOT NULL DEFAULT 0,
                backspace_repeats INTEGER NOT NULL DEFAULT 0,
                summary_json TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRAINING_RESULTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                run_id TEXT NOT NULL,
                block_index INTEGER NOT NULL DEFAULT 0,
                item_index INTEGER NOT NULL,
                layout_id TEXT NOT NULL,
                geometry_id TEXT NOT NULL,
                target_text TEXT NOT NULL,
                typed_text TEXT NOT NULL,
                top1_candidate TEXT,
                offered_json TEXT,
                matched_exact INTEGER NOT NULL,
                top1_matched INTEGER NOT NULL,
                chip_rescued INTEGER NOT NULL DEFAULT 0,
                cause_code TEXT,
                raw_taps INTEGER NOT NULL DEFAULT 0,
                letter_presses INTEGER,
                letter_presses_right INTEGER,
                backspace_taps INTEGER NOT NULL DEFAULT 0,
                backspace_repeats INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                ts_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRAINING_KEY_STATS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                run_id TEXT NOT NULL,
                layout_id TEXT NOT NULL,
                geometry_id TEXT NOT NULL,
                key_label TEXT NOT NULL,
                taps INTEGER NOT NULL DEFAULT 0,
                misses INTEGER NOT NULL DEFAULT 0,
                backspaces INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sessions_origin ON $TABLE_SESSIONS(session_origin, training_run_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_training_runs_started ON $TABLE_TRAINING_RUNS(started_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_training_runs_geom ON $TABLE_TRAINING_RUNS(geometry_a, started_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_training_results_run ON $TABLE_TRAINING_RESULTS(run_id, block_index, item_index)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_training_key_stats_run ON $TABLE_TRAINING_KEY_STATS(run_id, geometry_id)")
    }

    private fun createV3Indexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_corr_events_design ON $TABLE_CORRECTION_EVENTS(qwerty_design, kind)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ui_events_design ON $TABLE_UI_EVENTS(qwerty_design, control_id)")
    }

    private fun createV4TablesAndIndexes(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FEEDBACK_IMPRESSIONS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                message_id TEXT,
                ts_ms INTEGER NOT NULL,
                input_generation INTEGER NOT NULL,
                trigger_mono_ms INTEGER,
                computed_mono_ms INTEGER,
                rendered_mono_ms INTEGER NOT NULL,
                compute_ms INTEGER,
                render_latency_ms INTEGER,
                dwell_ms INTEGER,
                qwerty_design TEXT,
                active_word TEXT,
                visible_lower_json TEXT,
                all_lower_json TEXT,
                visible_upper_json TEXT,
                issue_count INTEGER,
                lower_viewport_px INTEGER,
                outcome TEXT DEFAULT 'shown'
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_MESSAGE_REVISIONS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                message_id TEXT NOT NULL,
                ts_ms INTEGER NOT NULL,
                event_mono_ms INTEGER NOT NULL,
                reason TEXT NOT NULL,
                caret_start INTEGER,
                caret_end INTEGER,
                text_len INTEGER NOT NULL,
                text TEXT NOT NULL,
                issue_count INTEGER,
                shadow_diverged INTEGER,
                qwerty_design TEXT
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_feedback_impressions_session ON $TABLE_FEEDBACK_IMPRESSIONS(session_id, rendered_mono_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_message_revisions_msg ON $TABLE_MESSAGE_REVISIONS(message_id, id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_key_events_tap_token ON $TABLE_KEY_EVENTS(session_id, tap_token)")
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
                qwerty_design TEXT,
                event_mono_ms INTEGER,
                message_id TEXT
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
                issue_count INTEGER,
                message_id TEXT,
                outcome TEXT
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
        messageId: String? = null,
        hapticsEnabled: Boolean? = null,
        calibrationReady: Boolean? = null,
        calibrationSamples: Int? = null,
        pitchDeg: Float? = null,
        rollDeg: Float? = null,
        rotationDeg: Int? = null,
        openReason: String? = null,
        sessionOrigin: String = SESSION_ORIGIN_ORGANIC,
        trainingRunId: String? = null,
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
            if (messageId != null) put("message_id", messageId)
            if (hapticsEnabled != null) put("haptics_enabled", if (hapticsEnabled) 1 else 0)
            if (calibrationReady != null) put("calibration_ready", if (calibrationReady) 1 else 0)
            if (calibrationSamples != null) put("calibration_samples", calibrationSamples)
            if (pitchDeg != null && pitchDeg.isFinite()) put("pitch_deg", pitchDeg)
            if (rollDeg != null && rollDeg.isFinite()) put("roll_deg", rollDeg)
            if (rotationDeg != null) put("rotation_deg", rotationDeg)
            if (openReason != null) put("open_reason", openReason)
            put("schema_version", DB_VERSION)
            put("session_origin", sessionOrigin)
            if (trainingRunId != null) put("training_run_id", trainingRunId)
        }
        return writableDatabase.insertOrThrow(TABLE_SESSIONS, null, values)
    }

    @Synchronized
    fun endSession(
        sessionId: Long,
        endedAtMs: Long,
        finalText: String?,
        finalIssueCount: Int?,
        closeReason: String? = null,
    ) {
        if (sessionId <= 0L) return
        val values = ContentValues().apply {
            put("ended_at_ms", endedAtMs)
            if (finalText != null) put("final_text", finalText)
            if (finalIssueCount != null) put("final_issue_count", finalIssueCount)
            if (closeReason != null) put("close_reason", closeReason)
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
        eventMonoMs: Long? = null,
        gestureId: String? = null,
        pointerId: Int? = null,
        repeatIndex: Int? = null,
        rolloverRelease: Boolean? = null,
        touchAngleRad: Float? = null,
        touchMajorPx: Float? = null,
        touchMinorPx: Float? = null,
        touchPressure: Float? = null,
        pitchDeg: Float? = null,
        rollDeg: Float? = null,
        rotationDeg: Int? = null,
        adaptedActive: Boolean? = null,
        layerBefore: String? = null,
        tapToken: Int? = null,
        cancelReason: String? = null,
        cancelTargetCode: Int? = null,
        geometryId: String? = null,
        keyChanged: Boolean? = null,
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
            if (eventMonoMs != null) put("event_mono_ms", eventMonoMs)
            if (gestureId != null) put("gesture_id", gestureId)
            if (pointerId != null) put("pointer_id", pointerId)
            if (repeatIndex != null) put("repeat_index", repeatIndex)
            if (rolloverRelease != null) put("rollover_release", if (rolloverRelease) 1 else 0)
            if (touchAngleRad != null && touchAngleRad.isFinite()) put("touch_angle_rad", touchAngleRad)
            if (touchMajorPx != null && touchMajorPx.isFinite()) put("touch_major_px", touchMajorPx)
            if (touchMinorPx != null && touchMinorPx.isFinite()) put("touch_minor_px", touchMinorPx)
            if (touchPressure != null && touchPressure.isFinite()) put("touch_pressure", touchPressure)
            if (pitchDeg != null && pitchDeg.isFinite()) put("pitch_deg", pitchDeg)
            if (rollDeg != null && rollDeg.isFinite()) put("roll_deg", rollDeg)
            if (rotationDeg != null) put("rotation_deg", rotationDeg)
            if (adaptedActive != null) put("adapted_active", if (adaptedActive) 1 else 0)
            if (layerBefore != null) put("layer_before", layerBefore)
            if (tapToken != null) put("tap_token", tapToken)
            if (cancelReason != null) put("cancel_reason", cancelReason)
            if (cancelTargetCode != null) put("cancel_target_code", cancelTargetCode)
            if (geometryId != null) put("geometry_id", geometryId)
            if (keyChanged != null) put("key_changed", if (keyChanged) 1 else 0)
        }
        return writableDatabase.insertOrThrow(TABLE_KEY_EVENTS, null, values)
    }

    /**
     * Marks exact physical taps identified by [tapTokens] as surviving (`1`) or failed (`0`),
     * strictly preserving `survived IS NULL` so backspaced/failed taps can NEVER be resurrected.
     */
    @Synchronized
    fun markTapTokensOutcome(sessionId: Long, tapTokens: List<Int>, survived: Boolean) {
        if (sessionId <= 0L || tapTokens.isEmpty()) return
        val values = ContentValues().apply {
            put("survived", if (survived) 1 else 0)
        }
        val db = writableDatabase
        val chunkSize = 200
        var offset = 0
        while (offset < tapTokens.size) {
            val end = minOf(offset + chunkSize, tapTokens.size)
            val slice = tapTokens.subList(offset, end)
            val placeholders = slice.joinToString(",") { "?" }
            val args = Array(slice.size + 1) { idx ->
                if (idx == 0) sessionId.toString() else slice[idx - 1].toString()
            }
            db.update(
                TABLE_KEY_EVENTS,
                values,
                "session_id = ? AND event_type = 'tap' AND survived IS NULL AND tap_token IN ($placeholders)",
                args,
            )
            offset = end
        }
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
        eventMonoMs: Long? = null,
        messageId: String? = null,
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
            if (eventMonoMs != null) put("event_mono_ms", eventMonoMs)
            if (messageId != null) put("message_id", messageId)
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
        eventMonoMs: Long? = null,
        messageId: String? = null,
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
            if (eventMonoMs != null) put("event_mono_ms", eventMonoMs)
            if (messageId != null) put("message_id", messageId)
        }
        return writableDatabase.insertOrThrow(TABLE_UI_EVENTS, null, values)
    }

    @Synchronized
    fun insertVoiceDictation(sessionId: Long?, record: VoiceDictationRecord): Long {
        val values = ContentValues()
        for ((name, value) in VoiceDictationTable.columns(sessionId, record)) {
            if (value is Long) values.put(name, value) else values.put(name, value as String?)
        }
        return writableDatabase.insertOrThrow(VoiceDictationTable.NAME, null, values)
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
        messageId: String,
        outcome: String?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("ts_ms", tsMs)
            put("app_package", appPackage)
            put("trigger", trigger)
            put("text", text)
            put("word_count", wordCount)
            if (issueCount != null) put("issue_count", issueCount)
            put("message_id", messageId)
            if (outcome != null) put("outcome", outcome)
        }
        return writableDatabase.insertOrThrow(TABLE_DRAFT_COMMITS, null, values)
    }

    @Synchronized
    fun insertFeedbackImpression(
        sessionId: Long,
        messageId: String?,
        tsMs: Long,
        inputGeneration: Long,
        triggerMonoMs: Long?,
        computedMonoMs: Long?,
        renderedMonoMs: Long,
        computeMs: Long?,
        renderLatencyMs: Long?,
        qwertyDesign: String?,
        activeWord: String?,
        visibleLowerJson: String?,
        allLowerJson: String?,
        visibleUpperJson: String?,
        issueCount: Int?,
        lowerViewportPx: Int?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            if (messageId != null) put("message_id", messageId)
            put("ts_ms", tsMs)
            put("input_generation", inputGeneration)
            if (triggerMonoMs != null) put("trigger_mono_ms", triggerMonoMs)
            if (computedMonoMs != null) put("computed_mono_ms", computedMonoMs)
            put("rendered_mono_ms", renderedMonoMs)
            if (computeMs != null) put("compute_ms", computeMs)
            if (renderLatencyMs != null) put("render_latency_ms", renderLatencyMs)
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
            if (activeWord != null) put("active_word", activeWord)
            if (visibleLowerJson != null) put("visible_lower_json", visibleLowerJson)
            if (allLowerJson != null) put("all_lower_json", allLowerJson)
            if (visibleUpperJson != null) put("visible_upper_json", visibleUpperJson)
            if (issueCount != null) put("issue_count", issueCount)
            if (lowerViewportPx != null) put("lower_viewport_px", lowerViewportPx)
            put("outcome", "shown")
        }
        return writableDatabase.insertOrThrow(TABLE_FEEDBACK_IMPRESSIONS, null, values)
    }

    @Synchronized
    fun updateFeedbackImpressionOutcome(
        impressionId: Long,
        dwellMs: Long,
        outcome: String,
    ) {
        if (impressionId <= 0L) return
        val values = ContentValues().apply {
            put("dwell_ms", dwellMs.coerceAtLeast(0L))
            put("outcome", outcome)
        }
        writableDatabase.update(
            TABLE_FEEDBACK_IMPRESSIONS,
            values,
            "id = ? AND outcome = 'shown'",
            arrayOf(impressionId.toString()),
        )
    }

    @Synchronized
    fun insertMessageRevision(
        sessionId: Long,
        messageId: String,
        tsMs: Long,
        eventMonoMs: Long,
        reason: String,
        caretStart: Int?,
        caretEnd: Int?,
        text: String,
        issueCount: Int?,
        shadowDiverged: Boolean?,
        qwertyDesign: String?,
    ): Long {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("message_id", messageId)
            put("ts_ms", tsMs)
            put("event_mono_ms", eventMonoMs)
            put("reason", reason)
            if (caretStart != null) put("caret_start", caretStart)
            if (caretEnd != null) put("caret_end", caretEnd)
            put("text_len", text.length)
            put("text", text)
            if (issueCount != null) put("issue_count", issueCount)
            if (shadowDiverged != null) put("shadow_diverged", if (shadowDiverged) 1 else 0)
            if (qwertyDesign != null) put("qwerty_design", qwertyDesign)
        }
        return writableDatabase.insertOrThrow(TABLE_MESSAGE_REVISIONS, null, values)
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
            feedbackImpressionCount = DatabaseUtils.queryNumEntries(db, TABLE_FEEDBACK_IMPRESSIONS),
            messageRevisionCount = DatabaseUtils.queryNumEntries(db, TABLE_MESSAGE_REVISIONS),
        )
    }

    /**
     * Aggregates real per-layout organic usage, delete rates, causal auto-correct survival, and tap
     * hold durations directly from `key_events` and `correction_events`, aggregating renamed layout
     * lineages via `layout_lineage` while excluding non-organic trainer drills.
     */
    @Synchronized
    fun queryLayoutTelemetryStats(): Map<String, LayoutTelemetryStats> {
        val db = readableDatabase
        val acc = LinkedHashMap<String, LayoutTelemetryStats>()

        db.rawQuery(
            """
            SELECT COALESCE(l.current_layout_id, COALESCE(k.qwerty_design, s.qwerty_design)) AS design_id,
                   COUNT(DISTINCT k.session_id),
                   SUM(CASE WHEN k.event_type = 'tap' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'backspace' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'forward_delete' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'swipe' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN k.event_type = 'tap' AND k.merged_chars IS NOT NULL AND length(k.merged_chars) > 0 THEN 1 ELSE 0 END),
                   AVG(CASE WHEN k.event_type = 'tap' AND k.duration_ms BETWEEN 10 AND 800 AND COALESCE(k.repeat_index, 0) = 0 THEN k.duration_ms ELSE NULL END),
                   MAX(k.ts_ms)
            FROM $TABLE_KEY_EVENTS k
            LEFT JOIN $TABLE_SESSIONS s ON s.id = k.session_id
            LEFT JOIN $TABLE_LAYOUT_LINEAGE l ON l.recorded_design = COALESCE(k.qwerty_design, s.qwerty_design)
            WHERE COALESCE(k.qwerty_design, s.qwerty_design) IS NOT NULL
              AND ${organicSession("s")}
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

        // Count only true organic auto-correct reverts (causally linked to an `auto_correct`, or unlinked legacy v1).
        db.rawQuery(
            """
            SELECT COALESCE(l.current_layout_id, COALESCE(c.qwerty_design, s.qwerty_design)) AS design_id,
                   SUM(CASE WHEN c.kind = 'auto_correct' AND COALESCE(c.outcome, 'applied') = 'applied' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN c.kind = 'auto_correct_reverted' AND COALESCE(c.outcome, 'applied') = 'applied'
                             AND (c.target_operation_id IS NULL OR orig.kind = 'auto_correct') THEN 1 ELSE 0 END),
                   SUM(CASE WHEN c.kind = 'tap_suggestion_accepted' AND COALESCE(c.outcome, 'applied') = 'applied' THEN 1 ELSE 0 END)
            FROM $TABLE_CORRECTION_EVENTS c
            LEFT JOIN $TABLE_SESSIONS s ON s.id = c.session_id
            LEFT JOIN $TABLE_LAYOUT_LINEAGE l ON l.recorded_design = COALESCE(c.qwerty_design, s.qwerty_design)
            LEFT JOIN $TABLE_CORRECTION_EVENTS orig ON orig.operation_id = c.target_operation_id
            WHERE COALESCE(c.qwerty_design, s.qwerty_design) IS NOT NULL
              AND ${organicSession("s")}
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
     * Computes per-key touch bias and scatter from surviving tap telemetry (`key_events`).
     *
     * Queries ALL verified surviving taps (`survived = 1`) on the revision of [qwertyDesign] painted
     * now (`geometry_id`, recorded from v7, under any of [KeyboardLayout.recordedGeometryIds]) at
     * [heightPreset], without arbitrary row cutoffs, in ordinary typing sessions only: Trainer and
     * playground presses are practice, not where the user types. Every letter tap since v4 carries
     * a `tap_token`, so taps with an unknown outcome do not count. Neither do presses that began on
     * another key ([TouchCalibration.wentDownOnItsKey]).
     */
    @Synchronized
    fun computeTouchCalibration(
        qwertyDesign: PrefsStore.QwertyDesign,
        heightPreset: String,
    ): TouchCalibration.Profile {
        val db = readableDatabase
        val geometry = KeyboardLayout.computeKeyGeometry(qwertyDesign)
        val geometryId = KeyboardLayout.geometryId(qwertyDesign)
        val count = IntArray(26)
        val sumDx = DoubleArray(26)
        val sumDy = DoubleArray(26)
        val sumDxSq = DoubleArray(26)
        val sumDySq = DoubleArray(26)
        val outlierY = geometry.spacebarOutlierY
        val geomKey = TouchCalibration.profileKey(geometryId, heightPreset)
        // Only presses on the revision of the layout painted now: an earlier revision of the same
        // design put its keys elsewhere, so its presses would bias these keys' centers.
        val recordedIds = KeyboardLayout.recordedGeometryIds(qwertyDesign)
        val sameGeometry = (recordedIds + heightPreset).toTypedArray()
        val sameGeometryWhere = listOf(
            "k.geometry_id IN (${recordedIds.joinToString(",") { "?" }})",
            "k.height_preset = ?",
            organicSession("s"),
        )
        val fromOrganicKeyEvents = "FROM $TABLE_KEY_EVENTS k LEFT JOIN $TABLE_SESSIONS s ON s.id = k.session_id"

        val whereClauses = ArrayList<String>(10)
        whereClauses.addAll(sameGeometryWhere)
        whereClauses.add("k.event_type = 'tap'")
        whereClauses.add("length(k.key_label) = 1")
        whereClauses.add("k.canonical_x IS NOT NULL")
        whereClauses.add("k.canonical_y IS NOT NULL")
        whereClauses.add("k.survived = 1")

        val sql = """
            SELECT lower(k.key_label), k.canonical_x, k.canonical_y, $TOUCH_DOWN_COLUMNS
            $fromOrganicKeyEvents
            WHERE ${whereClauses.joinToString(" AND ")}
            ORDER BY k.id ASC
        """.trimIndent()

        db.rawQuery(sql, sameGeometry).use { cursor ->
            while (cursor.moveToNext()) {
                val label = cursor.getString(0) ?: continue
                if (label.length != 1) continue
                val ch = label[0]
                if (ch !in 'a'..'z') continue
                if (!wentDownOnItsKey(cursor, firstColumn = 3)) continue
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
        // Space presses, selected apart from letter taps and their filters: where this layout's Space is
        // pressed. Boundary rows are written before the commit, so they give press positions only.
        val spaceWhere = sameGeometryWhere + listOf(
            "k.event_type = 'boundary'",
            "k.key_code = ${KeyCode.SPACE}",
            "k.canonical_x IS NOT NULL",
        )
        var spaceCount = 0
        var spaceSumX = 0.0
        var spaceSumXSq = 0.0
        db.rawQuery(
            "SELECT k.canonical_x, $TOUCH_DOWN_COLUMNS $fromOrganicKeyEvents WHERE ${spaceWhere.joinToString(" AND ")}",
            sameGeometry,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                if (!wentDownOnItsKey(cursor, firstColumn = 1)) continue
                val x = cursor.getDouble(0)
                spaceCount++
                spaceSumX += x
                spaceSumXSq += x * x
            }
        }
        val spaceReach = TouchCalibration.buildSpaceReach(count = spaceCount, sumX = spaceSumX, sumXSq = spaceSumXSq)
        return TouchCalibration.buildProfile(aggregates, geometryKey = geomKey).copy(spaceReach = spaceReach)
    }

    /** [TouchCalibration.wentDownOnItsKey] for the row at [cursor], whose [TOUCH_DOWN_COLUMNS] start at [firstColumn]. */
    private fun wentDownOnItsKey(cursor: Cursor, firstColumn: Int): Boolean {
        fun px(offset: Int): Float? = (firstColumn + offset).let { if (cursor.isNull(it)) null else cursor.getFloat(it) }
        return TouchCalibration.wentDownOnItsKey(
            keyChanged = if (cursor.isNull(firstColumn)) null else cursor.getInt(firstColumn) != 0,
            downX = px(1),
            downY = px(2),
            keyCenterX = px(3),
            keyCenterY = px(4),
            keyWidthPx = px(5),
            keyHeightPx = px(6),
        )
    }

    /**
     * Trains a local-only [PersonalTypingModel] from ALL border-scrubbed committed drafts,
     * session-end `final_text` snapshots (deduplicated per real `session_id` so one session never
     * double-counts), and ALL causally linked `correction_events` (no silent row cap).
     */
    @Synchronized
    fun computePersonalTypingModel(
        isVerifiedWord: (String) -> Boolean,
        typedElsewhere: TypedCounts,
    ): PersonalTypingModel {
        val db = readableDatabase
        val builder = PersonalTypingModel.Builder(isVerifiedWord)
        builder.addTypedElsewhere(typedElsewhere)
        val boards = tappedLettersByBoard(db)

        // What the keyboard itself wrote, the only words a field's text may teach.
        val keyEventTypes = PersonalTypingModel.PRESS_EVENTS + PersonalTypingModel.EDIT_EVENTS + PersonalTypingModel.DOUBT_EVENTS
        db.rawQuery(
            """
            SELECT k.session_id, k.event_type, k.key_label, k.active_word_before
            FROM $TABLE_KEY_EVENTS k JOIN $TABLE_SESSIONS s ON s.id = k.session_id
            WHERE k.event_type IN (${keyEventTypes.joinToString(",") { "?" }})
              AND ${organicSession("s")}
            ORDER BY k.session_id, k.id
            """.trimIndent(),
            keyEventTypes.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                builder.addKeyEvent(
                    sessionId = cursor.getLong(0),
                    eventType = cursor.getString(1),
                    label = cursor.getString(2),
                    activeWordBefore = cursor.getString(3),
                )
            }
        }
        val writtenKinds = PersonalTypingModel.WRITTEN_KINDS.joinToString(",") { "?" }
        db.rawQuery(
            """
            SELECT c.session_id, c.after_word
            FROM $TABLE_CORRECTION_EVENTS c JOIN $TABLE_SESSIONS s ON s.id = c.session_id
            WHERE c.after_word IS NOT NULL
              AND COALESCE(c.outcome, 'applied') = 'applied'
              AND c.kind IN ($writtenKinds)
              AND ${organicSession("s")}
            """.trimIndent(),
            PersonalTypingModel.WRITTEN_KINDS.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) builder.addWrite(sessionId = cursor.getLong(0), afterWord = cursor.getString(1))
        }

        db.rawQuery(
            """
            SELECT d.session_id AS sid, d.trigger, d.text,
                   CASE WHEN d.trigger = 'session_close' THEN s.message_id ELSE d.message_id END,
                   0 AS is_final, d.id AS row_id, s.input_type, s.auto_cap_enabled, s.qwerty_design
            FROM $TABLE_DRAFT_COMMITS d LEFT JOIN $TABLE_SESSIONS s ON d.session_id = s.id
            WHERE length(d.text) > 0
              AND ${organicSession("s")}
            UNION ALL
            SELECT id, NULL, final_text, message_id, 1, id, input_type, auto_cap_enabled, qwerty_design FROM $TABLE_SESSIONS
            WHERE length(final_text) > 0
              AND ${organicSession(TABLE_SESSIONS)}
            ORDER BY sid, is_final, row_id
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val source = when {
                    cursor.getInt(4) != 0 -> PersonalTypingModel.TextSource.SESSION_FINAL_TEXT
                    cursor.getString(1) == "session_close" -> PersonalTypingModel.TextSource.LEGACY_SESSION_CLOSE_DRAFT
                    else -> PersonalTypingModel.TextSource.DRAFT_COMMIT
                }
                builder.addSessionText(
                    cursor.getString(2),
                    sessionId = cursor.getLong(0),
                    source = source,
                    messageId = cursor.getString(3),
                    fieldCaps = PersonalTypingModel.FieldCaps.of(
                        inputType = if (cursor.isNull(6)) null else cursor.getInt(6),
                        autoCapEnabled = if (cursor.isNull(7)) null else cursor.getInt(7) != 0,
                    ),
                    board = boards[cursor.getString(8)],
                )
            }
        }

        db.rawQuery(
            """
            SELECT c.kind, c.before_word, c.after_word, c.operation_id, c.target_operation_id,
                   c.outcome, c.offered_json, c.chosen_rank, c.ts_ms
            FROM $TABLE_CORRECTION_EVENTS c
            LEFT JOIN $TABLE_SESSIONS s ON s.id = c.session_id
            WHERE ((c.before_word IS NOT NULL AND c.after_word IS NOT NULL)
               OR c.target_operation_id IS NOT NULL)
              AND ${organicSession("s")}
            ORDER BY c.id ASC
            """.trimIndent(),
            null,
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
                        offeredJson = if (cursor.isNull(6)) null else cursor.getString(6),
                        chosenRank = if (cursor.isNull(7)) null else cursor.getInt(7),
                        tsMs = if (cursor.isNull(8)) 0L else cursor.getLong(8),
                    ),
                )
            }
        }

        return builder.build()
    }

    /** By recorded board (null before boards were recorded), the letters its taps typed. */
    private fun tappedLettersByBoard(db: SQLiteDatabase): Map<String?, PersonalTypingModel.TappedLetters> {
        val typed = HashMap<String?, HashSet<Char>>()
        val onMergedKeys = HashMap<String?, HashSet<Char>>()
        db.rawQuery(
            """
            SELECT DISTINCT qwerty_design, lower(key_label), COALESCE(length(merged_chars), 0) > 1
            FROM $TABLE_KEY_EVENTS WHERE event_type = 'tap' AND length(key_label) = 1
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val board = cursor.getString(0)
                val letter = cursor.getString(1)[0]
                typed.getOrPut(board) { HashSet() }.add(letter)
                if (cursor.getInt(2) != 0) onMergedKeys.getOrPut(board) { HashSet() }.add(letter)
            }
        }
        return typed.mapValues { (board, letters) ->
            PersonalTypingModel.TappedLetters(letters, onMergedKeys[board].orEmpty())
        }
    }

    @Synchronized
    fun upsertTrainingRun(run: TrainingRunRecord) {
        val values = ContentValues().apply {
            put("run_id", run.runId)
            put("started_at_ms", run.startedAtMs)
            if (run.endedAtMs != null) put("ended_at_ms", run.endedAtMs) else putNull("ended_at_ms")
            put("mode", run.mode)
            put("layout_a", run.layoutA)
            put("geometry_a", run.geometryA)
            if (run.layoutB != null) put("layout_b", run.layoutB) else putNull("layout_b")
            if (run.geometryB != null) put("geometry_b", run.geometryB) else putNull("geometry_b")
            put("seed", run.seed)
            put("item_count", run.itemCount)
            put("completed_count", run.completedCount)
            if (run.netWpm != null) put("net_wpm", run.netWpm) else putNull("net_wpm")
            if (run.rawKeyAccPct != null) put("raw_key_acc_pct", run.rawKeyAccPct) else putNull("raw_key_acc_pct")
            if (run.decoderTop1Pct != null) put("decoder_top1_pct", run.decoderTop1Pct) else putNull("decoder_top1_pct")
            if (run.finalWordAccPct != null) put("final_word_acc_pct", run.finalWordAccPct) else putNull("final_word_acc_pct")
            if (run.chipRescuePct != null) put("chip_rescue_pct", run.chipRescuePct) else putNull("chip_rescue_pct")
            put("backspace_taps", run.backspaceTaps)
            put("backspace_repeats", run.backspaceRepeats)
            if (run.summaryJson != null) put("summary_json", run.summaryJson) else putNull("summary_json")
        }
        writableDatabase.insertWithOnConflict(TABLE_TRAINING_RUNS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun insertTrainingResult(result: TrainingResultRecord): Long {
        val values = ContentValues().apply {
            put("run_id", result.runId)
            put("block_index", result.blockIndex)
            put("item_index", result.itemIndex)
            put("layout_id", result.layoutId)
            put("geometry_id", result.geometryId)
            put("target_text", result.targetText)
            put("typed_text", result.typedText)
            if (result.top1Candidate != null) put("top1_candidate", result.top1Candidate)
            if (result.offeredJson != null) put("offered_json", result.offeredJson)
            put("matched_exact", if (result.matchedExact) 1 else 0)
            put("top1_matched", if (result.top1Matched) 1 else 0)
            put("chip_rescued", if (result.chipRescued) 1 else 0)
            if (result.causeCode != null) put("cause_code", result.causeCode)
            put("raw_taps", result.rawTaps)
            put("letter_presses", result.letterPresses)
            put("letter_presses_right", result.letterPressesRight)
            put("backspace_taps", result.backspaceTaps)
            put("backspace_repeats", result.backspaceRepeats)
            put("duration_ms", result.durationMs)
            put("ts_ms", result.tsMs)
        }
        return writableDatabase.insertOrThrow(TABLE_TRAINING_RESULTS, null, values)
    }

    @Synchronized
    fun replaceTrainingKeyStats(runId: String, stats: List<TrainingKeyStatRecord>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_TRAINING_KEY_STATS, "run_id = ?", arrayOf(runId))
            for (s in stats) {
                val values = ContentValues().apply {
                    put("run_id", s.runId)
                    put("layout_id", s.layoutId)
                    put("geometry_id", s.geometryId)
                    put("key_label", s.keyLabel)
                    put("taps", s.taps)
                    put("misses", s.misses)
                    put("backspaces", s.backspaces)
                }
                db.insertOrThrow(TABLE_TRAINING_KEY_STATS, null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun queryRecentTrainingRuns(geometryId: String? = null, limit: Int = 25): List<TrainingRunRecord> {
        val db = readableDatabase
        val out = ArrayList<TrainingRunRecord>()
        val where = if (geometryId != null) "WHERE geometry_a = ? OR geometry_b = ?" else ""
        val args = if (geometryId != null) arrayOf(geometryId, geometryId) else null
        db.rawQuery(
            """
            SELECT run_id, started_at_ms, ended_at_ms, mode, layout_a, geometry_a, layout_b, geometry_b,
                   seed, item_count, completed_count, net_wpm, raw_key_acc_pct, decoder_top1_pct,
                   final_word_acc_pct, chip_rescue_pct, backspace_taps, backspace_repeats, summary_json
            FROM $TABLE_TRAINING_RUNS
            $where
            ORDER BY started_at_ms DESC
            LIMIT ${limit.coerceAtLeast(1)}
            """.trimIndent(),
            args,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TrainingRunRecord(
                        runId = c.getString(0),
                        startedAtMs = c.getLong(1),
                        endedAtMs = if (c.isNull(2)) null else c.getLong(2),
                        mode = c.getString(3),
                        layoutA = c.getString(4),
                        geometryA = c.getString(5),
                        layoutB = if (c.isNull(6)) null else c.getString(6),
                        geometryB = if (c.isNull(7)) null else c.getString(7),
                        seed = c.getLong(8),
                        itemCount = c.getInt(9),
                        completedCount = c.getInt(10),
                        netWpm = if (c.isNull(11)) null else c.getDouble(11),
                        rawKeyAccPct = if (c.isNull(12)) null else c.getDouble(12),
                        decoderTop1Pct = if (c.isNull(13)) null else c.getDouble(13),
                        finalWordAccPct = if (c.isNull(14)) null else c.getDouble(14),
                        chipRescuePct = if (c.isNull(15)) null else c.getDouble(15),
                        backspaceTaps = c.getInt(16),
                        backspaceRepeats = c.getInt(17),
                        summaryJson = if (c.isNull(18)) null else c.getString(18),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun checkpoint(): CheckpointResult {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
            if (!cursor.moveToFirst()) {
                error("PRAGMA wal_checkpoint(TRUNCATE) returned no status row")
            }
            return CheckpointResult(
                busy = cursor.getInt(0),
                logFrames = cursor.getInt(1),
                checkpointedFrames = cursor.getInt(2),
            )
        }
    }

    /**
     * Writes a verified, standalone, WAL-free SQLite snapshot to [snapshotFile], which must not
     * exist yet. The caller owns the file afterwards (and on failure, whatever was written).
     *
     * Must be invoked on `TelemetryRepository`'s single-writer executor so no concurrent write
     * can race with checkpointing or `VACUUM INTO`.
     */
    @Synchronized
    fun exportConsistentSnapshot(snapshotFile: File, requestId: String): SnapshotExportResult {
        check(!snapshotFile.exists()) { "Snapshot target already exists" }
        val db = writableDatabase
        val cp = checkpoint()

        val sqliteVer = db.rawQuery("SELECT sqlite_version()", null).use { c ->
            if (c.moveToFirst()) c.getString(0) else "0.0.0"
        }
        if (supportsVacuumInto(sqliteVer)) {
            val escaped = snapshotFile.absolutePath.replace("'", "''")
            db.execSQL("VACUUM INTO '$escaped'")
        } else {
            val srcFile = File(db.path)
            val walFile = File("${db.path}-wal")
            val walBytes = if (walFile.exists()) walFile.length() else 0L
            requireCompleteCheckpointForCopy(cp, walBytes)
            srcFile.copyTo(snapshotFile)
        }

        val (quickCheck, userVersion, snapStats) = SQLiteDatabase.openDatabase(
            snapshotFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { snapDb ->
            val qc = snapDb.rawQuery("PRAGMA quick_check", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else "empty"
            }
            val uv = snapDb.rawQuery("PRAGMA user_version", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            val stats = TelemetryStats(
                sessionCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_SESSIONS),
                keyEventCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_KEY_EVENTS),
                correctionCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_CORRECTION_EVENTS),
                uiEventCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_UI_EVENTS),
                draftCommitCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_DRAFT_COMMITS),
                feedbackImpressionCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_FEEDBACK_IMPRESSIONS),
                messageRevisionCount = DatabaseUtils.queryNumEntries(snapDb, TABLE_MESSAGE_REVISIONS),
            )
            Triple(qc, uv, stats)
        }
        if (!quickCheck.equals("ok", ignoreCase = true) || userVersion != DB_VERSION) {
            error("Snapshot integrity failed: quick_check=$quickCheck user_version=$userVersion")
        }

        return SnapshotExportResult(
            requestId = requestId,
            sizeBytes = snapshotFile.length(),
            sha256Hex = sha256HexOfFile(snapshotFile),
            userVersion = userVersion,
            stats = snapStats,
        )
    }

    companion object {
        const val DB_NAME = "mcphee_telemetry.db"
        const val DB_VERSION = 9
        const val SESSION_ORIGIN_ORGANIC = "organic"
        const val SESSION_ORIGIN_TRAINER = "trainer"
        const val SESSION_ORIGIN_PLAYGROUND = "playground"
        const val SNAPSHOT_DIR_NAME = "telemetry_snapshots"
        private val SNAPSHOT_REQUEST_ID_RE = Regex("^[A-Za-z0-9_-]{8,64}$")
        private const val TABLE_SESSIONS = "typing_sessions"
        private const val TABLE_KEY_EVENTS = "key_events"
        private const val TOUCH_DOWN_COLUMNS =
            "k.key_changed, k.down_x, k.down_y, k.key_center_x, k.key_center_y, k.key_width_px, k.key_height_px"
        private const val TABLE_CORRECTION_EVENTS = "correction_events"
        private const val TABLE_UI_EVENTS = "ui_events"
        private const val TABLE_DRAFT_COMMITS = "draft_commits"
        private const val TABLE_FEEDBACK_IMPRESSIONS = "feedback_impressions"
        private const val TABLE_MESSAGE_REVISIONS = "message_revisions"
        private const val TABLE_LAYOUT_LINEAGE = "layout_lineage"
        private const val TABLE_TRAINING_RUNS = "training_runs"
        private const val TABLE_TRAINING_RESULTS = "training_results"
        private const val TABLE_TRAINING_KEY_STATS = "training_key_stats"

        fun isValidSnapshotRequestId(requestId: String?): Boolean =
            requestId != null && SNAPSHOT_REQUEST_ID_RE.matches(requestId)

        fun snapshotFileNameForRequest(requestId: String): String {
            require(isValidSnapshotRequestId(requestId)) { "Invalid snapshot request_id" }
            return "telemetry_snapshot_$requestId.db"
        }

        /** The header line that precedes the snapshot bytes in the stream `scripts/pull-telemetry.sh` reads. */
        fun formatSnapshotOkLine(res: SnapshotExportResult): String =
            "SNAPSHOT_OK request_id=${res.requestId} " +
                "v=${res.userVersion} sessions=${res.stats.sessionCount} " +
                "keys=${res.stats.keyEventCount} bytes=${res.sizeBytes} sha256=${res.sha256Hex} " +
                "stale_removed=${res.staleFilesRemoved}"

        internal fun requireCompleteCheckpointForCopy(
            result: CheckpointResult?,
            walFileLengthBytes: Long,
        ) {
            if (result == null) {
                error("Cannot copy pre-3.27 SQLite snapshot: missing WAL checkpoint status")
            }
            if (!result.isComplete) {
                error(
                    "Cannot copy pre-3.27 SQLite snapshot: incomplete WAL checkpoint " +
                        "busy=${result.busy} log=${result.logFrames} checkpointed=${result.checkpointedFrames}",
                )
            }
            if (walFileLengthBytes > 0L) {
                error("Cannot copy pre-3.27 SQLite snapshot: WAL file still holds $walFileLengthBytes uncheckpointed bytes")
            }
        }

        internal fun sha256HexOfFile(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        internal fun supportsVacuumInto(sqliteVersion: String): Boolean {
            val parts = sqliteVersion.trim().split('.')
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: return false
            return major > 3 || (major == 3 && minor >= 27)
        }
    }
}
