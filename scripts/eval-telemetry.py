#!/usr/bin/env python3
"""Offline analyzer for pulled McPhee Keyboard telemetry SQLite databases (schema v1, v2, and v3).

Reads `mcphee_telemetry.db` in read-only URI mode, computes exact causal correction survival
rates (via `operation_id` / `target_operation_id`), outcome/error distributions, UI button/chip
interaction stats, committed draft counts, per-layout comparison scorecards (speed/IKI, backspace,
forward-delete, tap survival, auto-correct survival, rank-0 suggestion rate), per-layout native
touch bias/scatter across all 9 keyboard designs (`R1`..`R5`, `A1`..`A3`, `Classic`), Spacebar
split/thumb-zone balance, non-letter key physics (`Space`, `⌫`, `Del`, `✕w`, `Enter`, `Nav`),
merged-key disambiguation stats (`q·w`, `j·k`, `z·x`, `q·z`), and mines failure/undo/ignore cases.
"""

import argparse
import json
import math
import os
import sqlite3
import sys
from collections import Counter, defaultdict

# Matches SwipeGeometry.kt & KeyboardLayout.kt exactly.
ROW_ASPECT = 1.25
QWERTY_ROWS = (
    ("qwertyuiop", 0.5, 0.0),
    ("asdfghjkl", 1.0, ROW_ASPECT),
    ("zxcvbnm", 2.0, ROW_ASPECT * 2.0),
)
KEY_CENTER: dict[str, tuple[float, float]] = {}
for _row_chars, _x_off, _y_off in QWERTY_ROWS:
    for _col, _ch in enumerate(_row_chars):
        KEY_CENTER[_ch] = (_x_off + _col, _y_off)

# Midpoint between bottom letter row (y=2.50) and spacebar row (y=3.75) on legacy 3-letter-row QWERTY.
SPACEBAR_BAND_Y = ROW_ASPECT * 2.5

LEGACY_QWERTY_DESIGNS = {
    "<legacy_untagged>",
    "<legacy_v1>",
    "classic",
    "a1_inverted_t",
    "a2_nav_strip",
    "a3_one_handed",
}

# Exact letter-row specs mirroring KeyboardLayout.kt (`R1`..`R5`) so canonical coordinates map to
# true layout-native centers even on v2 databases without rendered `key_center_x`/`key_width_px`.
# Each row is a list of (letters_str_or_empty, width_units).
RELAYOUT_LETTER_ROWS: dict[str, list[list[tuple[str, float]]]] = {
    "r1_big8_quasi": [
        [("w", 1.0), ("e", 1.0), ("r", 1.0), ("t", 1.0), ("y", 1.0), ("u", 1.0), ("i", 1.0), ("o", 1.0)],
        [("a", 1.0), ("s", 1.0), ("d", 1.0), ("f", 1.0), ("g", 1.0), ("h", 1.0), ("k", 1.0), ("l", 1.0)],
        [("c", 1.0), ("v", 1.0), ("b", 1.0), ("n", 1.0), ("m", 1.0), ("p", 1.0), ("", 2.0)],
        [("", 1.45), ("", 1.05), ("q", 0.75), ("z", 0.75), ("x", 0.75), ("j", 0.85), ("", 1.20), ("", 1.20)],
    ],
    "r2_merged_qwerty": [
        [("qw", 1.0), ("e", 1.0), ("r", 1.0), ("t", 1.0), ("y", 1.0), ("u", 1.0), ("i", 1.0), ("o", 1.0), ("p", 1.0)],
        [("", 1.20), ("a", 0.975), ("s", 0.975), ("d", 0.975), ("f", 0.975), ("g", 0.975), ("h", 0.975), ("jk", 0.975), ("l", 0.975)],
        [("", 1.15), ("zx", 0.95), ("c", 0.98), ("v", 0.98), ("b", 0.98), ("n", 0.98), ("m", 0.98), ("", 2.00)],
    ],
    "r3_split_qwerty": [
        [("w", 1.0), ("e", 1.0), ("r", 1.0), ("t", 1.0), ("", 1.6), ("y", 1.0), ("u", 1.0), ("i", 1.0), ("o", 1.0)],
        [("a", 1.0), ("s", 1.0), ("d", 1.0), ("f", 1.0), ("", 1.6), ("h", 1.0), ("j", 1.0), ("k", 1.0), ("l", 1.0)],
        [("g", 1.0), ("c", 1.0), ("v", 1.0), ("b", 1.0), ("", 1.6), ("n", 1.0), ("m", 1.0), ("p", 1.0), ("", 1.0)],
        [("", 1.05), ("qz", 0.85), ("x", 0.80), ("", 0.70), ("", 3.00), ("", 0.75), ("", 0.70), ("", 0.85), ("", 0.90)],
    ],
    "r4_kalq": [
        [("m", 1.0), ("b", 1.0), ("w", 1.0), ("h", 1.0), ("", 0.5), ("g", 1.0), ("t", 1.0), ("o", 1.0), ("j", 1.0)],
        [("p", 1.0), ("", 1.0), ("x", 1.0), ("c", 1.0), ("", 0.5), ("i", 1.0), ("e", 1.0), ("", 1.0), ("u", 1.0)],
        [("r", 1.0), ("y", 1.0), ("s", 1.0), ("z", 1.0), ("", 0.5), ("k", 1.0), ("a", 1.0), ("l", 1.0), ("q", 1.0)],
        [("d", 1.0), ("n", 1.0), ("f", 1.0), ("v", 1.0), ("", 0.5), ("", 2.4), ("", 1.6)],
    ],
    "r5_ernest_split": [
        [("j", 1.0), ("b", 1.0), ("m", 1.0), ("w", 1.0), ("", 0.4), ("p", 1.0), ("o", 1.0), ("u", 1.0), ("qz", 1.0)],
        [("x", 1.0), ("l", 1.0), ("t", 1.0), ("s", 1.0), ("", 0.4), ("a", 1.0), ("e", 1.0), ("i", 1.0), ("", 1.0)],
        [("v", 1.0), ("c", 1.0), ("n", 1.0), ("r", 1.0), ("", 0.4), ("y", 1.0), ("h", 1.0), ("g", 1.0), ("", 1.0)],
        [("", 1.0), ("k", 1.0), ("d", 1.0), ("f", 1.0), ("", 0.4), ("", 2.3), ("", 1.7)],
    ],
}


def build_design_key_centers() -> dict[str, dict[str, tuple[float, float]]]:
    """Reproduces KeyboardLayout.buildGeometryFromRows() for every relayout design."""
    out: dict[str, dict[str, tuple[float, float]]] = {}
    for d in LEGACY_QWERTY_DESIGNS:
        out[d] = dict(KEY_CENTER)
    for design_id, rows in RELAYOUT_LETTER_ROWS.items():
        fracs: list[float] = []
        for row in rows:
            total_w = max(1.0, sum(w for _, w in row))
            for letters, w in row:
                if letters:
                    fracs.append(w / total_w)
        fracs.sort()
        ref_unit = max(0.05, fracs[len(fracs) // 2]) if fracs else 0.1
        centers: dict[str, tuple[float, float]] = {}
        for lr_idx, row in enumerate(rows):
            total_w = max(1.0, sum(w for _, w in row))
            y = lr_idx * ROW_ASPECT
            x_frac = 0.0
            for letters, w in row:
                w_frac = w / total_w
                cx = (x_frac + 0.5 * w_frac) / ref_unit
                for ch in letters:
                    centers[ch] = (cx, y)
                x_frac += w_frac
        out[design_id] = centers
    return out


DESIGN_KEY_CENTERS = build_design_key_centers()


def connect_ro(db_path: str) -> sqlite3.Connection:
    abs_path = os.path.abspath(db_path)
    return sqlite3.connect(f"file:{abs_path}?mode=ro", uri=True)


def table_exists(conn: sqlite3.Connection, table: str) -> bool:
    row = conn.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
        (table,),
    ).fetchone()
    return row is not None


def table_columns(conn: sqlite3.Connection, table: str) -> set[str]:
    if not table_exists(conn, table):
        return set()
    return {r[1] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}


def pct(num: int, den: int) -> str:
    if den <= 0:
        return "n/a"
    return f"{num}/{den} ({100.0 * num / den:.1f}%)"


def median(values: list[float | int]) -> float | None:
    if not values:
        return None
    s = sorted(values)
    m = len(s) // 2
    if len(s) % 2 == 1:
        return float(s[m])
    return 0.5 * (float(s[m - 1]) + float(s[m]))


def analyze(db_path: str, export_cases_path: str | None) -> int:
    if not os.path.exists(db_path):
        print(f"ERROR: Telemetry database not found: {db_path}", file=sys.stderr)
        return 1

    conn = connect_ro(db_path)
    conn.row_factory = sqlite3.Row

    sess_cols = table_columns(conn, "typing_sessions")
    key_cols = table_columns(conn, "key_events")
    corr_cols = table_columns(conn, "correction_events")
    has_ui_events = table_exists(conn, "ui_events")
    has_draft_commits = table_exists(conn, "draft_commits")

    sessions = conn.execute("SELECT * FROM typing_sessions ORDER BY id ASC").fetchall()
    key_events = conn.execute("SELECT * FROM key_events ORDER BY id ASC").fetchall()
    corr_events = conn.execute("SELECT * FROM correction_events ORDER BY id ASC").fetchall()
    ui_events = conn.execute("SELECT * FROM ui_events ORDER BY id ASC").fetchall() if has_ui_events else []
    draft_commits = conn.execute("SELECT * FROM draft_commits ORDER BY id ASC").fetchall() if has_draft_commits else []

    session_by_id = {r["id"]: r for r in sessions}
    sessions_with_keys = len({r["session_id"] for r in key_events})
    sessions_with_text = sum(1 for r in sessions if r["final_text"] and r["final_text"].strip())
    if "key_center_x" in key_cols and "number_row" in sess_cols:
        schema_ver = 3
    elif "operation_id" in corr_cols and has_ui_events:
        schema_ver = 2
    else:
        schema_ver = 1

    print(f"=== McPhee Telemetry Evaluation (schema v{schema_ver}): {db_path} ===")
    print(
        f"Sessions: {len(sessions)} (with_keys={sessions_with_keys}, with_final_text={sessions_with_text}) "
        f"| Key events: {len(key_events)} | Correction events: {len(corr_events)} "
        f"| UI events: {len(ui_events)} | Draft commits: {len(draft_commits)}"
    )

    pkg_counts = Counter((r["app_package"] or "<unknown>") for r in sessions)
    if pkg_counts:
        top_pkgs = ", ".join(f"{pkg}={cnt}" for pkg, cnt in pkg_counts.most_common(8))
        print(f"Apps: {top_pkgs}")

    key_types = Counter(r["event_type"] for r in key_events)
    if key_types:
        print("Key event types:", ", ".join(f"{k}={v}" for k, v in key_types.most_common()))
        taps = key_types.get("tap", 0)
        bks = key_types.get("backspace", 0)
        if taps > 0:
            print(f"Backspace-to-tap ratio: {bks}/{taps} ({100.0 * bks / taps:.1f}%)")

    if "duration_ms" in key_cols:
        durations = [r["duration_ms"] for r in key_events if r["event_type"] == "tap" and r["duration_ms"] is not None]
        if durations:
            med = median(durations)
            avg = sum(durations) / len(durations)
            print(f"Tap hold duration: n={len(durations)}, avg={avg:.1f}ms, median={med:.0f}ms")

    corr_kinds = Counter(r["kind"] for r in corr_events)
    if corr_kinds:
        print("Correction events:", ", ".join(f"{k}={v}" for k, v in corr_kinds.most_common()))

    if "outcome" in corr_cols:
        outcomes = Counter((r["outcome"] or "applied") for r in corr_events)
        print("Correction outcomes:", ", ".join(f"{k}={v}" for k, v in outcomes.most_common()))

    # Exact causal auto-correct survival using operation_id -> target_operation_id when available.
    has_causal = "operation_id" in corr_cols and "target_operation_id" in corr_cols
    reverted_op_ids: set[str] = set()
    if has_causal:
        for r in corr_events:
            if r["kind"] in ("auto_correct_reverted", "edit_undone", "swipe_reverted"):
                tid = r["target_operation_id"]
                if tid:
                    reverted_op_ids.add(tid)

    linked_auto = [
        r for r in corr_events
        if r["kind"] == "auto_correct"
        and (not ("outcome" in corr_cols) or (r["outcome"] or "applied") == "applied")
        and has_causal
        and r["operation_id"]
    ]
    unlinked_auto = [
        r for r in corr_events
        if r["kind"] == "auto_correct"
        and (not ("outcome" in corr_cols) or (r["outcome"] or "applied") == "applied")
        and (not has_causal or not r["operation_id"])
    ]
    if linked_auto:
        linked_reverted = sum(1 for r in linked_auto if r["operation_id"] in reverted_op_ids)
        print(
            f"Auto-correct causal survival (linked v2+): "
            f"{pct(len(linked_auto) - linked_reverted, len(linked_auto))} (reverted={linked_reverted})"
        )
    if unlinked_auto:
        unlinked_rev = sum(
            1 for r in corr_events
            if r["kind"] == "auto_correct_reverted" and (not has_causal or not r["target_operation_id"])
        )
        print(
            f"Auto-correct survival (legacy unlinked v1): "
            f"applied={len(unlinked_auto)}, unlinked_reverts={unlinked_rev}"
        )

    tap_accepts = [r for r in corr_events if r["kind"] == "tap_suggestion_accepted"]
    ignored = corr_kinds.get("suggestion_ignored", 0)
    rank_counts = Counter(r["chosen_rank"] for r in tap_accepts)
    rank_summary = ", ".join(
        f"rank{k if k is not None else '?'}={v}"
        for k, v in sorted(rank_counts.items(), key=lambda x: (999 if x[0] is None else x[0]))
    )
    print(f"Tap suggestions: accepted={len(tap_accepts)} ({rank_summary or 'none'}) | ignored={ignored}")

    swipe_ok = corr_kinds.get("swipe_commit", 0)
    swipe_alt = corr_kinds.get("swipe_alt_accepted", 0)
    swipe_rev = corr_kinds.get("swipe_reverted", 0)
    print(f"Swipe outcomes: commits={swipe_ok}, alt_swaps={swipe_alt}, reverts={swipe_rev}")
    print(
        f"McPhee fixes: backward={corr_kinds.get('backward_fix_accepted', 0)}, "
        f"backward_alt={corr_kinds.get('backward_alt_accepted', 0)}, "
        f"issue_chip={corr_kinds.get('issue_chip_accepted', 0)}, "
        f"panel={corr_kinds.get('panel_fix_accepted', 0)}, "
        f"fix_all={corr_kinds.get('fix_all_accepted', 0)}, "
        f"cross_space={corr_kinds.get('cross_space_merge', 0)}, "
        f"next_word={corr_kinds.get('next_word_accepted', 0)}, "
        f"voice={corr_kinds.get('voice_commit', 0)}, "
        f"caps={corr_kinds.get('word_capitalized', 0)}, "
        f"dict_add={corr_kinds.get('dict_add', 0)}, "
        f"dict_ignore={corr_kinds.get('dict_ignore', 0)}, "
        f"dict_not_rare={corr_kinds.get('dict_not_rare', 0)}, "
        f"undo={corr_kinds.get('edit_undone', 0)}"
    )

    if ui_events:
        ui_outcomes = Counter(r["outcome"] for r in ui_events)
        ui_controls = Counter(f"{r['control_id']}:{r['action']}" for r in ui_events)
        print("\n--- UI Control Events ---")
        print("Outcomes:", ", ".join(f"{k}={v}" for k, v in ui_outcomes.most_common()))
        print("Top controls:", ", ".join(f"{k}={v}" for k, v in ui_controls.most_common(12)))
        failed_ui = [r for r in ui_events if r["outcome"] != "applied"]
        if failed_ui:
            print(f"Non-applied UI events ({len(failed_ui)} total, showing up to 10):")
            for r in failed_ui[:10]:
                print(
                    f"  [{r['control_id']}:{r['action']}] outcome={r['outcome']} "
                    f"err={r['error_code']} drawer={r['drawer_mode']} shown={r['shown_summary']!r}"
                )

    if draft_commits:
        trig_counts = Counter(r["trigger"] for r in draft_commits)
        total_words = sum(r["word_count"] for r in draft_commits)
        print(
            f"\n--- Draft Commits ({len(draft_commits)}, total_words={total_words}) ---\n  "
            + ", ".join(f"{k}={v}" for k, v in trig_counts.most_common())
        )

    has_geom = "qwerty_design" in key_cols and "height_preset" in key_cols
    has_survived = "survived" in key_cols
    has_key_box = "key_center_x" in key_cols and "key_width_px" in key_cols
    has_merged_col = "merged_chars" in key_cols
    has_kb_dim = "kb_width_px" in key_cols
    has_corr_geom = "qwerty_design" in corr_cols and "height_preset" in corr_cols

    def corr_geom(r: sqlite3.Row) -> tuple[str, str]:
        if has_corr_geom and r["qwerty_design"]:
            return (r["qwerty_design"], r["height_preset"] or "<unknown>")
        sess = session_by_id.get(r["session_id"])
        if sess is not None and "qwerty_design" in sess_cols:
            return (sess["qwerty_design"] or "<legacy_untagged>", sess["height_preset"] or "<unknown>")
        return ("<legacy_untagged>", "<unknown>")

    # --- Per-Layout Comparison Scorecard ---
    if has_geom:
        geom_counts: dict[tuple[str, str], Counter[str]] = defaultdict(Counter)
        geom_sessions: dict[tuple[str, str], set[int]] = defaultdict(set)
        geom_survived: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [kept, known]
        geom_ikis: dict[tuple[str, str], list[int]] = defaultdict(list)
        last_tap_by_sess: dict[int, tuple[tuple[str, str], int]] = {}

        for row in key_events:
            g = (row["qwerty_design"] or "<legacy_untagged>", row["height_preset"] or "<unknown>")
            et = row["event_type"]
            geom_counts[g][et] += 1
            geom_sessions[g].add(row["session_id"])
            if et == "tap" and has_survived and row["survived"] is not None:
                geom_survived[g][1] += 1
                if row["survived"] == 1:
                    geom_survived[g][0] += 1
            if et in ("tap", "boundary"):
                ts = row["down_ts_ms"] if ("down_ts_ms" in key_cols and row["down_ts_ms"] is not None) else row["ts_ms"]
                prev = last_tap_by_sess.get(row["session_id"])
                if prev is not None and prev[0] == g:
                    dt = ts - prev[1]
                    if 25 <= dt <= 1500:
                        geom_ikis[g].append(dt)
                last_tap_by_sess[row["session_id"]] = (g, ts)

        geom_auto: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [survived, total]
        geom_sugg: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [rank0, total_accept]
        for r in corr_events:
            g = corr_geom(r)
            outcome = (r["outcome"] or "applied") if "outcome" in corr_cols else "applied"
            if r["kind"] == "auto_correct" and outcome == "applied" and has_causal and r["operation_id"]:
                geom_auto[g][1] += 1
                if r["operation_id"] not in reverted_op_ids:
                    geom_auto[g][0] += 1
            elif r["kind"] == "tap_suggestion_accepted":
                geom_sugg[g][1] += 1
                if r["chosen_rank"] == 0:
                    geom_sugg[g][0] += 1

        print("\n--- Per-Layout Comparison Scorecard ---")
        for g, c in sorted(geom_counts.items(), key=lambda kv: -sum(kv[1].values())):
            t = c.get("tap", 0)
            b = c.get("backspace", 0)
            fd = c.get("forward_delete", 0)
            mod = c.get("modifier", 0)
            tp = c.get("trackpad", 0)
            surv_kept, surv_known = geom_survived[g]
            med_iki = median(geom_ikis[g])
            if med_iki and med_iki > 0:
                burst_wpm = 60000.0 / (5.0 * med_iki)
                speed_str = f"iki={med_iki:.0f}ms (~{burst_wpm:.0f}wpm, n={len(geom_ikis[g])})"
            else:
                speed_str = "iki=n/a"
            a_ok, a_tot = geom_auto[g]
            s_r0, s_tot = geom_sugg[g]
            print(
                f"  [{g[0]} / {g[1]}] sess={len(geom_sessions[g])} taps={t} {speed_str}\n"
                f"    bksp={pct(b, t)} | fdel={fd} | tap_surv={pct(surv_kept, surv_known)} "
                f"| auto_surv={pct(a_ok, a_tot)} | sugg_r0={pct(s_r0, s_tot)}\n"
                f"    boundary={c.get('boundary', 0)} (abs={c.get('boundary_absorbed', 0)}) "
                f"| long={c.get('long_press', 0)} | mod={mod} | trackpad={tp} | nav={c.get('nav', 0)}"
            )

    # --- Session Config Breakdown (v3) ---
    if "number_row" in sess_cols and "slide_enabled" in sess_cols:
        keys_per_sess: Counter[int] = Counter()
        taps_per_sess: Counter[int] = Counter()
        bksp_per_sess: Counter[int] = Counter()
        for row in key_events:
            sid = row["session_id"]
            keys_per_sess[sid] += 1
            if row["event_type"] == "tap":
                taps_per_sess[sid] += 1
            elif row["event_type"] == "backspace":
                bksp_per_sess[sid] += 1
        cfg_stats: dict[tuple, list[int]] = defaultdict(lambda: [0, 0, 0])  # [sessions, taps, bksp]
        for s in sessions:
            sid = s["id"]
            if keys_per_sess[sid] == 0:
                continue
            if s["number_row"] is None and s["slide_enabled"] is None:
                continue
            cfg = (
                s["qwerty_design"] or "<legacy>",
                s["height_preset"] or "?",
                s["touch_adapt_mode"] or "?",
                "num=ON" if s["number_row"] == 1 else "num=OFF",
                "swipe=ON" if s["slide_enabled"] == 1 else "swipe=OFF",
                "auto=ON" if s["auto_correct_enabled"] == 1 else "auto=OFF",
                s["orientation"] or "?",
            )
            cfg_stats[cfg][0] += 1
            cfg_stats[cfg][1] += taps_per_sess[sid]
            cfg_stats[cfg][2] += bksp_per_sess[sid]
        if cfg_stats:
            print("\n--- Session Config Breakdown (v3) ---")
            for cfg, (ns, nt, nb) in sorted(cfg_stats.items(), key=lambda kv: -kv[1][1]):
                print(f"  {' | '.join(cfg)}: sess={ns}, taps={nt}, bksp={pct(nb, nt)}")

    # --- Spacebar Thumb-Zone Balance & Non-Letter Key Physics (v3) ---
    if has_key_box and has_kb_dim:
        space_sides: dict[str, list[int]] = defaultdict(lambda: [0, 0])  # [left, right]
        space_cols: dict[str, Counter[int]] = defaultdict(Counter)
        non_letter_hits: dict[tuple[str, str], list[tuple[float, float, int | None]]] = defaultdict(list)

        for row in key_events:
            et = row["event_type"]
            design = (row["qwerty_design"] or "<legacy_untagged>") if has_geom else "<legacy_v1>"
            dx_px, dy_px = row["down_x"], row["down_y"]
            cx_px, cy_px = row["key_center_x"], row["key_center_y"]
            kw, kh = row["key_width_px"], row["key_height_px"]
            kb_w = row["kb_width_px"]
            if et in ("boundary", "boundary_absorbed") and row["key_code"] == -3 and dx_px is not None and kb_w:
                if dx_px < kb_w * 0.5:
                    space_sides[design][0] += 1
                else:
                    space_sides[design][1] += 1
                if row["key_col"] is not None:
                    space_cols[design][row["key_col"]] += 1
            if et in ("boundary", "backspace", "forward_delete", "enter", "nav") and None not in (dx_px, dy_px, cx_px, cy_px, kw, kh) and kw > 1 and kh > 1:
                bucket = "Space" if (et == "boundary" and row["key_code"] == -3) else (
                    "Punct" if et == "boundary" else et
                )
                norm_dx = (dx_px - cx_px) / kw
                norm_dy = (dy_px - cy_px) / kh
                non_letter_hits[(design, bucket)].append((norm_dx, norm_dy, row["duration_ms"]))

        if space_sides:
            print("\n--- Spacebar Thumb-Zone Balance (v3) ---")
            for design, (left_n, right_n) in sorted(space_sides.items(), key=lambda kv: -(kv[1][0] + kv[1][1])):
                tot = left_n + right_n
                col_str = ", ".join(f"col{c}={n}" for c, n in sorted(space_cols[design].items()))
                print(
                    f"  [{design}]: left_half={pct(left_n, tot)}, right_half={pct(right_n, tot)}"
                    + (f" | by_col: {col_str}" if col_str else "")
                )

        if non_letter_hits:
            print("\n--- Non-Letter Key Physics (normalized to rendered key box, v3) ---")
            for (design, bucket), pts in sorted(non_letter_hits.items(), key=lambda kv: (kv[0][0], -len(kv[1]))):
                n = len(pts)
                mx = sum(p[0] for p in pts) / n
                my = sum(p[1] for p in pts) / n
                edge_hits = sum(1 for p in pts if abs(p[0]) > 0.35 or abs(p[1]) > 0.35)
                durs = [p[2] for p in pts if p[2] is not None]
                med_dur = median(durs)
                dur_str = f"hold_med={med_dur:.0f}ms" if med_dur is not None else "hold=n/a"
                print(
                    f"  [{design}] {bucket:14s}: n={n:4d}  dx/w={mx:+.3f}  dy/h={my:+.3f}  "
                    f"edge(>35%)={pct(edge_hits, n)}  {dur_str}"
                )

    # --- Merged-Key Performance (q·w, j·k, z·x, q·z) ---
    if has_merged_col:
        merged_stats: dict[tuple[str, str], dict[str, int]] = defaultdict(
            lambda: {"taps": 0, "long_press": 0, "surv_ok": 0, "surv_known": 0}
        )
        for row in key_events:
            mc = row["merged_chars"]
            if not mc:
                continue
            design = (row["qwerty_design"] or "<legacy_untagged>") if has_geom else "<legacy_v1>"
            st = merged_stats[(design, mc)]
            if row["event_type"] == "tap":
                st["taps"] += 1
                if has_survived and row["survived"] is not None:
                    st["surv_known"] += 1
                    if row["survived"] == 1:
                        st["surv_ok"] += 1
            elif row["event_type"] == "long_press":
                st["long_press"] += 1
        if merged_stats:
            print("\n--- Merged-Key Usage & Survival (v3) ---")
            for (design, mc), st in sorted(merged_stats.items()):
                print(
                    f"  [{design}] '{mc}': taps={st['taps']}, explicit_long_press={st['long_press']}, "
                    f"tap_survival={pct(st['surv_ok'], st['surv_known'])}"
                )

    # --- Spatial Touch Bias Grouped Strictly by Physical Geometry ---
    # Uses exact layout-native centers for ALL 9 designs (and rendered key-box offsets when available on v3).
    deltas_by_geom: dict[tuple[str, str], dict[str, list[tuple[float, float]]]] = defaultdict(lambda: defaultdict(list))
    space_leaks: Counter[str] = Counter()
    bottom_counts: Counter[str] = Counter()

    for row in key_events:
        if row["event_type"] != "tap":
            continue
        if has_survived and row["survived"] == 0:
            continue
        label = (row["key_label"] or "").lower()
        if len(label) != 1 or not ("a" <= label <= "z"):
            continue
        geom = (
            (row["qwerty_design"] or "<legacy_untagged>") if has_geom else "<legacy_v1>",
            (row["height_preset"] or "<unknown>") if has_geom else "<unknown>",
        )
        # Prefer exact rendered key-box relative offsets on v3 when present; else use exact layout-native canonical center.
        used_box = False
        if has_key_box:
            dx_px, dy_px = row["down_x"], row["down_y"]
            cx_px, cy_px = row["key_center_x"], row["key_center_y"]
            kw, kh = row["key_width_px"], row["key_height_px"]
            if None not in (dx_px, dy_px, cx_px, cy_px, kw, kh) and kw > 1 and kh > 1:
                deltas_by_geom[geom][label].append(((dx_px - cx_px) / kw, (dy_px - cy_px) / kh))
                used_box = True

        cx, cy = row["canonical_x"], row["canonical_y"]
        if not used_box and cx is not None and cy is not None:
            centers = DESIGN_KEY_CENTERS.get(geom[0], KEY_CENTER)
            if label in centers:
                kx, ky = centers[label]
                deltas_by_geom[geom][label].append((cx - kx, cy - ky))

        if geom[0] in LEGACY_QWERTY_DESIGNS and label in "zxcvbnm" and cy is not None:
            bottom_counts[label] += 1
            if cy > SPACEBAR_BAND_Y:
                space_leaks[label] += 1

    if any(space_leaks.values()):
        print("\n--- Spacebar-Band Leakage into Bottom Letters (legacy QWERTY, downY > 3.125) ---")
        for ch in "zxcvbnm":
            if bottom_counts[ch] > 0 and space_leaks[ch] > 0:
                print(f"  '{ch}': {pct(space_leaks[ch], bottom_counts[ch])} started in Spacebar band")

    for geom, deltas in sorted(deltas_by_geom.items()):
        biased_keys = [(ch, pts) for ch, pts in deltas.items() if len(pts) >= 5]
        if biased_keys:
            print(f"\n--- Per-Key Touch Bias [{geom[0]} / {geom[1]}] (layout-native key units, n >= 5) ---")
            biased_keys.sort(key=lambda item: -len(item[1]))
            for ch, pts in biased_keys[:26]:
                n = len(pts)
                mx = sum(p[0] for p in pts) / n
                my = sum(p[1] for p in pts) / n
                std_r = math.sqrt(sum((p[0] - mx) ** 2 + (p[1] - my) ** 2 for p in pts) / n)
                print(f"  '{ch}': n={n:3d}  mean_dx={mx:+.3f}  mean_dy={my:+.3f}  radius_sd={std_r:.3f}")

    # High-value failure / learning samples
    interesting_kinds = {
        "auto_correct_reverted",
        "swipe_reverted",
        "swipe_alt_accepted",
        "backward_alt_accepted",
        "edit_undone",
        "word_deleted",
        "dict_add",
        "dict_ignore",
        "dict_not_rare",
        "cross_space_merge",
    }
    cases = []
    for r in corr_events:
        outcome = (r["outcome"] or "applied") if "outcome" in corr_cols else "applied"
        if (
            r["kind"] in interesting_kinds
            or outcome != "applied"
            or (r["kind"] == "tap_suggestion_accepted" and r["chosen_rank"] is not None and r["chosen_rank"] > 0)
            or r["kind"] == "suggestion_ignored"
        ):
            offered = []
            if r["offered_json"]:
                try:
                    offered = json.loads(r["offered_json"])
                except Exception:
                    offered = []
            g = corr_geom(r)
            cases.append({
                "session_id": r["session_id"],
                "qwerty_design": g[0],
                "height_preset": g[1],
                "kind": r["kind"],
                "outcome": outcome,
                "error_code": r["error_code"] if "error_code" in corr_cols else None,
                "operation_id": r["operation_id"] if has_causal else None,
                "target_operation_id": r["target_operation_id"] if has_causal else None,
                "before": r["before_word"],
                "after": r["after_word"],
                "context_before": r["context_before"],
                "chosen_rank": r["chosen_rank"],
                "offered": offered,
            })

    if cases:
        print(f"\n--- Sample Mined Learning / Failure Cases (showing up to 20 of {len(cases)}) ---")
        for item in cases[:20]:
            op_info = f" op={item['operation_id']}" if item["operation_id"] else ""
            tgt_info = f" target={item['target_operation_id']}" if item["target_operation_id"] else ""
            out_info = f" outcome={item['outcome']}" if item["outcome"] != "applied" else ""
            print(
                f"  [{item['kind']}{out_info}] ({item['qwerty_design']}) {item['before']!r} -> {item['after']!r} "
                f"rank={item['chosen_rank']}{op_info}{tgt_info} offered={item['offered']} ctx={item['context_before']!r}"
            )

    if export_cases_path:
        os.makedirs(os.path.dirname(os.path.abspath(export_cases_path)), exist_ok=True)
        with open(export_cases_path, "w", encoding="utf-8") as f:
            json.dump({"schemaVersion": schema_ver, "sessions": len(sessions), "cases": cases}, f, indent=2)
        print(f"\nExported {len(cases)} replayable cases to {export_cases_path}")

    conn.close()
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Evaluate pulled McPhee Keyboard telemetry SQLite data.")
    parser.add_argument("db_path", nargs="?", default="eval/data/latest.db", help="Path to telemetry SQLite file")
    parser.add_argument("--export-cases", default=None, help="Optional JSON path to write mined failure/accept cases")
    args = parser.parse_args()
    return analyze(args.db_path, args.export_cases)


if __name__ == "__main__":
    raise SystemExit(main())
