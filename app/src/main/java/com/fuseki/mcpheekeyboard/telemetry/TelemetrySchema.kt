package com.fuseki.mcpheekeyboard.telemetry

/**
 * The tables of `mcphee_telemetry.db`, and what each version added to the one before, as plain SQL.
 * `eval/telemetry-schema/v<VERSION>.json` holds the same statements, and
 * `scripts/test_telemetry_schema.py` runs them in real SQLite: every earlier version upgrades to
 * exactly the tables a new installation gets, with its rows kept. A change here needs a new
 * [VERSION] and a new [Step].
 */
object TelemetrySchema {
    const val VERSION = 12

    const val TABLE_SESSIONS = "typing_sessions"
    const val TABLE_KEY_EVENTS = "key_events"
    const val TABLE_CORRECTION_EVENTS = "correction_events"
    const val TABLE_UI_EVENTS = "ui_events"
    const val TABLE_DRAFT_COMMITS = "draft_commits"
    const val TABLE_FEEDBACK_IMPRESSIONS = "feedback_impressions"
    const val TABLE_MESSAGE_REVISIONS = "message_revisions"
    const val TABLE_LAYOUT_LINEAGE = "layout_lineage"
    const val TABLE_TRAINING_RUNS = "training_runs"
    const val TABLE_TRAINING_RESULTS = "training_results"
    const val TABLE_TRAINING_KEY_STATS = "training_key_stats"

    /** A column an older database may lack. */
    data class Column(val table: String, val definition: String) {
        val name: String get() = definition.substringBefore(' ')
    }

    /** What [version] added: first [columns] to tables that were already there, then [statements]. */
    data class Step(
        val version: Int,
        val columns: List<Column> = emptyList(),
        val statements: List<String> = emptyList(),
    )

    private val firstTables = listOf(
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
            training_run_id TEXT,
            entered_text TEXT,
            start_text_len INTEGER,
            entered_text_basis TEXT,
            content_withheld TEXT
        )
        """.trimIndent(),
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
            key_changed INTEGER,
            rule_json TEXT,
            meant_letter TEXT
        )
        """.trimIndent(),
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
            message_id TEXT,
            rule_json TEXT,
            words_in_doubt TEXT
        )
        """.trimIndent(),
    )

    private val firstIndexes = listOf(
        "CREATE INDEX idx_key_events_session_ts ON $TABLE_KEY_EVENTS(session_id, ts_ms)",
        "CREATE INDEX idx_corr_events_session_ts ON $TABLE_CORRECTION_EVENTS(session_id, ts_ms)",
        "CREATE INDEX idx_corr_events_kind ON $TABLE_CORRECTION_EVENTS(kind)",
    )

    val steps: List<Step> = listOf(
        Step(
            version = 2,
            columns = listOf(
                Column(TABLE_SESSIONS, "qwerty_design TEXT"),
                Column(TABLE_SESSIONS, "touch_adapt_mode TEXT"),
                Column(TABLE_KEY_EVENTS, "down_ts_ms INTEGER"),
                Column(TABLE_KEY_EVENTS, "up_ts_ms INTEGER"),
                Column(TABLE_KEY_EVENTS, "duration_ms INTEGER"),
                Column(TABLE_KEY_EVENTS, "down_x REAL"),
                Column(TABLE_KEY_EVENTS, "down_y REAL"),
                Column(TABLE_KEY_EVENTS, "up_x REAL"),
                Column(TABLE_KEY_EVENTS, "up_y REAL"),
                Column(TABLE_KEY_EVENTS, "qwerty_design TEXT"),
                Column(TABLE_KEY_EVENTS, "height_preset TEXT"),
                Column(TABLE_KEY_EVENTS, "touch_adapt_mode TEXT"),
                Column(TABLE_KEY_EVENTS, "word_seq INTEGER"),
                Column(TABLE_KEY_EVENTS, "operation_id TEXT"),
                Column(TABLE_KEY_EVENTS, "survived INTEGER"),
                Column(TABLE_CORRECTION_EVENTS, "operation_id TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "target_operation_id TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "modality TEXT DEFAULT 'android_ime'"),
                Column(TABLE_CORRECTION_EVENTS, "outcome TEXT DEFAULT 'applied'"),
                Column(TABLE_CORRECTION_EVENTS, "error_code TEXT"),
            ),
            statements = listOf(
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
                "CREATE INDEX IF NOT EXISTS idx_corr_events_op_id ON $TABLE_CORRECTION_EVENTS(operation_id)",
                "CREATE INDEX IF NOT EXISTS idx_corr_events_target_op ON $TABLE_CORRECTION_EVENTS(target_operation_id)",
                "CREATE INDEX IF NOT EXISTS idx_ui_events_session_ts ON $TABLE_UI_EVENTS(session_id, ts_ms)",
                "CREATE INDEX IF NOT EXISTS idx_draft_commits_session_ts ON $TABLE_DRAFT_COMMITS(session_id, ts_ms)",
                "CREATE INDEX IF NOT EXISTS idx_key_events_geom ON $TABLE_KEY_EVENTS(qwerty_design, height_preset, id)",
                "CREATE INDEX IF NOT EXISTS idx_key_events_word_seq ON $TABLE_KEY_EVENTS(session_id, word_seq)",
            ),
        ),
        Step(
            version = 3,
            columns = listOf(
                Column(TABLE_SESSIONS, "number_row INTEGER"),
                Column(TABLE_SESSIONS, "slide_enabled INTEGER"),
                Column(TABLE_SESSIONS, "auto_correct_enabled INTEGER"),
                Column(TABLE_SESSIONS, "auto_cap_enabled INTEGER"),
                Column(TABLE_SESSIONS, "kb_width_px INTEGER"),
                Column(TABLE_SESSIONS, "kb_height_px INTEGER"),
                Column(TABLE_SESSIONS, "orientation TEXT"),
                Column(TABLE_KEY_EVENTS, "number_row INTEGER"),
                Column(TABLE_KEY_EVENTS, "key_row INTEGER"),
                Column(TABLE_KEY_EVENTS, "key_col INTEGER"),
                Column(TABLE_KEY_EVENTS, "key_center_x REAL"),
                Column(TABLE_KEY_EVENTS, "key_center_y REAL"),
                Column(TABLE_KEY_EVENTS, "key_width_px REAL"),
                Column(TABLE_KEY_EVENTS, "key_height_px REAL"),
                Column(TABLE_KEY_EVENTS, "merged_chars TEXT"),
                Column(TABLE_KEY_EVENTS, "kb_width_px INTEGER"),
                Column(TABLE_KEY_EVENTS, "kb_height_px INTEGER"),
                Column(TABLE_CORRECTION_EVENTS, "qwerty_design TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "height_preset TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "touch_adapt_mode TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "number_row INTEGER"),
                Column(TABLE_UI_EVENTS, "qwerty_design TEXT"),
            ),
            statements = listOf(
                "CREATE INDEX IF NOT EXISTS idx_corr_events_design ON $TABLE_CORRECTION_EVENTS(qwerty_design, kind)",
                "CREATE INDEX IF NOT EXISTS idx_ui_events_design ON $TABLE_UI_EVENTS(qwerty_design, control_id)",
            ),
        ),
        Step(
            version = 4,
            columns = listOf(
                Column(TABLE_SESSIONS, "message_id TEXT"),
                Column(TABLE_SESSIONS, "haptics_enabled INTEGER"),
                Column(TABLE_SESSIONS, "calibration_ready INTEGER"),
                Column(TABLE_SESSIONS, "calibration_samples INTEGER"),
                Column(TABLE_SESSIONS, "pitch_deg REAL"),
                Column(TABLE_SESSIONS, "roll_deg REAL"),
                Column(TABLE_SESSIONS, "rotation_deg INTEGER"),
                Column(TABLE_SESSIONS, "open_reason TEXT"),
                Column(TABLE_SESSIONS, "close_reason TEXT"),
                Column(TABLE_KEY_EVENTS, "event_mono_ms INTEGER"),
                Column(TABLE_KEY_EVENTS, "gesture_id TEXT"),
                Column(TABLE_KEY_EVENTS, "pointer_id INTEGER"),
                Column(TABLE_KEY_EVENTS, "repeat_index INTEGER"),
                Column(TABLE_KEY_EVENTS, "rollover_release INTEGER"),
                Column(TABLE_KEY_EVENTS, "touch_angle_rad REAL"),
                Column(TABLE_KEY_EVENTS, "touch_major_px REAL"),
                Column(TABLE_KEY_EVENTS, "touch_minor_px REAL"),
                Column(TABLE_KEY_EVENTS, "touch_pressure REAL"),
                Column(TABLE_KEY_EVENTS, "pitch_deg REAL"),
                Column(TABLE_KEY_EVENTS, "roll_deg REAL"),
                Column(TABLE_KEY_EVENTS, "rotation_deg INTEGER"),
                Column(TABLE_KEY_EVENTS, "adapted_active INTEGER"),
                Column(TABLE_KEY_EVENTS, "layer_before TEXT"),
                Column(TABLE_KEY_EVENTS, "tap_token INTEGER"),
                Column(TABLE_CORRECTION_EVENTS, "event_mono_ms INTEGER"),
                Column(TABLE_CORRECTION_EVENTS, "message_id TEXT"),
                Column(TABLE_UI_EVENTS, "event_mono_ms INTEGER"),
                Column(TABLE_UI_EVENTS, "message_id TEXT"),
            ),
            statements = listOf(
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
                    qwerty_design TEXT,
                    base_revision_id INTEGER,
                    prefix_len INTEGER,
                    suffix_len INTEGER
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS idx_feedback_impressions_session ON $TABLE_FEEDBACK_IMPRESSIONS(session_id, rendered_mono_ms)",
                "CREATE INDEX IF NOT EXISTS idx_message_revisions_msg ON $TABLE_MESSAGE_REVISIONS(message_id, id)",
                "CREATE INDEX IF NOT EXISTS idx_key_events_tap_token ON $TABLE_KEY_EVENTS(session_id, tap_token)",
            ),
        ),
        Step(
            version = 5,
            columns = listOf(
                Column(TABLE_DRAFT_COMMITS, "message_id TEXT"),
                Column(TABLE_DRAFT_COMMITS, "outcome TEXT"),
            ),
        ),
        Step(
            version = 6,
            columns = listOf(
                Column(TABLE_SESSIONS, "schema_version INTEGER"),
                Column(TABLE_KEY_EVENTS, "cancel_reason TEXT"),
                Column(TABLE_KEY_EVENTS, "cancel_target_code INTEGER"),
            ),
        ),
        Step(
            version = 7,
            // Earlier rows stay NULL: which revision of their design they were pressed on is not recorded.
            columns = listOf(
                Column(TABLE_KEY_EVENTS, "geometry_id TEXT"),
            ),
            statements = listOf(
                "CREATE INDEX IF NOT EXISTS idx_key_events_geometry_id ON $TABLE_KEY_EVENTS(geometry_id, height_preset, event_type)",
            ),
        ),
        Step(
            version = 8,
            columns = listOf(
                Column(TABLE_SESSIONS, "session_origin TEXT NOT NULL DEFAULT 'organic'"),
                Column(TABLE_SESSIONS, "training_run_id TEXT"),
            ),
            statements = listOf(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_LAYOUT_LINEAGE (
                    recorded_design TEXT PRIMARY KEY,
                    current_layout_id TEXT,
                    disposition TEXT NOT NULL CHECK(disposition IN ('renamed', 'retired'))
                )
                """.trimIndent(),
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
                    backspace_taps INTEGER NOT NULL DEFAULT 0,
                    backspace_repeats INTEGER NOT NULL DEFAULT 0,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    ts_ms INTEGER NOT NULL,
                    letter_presses INTEGER,
                    letter_presses_right INTEGER
                )
                """.trimIndent(),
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
                "CREATE INDEX IF NOT EXISTS idx_sessions_origin ON $TABLE_SESSIONS(session_origin, training_run_id)",
                "CREATE INDEX IF NOT EXISTS idx_training_runs_started ON $TABLE_TRAINING_RUNS(started_at_ms DESC)",
                "CREATE INDEX IF NOT EXISTS idx_training_runs_geom ON $TABLE_TRAINING_RUNS(geometry_a, started_at_ms DESC)",
                "CREATE INDEX IF NOT EXISTS idx_training_results_run ON $TABLE_TRAINING_RESULTS(run_id, block_index, item_index)",
                "CREATE INDEX IF NOT EXISTS idx_training_key_stats_run ON $TABLE_TRAINING_KEY_STATS(run_id, geometry_id)",
            ),
        ),
        Step(
            version = 9,
            // Earlier rows stay NULL: what was entered, why nothing was stored, whether the finger slid
            // from another key, and how many of a drill's presses were letters was not recorded.
            columns = listOf(
                Column(TABLE_SESSIONS, "entered_text TEXT"),
                Column(TABLE_SESSIONS, "start_text_len INTEGER"),
                Column(TABLE_SESSIONS, "entered_text_basis TEXT"),
                Column(TABLE_SESSIONS, "content_withheld TEXT"),
                Column(TABLE_MESSAGE_REVISIONS, "base_revision_id INTEGER"),
                Column(TABLE_MESSAGE_REVISIONS, "prefix_len INTEGER"),
                Column(TABLE_MESSAGE_REVISIONS, "suffix_len INTEGER"),
                Column(TABLE_KEY_EVENTS, "key_changed INTEGER"),
                Column(TABLE_TRAINING_RESULTS, "letter_presses INTEGER"),
                Column(TABLE_TRAINING_RESULTS, "letter_presses_right INTEGER"),
            ),
            statements = listOf(VoiceDictationTable.CREATE),
        ),
        Step(
            version = 10,
            // How the word was chosen that a key or a tapped suggestion ended.
            columns = listOf(
                Column(TABLE_KEY_EVENTS, "rule_json TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "rule_json TEXT"),
            ),
        ),
        Step(
            version = 11,
            // Which letter a tap was meant for. Of earlier rows that is known where the word stayed as typed.
            // And what the recognizer got, what it said about each word, and when it kept the user waiting.
            // Two branches each made a v11 of half of this; the phone never had either.
            columns = listOf(
                Column(TABLE_KEY_EVENTS, "meant_letter TEXT"),
                Column(TABLE_CORRECTION_EVENTS, "words_in_doubt TEXT"),
                Column(VoiceDictationTable.NAME, "mic_open_ms INTEGER"),
                Column(VoiceDictationTable.NAME, "early_ends INTEGER"),
                Column(VoiceDictationTable.NAME, "early_closed_ms INTEGER"),
                Column(VoiceDictationTable.NAME, "insert_ms INTEGER"),
                Column(VoiceDictationTable.NAME, "listed_text INTEGER"),
                Column(VoiceDictationTable.NAME, "listed_mended INTEGER"),
                Column(VoiceDictationTable.NAME, "listed_saved INTEGER"),
                Column(VoiceDictationTable.NAME, "listed_learned INTEGER"),
                Column(VoiceDictationTable.NAME, "word_certainty TEXT"),
                Column(VoiceDictationTable.NAME, "word_start_ms TEXT"),
                Column(VoiceDictationTable.NAME, "other_reading_stretches INTEGER"),
                Column(VoiceDictationTable.NAME, "other_readings INTEGER"),
            ),
            statements = listOf(
                "UPDATE $TABLE_KEY_EVENTS SET meant_letter = lower(key_label) " +
                    "WHERE event_type = 'tap' AND survived = 1 AND key_label GLOB '[A-Za-z]'",
                // With the letter, for the newest presses of each (LearningQueries.letterPresses).
                "DROP INDEX IF EXISTS idx_key_events_geometry_id",
                "CREATE INDEX IF NOT EXISTS idx_key_events_pressed ON " +
                    "$TABLE_KEY_EVENTS(geometry_id, height_preset, event_type, meant_letter)",
            ),
        ),
        BoardTable.step(version = 12),
    )

    /** Everything a new installation runs. */
    val create: List<String> = firstTables + steps.flatMap { it.statements } + firstIndexes
}
