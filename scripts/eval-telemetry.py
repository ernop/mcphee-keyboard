#!/usr/bin/env python3
"""Offline analyzer for pulled McPhee Keyboard telemetry SQLite databases (schema v1..v11).

Reads `mcphee_telemetry.db` in read-only URI mode and loads canonical 2D letter coordinates for
ALL keyboard designs from the single authoritative manifest `eval/layout-geometry.json` (verified
against `KeyboardLayout.kt` by `LayoutGeometryParityTest`).

Key guarantees:
- Aggregate-only stdout by default (raw typed strings, chip summaries, and context snippets are
  NEVER printed unless `--show-samples` is explicitly passed).
- Strict same-clock timing (`event_mono_ms` > `down_ts_ms` > `ts_ms`): never subtracts timestamps
  from mixed clock domains, and reports exact exclusion counts alongside every aggregate.
- Never pools rendered key-box fractions (`dx/w`) with canonical key-unit offsets (`cx - kx`).
- Reports v4 UI feedback impressions & latency (`feedback_impressions`), physical touch contact
  ellipse / posture (`touch_angle_rad`, `touch_major_px`, `pitch_deg`, `roll_deg`), and message
  progression / shadow-buffer integrity (`message_revisions`).
- Reports typing speed per layout from what sessions typed, deleted and corrected, with the number
  of sessions and minutes behind it, a 95% range and the sessions left out.
- Reports v6 cancelled key presses (`press_cancel` rows): why each press typed nothing, which key
  the finger ended on, and how often that key's presses end this way in sessions that record them.
- Aim figures leave out presses whose finger went down on another key than the one they typed.
- Reports dictations (`voice_dictations`): how long they listened (v9), and how long the user waited for the
  microphone and the text, how sure the recognizer was of the words, and how many of the user's own it got (v11).
"""

import argparse
import json
import math
import os
import random
import sqlite3
import sys
from collections import Counter, defaultdict
from typing import Callable, List, Optional

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)
import free_boards  # noqa: E402
from word_evidence import EDITOR_EVENTS, correction_length_change, key_length_change, session_origin  # noqa: E402

DEFAULT_MANIFEST_PATH = os.path.normpath(os.path.join(SCRIPT_DIR, "..", "eval", "layout-geometry.json"))

LEGACY_QWERTY_DESIGNS = {
    "<legacy_untagged>",
    "<legacy_v1>",
    "classic",
    "a1_inverted_t",
    "a2_nav_strip",
    "a3_one_handed",
    "qwerty_classic",
    "qwerty_inverted",
    "qwerty_nav",
}


def load_geometry_manifest(manifest_path: str = DEFAULT_MANIFEST_PATH) -> tuple[float, dict[str, dict[str, tuple[float, float]]], dict[str, float]]:
    """Loads authoritative per-design canonical letter centers and spacebar cutoffs from JSON.

    Also loads sibling `layout-geometry-archive.json` when present so historical retired/renamed
    layout IDs retain exact coordinates when analyzing older telemetry databases.
    """
    if not os.path.exists(manifest_path):
        raise FileNotFoundError(
            f"Authoritative layout geometry manifest not found at {manifest_path}. "
            "Run LayoutGeometryParityTest with MCPHEE_UPDATE_GEOMETRY=true to generate it."
        )
    with open(manifest_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    row_aspect = float(data["rowAspect"])
    centers: dict[str, dict[str, tuple[float, float]]] = {}
    spacebar_cutoffs: dict[str, float] = {}

    archive_path = os.path.join(os.path.dirname(manifest_path), "layout-geometry-archive.json")
    if os.path.exists(archive_path):
        with open(archive_path, "r", encoding="utf-8") as af:
            archive = json.load(af)
        for design_id, spec in archive.get("designs", {}).items():
            centers[design_id] = {ch: (float(xy[0]), float(xy[1])) for ch, xy in spec["keys"].items()}
            spacebar_cutoffs[design_id] = float(spec["spacebarOutlierY"])

    for design_id, spec in data["designs"].items():
        centers[design_id] = {ch: (float(xy[0]), float(xy[1])) for ch, xy in spec["keys"].items()}
        spacebar_cutoffs[design_id] = float(spec["spacebarOutlierY"])

    for old_id, entry in data.get("lineage", {}).items():
        cur_id = entry.get("currentLayoutId")
        if cur_id and cur_id in centers and old_id not in centers:
            centers[old_id] = centers[cur_id]
            spacebar_cutoffs[old_id] = spacebar_cutoffs[cur_id]

    classic = centers.get("qwerty_classic") or centers.get("classic", {})
    classic_cutoff = spacebar_cutoffs.get("qwerty_classic", spacebar_cutoffs.get("classic", row_aspect * 2.5))
    for legacy in ("<legacy_untagged>", "<legacy_v1>"):
        centers[legacy] = classic
        spacebar_cutoffs[legacy] = classic_cutoff
    return row_aspect, centers, spacebar_cutoffs


def load_geometry_ids(manifest_path: str = DEFAULT_MANIFEST_PATH) -> dict[str, str]:
    """Each design's current layout revision (`KeyboardLayout.geometryId`), including renamed aliases."""
    with open(manifest_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    out = {design_id: spec["geometryId"] for design_id, spec in data["designs"].items()}
    for old_id, entry in data.get("lineage", {}).items():
        cur_id = entry.get("currentLayoutId")
        if cur_id and cur_id in out:
            out[old_id] = out[cur_id]
    return out


def load_merged_design_ids(manifest_path: str = DEFAULT_MANIFEST_PATH) -> set[str]:
    """Every current or archived design that puts several letters on one key."""
    out: set[str] = set()
    archive_path = os.path.join(os.path.dirname(manifest_path), "layout-geometry-archive.json")
    for path in (manifest_path, archive_path):
        with open(path, "r", encoding="utf-8") as f:
            out.update(design_id for design_id, spec in json.load(f)["designs"].items() if spec["hasMergedKeys"])
    return out


def load_historical_design_ids(manifest_path: str = DEFAULT_MANIFEST_PATH) -> set[str]:
    """Every layout id recorded before the reorganization, renamed or retired (`LayoutLineage`)."""
    with open(manifest_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    return set(data["lineage"].keys())


def current_form_geometry_id(stored: str | None, historical_design_ids: set[str]) -> str | None:
    """A recorded `geometry_id` in today's form. Build 134 (801c292) wrote `<designId>:<digest>` over
    the same text `g1:<digest>` hashes now, so under a historical design id it names that geometry."""
    if stored is None:
        return None
    prefix, sep, digest = stored.partition(":")
    if sep and prefix in historical_design_ids:
        return "g1:" + digest
    return stored


SESSION_ORIGINS = ("organic", "trainer", "playground")


def load_key_code_names(manifest_path: str = DEFAULT_MANIFEST_PATH) -> dict[int, str]:
    """Names of the keyboard's special key codes (`-2 -> ENTER`), exported from `KeyCode`."""
    with open(manifest_path, "r", encoding="utf-8") as f:
        data = json.load(f)
    return {int(code): name for code, name in data["keyCodes"].items()}


def key_code_name(code: int | None, names: dict[int, str]) -> str:
    if code is None:
        return "no key"
    if code == 0:
        return "slide trace"
    if code in names:
        return names[code]
    if code > 0:
        return repr(chr(code).lower())
    return f"code {code}"


# Rows that are not one completed press of their key_code: long_press/literal_flick/literal_qwerty
# store the explicitly chosen character, swipe/trackpad/backspace_swipe are drags, and press_cancel typed nothing.
NOT_A_COMPLETED_PRESS = {
    "press_cancel", "long_press", "literal_flick", "literal_qwerty",
    "swipe", "swipe_failed", "trackpad", "backspace_swipe",
}
# Slide-typing traces that reached release (decoded or not).
COMPLETED_SLIDE = {"swipe", "swipe_failed"}


def press_key(code: int) -> int:
    """Folds letter case so a shifted tap counts as a press of the same key."""
    if code <= 0:
        return code
    lower = chr(code).lower()
    return ord(lower) if len(lower) == 1 else code


def cancel_kind(row: sqlite3.Row) -> str:
    """Which population a cancel belongs to: a key press, a slide trace, or a long-press popup."""
    reason = row["cancel_reason"]
    if reason == "system_cancel_swipe":
        return "slide"
    if reason == "system_cancel_long_press":
        return "long_press"
    return "press"


def report_press_cancels(
    key_events: list[sqlite3.Row],
    sessions: list[sqlite3.Row],
    sess_cols: set[str],
    names: dict[int, str],
) -> None:
    """v6: presses that typed nothing, by reason, key, and the key the finger ended on."""
    cancels = [r for r in key_events if r["event_type"] == "press_cancel"]
    covered = (
        {s["id"] for s in sessions if s["schema_version"] is not None and s["schema_version"] >= 6}
        if "schema_version" in sess_cols
        else set()
    )
    print(
        f"\n--- Cancelled Key Presses (v6; sessions that record them: {len(covered)}/{len(sessions)}) ---"
    )
    if not cancels:
        print("  press_cancel rows: 0")
        return
    reasons = Counter(r["cancel_reason"] or "<none>" for r in cancels)
    print(f"  press_cancel rows: {len(cancels)} | reasons: " + ", ".join(f"{k}={v}" for k, v in reasons.most_common()))

    # One completed press per gesture: a held Backspace writes only its repeats (index 1..n),
    # all under one gesture_id. Rows without a gesture_id count once at repeat_index 0.
    typed_presses: dict[int, set[tuple[str, object]]] = defaultdict(set)
    completed_slides = 0
    for r in key_events:
        if r["session_id"] not in covered:
            continue
        if r["event_type"] in COMPLETED_SLIDE:
            completed_slides += 1
        if r["event_type"] in NOT_A_COMPLETED_PRESS:
            continue
        if r["gesture_id"]:
            typed_presses[press_key(r["key_code"])].add(("gesture", r["gesture_id"]))
        elif (r["repeat_index"] or 0) == 0:
            typed_presses[press_key(r["key_code"])].add(("row", r["id"]))

    rows_by_session: dict[int, list[sqlite3.Row]] = defaultdict(list)
    for r in key_events:
        rows_by_session[r["session_id"]].append(r)
    next_row: dict[int, sqlite3.Row | None] = {}
    for rows in rows_by_session.values():
        for i, r in enumerate(rows):
            if r["event_type"] == "press_cancel":
                next_row[r["id"]] = rows[i + 1] if i + 1 < len(rows) else None

    def retried(kind: str, code: int, nxt: sqlite3.Row | None) -> bool:
        if nxt is None:
            return False
        if kind == "slide":
            return nxt["event_type"] in COMPLETED_SLIDE
        if kind == "long_press":
            return nxt["event_type"] == "long_press"
        return nxt["event_type"] not in NOT_A_COMPLETED_PRESS and press_key(nxt["key_code"]) == code

    retry_label = {
        "press": "next key event typed the same key",
        "slide": "next key event was a slide trace",
        "long_press": "next key event was a long press",
    }

    groups: dict[tuple[str, int], list[sqlite3.Row]] = defaultdict(list)
    for r in cancels:
        groups[(cancel_kind(r), press_key(r["key_code"]))].append(r)
    for (kind, code), rows in sorted(groups.items(), key=lambda kv: -len(kv[1])):
        uncovered = sum(1 for r in rows if r["session_id"] not in covered)
        in_covered = len(rows) - uncovered
        if kind == "press":
            title = key_code_name(code, names)
            typed = len(typed_presses[code])
            share_str = f"typed={typed} -> cancelled share {pct(in_covered, in_covered + typed)}"
        elif kind == "slide":
            title = "slide trace"
            share_str = (
                f"completed traces={completed_slides} -> cancelled share "
                f"{pct(in_covered, in_covered + completed_slides)}"
            )
        else:
            title = f"long-press popup on {key_code_name(code, names)}"
            share_str = "cancelled share n/a (a completed long press records the chosen character, not the key)"
        targets = Counter(key_code_name(r["cancel_target_code"], names) for r in rows)
        retries = 0
        gaps = []
        for r in rows:
            nxt = next_row[r["id"]]
            if not retried(kind, code, nxt):
                continue
            retries += 1
            if nxt["down_ts_ms"] is not None and r["up_ts_ms"] is not None:
                gaps.append(nxt["down_ts_ms"] - r["up_ts_ms"])
        held = [r["duration_ms"] for r in rows if r["duration_ms"] is not None]
        gap_str = f", median gap {median(gaps):.0f}ms (n={len(gaps)})" if gaps else ""
        held_str = f"{median(held):.0f}ms" if held else "n/a"
        uncovered_str = f" (+{uncovered} in sessions without schema_version)" if uncovered else ""
        print(
            f"  {title}: cancelled={len(rows)}{uncovered_str}, {share_str} | held until cancel med={held_str}\n"
            f"    ended on: " + ", ".join(f"{k}={v}" for k, v in targets.most_common()) + "\n"
            f"    {retry_label[kind]}: {pct(retries, len(rows))}{gap_str}"
        )


def report_dictations(dictations: list[sqlite3.Row], cols: set[str], inserted: set[str]) -> None:
    """Dictations in times and counts. What a row lacks is not known, so each figure says how many rows it comes from.

    [inserted]: the names (`operation_id`) of those whose words got into a field.
    """

    def known(column: str) -> list:
        return [r[column] for r in dictations if r[column] is not None]

    def line(label: str, values: list, figure: Callable[[], str]) -> None:
        print(f"  {label:<15}: n={len(values)}/{len(dictations)}" + (f", {figure()}" if values else ""))

    def times(label: str, column: str) -> None:
        ms = known(column)
        line(label, ms, lambda: f"med={median(ms):.0f}ms, p95={percentile(ms, 0.95):.0f}ms")

    # One that went on after it was closed has a row for each time, the last with all its words. Before v11 only an inserted one has a name.
    last_rows = {r["operation_id"] or r["id"]: r for r in dictations}
    outcomes = Counter(r["outcome"] for r in dictations)
    print("\n--- Dictations (v9; from the microphone's opening on since v11) ---")
    print(
        f"Dictations: {len(last_rows)} in {len(dictations)} rows, {len(last_rows.keys() & inserted)} of them in a field in the end"
        " | rows by outcome: " + ", ".join(f"{k}={v}" for k, v in outcomes.most_common())
        + f" | words: {sum(r['word_count'] for r in last_rows.values())}"
        f", never confirmed: {sum(r['unconfirmed_words'] for r in last_rows.values())}"
    )
    times("Listening", "listening_ms")
    times("First words", "first_word_ms")
    if "word_certainty" not in cols:
        return
    times("Microphone open", "mic_open_ms")
    times("Insert to text", "insert_ms")
    ends = known("early_ends")
    line("Ended by itself", ends, lambda: (
        f"{sum(ends)} times in {sum(1 for n in ends if n)} dictations, "
        f"microphone closed for {sum(known('early_closed_ms'))}ms"
    ))
    sources = {name: known(f"listed_{name}") for name in ("text", "mended", "saved", "learned")}
    lists = list(zip(*sources.values(), strict=True))
    line("Words listed", lists, lambda: (
        "med " + ", ".join(f"{name}={median(words):.0f}" for name, words in sources.items())
        + f", none at all: {sum(1 for words in lists if not any(words))}"
    ))
    certainty = known("word_certainty")
    levels = Counter("".join(certainty))
    line("Certainty", certainty, lambda: (
        f"words rated: {pct(levels.total() - levels['0'], levels.total())}, "
        + ", ".join(f"{level}={levels[level]}" for level in "12345")
    ))
    starts = [json.loads(r) for r in known("word_start_ms")]
    line("Word times", starts, lambda: (
        f"words timed: {pct(sum(ms is not None for r in starts for ms in r), sum(map(len, starts)))}"
    ))
    readings = known("other_readings")
    line("Other readings", readings, lambda: f"{sum(readings)} in {sum(known('other_reading_stretches'))} stretches")
    print("    A dictation not counted here had none, or nothing was said about them.")


# The first installed build that judges a tap on a merged key by the key (75b01d1).
MERGED_SURVIVAL_BUILD = 134


def tap_survival(row: sqlite3.Row, session: sqlite3.Row | None, merged_designs: set[str]) -> int | None:
    """1 when what a tap typed was kept, 0 when it was deleted or replaced, None when that is not known.

    Older builds compared letters, so on a board with merged keys a word that came out with another
    letter of the same key marked its taps as replaced; there the recorded value says nothing."""
    if row["qwerty_design"] in merged_designs and (
        session is None or session["version_code"] < MERGED_SURVIVAL_BUILD
    ):
        return None
    return row["survived"]


KEY_BOX_COLUMNS = {"key_row", "key_col", "key_center_x", "key_center_y", "key_width_px", "key_height_px"}


def presses_begun_on_another_key(
    key_events: list[sqlite3.Row],
    session_by_id: dict[int, sqlite3.Row],
    key_cols: set[str],
) -> tuple[set[int], set[int]]:
    """Row ids of presses whose touch-down was on another key than the one they typed, so that it says
    nothing about aim at that key: those v9 recorded so (`key_changed`), and older ones shown so.

    Before v9 a finger that slid onto a neighbour was stored like any press. Its touch-down shows the
    slide when it is outside the recorded key's painted box and inside another key's, as painted on the
    same board. In a gap, or past the last row, it shows nothing, and the press stays."""
    has_flag = "key_changed" in key_cols
    typed = [r for r in key_events if r["event_type"] != "press_cancel"]
    recorded = {r["id"] for r in typed if has_flag and r["key_changed"] == 1}
    if not KEY_BOX_COLUMNS <= key_cols:
        return recorded, set()

    def board(r: sqlite3.Row) -> tuple:
        session = session_by_id.get(r["session_id"])
        return (
            session["version_code"] if session is not None else None,
            r["qwerty_design"], r["height_preset"], r["number_row"],
            (r["layer_before"] if "layer_before" in key_cols else None) or r["layout"],
            r["kb_width_px"], r["kb_height_px"],
            r["adapted_active"] if "adapted_active" in key_cols else None,
        )

    def inside(r: sqlite3.Row, box: tuple[float, float, float, float]) -> bool:
        cx, cy, w, h = box
        return abs(r["down_x"] - cx) <= w / 2 and abs(r["down_y"] - cy) <= h / 2

    boxed = [
        (r, (r["key_row"], r["key_col"]), (r["key_center_x"], r["key_center_y"], r["key_width_px"], r["key_height_px"]))
        for r in typed
        if not any(r[c] is None for c in KEY_BOX_COLUMNS | {"down_x", "down_y"})
    ]
    painted: dict[tuple, dict[tuple[int, int], set[tuple]]] = defaultdict(lambda: defaultdict(set))
    for r, key, box in boxed:
        painted[board(r)][key].add(box)
    shown = {
        r["id"]
        for r, key, box in boxed
        if not (has_flag and r["key_changed"] is not None)
        and not inside(r, box)
        and any(inside(r, b) for other, boxes in painted[board(r)].items() if other != key for b in boxes)
    }
    return recorded, shown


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


def percentile(values: list[float | int], q: float) -> float | None:
    if not values:
        return None
    s = sorted(values)
    idx = (len(s) - 1) * q
    lo = int(math.floor(idx))
    hi = int(math.ceil(idx))
    if lo == hi:
        return float(s[lo])
    return float(s[lo]) + (idx - lo) * (float(s[hi]) - float(s[lo]))


def median(values: list[float | int]) -> float | None:
    return percentile(values, 0.50)


def key_event_clock_and_ts(row: sqlite3.Row, key_cols: set[str]) -> tuple[str, int] | None:
    """Returns `(clock_domain, ts_ms)` strictly preserving clock-domain separation."""
    if "down_ts_ms" in key_cols and row["down_ts_ms"] is not None:
        return ("mono", int(row["down_ts_ms"]))
    if "event_mono_ms" in key_cols and row["event_mono_ms"] is not None:
        return ("mono", int(row["event_mono_ms"]))
    if row["ts_ms"] is not None:
        return ("wall", int(row["ts_ms"]))
    return None


# Of a longer pause between two key events, this much counts as typing.
SPEED_PAUSE_MS = 2000
SPEED_MIN_KEY_EVENTS = 20
BOOTSTRAP_DRAWS = 2000
DELETING = {"backspace", "forward_delete", "backspace_swipe"}


def typing_speed_samples(
    key_events: list[sqlite3.Row],
    corr_events: list[sqlite3.Row],
    corr_cols: set[str],
    current_layouts: dict[str, str],
) -> tuple[dict[str, list[tuple[int, int, int]]], Counter[str]]:
    """For each layout, one (characters, active ms, ms of it deleting) per session whose speed can be
    measured, and how many sessions were left out for which reason.

    Characters are those the key events put in, minus those they deleted, plus what applied
    corrections added or took away, never below 0. The space the keyboard adds after a tapped
    suggestion is not recorded and not counted. An old layout id counts as its current one."""
    keys_of: dict[int, list[sqlite3.Row]] = defaultdict(list)
    for r in key_events:
        keys_of[r["session_id"]].append(r)
    corrections_of: dict[int, list[sqlite3.Row]] = defaultdict(list)
    for r in corr_events:
        if "outcome" not in corr_cols or r["outcome"] in (None, "applied", "unverified"):
            corrections_of[r["session_id"]].append(r)

    samples: dict[str, list[tuple[int, int, int]]] = defaultdict(list)
    left_out: Counter[str] = Counter()
    for sid, keys in keys_of.items():
        kinds = {r["event_type"] for r in keys} | {r["kind"] for r in corrections_of[sid]}
        layouts = {current_layouts.get(r["qwerty_design"], r["qwerty_design"] or "<not recorded>") for r in keys}
        changes = [key_length_change(r["event_type"], r["key_label"]) for r in keys] + [
            correction_length_change(r["kind"], r["before_word"], r["after_word"]) for r in corrections_of[sid]]
        if len(keys) < SPEED_MIN_KEY_EVENTS:
            left_out[f"fewer than {SPEED_MIN_KEY_EVENTS} key events"] += 1
        elif kinds & {"swipe", "swipe_commit"}:
            left_out["swiped words"] += 1
        elif "voice_commit" in kinds:
            left_out["dictated text"] += 1
        elif len(layouts) > 1:
            left_out["more than one layout"] += 1
        elif None in changes:
            left_out["an edit of unrecorded length"] += 1
        else:
            active_ms = deleting_ms = 0
            for before, r in zip(keys, keys[1:]):
                gap = min(max(r["ts_ms"] - before["ts_ms"], 0), SPEED_PAUSE_MS)
                active_ms += gap
                if r["event_type"] in DELETING:
                    deleting_ms += gap
            samples[layouts.pop()].append((max(sum(changes), 0), active_ms, deleting_ms))
    return samples, left_out


def words_per_minute(samples: list[tuple[int, int, int]]) -> float:
    return sum(chars for chars, _, _ in samples) / 5 / (sum(active for _, active, _ in samples) / 60000)


def report_typing_speed(samples: dict[str, list[tuple[int, int, int]]], left_out: Counter[str]) -> None:
    measured = sum(len(rows) for rows in samples.values())
    print(
        "\n--- Typing Speed by Layout ---\n"
        "  Characters typed minus those deleted, corrections included, / 5 per minute; "
        f"a pause counts for at most {SPEED_PAUSE_MS / 1000:g} s\n"
        f"  measured sessions: {measured}/{measured + sum(left_out.values())}"
        + "".join(f" | {reason}: {n}" for reason, n in left_out.most_common())
    )
    draws = random.Random(0)  # the same database gives the same ranges
    for layout, rows in sorted(samples.items(), key=lambda kv: -sum(active for _, active, _ in kv[1])):
        active_ms = sum(active for _, active, _ in rows)
        if len(rows) > 1:
            redrawn = [words_per_minute(draws.choices(rows, k=len(rows))) for _ in range(BOOTSTRAP_DRAWS)]
            spread = f"95% range {percentile(redrawn, 0.025):.1f}-{percentile(redrawn, 0.975):.1f}"
        else:
            spread = "no range from one session"
        print(
            f"  [{layout}] {words_per_minute(rows):.1f} wpm ({spread}) | sessions={len(rows)}, "
            f"minutes={active_ms / 60000:.1f} | deleting={100 * sum(ms for _, _, ms in rows) / active_ms:.1f}% of the time"
        )


def analyze(
    db_path: str,
    export_cases_path: str | None,
    show_samples: bool = False,
    manifest_path: str = DEFAULT_MANIFEST_PATH,
    origin: str = "organic",
) -> int:
    if origin not in SESSION_ORIGINS:
        raise ValueError(f"origin must be one of {SESSION_ORIGINS}, got {origin!r}")
    if not os.path.exists(db_path):
        print(f"ERROR: Telemetry database not found: {db_path}", file=sys.stderr)
        return 1

    _, design_key_centers, design_spacebar_y = load_geometry_manifest(manifest_path)
    geometry_ids = load_geometry_ids(manifest_path)
    historical_design_ids = load_historical_design_ids(manifest_path)
    key_code_names = load_key_code_names(manifest_path)
    merged_design_ids = load_merged_design_ids(manifest_path)

    conn = connect_ro(db_path)
    conn.row_factory = sqlite3.Row

    pragma_user_version = int(conn.execute("PRAGMA user_version").fetchone()[0])
    sess_cols = table_columns(conn, "typing_sessions")
    key_cols = table_columns(conn, "key_events")
    corr_cols = table_columns(conn, "correction_events")
    has_ui_events = table_exists(conn, "ui_events")
    has_draft_commits = table_exists(conn, "draft_commits")
    draft_cols = table_columns(conn, "draft_commits") if has_draft_commits else set()
    has_feedback_impressions = table_exists(conn, "feedback_impressions")
    has_message_revisions = table_exists(conn, "message_revisions")
    voice_cols = table_columns(conn, "voice_dictations")

    sessions = conn.execute("SELECT * FROM typing_sessions ORDER BY id ASC").fetchall()
    key_events = conn.execute("SELECT * FROM key_events ORDER BY id ASC").fetchall()
    corr_events = conn.execute("SELECT * FROM correction_events ORDER BY id ASC").fetchall()
    ui_events = conn.execute("SELECT * FROM ui_events ORDER BY id ASC").fetchall() if has_ui_events else []
    draft_commits = conn.execute("SELECT * FROM draft_commits ORDER BY id ASC").fetchall() if has_draft_commits else []
    impressions = (
        conn.execute("SELECT * FROM feedback_impressions ORDER BY id ASC").fetchall()
        if has_feedback_impressions
        else []
    )
    revisions = (
        conn.execute("SELECT * FROM message_revisions ORDER BY id ASC").fetchall()
        if has_message_revisions
        else []
    )
    dictations = conn.execute("SELECT * FROM voice_dictations ORDER BY id ASC").fetchall() if voice_cols else []

    # Trainer drills and playground typing are reported apart from ordinary typing, never pooled.
    # A row whose session is missing counts as organic, as in the keyboard's own queries.
    origin_by_session = {r["id"]: session_origin(r, sess_cols) for r in sessions}
    origin_counts = Counter(origin_by_session.values())

    def in_origin(rows: list[sqlite3.Row]) -> list[sqlite3.Row]:
        return [r for r in rows if origin_by_session.get(r["session_id"], "organic") == origin]

    all_session_count = len(sessions)
    sessions = [r for r in sessions if origin_by_session[r["id"]] == origin]
    key_events = in_origin(key_events)
    # What the editor reported is stored among the key events but has no key behind it, so it
    # is counted here and enters no figure about keys.
    editor_reports = Counter(r["event_type"] for r in key_events if r["event_type"] in EDITOR_EVENTS)
    key_events = [r for r in key_events if r["event_type"] not in EDITOR_EVENTS]
    corr_events = in_origin(corr_events)
    ui_events = in_origin(ui_events)
    draft_commits = in_origin(draft_commits)
    impressions = in_origin(impressions)
    revisions = in_origin(revisions)
    dictations = in_origin(dictations)

    # Where the keys of a board without rows stand, the recording says itself. Its current revision is the one typed on last.
    board_files = free_boards.files(conn)
    typed_on_last = {r["qwerty_design"]: r["geometry_id"] for r in key_events if board_files and r["geometry_id"] in board_files}
    for design_id, geometry_id in typed_on_last.items():
        design_key_centers[design_id] = free_boards.design(board_files[geometry_id])["keys"]
        geometry_ids[design_id] = geometry_id

    session_by_id = {r["id"]: r for r in sessions}
    sessions_with_keys = len({r["session_id"] for r in key_events})
    sessions_with_text = sum(1 for r in sessions if r["final_text"] and r["final_text"].strip())
    if table_exists(conn, "boards"):
        schema_ver = 12
    elif "meant_letter" in key_cols and "word_certainty" in voice_cols:
        schema_ver = 11
    elif "rule_json" in key_cols:
        schema_ver = 10
    elif "key_changed" in key_cols:
        schema_ver = 9
    elif "session_origin" in sess_cols:
        schema_ver = 8
    elif "geometry_id" in key_cols:
        schema_ver = 7
    elif "cancel_reason" in key_cols:
        schema_ver = 6
    elif "message_id" in draft_cols:
        schema_ver = 5
    elif has_feedback_impressions and "event_mono_ms" in key_cols:
        schema_ver = 4
    elif "key_center_x" in key_cols and "number_row" in sess_cols:
        schema_ver = 3
    elif "operation_id" in corr_cols and has_ui_events:
        schema_ver = 2
    else:
        schema_ver = 1

    print(
        f"=== McPhee Telemetry Evaluation (schema v{schema_ver}, PRAGMA user_version={pragma_user_version}): {db_path} ==="
    )
    print(
        f"Session origin: {origin} ({len(sessions)}/{all_session_count} sessions); all origins: "
        + ", ".join(
            f"{o}={origin_counts.get(o, 0)}"
            for o in list(SESSION_ORIGINS) + sorted(set(origin_counts) - set(SESSION_ORIGINS))
        )
        + "; --origin selects another"
    )
    print(
        f"Sessions: {len(sessions)} (with_keys={sessions_with_keys}, with_final_text={sessions_with_text}) "
        f"| Key events: {len(key_events)} | Corrections: {len(corr_events)} "
        f"| UI events: {len(ui_events)} | Drafts: {len(draft_commits)} "
        f"| Impressions: {len(impressions)} | Revisions: {len(revisions)}"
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
    if editor_reports:
        print("Selections and restarts the editor reported:", ", ".join(f"{k}={v}" for k, v in editor_reports.most_common()))

    has_repeat = "repeat_index" in key_cols
    if "duration_ms" in key_cols:
        durations = [
            r["duration_ms"]
            for r in key_events
            if r["event_type"] == "tap"
            and r["duration_ms"] is not None
            and (not has_repeat or (r["repeat_index"] or 0) == 0)
        ]
        if durations:
            med = median(durations)
            p95 = percentile(durations, 0.95)
            avg = sum(durations) / len(durations)
            print(f"Tap hold duration (non-repeat): n={len(durations)}, avg={avg:.1f}ms, med={med:.0f}ms, p95={p95:.0f}ms")

    corr_kinds = Counter(r["kind"] for r in corr_events)
    if corr_kinds:
        print("Correction events:", ", ".join(f"{k}={v}" for k, v in corr_kinds.most_common()))

    if "outcome" in corr_cols:
        outcomes = Counter((r["outcome"] or "applied") for r in corr_events)
        print("Correction outcomes:", ", ".join(f"{k}={v}" for k, v in outcomes.most_common()))

    # Exact causal auto-correct survival using operation_id -> target_operation_id.
    has_causal = "operation_id" in corr_cols and "target_operation_id" in corr_cols
    reverted_op_ids: set[str] = set()
    corr_kind_by_op: dict[str, str] = {}
    if has_causal:
        for r in corr_events:
            op_id = r["operation_id"]
            if op_id:
                corr_kind_by_op[op_id] = r["kind"]
        for r in corr_events:
            outcome = (r["outcome"] or "applied") if "outcome" in corr_cols else "applied"
            if outcome != "applied":
                continue
            if r["kind"] in ("auto_correct_reverted", "suggestion_reverted", "capitalize_reverted", "edit_undone", "swipe_reverted"):
                tid = r["target_operation_id"]
                if tid:
                    reverted_op_ids.add(tid)

    linked_auto = [
        r
        for r in corr_events
        if r["kind"] == "auto_correct"
        and (not ("outcome" in corr_cols) or (r["outcome"] or "applied") == "applied")
        and has_causal
        and r["operation_id"]
    ]
    unlinked_auto = [
        r
        for r in corr_events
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
            1
            for r in corr_events
            if r["kind"] == "auto_correct_reverted" and (not has_causal or not r["target_operation_id"])
        )
        print(
            f"Auto-correct survival (legacy unlinked v1): "
            f"applied={len(unlinked_auto)}, unlinked_reverts={unlinked_rev}"
        )

    tap_accepts = [
        r
        for r in corr_events
        if r["kind"] == "tap_suggestion_accepted"
        and (not ("outcome" in corr_cols) or (r["outcome"] or "applied") == "applied")
    ]
    ignored = corr_kinds.get("suggestion_ignored", 0)
    rank_counts = Counter(r["chosen_rank"] for r in tap_accepts)
    rank_summary = ", ".join(
        f"rank{k if k is not None else '?'}={v}"
        for k, v in sorted(rank_counts.items(), key=lambda x: (999 if x[0] is None else x[0]))
    )
    print(f"Tap suggestions: accepted={len(tap_accepts)} ({rank_summary or 'none'}) | ignored={ignored}")

    if "latency_ms" in corr_cols:
        corr_lats_by_kind: dict[str, list[int]] = defaultdict(list)
        for r in corr_events:
            lat = r["latency_ms"]
            if lat is not None and lat >= 0:
                corr_lats_by_kind[r["kind"]].append(int(lat))
        if corr_lats_by_kind:
            lat_parts = []
            for k, vals in sorted(corr_lats_by_kind.items(), key=lambda kv: -len(kv[1])):
                lat_parts.append(f"{k}(n={len(vals)}, med={median(vals):.0f}ms, p95={percentile(vals, 0.95):.0f}ms)")
            print("Correction latencies:", ", ".join(lat_parts))

    swipe_ok = corr_kinds.get("swipe_commit", 0)
    swipe_alt = corr_kinds.get("swipe_alt_accepted", 0)
    swipe_rev = corr_kinds.get("swipe_reverted", 0)
    swipe_fail = key_types.get("swipe_failed", 0)
    print(f"Swipe outcomes: commits={swipe_ok}, alt_swaps={swipe_alt}, reverts={swipe_rev}, empty_failed={swipe_fail}")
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
            fail_counts = Counter(f"{r['control_id']}:{r['action']}:{r['outcome']}:{r['error_code']}" for r in failed_ui)
            print(
                f"Non-applied UI events ({len(failed_ui)} total): "
                + ", ".join(f"{k}={v}" for k, v in fail_counts.most_common(10))
            )
            if show_samples:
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
        if "message_id" in draft_cols:
            with_msg = [r for r in draft_commits if r["message_id"]]
            sends = [r for r in draft_commits if r["trigger"] == "enter_send"]
            send_outcomes = Counter((r["outcome"] or "unknown") for r in sends)
            print(
                f"  messages={len({r['message_id'] for r in with_msg})} "
                f"(rows with message_id {len(with_msg)}/{len(draft_commits)}; "
                f"rows sharing a message count once in personal learning)"
            )
            if sends:
                print("  enter_send outcomes: " + ", ".join(f"{k}={v}" for k, v in send_outcomes.most_common()))

    # --- UI Feedback Effectiveness (v4) ---
    if impressions:
        imp_outcomes = Counter((r["outcome"] or "shown") for r in impressions)
        comp_ms = [int(r["compute_ms"]) for r in impressions if r["compute_ms"] is not None and r["compute_ms"] >= 0]
        rend_ms = [int(r["render_latency_ms"]) for r in impressions if r["render_latency_ms"] is not None and r["render_latency_ms"] >= 0]
        dwell_ms = [int(r["dwell_ms"]) for r in impressions if r["dwell_ms"] is not None and r["dwell_ms"] >= 0]
        clipped_count = 0
        total_with_lower = 0
        for r in impressions:
            try:
                all_l = json.loads(r["all_lower_json"]) if r["all_lower_json"] else []
                vis_l = json.loads(r["visible_lower_json"]) if r["visible_lower_json"] else []
            except Exception:
                continue
            if all_l:
                total_with_lower += 1
                if len(vis_l) < len(all_l):
                    clipped_count += 1
        print("\n--- UI Feedback Effectiveness (v4) ---")
        print(
            f"Impressions: {len(impressions)} | outcomes: "
            + ", ".join(f"{k}={v}" for k, v in imp_outcomes.most_common())
        )
        if comp_ms:
            print(f"  Compute latency : n={len(comp_ms)}, med={median(comp_ms):.0f}ms, p95={percentile(comp_ms, 0.95):.0f}ms")
        if rend_ms:
            print(f"  Render latency  : n={len(rend_ms)}, med={median(rend_ms):.0f}ms, p95={percentile(rend_ms, 0.95):.0f}ms")
        if dwell_ms:
            print(f"  Visible dwell   : n={len(dwell_ms)}, med={median(dwell_ms):.0f}ms, p95={percentile(dwell_ms, 0.95):.0f}ms")
        if total_with_lower > 0:
            print(f"  Viewport clipped: {pct(clipped_count, total_with_lower)} lower-band renders had off-screen chips")

    # --- Message Progression & Shadow Integrity (v4) ---
    if revisions:
        msg_ids = {r["message_id"] for r in revisions}
        rev_reasons = Counter(r["reason"] for r in revisions)
        shadow_checked = [r for r in revisions if r["shadow_diverged"] is not None]
        shadow_div = sum(1 for r in shadow_checked if r["shadow_diverged"] == 1)
        print("\n--- Message Progression & Shadow Integrity (v4) ---")
        print(
            f"Messages: {len(msg_ids)} | Revisions: {len(revisions)} "
            f"(avg {len(revisions) / max(1, len(msg_ids)):.1f}/msg) | "
            f"shadow_diverged={pct(shadow_div, len(shadow_checked))}"
        )
        print("  Reasons:", ", ".join(f"{k}={v}" for k, v in rev_reasons.most_common()))

    if dictations:
        # A cancelled one that was shown again is inserted by a commit with its name, and has no other row.
        report_dictations(
            dictations, voice_cols,
            {r["operation_id"] for r in corr_events if r["kind"] == "voice_commit" and r["outcome"] in ("applied", "unverified")},
        )

    # --- Physical Touch Contact & Phone Posture Summary (v4) ---
    if "touch_angle_rad" in key_cols or "pitch_deg" in key_cols:
        angles_deg = [
            math.degrees(float(r["touch_angle_rad"]))
            for r in key_events
            if "touch_angle_rad" in key_cols and r["touch_angle_rad"] is not None
        ]
        majors = [
            float(r["touch_major_px"])
            for r in key_events
            if "touch_major_px" in key_cols and r["touch_major_px"] is not None and r["touch_major_px"] > 0
        ]
        minors = [
            float(r["touch_minor_px"])
            for r in key_events
            if "touch_minor_px" in key_cols and r["touch_minor_px"] is not None and r["touch_minor_px"] > 0
        ]
        pressures = [
            float(r["touch_pressure"])
            for r in key_events
            if "touch_pressure" in key_cols and r["touch_pressure"] is not None
        ]
        pitches = [
            float(r["pitch_deg"])
            for r in key_events
            if "pitch_deg" in key_cols and r["pitch_deg"] is not None
        ]
        rolls = [
            float(r["roll_deg"])
            for r in key_events
            if "roll_deg" in key_cols and r["roll_deg"] is not None
        ]
        rollover_rows = [r for r in key_events if "rollover_release" in key_cols and r["rollover_release"] is not None]
        rollover_n = sum(1 for r in rollover_rows if r["rollover_release"] == 1)
        repeat_rows = [r for r in key_events if has_repeat and r["repeat_index"] is not None]
        repeat_n = sum(1 for r in repeat_rows if r["repeat_index"] > 0)
        if angles_deg or majors or pitches or rollover_rows:
            print("\n--- Physical Touch & Phone Posture (v4) ---")
            if angles_deg:
                print(
                    f"  Touch angle  : n={len(angles_deg)}, med={median(angles_deg):+.1f}deg, "
                    f"p95={percentile([abs(a) for a in angles_deg], 0.95):.1f}deg"
                )
            if majors:
                minor_str = f", minor_med={median(minors):.1f}px" if minors else ""
                print(f"  Touch pad px : n={len(majors)}, major_med={median(majors):.1f}px{minor_str}")
            if pressures:
                print(f"  Touch press  : n={len(pressures)}, med={median(pressures):.2f}")
            if rollover_rows:
                print(f"  Rollover rel : {pct(rollover_n, len(rollover_rows))} | Hold repeats: {pct(repeat_n, len(repeat_rows))}")
            if pitches:
                roll_str = f" | roll med={median(rolls):+.1f}deg" if rolls else ""
                print(f"  Phone tilt   : n={len(pitches)}, pitch med={median(pitches):+.1f}deg{roll_str}")

    if "cancel_reason" in key_cols:
        report_press_cancels(key_events, sessions, sess_cols, key_code_names)

    has_geom = "qwerty_design" in key_cols and "height_preset" in key_cols
    survival = (
        {
            r["id"]: tap_survival(r, session_by_id.get(r["session_id"]), merged_design_ids)
            for r in key_events
            if r["event_type"] == "tap"
        }
        if "survived" in key_cols and has_geom
        else {}
    )
    has_key_box = "key_center_x" in key_cols and "key_width_px" in key_cols
    has_geometry_id = "geometry_id" in key_cols
    has_merged_col = "merged_chars" in key_cols
    has_kb_dim = "kb_width_px" in key_cols
    has_corr_geom = "qwerty_design" in corr_cols and "height_preset" in corr_cols

    slid_recorded, slid_shown = presses_begun_on_another_key(key_events, session_by_id, key_cols)
    slid = slid_recorded | slid_shown
    if slid:
        print(
            f"\nPresses that began on another key and slid onto the one they typed: {len(slid)} "
            f"(recorded since v9: {len(slid_recorded)}; before v9, shown by a touch-down inside another key's box: "
            f"{len(slid_shown)}); the aim figures below leave them out"
        )

    def corr_geom(r: sqlite3.Row) -> tuple[str, str]:
        if has_corr_geom and r["qwerty_design"]:
            return (r["qwerty_design"], r["height_preset"] or "<unknown>")
        sess = session_by_id.get(r["session_id"])
        if sess is not None and "qwerty_design" in sess_cols:
            return (sess["qwerty_design"] or "<legacy_untagged>", sess["height_preset"] or "<unknown>")
        return ("<legacy_untagged>", "<unknown>")

    if has_geom:
        current_layouts = (
            dict(conn.execute("SELECT recorded_design, current_layout_id FROM layout_lineage "
                              "WHERE current_layout_id IS NOT NULL"))
            if table_exists(conn, "layout_lineage")
            else {}
        )
        report_typing_speed(*typing_speed_samples(key_events, corr_events, corr_cols, current_layouts))

    # --- Per-Layout Comparison Scorecard (strict same-clock timing) ---
    if has_geom:
        geom_counts: dict[tuple[str, str], Counter[str]] = defaultdict(Counter)
        geom_sessions: dict[tuple[str, str], set[int]] = defaultdict(set)
        geom_survived: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [kept, known]
        geom_ikis: dict[tuple[str, str], list[int]] = defaultdict(list)
        geom_clock_skips: Counter[tuple[str, str]] = Counter()

        last_tap_by_sess: dict[int, tuple[tuple[str, str], str, int]] = {}

        for row in key_events:
            g = (row["qwerty_design"] or "<legacy_untagged>", row["height_preset"] or "<unknown>")
            et = row["event_type"]
            sid = row["session_id"]
            geom_counts[g][et] += 1
            geom_sessions[g].add(sid)
            if survival.get(row["id"]) is not None:
                geom_survived[g][1] += 1
                geom_survived[g][0] += survival[row["id"]]
            clk_ts = key_event_clock_and_ts(row, key_cols)
            if clk_ts is not None and et in ("tap", "boundary"):
                domain, ts = clk_ts
                prev_tap = last_tap_by_sess.get(sid)
                if prev_tap is not None and prev_tap[0] == g:
                    if prev_tap[1] != domain:
                        geom_clock_skips[g] += 1
                    else:
                        dt = ts - prev_tap[2]
                        if 25 <= dt <= 1500:
                            geom_ikis[g].append(dt)
                last_tap_by_sess[sid] = (g, domain, ts)

        geom_auto: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [survived, total]
        geom_sugg: dict[tuple[str, str], list[int]] = defaultdict(lambda: [0, 0])  # [rank0, total_accept]
        for r in corr_events:
            g = corr_geom(r)
            outcome = (r["outcome"] or "applied") if "outcome" in corr_cols else "applied"
            if r["kind"] == "auto_correct" and outcome == "applied" and has_causal and r["operation_id"]:
                geom_auto[g][1] += 1
                if r["operation_id"] not in reverted_op_ids:
                    geom_auto[g][0] += 1
            elif r["kind"] == "tap_suggestion_accepted" and outcome == "applied":
                geom_sugg[g][1] += 1
                if r["chosen_rank"] == 0:
                    geom_sugg[g][0] += 1

        print("\n--- Per-Layout Comparison Scorecard (same-clock timing) ---")
        unusable = sum(1 for r in key_events if r["id"] in survival and survival[r["id"]] is None and r["survived"] is not None)
        if unusable:
            print(
                f"  tap survival leaves out {unusable} taps on merged-key boards from builds before "
                f"{MERGED_SURVIVAL_BUILD}, which judged them by letter instead of by key"
            )
        for g, c in sorted(geom_counts.items(), key=lambda kv: -sum(kv[1].values())):
            t = c.get("tap", 0)
            b = c.get("backspace", 0)
            fd = c.get("forward_delete", 0)
            mod = c.get("modifier", 0)
            tp = c.get("trackpad", 0)
            surv_kept, surv_known = geom_survived[g]
            med_iki = median(geom_ikis[g])
            skips = geom_clock_skips[g]
            skip_note = f", clk_skip={skips}" if skips > 0 else ""
            iki_str = f"{med_iki:.0f}ms (n={len(geom_ikis[g])}{skip_note})" if med_iki else f"n/a{skip_note}"
            a_ok, a_tot = geom_auto[g]
            s_r0, s_tot = geom_sugg[g]
            print(
                f"  [{g[0]} / {g[1]}] sess={len(geom_sessions[g])} taps={t} iki={iki_str}\n"
                f"    bksp={pct(b, t)} | fdel={fd} | tap_surv={pct(surv_kept, surv_known)} "
                f"| auto_surv={pct(a_ok, a_tot)} | sugg_r0={pct(s_r0, s_tot)}\n"
                f"    boundary={c.get('boundary', 0)} (abs={c.get('boundary_absorbed', 0)}) "
                f"| long={c.get('long_press', 0)} | mod={mod} | trackpad={tp} | nav={c.get('nav', 0)}"
            )

    # --- Session Config Breakdown (v3+) ---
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
            print("\n--- Session Config Breakdown (v3+) ---")
            for cfg, (ns, nt, nb) in sorted(cfg_stats.items(), key=lambda kv: -kv[1][1]):
                print(f"  {' | '.join(cfg)}: sess={ns}, taps={nt}, bksp={pct(nb, nt)}")

    # --- Spacebar Thumb-Zone Balance & Non-Letter Key Physics (v3+) ---
    if has_key_box and has_kb_dim:
        space_sides: dict[str, list[int]] = defaultdict(lambda: [0, 0])  # [left, right]
        space_cols: dict[str, Counter[int]] = defaultdict(Counter)
        non_letter_hits: dict[tuple[str, str], list[tuple[float, float, int | None]]] = defaultdict(list)

        for row in key_events:
            if row["id"] in slid:
                continue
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
            if (
                et in ("boundary", "backspace", "forward_delete", "enter", "nav")
                and (not has_repeat or (row["repeat_index"] or 0) == 0)
                and None not in (dx_px, dy_px, cx_px, cy_px, kw, kh)
                and kw > 1
                and kh > 1
            ):
                bucket = "Space" if (et == "boundary" and row["key_code"] == -3) else (
                    "Punct" if et == "boundary" else et
                )
                norm_dx = (dx_px - cx_px) / kw
                norm_dy = (dy_px - cy_px) / kh
                non_letter_hits[(design, bucket)].append((norm_dx, norm_dy, row["duration_ms"]))

        if space_sides:
            print("\n--- Spacebar Thumb-Zone Balance (v3+) ---")
            for design, (left_n, right_n) in sorted(space_sides.items(), key=lambda kv: -(kv[1][0] + kv[1][1])):
                tot = left_n + right_n
                col_str = ", ".join(f"col{c}={n}" for c, n in sorted(space_cols[design].items()))
                print(
                    f"  [{design}]: left_half={pct(left_n, tot)}, right_half={pct(right_n, tot)}"
                    + (f" | by_col: {col_str}" if col_str else "")
                )

        if non_letter_hits:
            print("\n--- Non-Letter Key Physics (rendered key-box fraction, non-repeat) ---")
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

    # --- Merged-Key Performance (q·w, j·k, z·x, q·z, i·j, y·u, j·q·x·z, y·u·h, etc.) ---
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
                if survival.get(row["id"]) is not None:
                    st["surv_known"] += 1
                    st["surv_ok"] += survival[row["id"]]
            elif row["event_type"] == "long_press":
                st["long_press"] += 1
        if merged_stats:
            print("\n--- Merged-Key Usage & Survival (v3+) ---")
            for (design, mc), st in sorted(merged_stats.items()):
                print(
                    f"  [{design}] '{mc}': taps={st['taps']}, explicit_long_press={st['long_press']}, "
                    f"tap_survival={pct(st['surv_ok'], st['surv_known'])}"
                )

    # --- Spatial Touch Bias Grouped Strictly by Physical Geometry & Coordinate System (NEVER pooled!) ---
    box_deltas_by_geom: dict[tuple[str, str], dict[str, list[tuple[float, float]]]] = defaultdict(lambda: defaultdict(list))
    canon_deltas_by_geom: dict[tuple[str, str], dict[str, list[tuple[float, float]]]] = defaultdict(lambda: defaultdict(list))
    excluded_failed_taps: Counter[tuple[str, str]] = Counter()
    unknown_design_taps: Counter[str] = Counter()
    other_revision_taps: Counter[tuple[str, str]] = Counter()
    space_leaks: Counter[str] = Counter()
    bottom_counts: Counter[str] = Counter()

    for row in key_events:
        if row["event_type"] != "tap":
            continue
        label = (row["key_label"] or "").lower()
        if len(label) != 1 or not ("a" <= label <= "z"):
            continue
        geom = (
            (row["qwerty_design"] or "<legacy_untagged>") if has_geom else "<legacy_v1>",
            (row["height_preset"] or "<unknown>") if has_geom else "<unknown>",
        )
        if survival.get(row["id"]) == 0:
            excluded_failed_taps[geom] += 1
            continue
        began_on_its_key = row["id"] not in slid
        if has_key_box and began_on_its_key:
            dx_px, dy_px = row["down_x"], row["down_y"]
            cx_px, cy_px = row["key_center_x"], row["key_center_y"]
            kw, kh = row["key_width_px"], row["key_height_px"]
            if None not in (dx_px, dy_px, cx_px, cy_px, kw, kh) and kw > 1 and kh > 1:
                box_deltas_by_geom[geom][label].append(((dx_px - cx_px) / kw, (dy_px - cy_px) / kh))

        cx, cy = row["canonical_x"], row["canonical_y"]
        if cx is not None and cy is not None and began_on_its_key:
            centers = design_key_centers.get(geom[0])
            if centers is None:
                unknown_design_taps[geom[0]] += 1
            elif not has_geometry_id or (
                current_form_geometry_id(row["geometry_id"], historical_design_ids) != geometry_ids.get(geom[0])
            ):
                # Pressed on another revision of the layout (or one not recorded, before v7): its keys
                # were elsewhere, so today's centers say nothing about where these presses aimed.
                other_revision_taps[geom] += 1
            elif label in centers:
                kx, ky = centers[label]
                canon_deltas_by_geom[geom][label].append((cx - kx, cy - ky))

        if geom[0] in LEGACY_QWERTY_DESIGNS and label in "zxcvbnm" and cy is not None:
            bottom_counts[label] += 1
            cutoff = design_spacebar_y.get(geom[0], 3.125)
            if cy > cutoff:
                space_leaks[label] += 1

    if unknown_design_taps:
        print(
            "\nWARNING: Designs missing from layout-geometry.json: "
            + ", ".join(f"{k}={v}" for k, v in unknown_design_taps.items())
        )

    if other_revision_taps:
        print(
            "\nCanonical key bias leaves out taps pressed on an earlier or unrecorded revision of their layout: "
            + ", ".join(f"{d}/{h}={n}" for (d, h), n in sorted(other_revision_taps.items()))
        )

    if any(space_leaks.values()):
        print("\n--- Spacebar-Band Leakage into Bottom Letters (legacy QWERTY) ---")
        for ch in "zxcvbnm":
            if bottom_counts[ch] > 0 and space_leaks[ch] > 0:
                print(f"  '{ch}': {pct(space_leaks[ch], bottom_counts[ch])} started in Spacebar band")

    all_spatial_geoms = sorted(set(box_deltas_by_geom.keys()) | set(canon_deltas_by_geom.keys()))
    for geom in all_spatial_geoms:
        box_keys = [(ch, pts) for ch, pts in box_deltas_by_geom.get(geom, {}).items() if len(pts) >= 5]
        canon_keys = [(ch, pts) for ch, pts in canon_deltas_by_geom.get(geom, {}).items() if len(pts) >= 5]
        excl = excluded_failed_taps[geom]
        if box_keys:
            print(
                f"\n--- Per-Key Touch Bias [{geom[0]} / {geom[1]}] (rendered key-box dx/w, dy/h, n >= 5; excluded_failed={excl}) ---"
            )
            box_keys.sort(key=lambda item: -len(item[1]))
            for ch, pts in box_keys[:26]:
                n = len(pts)
                mx = sum(p[0] for p in pts) / n
                my = sum(p[1] for p in pts) / n
                std_r = math.sqrt(sum((p[0] - mx) ** 2 + (p[1] - my) ** 2 for p in pts) / n)
                print(f"  '{ch}': n={n:3d}  dx/w={mx:+.3f}  dy/h={my:+.3f}  radius_sd={std_r:.3f}")
        elif canon_keys:
            print(
                f"\n--- Per-Key Touch Bias [{geom[0]} / {geom[1]}] (canonical key units, current layout revision, n >= 5; excluded_failed={excl}) ---"
            )
            canon_keys.sort(key=lambda item: -len(item[1]))
            for ch, pts in canon_keys[:26]:
                n = len(pts)
                mx = sum(p[0] for p in pts) / n
                my = sum(p[1] for p in pts) / n
                std_r = math.sqrt(sum((p[0] - mx) ** 2 + (p[1] - my) ** 2 for p in pts) / n)
                print(f"  '{ch}': n={n:3d}  mean_dx={mx:+.3f}  mean_dy={my:+.3f}  radius_sd={std_r:.3f}")

    # Mined learning / failure cases (aggregate counts always; raw samples ONLY with --show-samples)
    interesting_kinds = {
        "auto_correct_reverted",
        "suggestion_reverted",
        "capitalize_reverted",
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
    case_kind_counts: Counter[str] = Counter()
    for r in corr_events:
        outcome = (r["outcome"] or "applied") if "outcome" in corr_cols else "applied"
        if (
            r["kind"] in interesting_kinds
            or outcome != "applied"
            or (r["kind"] == "tap_suggestion_accepted" and r["chosen_rank"] is not None and r["chosen_rank"] > 0)
            or r["kind"] == "suggestion_ignored"
        ):
            case_kind_counts[f"{r['kind']}:{outcome}"] += 1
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
        print(
            f"\n--- Mined Learning / Failure Cases ({len(cases)} total; pass --show-samples to inspect raw text) ---\n  "
            + ", ".join(f"{k}={v}" for k, v in case_kind_counts.most_common(12))
        )
        if show_samples:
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


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Evaluate pulled McPhee Keyboard telemetry SQLite data.")
    parser.add_argument("db_path", nargs="?", default="eval/data/latest.db", help="Path to telemetry SQLite file")
    parser.add_argument("--export-cases", default=None, help="Optional JSON path to write mined failure/accept cases")
    parser.add_argument(
        "--show-samples",
        action="store_true",
        help="Include raw typed words/context samples in stdout (aggregate-only by default for privacy)",
    )
    parser.add_argument(
        "--manifest",
        default=DEFAULT_MANIFEST_PATH,
        help="Path to authoritative layout-geometry.json manifest",
    )
    parser.add_argument(
        "--origin",
        choices=SESSION_ORIGINS,
        default="organic",
        help="Which sessions to report: ordinary typing (default), Trainer drills, or the in-app playground",
    )
    args = parser.parse_args(argv)
    return analyze(
        args.db_path,
        args.export_cases,
        show_samples=args.show_samples,
        manifest_path=args.manifest,
        origin=args.origin,
    )


if __name__ == "__main__":
    raise SystemExit(main())
