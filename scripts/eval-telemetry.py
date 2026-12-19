#!/usr/bin/env python3
"""Offline analyzer for pulled McPhee Keyboard telemetry SQLite databases (schema v1 and v2).

Reads `mcphee_telemetry.db` in read-only URI mode, computes exact causal correction survival
rates (via `operation_id` / `target_operation_id` on v2 DBs), outcome/error distributions,
UI button/chip interaction stats, committed draft counts, backspace ratio, per-geometry
canonical touch bias/scatter grouped by `(qwerty_design, height_preset)`, Spacebar-band
upward drag leakage, and mines high-value failure/undo/ignore cases.
"""

import argparse
import json
import math
import os
import sqlite3
import sys
from collections import Counter, defaultdict

# Matches SwipeGeometry.kt exactly: ROW_ASPECT = 1.25, Q at (0.5, 0.0), A at (1.0, 1.25), Z at (2.0, 2.50).
ROW_ASPECT = 1.25
QWERTY_ROWS = (
    ("qwertyuiop", 0.5, 0.0),
    ("asdfghjkl", 1.0, ROW_ASPECT),
    ("zxcvbnm", 2.0, ROW_ASPECT * 2.0),
)
KEY_CENTER = {}
for row_chars, x_off, y_off in QWERTY_ROWS:
    for col, ch in enumerate(row_chars):
        KEY_CENTER[ch] = (x_off + col, y_off)

# Midpoint between bottom letter row (y=2.50) and spacebar row (y=3.75).
SPACEBAR_BAND_Y = ROW_ASPECT * 2.5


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


def analyze(db_path: str, export_cases_path: str | None) -> int:
    if not os.path.exists(db_path):
        print(f"ERROR: Telemetry database not found: {db_path}", file=sys.stderr)
        return 1

    conn = connect_ro(db_path)
    conn.row_factory = sqlite3.Row

    key_cols = table_columns(conn, "key_events")
    corr_cols = table_columns(conn, "correction_events")
    has_ui_events = table_exists(conn, "ui_events")
    has_draft_commits = table_exists(conn, "draft_commits")

    sessions = conn.execute("SELECT * FROM typing_sessions ORDER BY id ASC").fetchall()
    key_events = conn.execute("SELECT * FROM key_events ORDER BY id ASC").fetchall()
    corr_events = conn.execute("SELECT * FROM correction_events ORDER BY id ASC").fetchall()
    ui_events = conn.execute("SELECT * FROM ui_events ORDER BY id ASC").fetchall() if has_ui_events else []
    draft_commits = conn.execute("SELECT * FROM draft_commits ORDER BY id ASC").fetchall() if has_draft_commits else []

    sessions_with_keys = len({r["session_id"] for r in key_events})
    sessions_with_text = sum(1 for r in sessions if r["final_text"] and r["final_text"].strip())
    schema_ver = 2 if ("operation_id" in corr_cols and has_ui_events) else 1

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
            durations_sorted = sorted(durations)
            med = durations_sorted[len(durations_sorted) // 2]
            avg = sum(durations) / len(durations)
            print(f"Tap hold duration: n={len(durations)}, avg={avg:.1f}ms, median={med}ms")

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
            f"Auto-correct causal survival (linked v2): "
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

    # Per-geometry backspace & efficiency summary (critical when A/B testing R1..R5 vs Classic/A2)
    if has_geom:
        geom_counts: dict[tuple[str, str], Counter[str]] = defaultdict(Counter)
        for row in key_events:
            g = (row["qwerty_design"] or "<legacy_untagged>", row["height_preset"] or "<unknown>")
            geom_counts[g][row["event_type"]] += 1
        print("\n--- Per-Layout Key Event Summary ---")
        for g, c in sorted(geom_counts.items(), key=lambda kv: -sum(kv[1].values())):
            t = c.get("tap", 0)
            b = c.get("backspace", 0)
            fd = c.get("forward_delete", 0)
            mod = c.get("modifier", 0)
            tp = c.get("trackpad", 0)
            print(
                f"  [{g[0]} / {g[1]}]: taps={t}, bksp={pct(b, t)}, fdel={fd}, "
                f"boundary={c.get('boundary', 0)}, mod={mod}, trackpad={tp}, nav={c.get('nav', 0)}"
            )

    # Spatial touch bias grouped strictly by physical geometry (qwerty_design, height_preset)
    # so different keyboard layouts are never conflated.
    legacy_qwerty_designs = {
        "<legacy_untagged>",
        "<legacy_v1>",
        "classic",
        "a1_inverted_t",
        "a2_nav_strip",
        "a3_one_handed",
    }
    deltas_by_geom: dict[tuple[str, str], dict[str, list[tuple[float, float]]]] = defaultdict(lambda: defaultdict(list))
    space_leaks: Counter[str] = Counter()
    bottom_counts: Counter[str] = Counter()

    for row in key_events:
        if row["event_type"] != "tap":
            continue
        if has_survived and row["survived"] == 0:
            continue
        label = (row["key_label"] or "").lower()
        cx, cy = row["canonical_x"], row["canonical_y"]
        if len(label) == 1 and label in KEY_CENTER and cx is not None and cy is not None:
            geom = (
                (row["qwerty_design"] or "<legacy_untagged>") if has_geom else "<legacy_v1>",
                (row["height_preset"] or "<unknown>") if has_geom else "<unknown>",
            )
            if geom[0] not in legacy_qwerty_designs:
                # Non-QWERTY layouts use layout-native canonical coordinates; report scatter around observed mean.
                deltas_by_geom[geom][label].append((cx, cy))
                continue
            kx, ky = KEY_CENTER[label]
            deltas_by_geom[geom][label].append((cx - kx, cy - ky))
            if label in "zxcvbnm":
                bottom_counts[label] += 1
                if cy > SPACEBAR_BAND_Y:
                    space_leaks[label] += 1

    if any(space_leaks.values()):
        print("\n--- Spacebar-Band Leakage into Bottom Letters (downY > 3.125) ---")
        for ch in "zxcvbnm":
            if bottom_counts[ch] > 0 and space_leaks[ch] > 0:
                print(f"  '{ch}': {pct(space_leaks[ch], bottom_counts[ch])} started in Spacebar band")

    for geom, deltas in sorted(deltas_by_geom.items()):
        biased_keys = [(ch, pts) for ch, pts in deltas.items() if len(pts) >= 5]
        if biased_keys:
            print(f"\n--- Per-Key Touch Bias [{geom[0]} / {geom[1]}] (n >= 5) ---")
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
            cases.append({
                "session_id": r["session_id"],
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
                f"  [{item['kind']}{out_info}] {item['before']!r} -> {item['after']!r} "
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
