#!/usr/bin/env python3
"""Automated SQLite schema and evaluator tests for scripts/eval-telemetry.py."""

import contextlib
import io
import json
import os
import sqlite3
import tempfile
import unittest
from pathlib import Path

import importlib.util

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
EVAL_PATH = os.path.join(SCRIPT_DIR, "eval-telemetry.py")
MANIFEST_PATH = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "eval", "layout-geometry.json"))

_spec = importlib.util.spec_from_file_location("eval_telemetry", EVAL_PATH)
eval_telemetry = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(eval_telemetry)

import word_evidence  # noqa: E402  (the script puts this folder on the path)


def create_v4_fixture_db(path: str) -> None:
    conn = sqlite3.connect(path)
    conn.execute("PRAGMA user_version = 4")
    conn.executescript(
        """
        CREATE TABLE typing_sessions (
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
            close_reason TEXT
        );
        CREATE TABLE key_events (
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
            tap_token INTEGER
        );
        CREATE TABLE correction_events (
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
        );
        CREATE TABLE ui_events (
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
        );
        CREATE TABLE draft_commits (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            session_id INTEGER NOT NULL,
            ts_ms INTEGER NOT NULL,
            app_package TEXT,
            trigger TEXT NOT NULL,
            text TEXT NOT NULL,
            word_count INTEGER NOT NULL,
            issue_count INTEGER
        );
        CREATE TABLE feedback_impressions (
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
        );
        CREATE TABLE message_revisions (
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
        );
        """
    )

    conn.execute(
        """
        INSERT INTO typing_sessions (
            id, started_at_ms, ended_at_ms, app_package, profile, version_code, git_ref,
            height_preset, qwerty_design, touch_adapt_mode, number_row, slide_enabled,
            auto_correct_enabled, auto_cap_enabled, kb_width_px, kb_height_px, orientation,
            final_text, final_issue_count, message_id, haptics_enabled, calibration_ready,
            calibration_samples, pitch_deg, roll_deg, rotation_deg, open_reason, close_reason
        ) VALUES (
            1, 1700000000000, 1700000010000, 'com.test.app', 'standard', 99, 'abc1234',
            'normal', 'c3_comb_3', 'off', 0, 1, 1, 1, 1080, 720, 'portrait',
            'hello SECRET_SAMPLE_WORD', 0, 'msg_1', 1, 0, 0, 48.0, -3.5, 0, 'field_start', 'view_finish'
        )
        """
    )

    # 6 surviving taps on c3_comb_3 with consistent monotonic clock, plus 1 wall-only boundary to verify clk_skip!
    mono = 50_000
    for i in range(6):
        conn.execute(
            """
            INSERT INTO key_events (
                session_id, ts_ms, event_type, key_code, key_label, canonical_x, canonical_y,
                down_ts_ms, up_ts_ms, duration_ms, down_x, down_y, up_x, up_y,
                qwerty_design, height_preset, key_row, key_col, key_center_x, key_center_y,
                key_width_px, key_height_px, merged_chars, kb_width_px, kb_height_px,
                word_seq, survived, event_mono_ms, gesture_id, pointer_id, repeat_index,
                rollover_release, touch_angle_rad, touch_major_px, touch_minor_px,
                touch_pressure, pitch_deg, roll_deg, rotation_deg, adapted_active, layer_before, tap_token
            ) VALUES (
                1, ?, 'tap', 119, 'w', 0.55, 0.02,
                ?, ?, 65, 65.0, 45.0, 66.0, 45.0,
                'c3_comb_3', 'normal', 0, 0, 60.0, 45.0,
                120.0, 140.0, 'qw', 1080, 720,
                1, 1, ?, 'g_1', 0, 0,
                ?, -0.25, 48.0, 36.0,
                0.65, 48.0, -3.5, 0, 0, 'QWERTY', ?
            )
            """,
            (1700000000000 + i * 200, mono + i * 200, mono + i * 200 + 65, mono + i * 200 + 65, 1 if i == 2 else 0, i + 1),
        )
    # Wall-only boundary (missing down_ts_ms and event_mono_ms) right after a mono tap -> must increment clk_skip!
    conn.execute(
        """
        INSERT INTO key_events (
            session_id, ts_ms, event_type, key_code, key_label, qwerty_design, height_preset
        ) VALUES (1, 1700000001500, 'boundary', -3, ' ', 'c3_comb_3', 'normal')
        """
    )

    # Auto-correct (applied, kept) + manual suggestion accept & revert (must NOT count as auto-correct revert!).
    conn.execute(
        """
        INSERT INTO correction_events (
            session_id, ts_ms, kind, before_word, after_word, context_before, offered_json,
            chosen_rank, latency_ms, operation_id, outcome, qwerty_design, height_preset, event_mono_ms, message_id
        ) VALUES (
            1, 1700000002000, 'auto_correct', 'teh', 'the', 'SECRET_CTX_SNIPPET', '["the"]',
            0, 4, 'ac_1', 'applied', 'c3_comb_3', 'normal', 52000, 'msg_1'
        )
        """
    )
    conn.execute(
        """
        INSERT INTO correction_events (
            session_id, ts_ms, kind, before_word, after_word, context_before, offered_json,
            chosen_rank, latency_ms, operation_id, outcome, qwerty_design, height_preset, event_mono_ms, message_id
        ) VALUES (
            1, 1700000003000, 'tap_suggestion_accepted', 'SECRET_BEFORE', 'SECRET_AFTER', 'SECRET_CTX_2', '["SECRET_AFTER"]',
            1, 410, 'ts_1', 'applied', 'c3_comb_3', 'normal', 53000, 'msg_1'
        )
        """
    )
    conn.execute(
        """
        INSERT INTO correction_events (
            session_id, ts_ms, kind, before_word, after_word, operation_id, target_operation_id,
            outcome, qwerty_design, height_preset, event_mono_ms, message_id
        ) VALUES (
            1, 1700000003500, 'suggestion_reverted', 'SECRET_AFTER', 'SECRET_BEFORE', 'rv_1', 'ts_1',
            'applied', 'c3_comb_3', 'normal', 53500, 'msg_1'
        )
        """
    )

    # Feedback impression with viewport clipping (2 visible out of 3 rendered)
    conn.execute(
        """
        INSERT INTO feedback_impressions (
            session_id, message_id, ts_ms, input_generation, trigger_mono_ms, computed_mono_ms,
            rendered_mono_ms, compute_ms, render_latency_ms, dwell_ms, qwerty_design, active_word,
            visible_lower_json, all_lower_json, visible_upper_json, issue_count, lower_viewport_px, outcome
        ) VALUES (
            1, 'msg_1', 1700000002500, 7, 52000, 52008, 52020, 8, 20, 410, 'c3_comb_3', 'hel',
            '["help","hello"]', '["held","help","hello"]', '["teh->the"]', 1, 900, 'accepted'
        )
        """
    )

    # Message revisions with 1 clean and 1 shadow-diverged check
    conn.execute(
        """
        INSERT INTO message_revisions (
            session_id, message_id, ts_ms, event_mono_ms, reason, caret_start, caret_end,
            text_len, text, issue_count, shadow_diverged, qwerty_design
        ) VALUES (
            1, 'msg_1', 1700000004000, 54000, 'analyze', 5, 5, 5, 'hello', 0, 0, 'c3_comb_3'
        )
        """
    )
    conn.execute(
        """
        INSERT INTO message_revisions (
            session_id, message_id, ts_ms, event_mono_ms, reason, caret_start, caret_end,
            text_len, text, issue_count, shadow_diverged, qwerty_design
        ) VALUES (
            1, 'msg_1', 1700000005000, 55000, 'analyze', 10, 10, 10, 'hello test', 0, 1, 'c3_comb_3'
        )
        """
    )

    conn.commit()
    conn.close()


class EvalTelemetryTests(unittest.TestCase):
    def test_geometry_manifest_covers_all_16_designs(self):
        self.assertTrue(os.path.exists(MANIFEST_PATH), f"Missing {MANIFEST_PATH}")
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        for required in (
            "c1_comb_1",
            "c2_comb_2",
            "c3_comb_3",
            "c3s_rare_super",
            "c4_comb_4",
            "c6_comb_6",
            "c8_comb_8",
            "r1_big8_quasi",
            "r2_merged_qwerty",
            "r3_split_qwerty",
            "r4_kalq",
            "r5_ernest_split",
            "a1_inverted_t",
            "a2_nav_strip",
            "a3_one_handed",
            "classic",
        ):
            self.assertIn(required, centers)
            self.assertEqual(26, len(centers[required]), f"{required} missing letters")

    def test_v4_evaluator_aggregate_privacy_clocks_and_new_sections(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "v4.db")
            create_v4_fixture_db(db_path)

            # 1. Default run MUST be aggregate-only (zero leaked raw strings!)
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc)
            out = buf.getvalue()
            self.assertIn("schema v4, PRAGMA user_version=4", out)
            self.assertIn("Auto-correct causal survival (linked v2+): 1/1 (100.0%)", out)
            self.assertIn("clk_skip=1", out)
            self.assertIn("UI Feedback Effectiveness (v4)", out)
            self.assertIn("Viewport clipped: 1/1 (100.0%)", out)
            self.assertIn("Message Progression & Shadow Integrity (v4)", out)
            self.assertIn("shadow_diverged=1/2 (50.0%)", out)
            self.assertIn("Physical Touch & Phone Posture (v4)", out)
            self.assertIn("pitch med=+48.0deg", out)
            self.assertNotIn("SECRET_BEFORE", out)
            self.assertNotIn("SECRET_AFTER", out)
            self.assertNotIn("SECRET_CTX_2", out)

            # 2. Explicit --show-samples prints raw mined cases when requested.
            buf_samples = io.StringIO()
            with contextlib.redirect_stdout(buf_samples):
                rc2 = eval_telemetry.analyze(db_path, None, show_samples=True, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc2)
            out2 = buf_samples.getvalue()
            self.assertIn("SECRET_BEFORE", out2)
            self.assertIn("SECRET_AFTER", out2)


    def test_v5_draft_commits_report_message_identity_and_send_outcomes(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "v5.db")
            create_v4_fixture_db(db_path)
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA user_version = 5")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN message_id TEXT")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN outcome TEXT")
            rows = [
                (1, 1000, "enter_send", "SECRET_DRAFT one", 2, "msg_a", "editor_rejected"),
                (1, 2000, "session_close_unsent", "SECRET_DRAFT one", 2, "msg_a", None),
                (1, 3000, "enter_send", "SECRET_DRAFT two", 2, "msg_b", "applied"),
            ]
            conn.executemany(
                "INSERT INTO draft_commits (session_id, ts_ms, trigger, text, word_count, message_id, outcome) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                rows,
            )
            conn.commit()
            conn.close()

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc)
            out = buf.getvalue()
            self.assertIn("schema v5, PRAGMA user_version=5", out)
            self.assertIn("messages=2 (rows with message_id 3/3;", out)
            self.assertIn("enter_send outcomes: editor_rejected=1, applied=1", out)
            self.assertNotIn("SECRET_DRAFT", out)

    def test_v6_press_cancels_report_reason_key_ending_and_share(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "v6.db")
            create_v4_fixture_db(db_path)
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA user_version = 6")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN message_id TEXT")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN outcome TEXT")
            conn.execute("ALTER TABLE typing_sessions ADD COLUMN schema_version INTEGER")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_reason TEXT")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_target_code INTEGER")
            conn.execute("UPDATE typing_sessions SET schema_version = 6 WHERE id = 1")
            # An older session (no schema_version) whose Enter sends must not count toward the share.
            conn.execute(
                "INSERT INTO typing_sessions (id, started_at_ms, profile, version_code, git_ref, height_preset) "
                "VALUES (2, 1690000000000, 'standard', 90, 'old', 'normal')"
            )
            conn.execute(
                "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, down_ts_ms, up_ts_ms) "
                "VALUES (2, 1690000000100, 'enter', -2, '\n', 10, 20)"
            )
            rows = [
                # (event_type, key_code, label, down, up, duration, reason, target)
                ("press_cancel", -2, "Send", 60_000, 60_090, 90, "left_key", -11),
                ("enter", -2, "\n", 60_390, 60_450, 60, None, None),
                ("press_cancel", -2, "Send", 61_000, 61_200, 200, "released_off_key", None),
                ("tap", 97, "a", 61_500, 61_560, 60, None, None),
                ("enter", -2, "\n", 62_000, 62_060, 60, None, None),
                ("enter", -2, "\n", 63_000, 63_060, 60, None, None),
            ]
            conn.executemany(
                "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, down_ts_ms, up_ts_ms, "
                "duration_ms, repeat_index, cancel_reason, cancel_target_code) VALUES (1, 1700000006000, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                rows,
            )
            conn.commit()
            conn.close()

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc)
            out = buf.getvalue()
            self.assertIn("schema v6, PRAGMA user_version=6", out)
            self.assertIn("Cancelled Key Presses (v6; sessions that record them: 1/2)", out)
            self.assertIn("press_cancel rows: 2 | reasons: left_key=1, released_off_key=1", out)
            self.assertIn("ENTER: cancelled=2, typed=3 -> cancelled share 2/5 (40.0%)", out)
            self.assertIn("ended on: RIGHT=1, no key=1", out)
            self.assertIn("next key event typed the same key: 1/2 (50.0%), median gap 300ms (n=1)", out)

    def test_v6_cancel_shares_count_held_keys_once_and_match_gesture_populations(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "v6_pop.db")
            create_v4_fixture_db(db_path)
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA user_version = 6")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN message_id TEXT")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN outcome TEXT")
            conn.execute("ALTER TABLE typing_sessions ADD COLUMN schema_version INTEGER")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_reason TEXT")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_target_code INTEGER")
            conn.execute("UPDATE typing_sessions SET schema_version = 6 WHERE id = 1")
            rows = [
                # (event_type, key_code, label, gesture_id, repeat_index, reason)
                ("press_cancel", -1, "\u232b", "g_bk_cancel", 0, "system_cancel"),
                # A held Backspace writes only repeats 1..3 under one gesture: one typed press.
                ("backspace", -1, "", "g_bk_held", 1, None),
                ("backspace", -1, "", "g_bk_held", 2, None),
                ("backspace", -1, "", "g_bk_held", 3, None),
                ("press_cancel", 0, "", "g_slide_cancel", 0, "system_cancel_swipe"),
            ]
            rows += [("swipe", 0, "word", f"g_slide_{i}", 0, None) for i in range(9)]
            rows += [
                ("press_cancel", 101, "e", "g_lp_cancel", 0, "system_cancel_long_press"),
                ("long_press", 233, "\u00e9", "g_lp_ok", 0, None),
            ]
            conn.executemany(
                "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, gesture_id, repeat_index, "
                "cancel_reason) VALUES (1, 1700000006000, ?, ?, ?, ?, ?, ?)",
                rows,
            )
            conn.commit()
            conn.close()

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc)
            out = buf.getvalue()
            self.assertIn("DELETE: cancelled=1, typed=1 -> cancelled share 1/2 (50.0%)", out)
            self.assertIn("slide trace: cancelled=1, completed traces=9 -> cancelled share 1/10 (10.0%)", out)
            self.assertIn("next key event was a slide trace: 1/1 (100.0%)", out)
            self.assertIn("long-press popup on 'e': cancelled=1, cancelled share n/a", out)
            self.assertIn("next key event was a long press: 1/1 (100.0%)", out)

    def test_v7_canonical_bias_counts_only_taps_on_the_current_layout_revision(self):
        current = eval_telemetry.load_geometry_ids(MANIFEST_PATH)["a2_nav_strip"]
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        ex, ey = centers["a2_nav_strip"]["e"]
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "v7.db")
            create_v4_fixture_db(db_path)
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA user_version = 7")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN message_id TEXT")
            conn.execute("ALTER TABLE draft_commits ADD COLUMN outcome TEXT")
            conn.execute("ALTER TABLE typing_sessions ADD COLUMN schema_version INTEGER")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_reason TEXT")
            conn.execute("ALTER TABLE key_events ADD COLUMN cancel_target_code INTEGER")
            conn.execute("ALTER TABLE key_events ADD COLUMN geometry_id TEXT")
            # Six presses on today's A2, 0.1 right of `e`; seven elsewhere: an earlier A2 revision and unrecorded.
            rows = [(ex + 0.1, current)] * 6 + [(ex + 0.6, "a2_nav_strip:0000000000000000")] * 4 + [(ex + 0.6, None)] * 3
            conn.executemany(
                "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, canonical_x, canonical_y, "
                "qwerty_design, height_preset, geometry_id) VALUES (1, 1700000007000, 'tap', 101, 'e', ?, ?, 'a2_nav_strip', 'tall', ?)",
                [(x, ey, gid) for x, gid in rows],
            )
            conn.commit()
            conn.close()

            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH)
            self.assertEqual(0, rc)
            out = buf.getvalue()
            self.assertIn("schema v7, PRAGMA user_version=7", out)
            self.assertIn("a2_nav_strip/tall=7", out)
            self.assertIn("--- Per-Key Touch Bias [a2_nav_strip / tall] (canonical key units, current layout revision", out)
            self.assertIn("'e': n=  6  mean_dx=+0.100", out)

    def test_the_aim_on_a_board_without_rows_is_measured_from_the_file_in_the_recording(self):
        def file(e_at: float) -> str:
            return json.dumps({"id": "free_e", "keys": [{"x": e_at, "y": 1.0, "letters": "e"}, {"x": 0.8, "y": 3.0, "does": "space"}]})

        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "free.db")
            conn = sqlite3.connect(db_path)
            for sql in json.loads(Path(SCRIPT_DIR, "..", "eval", "telemetry-schema", "v12.json").read_text())["create"]:
                conn.execute(sql)
            conn.execute("PRAGMA user_version = 12")
            conn.execute("INSERT INTO typing_sessions (id, started_at_ms, field_id, input_type, profile, version_code, git_ref, height_preset) "
                         "VALUES (1, 1700000000000, 0, 0, 'standard', 300, 'new', 'tall')")
            # Six presses on the keys as they stand now, 0.1 units right of `e`, and four from before it was moved.
            for geometry_id, e_at, x, presses in (("b1:1", 0.3, 3.6, 4), ("b1:2", 0.5, 5.1, 6)):
                conn.execute("INSERT INTO boards VALUES (?, 1700000000000, ?)", (geometry_id, file(e_at)))
                conn.executemany(
                    "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, canonical_x, canonical_y, "
                    "qwerty_design, height_preset, geometry_id) VALUES (1, 1700000007000, 'tap', 101, 'e', ?, 1.25, 'free_e', 'tall', ?)",
                    [(x, geometry_id)] * presses)
            conn.commit()
            conn.close()
            out = self._report(db_path)
        self.assertNotIn("WARNING", out)
        self.assertIn("earlier or unrecorded revision of their layout: free_e/tall=4", out)
        self.assertIn("'e': n=  6  mean_dx=+0.100  mean_dy=+0.000", out)

    def _v7_db_with_taps(self, tmp: str, rows: list[tuple[int, float, str | None]], with_origin: bool) -> str:
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        _, ey = centers["a2_nav_strip"]["e"]
        db_path = os.path.join(tmp, "v8.db" if with_origin else "v7.db")
        create_v4_fixture_db(db_path)
        conn = sqlite3.connect(db_path)
        conn.execute(f"PRAGMA user_version = {8 if with_origin else 7}")
        conn.execute("ALTER TABLE draft_commits ADD COLUMN message_id TEXT")
        conn.execute("ALTER TABLE draft_commits ADD COLUMN outcome TEXT")
        conn.execute("ALTER TABLE typing_sessions ADD COLUMN schema_version INTEGER")
        conn.execute("ALTER TABLE key_events ADD COLUMN cancel_reason TEXT")
        conn.execute("ALTER TABLE key_events ADD COLUMN cancel_target_code INTEGER")
        conn.execute("ALTER TABLE key_events ADD COLUMN geometry_id TEXT")
        if with_origin:
            conn.execute("ALTER TABLE typing_sessions ADD COLUMN session_origin TEXT NOT NULL DEFAULT 'organic'")
            conn.execute("ALTER TABLE typing_sessions ADD COLUMN training_run_id TEXT")
            conn.execute(
                "INSERT INTO typing_sessions (id, started_at_ms, profile, version_code, git_ref, height_preset, "
                "session_origin, training_run_id) VALUES (2, 1700000008000, 'standard', 147, 'new', 'tall', 'trainer', 'run1')"
            )
        conn.executemany(
            "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, canonical_x, canonical_y, "
            "qwerty_design, height_preset, geometry_id) VALUES (?, 1700000007000, 'tap', 101, 'e', ?, ?, 'a2_nav_strip', 'tall', ?)",
            [(sid, x, ey, gid) for sid, x, gid in rows],
        )
        conn.commit()
        conn.close()
        return db_path

    def _report(self, db_path: str, origin: str = "organic") -> str:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            rc = eval_telemetry.analyze(db_path, None, show_samples=False, manifest_path=MANIFEST_PATH, origin=origin)
        self.assertEqual(0, rc)
        return buf.getvalue()

    def test_presses_recorded_under_the_build_134_layout_id_count_as_the_current_revision(self):
        current = eval_telemetry.load_geometry_ids(MANIFEST_PATH)["a2_nav_strip"]
        digest = current.split(":", 1)[1]
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        ex, _ = centers["a2_nav_strip"]["e"]
        # Build 134 named the same geometry `a2_nav_strip:<digest>`; another digest is another revision.
        rows = [(1, ex + 0.1, current)] * 3 + [(1, ex + 0.1, f"a2_nav_strip:{digest}")] * 3
        rows += [(1, ex + 0.6, "a2_nav_strip:0000000000000000")] * 4
        with tempfile.TemporaryDirectory() as tmp:
            out = self._report(self._v7_db_with_taps(tmp, rows, with_origin=False))
        self.assertIn("schema v7, PRAGMA user_version=7", out)
        self.assertIn("a2_nav_strip/tall=4", out)
        self.assertIn("'e': n=  6  mean_dx=+0.100", out)
        self.assertEqual("g1:" + digest, eval_telemetry.current_form_geometry_id(f"c16_astra_c:{digest}", {"c16_astra_c"}))
        self.assertEqual("x_unknown:" + digest, eval_telemetry.current_form_geometry_id("x_unknown:" + digest, {"c16_astra_c"}))
        self.assertIsNone(eval_telemetry.current_form_geometry_id(None, {"c16_astra_c"}))

    def test_v8_reports_trainer_sessions_apart_from_ordinary_typing(self):
        current = eval_telemetry.load_geometry_ids(MANIFEST_PATH)["a2_nav_strip"]
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        ex, _ = centers["a2_nav_strip"]["e"]
        rows = [(1, ex + 0.1, current)] * 6 + [(2, ex + 0.5, current)] * 7
        with tempfile.TemporaryDirectory() as tmp:
            db_path = self._v7_db_with_taps(tmp, rows, with_origin=True)
            organic = self._report(db_path)
            trainer = self._report(db_path, origin="trainer")
        self.assertIn("schema v8, PRAGMA user_version=8", organic)
        self.assertIn("Session origin: organic (1/2 sessions); all origins: organic=1, trainer=1, playground=0", organic)
        self.assertIn("'e': n=  6  mean_dx=+0.100", organic)
        self.assertNotIn("mean_dx=+0.500", organic)
        self.assertIn("Session origin: trainer (1/2 sessions)", trainer)
        self.assertIn("'e': n=  7  mean_dx=+0.500", trainer)
        with self.assertRaises(ValueError):
            eval_telemetry.analyze("unused.db", None, origin="drill")

    def test_sessions_typed_in_this_app_are_playground_even_when_tagged_organic(self):
        current = eval_telemetry.load_geometry_ids(MANIFEST_PATH)["a2_nav_strip"]
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        ex, _ = centers["a2_nav_strip"]["e"]
        rows = [(1, ex + 0.1, current)] * 6 + [(3, ex + 0.4, current)] * 5
        for with_origin in (False, True):
            with tempfile.TemporaryDirectory() as tmp:
                db_path = self._v7_db_with_taps(tmp, rows, with_origin=with_origin)
                conn = sqlite3.connect(db_path)
                # Typed in this app before v8: migration tagged it organic (or there is no tag at all).
                conn.execute(
                    "INSERT INTO typing_sessions (id, started_at_ms, app_package, profile, version_code, git_ref, height_preset) "
                    "VALUES (3, 1700000009000, ?, 'standard', 120, 'old', 'tall')",
                    (word_evidence.OWN_PACKAGE,),
                )
                conn.commit()
                conn.close()
                organic = self._report(db_path)
                playground = self._report(db_path, origin="playground")
            self.assertIn("playground=1", organic)
            self.assertIn("'e': n=  6  mean_dx=+0.100", organic)
            self.assertNotIn("mean_dx=+0.400", organic)
            self.assertIn("'e': n=  5  mean_dx=+0.400", playground)

    def test_the_report_knows_the_tables_of_every_version_in_use(self):
        for path in Path(SCRIPT_DIR, "..", "eval", "telemetry-schema").glob("v*.json"):
            schema = json.loads(path.read_text())
            with self.subTest(version=schema["version"]), tempfile.TemporaryDirectory() as tmp:
                db_path = os.path.join(tmp, "new.db")
                conn = sqlite3.connect(db_path)
                for sql in schema["create"]:
                    conn.execute(sql)
                conn.execute(f"PRAGMA user_version = {schema['version']}")
                conn.commit()
                conn.close()
                self.assertIn(f"schema v{schema['version']}, PRAGMA user_version={schema['version']}", self._report(db_path))

    def test_dictations_say_how_many_of_them_a_figure_comes_from(self):
        schema = json.loads(Path(SCRIPT_DIR, "..", "eval", "telemetry-schema", "v11.json").read_text())
        dictations = [
            dict(session_id=1, operation_id="voice_a", listening_ms=6000, first_word_ms=2250, word_count=7, unconfirmed_words=2, outcome="applied",
                 mic_open_ms=250, early_ends=2, early_closed_ms=300, insert_ms=400, listed_text=3, listed_mended=0,
                 listed_saved=1, listed_learned=0, word_certainty="2540050",
                 word_start_ms="[450,1150,1550,null,null,65950,null]", other_reading_stretches=1, other_readings=2),
            # Recorded by a build before v11, outside any session.
            dict(session_id=None, operation_id="voice_b", listening_ms=2000, first_word_ms=900, word_count=5,
                 unconfirmed_words=0, outcome="applied"),
            dict(session_id=None, listening_ms=2000, word_count=0, unconfirmed_words=0, outcome="no_words"),
            # The microphone never opened, for a recognizer that got no list.
            dict(session_id=1, operation_id="voice_c", listening_ms=0, word_count=0, unconfirmed_words=0, outcome="error", early_ends=0,
                 early_closed_ms=0, listed_text=0, listed_mended=0, listed_saved=0, listed_learned=0, word_certainty="",
                 word_start_ms="[]"),
            # Words taken from storage, whose times nobody knows.
            dict(session_id=1, operation_id="voice_d", word_count=3, unconfirmed_words=0, outcome="canceled", word_certainty="000",
                 word_start_ms="[null,null,null]"),
            # Cancelled, shown again and inserted; and one that went on after it was cancelled.
            dict(session_id=1, operation_id="voice_e", listening_ms=3000, first_word_ms=800, word_count=6, unconfirmed_words=1,
                 outcome="canceled", listed_text=2, listed_mended=0, listed_saved=0, listed_learned=0, word_certainty="555550",
                 word_start_ms="[1,2,3,4,5,null]"),
            dict(session_id=1, operation_id="voice_f", listening_ms=1000, first_word_ms=700, word_count=2, unconfirmed_words=0,
                 outcome="canceled", word_certainty="55", word_start_ms="[1,2]"),
            dict(session_id=1, operation_id="voice_f", word_count=4, unconfirmed_words=0, outcome="applied", word_certainty="0055",
                 word_start_ms="[null,null,null,null]"),
        ]
        commits = [("voice_a", "applied"), ("voice_b", "unverified"), ("voice_x", "no_op"), ("voice_e", "applied"), ("voice_f", "applied"),
                   ("voice_again", "applied")]
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "dictated.db")
            conn = sqlite3.connect(db_path)
            for sql in schema["create"]:
                conn.execute(sql)
            conn.execute(
                "INSERT INTO typing_sessions (id, started_at_ms, profile, version_code, git_ref, height_preset) "
                "VALUES (1, 1700000000000, 'standard', 200, 'new', 'tall')"
            )
            for row in dictations:
                row = {"char_count": 0, "segment_count": 0, "qwerty_design": "slide_test", **row}
                conn.execute(
                    f"INSERT INTO voice_dictations ({', '.join(row)}) VALUES ({', '.join('?' * len(row))})", tuple(row.values())
                )
            conn.executemany(
                "INSERT INTO correction_events (session_id, ts_ms, kind, operation_id, outcome) VALUES (1, 1700000001000, 'voice_commit', ?, ?)", commits
            )
            conn.commit()
            conn.close()
            out = self._report(db_path)
            self.assertNotIn("Dictations", self._report(db_path, origin="trainer"))
        self.assertIn("""
Dictations: 7 in 8 rows, 4 of them in a field in the end | rows by outcome: applied=3, canceled=3, no_words=1, error=1 | words: 25, never confirmed: 3
  Listening      : n=6/8, med=2000ms, p95=5250ms
  First words    : n=4/8, med=850ms, p95=2047ms
  Microphone open: n=1/8, med=250ms, p95=250ms
  Insert to text : n=1/8, med=400ms, p95=400ms
  Ended by itself: n=2/8, 2 times in 1 dictations, microphone closed for 300ms
  Words listed   : n=3/8, med text=2, mended=0, saved=0, learned=0, none at all: 1
  Certainty      : n=6/8, words rated: 13/22 (59.1%), 1=0, 2=1, 3=0, 4=1, 5=11
  Word times     : n=6/8, words timed: 11/22 (50.0%)
  Other readings : n=1/8, 2 in 1 stretches
""", out)

    def test_presses_that_slid_from_another_key_are_left_out_of_aim_figures(self):
        with tempfile.TemporaryDirectory() as tmp:
            db_path = self._v7_db_with_taps(tmp, [], with_origin=True)
            conn = sqlite3.connect(db_path)
            conn.execute("PRAGMA user_version = 9")
            conn.execute("ALTER TABLE key_events ADD COLUMN key_changed INTEGER")
            # `e` is painted at 210..290 and its neighbour `r` at 310..390, both 80 px tall around y=200.
            boxes = {"e": (0, 2, 250.0), "r": (0, 3, 350.0)}

            def press(label: str, down_x: float, down_y: float, key_changed: int | None, event: str = "tap") -> None:
                row, col, center = boxes[label]
                conn.execute(
                    "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, down_x, down_y, up_x, up_y, "
                    "qwerty_design, height_preset, layout, key_row, key_col, key_center_x, key_center_y, key_width_px, "
                    "key_height_px, kb_width_px, kb_height_px, key_changed) VALUES (1, 1700000007000, ?, ?, ?, ?, ?, "
                    "?, ?, 'slide_test', 'tall', 'QWERTY', ?, ?, ?, 200.0, 80.0, 80.0, 1000, 700, ?)",
                    (event, ord(label), label, down_x, down_y, center, 200.0, row, col, center, key_changed),
                )

            for _ in range(6):
                press("e", 254.0, 200.0, 0)
                press("r", 350.0, 200.0, None)
            # In the gap beside the key, and below the last row: near misses, which are aim.
            press("r", 302.0, 200.0, None)
            press("r", 350.0, 248.0, None)
            # Went down on `e` and slid onto `r`: said so by the row (v9), shown by `e`'s box (older).
            press("r", 254.0, 200.0, 1)
            press("r", 254.0, 200.0, None)
            press("r", 270.0, 220.0, None)
            # The same slides, but cancelled: they typed nothing.
            press("r", 254.0, 200.0, 1, event="press_cancel")
            press("r", 254.0, 200.0, None, event="press_cancel")
            conn.commit()
            conn.close()
            out = self._report(db_path)
        self.assertIn("schema v9, PRAGMA user_version=9", out)
        self.assertIn(
            "slid onto the one they typed: 3 (recorded since v9: 1; before v9, shown by a touch-down inside another "
            "key's box: 2)",
            out,
        )
        self.assertIn("'r': n=  8  dx/w=-0.075  dy/h=+0.075", out)
        self.assertIn("'e': n=  6  dx/w=+0.050  dy/h=+0.000", out)

    def test_every_design_names_its_layout_revision(self):
        with open(MANIFEST_PATH, "r", encoding="utf-8") as f:
            manifest = json.load(f)
        canonical_ids = {d: spec["geometryId"] for d, spec in manifest["designs"].items()}
        ids = eval_telemetry.load_geometry_ids(MANIFEST_PATH)
        _, centers, _ = eval_telemetry.load_geometry_manifest(MANIFEST_PATH)
        for design, gid in canonical_ids.items():
            self.assertIn(design, centers)
            self.assertTrue(gid.startswith("g1:"), gid)
        self.assertEqual(len(canonical_ids), len(set(canonical_ids.values())))
        # Renamed legacy aliases resolve to the same geometry-only id as their canonical design.
        self.assertEqual(ids["qwerty_nav"], ids["a2_nav_strip"])
        self.assertEqual(ids["compact_16_astra"], ids["c16_astra_c"])

    def test_key_code_names_come_from_the_kotlin_manifest(self):
        names = eval_telemetry.load_key_code_names(MANIFEST_PATH)
        self.assertEqual("ENTER", names[-2])
        self.assertEqual("RIGHT", names[-11])
        self.assertEqual("'a'", eval_telemetry.key_code_name(ord("A"), names))
        self.assertEqual("no key", eval_telemetry.key_code_name(None, names))


class TypingSpeedTests(unittest.TestCase):
    """Speed by layout, from sessions that type synthetic text with one key event every 200 ms."""

    TEXT = "the quick brown fox jumps"  # 25 characters, so 24 gaps of 200 ms

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.db_path = os.path.join(tmp.name, "speed.db")
        create_v4_fixture_db(self.db_path)
        self.conn = sqlite3.connect(self.db_path)
        self.addCleanup(self.conn.close)
        # The fixture's own session (7 key events) is always left out.
        self.conn.execute("CREATE TABLE layout_lineage (recorded_design TEXT, current_layout_id TEXT, disposition TEXT)")
        self.conn.executemany("INSERT INTO layout_lineage VALUES (?, ?, ?)", [
            ("classic", "qwerty_classic", "renamed"), ("r4_kalq", None, "retired")])

    @staticmethod
    def typed(text: str) -> list[tuple]:
        return [("boundary", " ") if ch == " " else ("tap", ch) for ch in text]

    def session(self, events: list[tuple], design: str = "qwerty_classic", build: int = 190, survived: int | None = 1) -> None:
        """An event is (key event, label[, layout]), (correction, before, after, outcome) or ("pause", ms)."""
        sid = self.conn.execute(
            "INSERT INTO typing_sessions (started_at_ms, app_package, profile, version_code, git_ref, height_preset, "
            "qwerty_design) VALUES (1700000100000, 'com.test.app', 'standard', ?, 'x', 'tall', ?)", (build, design)).lastrowid
        now = 1700000100000
        for event in events:
            if event[0] == "pause":
                now += event[1]
            elif len(event) == 4:
                self.conn.execute("INSERT INTO correction_events (session_id, ts_ms, kind, before_word, after_word, outcome) "
                                  "VALUES (?, ?, ?, ?, ?, ?)", (sid, now, *event))
            else:
                self.conn.execute(
                    "INSERT INTO key_events (session_id, ts_ms, event_type, key_code, key_label, qwerty_design, "
                    "height_preset, survived) VALUES (?, ?, ?, 101, ?, ?, 'tall', ?)",
                    (sid, now, event[0], event[1], event[2] if len(event) == 3 else design, survived))
                now += 200
        self.conn.commit()

    def report(self) -> str:
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            self.assertEqual(0, eval_telemetry.analyze(self.db_path, None, manifest_path=MANIFEST_PATH))
        return buf.getvalue()

    def test_speed_is_the_text_produced_over_the_time_typing(self):
        self.session([
            *self.typed(self.TEXT),
            ("auto_correct", "teh", "then", "applied"),
            ("auto_correct", "teh", "thenceforth", "aborted"),  # changed nothing
            ("pause", 10_000), *[("backspace", "")] * 5,
        ])
        # 25 + 1 - 5 characters in 24 x 0.2 s, 2 s of the pause and 4 x 0.2 s: 21 / 5 / (7.6 / 60).
        self.assertIn("[qwerty_classic] 33.2 wpm (no range from one session) | sessions=1, minutes=0.1 | "
                      "deleting=36.8% of the time", self.report())

    def test_speed_does_not_depend_on_whether_taps_survived(self):
        for design, survived in (("qwerty_classic", 1), ("compact_16_astra", 0), ("compact_14_vowel", None)):
            self.session(self.typed(self.TEXT), design=design, build=120, survived=survived)
        report = self.report()
        for design in ("qwerty_classic", "compact_16_astra", "compact_14_vowel"):
            self.assertIn(f"[{design}] 62.5 wpm", report)

    def test_sessions_whose_speed_cannot_be_measured_are_counted_by_reason(self):
        typed = self.typed(self.TEXT)
        self.session(typed)
        self.session(typed[:19])
        self.session([*typed, ("swipe", "over")])
        self.session([*typed, ("voice_commit", "jumps", "over the lazy dog", "applied")])
        self.session([*typed, ("tap", "a", "compact_16_astra")])
        self.session([*typed, ("edit_undone", None, None, "applied")])
        self.session([*typed, ("clip_paste", None)])
        report = self.report()
        self.assertIn(
            "measured sessions: 1/8 | fewer than 20 key events: 2 | an edit of unrecorded length: 2 | "
            "swiped words: 1 | dictated text: 1 | more than one layout: 1", report)
        self.assertIn("[qwerty_classic] 62.5 wpm (no range from one session) | sessions=1", report)

    def test_what_the_editor_reported_is_no_key_event(self):
        typed = self.typed(self.TEXT)
        reports = [(event, None) for event in sorted(word_evidence.EDITOR_EVENTS)]
        self.session([*typed[:12], ("pause", 1500), reports[0], ("pause", 1500), *typed[12:]])
        self.session([*typed[:18], *reports])  # 18 key events are too few, however many reports come in
        report = self.report()
        # 23 gaps of 0.2 s, and 2 s of the pause the report fell into.
        self.assertIn("[qwerty_classic] 45.5 wpm (no range from one session) | sessions=1", report)
        self.assertIn("fewer than 20 key events: 2", report)
        self.assertIn(f"Selections and restarts the editor reported: {reports[0][0]}=2, ", report)
        self.assertRegex(report, r"Key event types: (?!.*(selection|restart))")

    def test_a_session_that_only_deletes_typed_nothing(self):
        self.session([*self.typed("abc"), *[("backspace", "")] * 30])
        self.assertIn("[qwerty_classic] 0.0 wpm", self.report())

    def test_an_old_layout_id_counts_as_its_current_layout(self):
        self.session(self.typed(self.TEXT), design="classic")
        self.session(self.typed(self.TEXT))
        # Both names of one layout in one session are still one layout.
        self.session([*self.typed(self.TEXT)[:-1], ("tap", "s", "classic")])
        self.session(self.typed(self.TEXT), design="r4_kalq")
        report = self.report()
        self.assertIn("[qwerty_classic] 62.5 wpm (95% range 62.5-62.5) | sessions=3", report)
        self.assertIn("[r4_kalq] 62.5 wpm (no range from one session) | sessions=1", report)
        self.assertNotIn("[classic] ", report)

    def test_the_range_comes_from_the_differences_between_sessions(self):
        fast = self.typed(self.TEXT)
        slow = [step for event in fast for step in (event, ("pause", 600))]
        for events in (fast, slow, fast, slow, fast, slow):
            self.session(events)
        report = self.report()
        # Three sessions of 4.8 s and three of 19.2 s, each with 25 characters. In 95% of the draws of six
        # sessions between one and five are fast ones: 17.9 to 41.7 wpm.
        self.assertIn("[qwerty_classic] 25.0 wpm (95% range 17.9-41.7) | sessions=6, minutes=1.2", report)
        self.assertEqual(report, self.report())

    def test_survival_judged_by_letter_on_merged_keys_is_left_out(self):
        self.session(self.typed(self.TEXT), design="compact_16_astra", build=120, survived=0)
        self.session(self.typed(self.TEXT), design="compact_16_astra", build=134, survived=1)
        self.session(self.typed(self.TEXT), design="qwerty_classic", build=120, survived=0)
        report = self.report()
        # The fixture's six taps on a merged board are from build 99.
        self.assertIn("tap survival leaves out 27 taps on merged-key boards from builds before 134", report)
        self.assertRegex(report, r"\[compact_16_astra / tall\] sess=2 taps=42 .*\n.*tap_surv=21/21 \(100\.0%\)")
        self.assertRegex(report, r"\[qwerty_classic / tall\] sess=1 taps=21 .*\n.*tap_surv=0/21 \(0\.0%\)")


if __name__ == "__main__":
    unittest.main()
