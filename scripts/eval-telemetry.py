#!/usr/bin/env python3
"""Offline analyzer for pulled McPhee Keyboard telemetry SQLite databases.

Reads `mcphee_telemetry.db` in read-only URI mode, computes correction precision/accept rates,
backspace ratio, true per-key canonical touch bias/scatter (matching SwipeGeometry.kt),
Spacebar-band upward drag leakage into v/b/n, and mines high-value failure/undo/ignore cases
(optionally exporting replayable JSON test cases via `--export-cases`).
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

    sessions = conn.execute("SELECT * FROM typing_sessions ORDER BY id ASC").fetchall()
    key_events = conn.execute("SELECT * FROM key_events ORDER BY id ASC").fetchall()
    corr_events = conn.execute("SELECT * FROM correction_events ORDER BY id ASC").fetchall()

    sessions_with_keys = len({r["session_id"] for r in key_events})
    sessions_with_text = sum(1 for r in sessions if r["final_text"] and r["final_text"].strip())

    print(f"=== McPhee Telemetry Evaluation: {db_path} ===")
    print(
        f"Sessions: {len(sessions)} (with_keys={sessions_with_keys}, with_final_text={sessions_with_text}) "
        f"| Key events: {len(key_events)} | Correction events: {len(corr_events)}"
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

    corr_kinds = Counter(r["kind"] for r in corr_events)
    if corr_kinds:
        print("Correction events:", ", ".join(f"{k}={v}" for k, v in corr_kinds.most_common()))

    auto_ok = corr_kinds.get("auto_correct", 0)
    auto_rev = corr_kinds.get("auto_correct_reverted", 0)
    print(f"Auto-correct survival: {pct(max(0, auto_ok - auto_rev), auto_ok)} (reverted={auto_rev})")

    tap_accepts = [r for r in corr_events if r["kind"] == "tap_suggestion_accepted"]
    ignored = corr_kinds.get("suggestion_ignored", 0)
    rank_counts = Counter(r["chosen_rank"] for r in tap_accepts)
    rank_summary = ", ".join(
        f"rank{k if k is not None else '?'}={v}" for k, v in sorted(rank_counts.items(), key=lambda x: (999 if x[0] is None else x[0]))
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
        f"undo={corr_kinds.get('edit_undone', 0)}"
    )

    # Spatial touch bias per letter key & spacebar-band leakage into bottom-row letters
    deltas: dict[str, list[tuple[float, float]]] = defaultdict(list)
    space_leaks: Counter[str] = Counter()
    bottom_counts: Counter[str] = Counter()
    for row in key_events:
        if row["event_type"] != "tap":
            continue
        label = (row["key_label"] or "").lower()
        cx, cy = row["canonical_x"], row["canonical_y"]
        if len(label) == 1 and label in KEY_CENTER and cx is not None and cy is not None:
            kx, ky = KEY_CENTER[label]
            deltas[label].append((cx - kx, cy - ky))
            if label in "zxcvbnm":
                bottom_counts[label] += 1
                if cy > SPACEBAR_BAND_Y:
                    space_leaks[label] += 1

    if any(space_leaks.values()):
        print("\n--- Spacebar-Band Leakage into Bottom Letters (downY > 3.125) ---")
        for ch in "zxcvbnm":
            if bottom_counts[ch] > 0 and space_leaks[ch] > 0:
                print(f"  '{ch}': {pct(space_leaks[ch], bottom_counts[ch])} started in Spacebar band")

    biased_keys = [(ch, pts) for ch, pts in deltas.items() if len(pts) >= 5]
    if biased_keys:
        print("\n--- Per-Key Touch Bias (true SwipeGeometry units, n >= 5) ---")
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
    }
    cases = []
    for r in corr_events:
        if r["kind"] in interesting_kinds or (
            r["kind"] == "tap_suggestion_accepted" and r["chosen_rank"] is not None and r["chosen_rank"] > 0
        ) or r["kind"] == "suggestion_ignored":
            offered = []
            if r["offered_json"]:
                try:
                    offered = json.loads(r["offered_json"])
                except Exception:
                    offered = []
            cases.append({
                "session_id": r["session_id"],
                "kind": r["kind"],
                "before": r["before_word"],
                "after": r["after_word"],
                "context_before": r["context_before"],
                "chosen_rank": r["chosen_rank"],
                "offered": offered,
            })

    if cases:
        print(f"\n--- Sample Mined Learning / Failure Cases (showing up to 20 of {len(cases)}) ---")
        for item in cases[:20]:
            print(
                f"  [{item['kind']}] {item['before']!r} -> {item['after']!r} "
                f"rank={item['chosen_rank']} offered={item['offered']} ctx={item['context_before']!r}"
            )

    if export_cases_path:
        os.makedirs(os.path.dirname(os.path.abspath(export_cases_path)), exist_ok=True)
        with open(export_cases_path, "w", encoding="utf-8") as f:
            json.dump({"sessions": len(sessions), "cases": cases}, f, indent=2)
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
