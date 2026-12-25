#!/usr/bin/env python3
"""Scores the keyboard on every word typed on the phone after a cutoff.

The keyboard is given only what was typed and sent before the cutoff, as the phone import would send
it. Words outside the bundled dictionaries are scored as a group of their own, and the spellings
nobody can vouch for are counted in the report, so no typed word drops out unseen. Phone texts are
the words the import learns from: written by the keyboard in another app, in messages on one side of
the cutoff. overrides.json records no dates, so it judges which spellings are words but teaches the
keyboard nothing before the cutoff. The text stays in a private temporary folder and is removed
afterwards.
"""

from __future__ import annotations

import argparse
import collections
import importlib.util
import json
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Dict, List, Optional

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPTS / "backfill-personal-dict.py")
backfill = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(backfill)
import word_evidence  # noqa: E402  (backfill puts this folder on the path)

DAY_MS = 86_400_000
KNOWLEDGE = [
    ("bundled", "Bundled dictionaries only"),
    ("words", "+ accepted words and names"),
    ("words+phone", "+ phone text"),
    ("words+phone+mail", "+ mail counts"),
]
GROUPS = [("known", "In the dictionaries"), ("own", "Other accepted words"), ("all", "Both together")]


def plan_for(phone, mail, corrections, dictionaries, overrides) -> Dict[str, object]:
    gmail, recipients = mail
    return backfill.classify_candidates(
        phone, gmail, recipients, *dictionaries, overrides=overrides, hand_corrections=corrections,
        broad_list=frozenset(word_evidence.load_broad_list()))


def lower_words(plan, *keys: str) -> set:
    return {(row.get("display") or row["word"]).lower() if key == "contact_names" else row["word"].lower()
            for key in keys for row in plan[key]}


def words_to_score(docs, known: set, own: set) -> tuple:
    """Each scored word with the word before it, and how many typed words were left out and why."""
    scored: List[dict] = []
    left_out = collections.Counter()
    for _, toks, _ in docs:
        previous = None
        for tok in toks:
            if tok is None:  # not written by the keyboard
                previous = None
                continue
            low = tok.lower()
            group = "known" if low in known else "own" if low in own else None
            if not re.fullmatch(r"[a-z]+", low):
                left_out["with an apostrophe, digit or hyphen"] += 1
            elif group is None:
                left_out["typos and unproven spellings"] += 1
            else:
                scored.append({"previous": previous, "word": low, "group": group})
            previous = low if group else None
    return scored, left_out


def written_runs(toks) -> List[str]:
    """A phone text as the runs of words the keyboard wrote, which the phone's model would count."""
    runs, run = [], []
    for tok in toks + [None]:
        if tok is None:
            if run:
                runs.append(" ".join(run))
            run = []
        else:
            run.append(tok)
    return runs


def extract_real_tap_cases(phone_db: Path, truth_path: Path) -> tuple[List[dict], Dict[str, int]]:
    """Joins labeled truth.jsonl entries to their recorded tap coordinates, layout, and causal prefix clause."""
    truth_rows = [json.loads(line) for line in truth_path.read_text(encoding="utf-8").splitlines() if line.strip()]
    sessions_needed = {r["session"] for r in truth_rows}
    conn = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    ev_by_sess: Dict[int, list] = collections.defaultdict(list)
    if sessions_needed:
        placeholders = ",".join("?" for _ in sessions_needed)
        for row in conn.execute(
            f"""
            SELECT session_id, id, ts_ms, event_type, key_label, canonical_x, canonical_y,
                   active_word_before, prev_word, qwerty_design
            FROM key_events
            WHERE session_id IN ({placeholders})
            ORDER BY session_id, id
            """,
            tuple(sessions_needed),
        ):
            ev_by_sess[row[0]].append(row)
        corr_by_sess: Dict[int, list] = collections.defaultdict(list)
        for row in conn.execute(
            f"""
            SELECT session_id, ts_ms, kind, before_word, after_word, qwerty_design
            FROM correction_events
            WHERE session_id IN ({placeholders})
            ORDER BY session_id, ts_ms
            """,
            tuple(sessions_needed),
        ):
            corr_by_sess[row[0]].append(row)
    else:
        corr_by_sess = {}
    conn.close()

    cases: List[dict] = []
    stats = collections.Counter()
    stats["truth_total"] = len(truth_rows)

    for r in truth_rows:
        accepted = [a for a in (r.get("accepted") or []) if isinstance(a, str) and a.strip()]
        if not accepted:
            stats["skipped_empty_accepted"] += 1
            continue
        raw_word = str(r.get("typed") or "")
        if not raw_word:
            stats["skipped_empty_typed"] += 1
            continue
        evs = ev_by_sess.get(r["session"], [])
        idx: Optional[int] = None
        for i, e in enumerate(evs):
            if e[2] == r["ts"]:
                idx = i
                break
        if idx is None:
            # Fallback match strictly to the nearest preceding key event within 1.5s when ts came from correction_events
            best_i = None
            for i, e in enumerate(evs):
                if e[2] <= r["ts"] and r["ts"] - e[2] <= 1500:
                    best_i = i
            idx = best_i
        if idx is None:
            stats["skipped_no_key_event"] += 1
            continue

        bnd = evs[idx]
        design = bnd[9] or "qwerty_classic"
        prev_word = bnd[8] or None

        # Collect preceding taps for this word via contiguous alpha walk (matching raw_word)
        taps_xy = None
        if idx > 0:
            collected = []
            j = idx - 1 if bnd[3] in ("boundary", "enter") else idx
            while j >= 0 and len(collected) < len(raw_word):
                e = evs[j]
                if e[3] == "tap" and e[4] and len(e[4]) == 1 and (e[4].isalpha() or e[4] in ("'", "\u2019")):
                    collected.append((e[4], e[5], e[6]))
                    j -= 1
                elif e[3] == "modifier":
                    j -= 1
                else:
                    break
            collected.reverse()
            if (
                len(collected) == len(raw_word)
                and "".join(c[0] for c in collected).lower() == raw_word.lower()
                and all(c[1] is not None and c[2] is not None for c in collected)
            ):
                taps_xy = [{"x": float(c[1]), "y": float(c[2])} for c in collected]
                stats["with_exact_coords"] += 1
            else:
                stats["without_exact_coords"] += 1
        else:
            stats["without_exact_coords"] += 1

        # Build causal prefix clause from prior words committed in this session before idx.
        # correction_events log 1..50ms AFTER the boundary key_event (and standalone chip accepts/swipes
        # have no boundary key_event), so match by timestamp window + before_word and interleave cleanly.
        session_corrs = [
            c for c in corr_by_sess.get(r["session"], [])
            if c[1] < bnd[2]
        ]
        used_corrs = set()
        # Collect timeline items: (ts_ms, event_kind, word, clears_clause)
        timeline = []
        for k in range(0, idx):
            ek = evs[k]
            if ek[3] not in ("boundary", "enter"):
                continue
            raw_w = ek[7]
            committed_w = raw_w
            matched_ci = None
            for ci, c in enumerate(session_corrs):
                if ci in used_corrs:
                    continue
                if c[2] in ("auto_correct", "tap_suggestion_accepted") and c[4]:
                    dt = c[1] - ek[2]
                    if 0 <= dt <= 500 and (not raw_w or not c[3] or c[3].lower() == raw_w.lower()):
                        committed_w = c[4]
                        matched_ci = ci
                        break
            if matched_ci is not None:
                used_corrs.add(matched_ci)
                # Honor immediate revert back to raw word
                for ci2, c2 in enumerate(session_corrs):
                    if ci2 > matched_ci and c2[2] == "auto_correct_reverted" and c2[1] - ek[2] <= 4000:
                        if c2[3] and committed_w and c2[3].lower() == committed_w.lower() and c2[4]:
                            committed_w = c2[4]
                            used_corrs.add(ci2)
                        break
            clears = (ek[4] in (".", "!", "?", "\n") or ek[3] == "enter")
            timeline.append((ek[2], "bnd", committed_w, clears))
        # Interleave standalone tap_suggestion_accepted / swipe_commit events that had no boundary key_event
        for ci, c in enumerate(session_corrs):
            if ci in used_corrs:
                continue
            if c[2] in ("tap_suggestion_accepted", "swipe_commit", "voice_commit") and c[4]:
                timeline.append((c[1], "corr", c[4], False))
        timeline.sort(key=lambda t: t[0])

        prior_words: List[str] = []
        for _, _, w, clears in timeline:
            if w:
                prior_words.extend(w.split())
            if clears:
                prior_words.clear()
        if not prior_words and prev_word:
            prior_words = [prev_word]
        prefix_clause = " ".join(prior_words[-10:])
        if prior_words:
            prev_word = prior_words[-1]

        cases.append({
            "layout": design,
            "rawWord": raw_word,
            "previous": prev_word,
            "prefixClause": prefix_clause,
            "suffixClause": "",
            "accepted": accepted,
            "kind": str(r.get("kind") or "unknown"),
            "taps": taps_xy,
        })
    stats["scored_cases"] = len(cases)
    return cases, dict(stats)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB)
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--days", type=float, default=3, help="Score the words typed in the last N days")
    parser.add_argument("--layouts", default="qwerty_classic,compact_16_astra", help="Layout ids, comma-separated")
    parser.add_argument("--truth-jsonl", type=Path, default=None,
                        help="Optional labeled truth.jsonl to replay with real recorded tap coordinates & sentence context")
    parser.add_argument("--with-grammar", action="store_true",
                        help="Compare no-grammar vs Harper sentence-context grammar scoring on --truth-jsonl")
    parser.add_argument("--show-misses", action="store_true", help="Print sample misses on --truth-jsonl")
    args = parser.parse_args()

    dictionaries = backfill.load_bundled_dictionaries(backfill.ASSETS_DIR)
    overrides = backfill.load_overrides(args.private_dir / "overrides.json")
    cutoff = int(time.time() * 1000 - args.days * DAY_MS)
    before, after = (0, cutoff), (cutoff, 2**62)
    mail_cache = args.private_dir / "gmail-sent-cache.json"
    mail_all = backfill.mine_gmail_sent(None, mail_cache, refresh=False, now_ms=0)
    mail_before = backfill.mine_gmail_sent(None, mail_cache, refresh=False, now_ms=0, window=before)
    phone_all, _ = backfill.mine_phone_telemetry(args.phone_db)
    phone_before, _ = backfill.mine_phone_telemetry(args.phone_db, before)
    phone_after, phone_left_out = backfill.mine_phone_telemetry(args.phone_db, after)

    # What counts as a word is judged on everything typed; what the keyboard knows, only on the past.
    everything = plan_for(phone_all, mail_all[:2], word_evidence.load_hand_corrections(args.pc_db, args.phone_db),
                          dictionaries, overrides)
    # An override may have been made after the cutoff, and its words then taught the answer.
    past = plan_for(phone_before, mail_before[:2],
                    word_evidence.load_hand_corrections(args.pc_db, args.phone_db, before), dictionaries, {})
    scored, left_out = words_to_score(
        phone_after, lower_words(everything, "covered"), lower_words(everything, "custom_words", "contact_names"))
    if not scored:
        print("No words typed in this period.", file=sys.stderr)
        return 1
    own = {w["word"] for w in scored if w["group"] == "own"}
    learnable = lower_words(past, "custom_words", "contact_names")

    real_cases: List[dict] = []
    real_stats: Dict[str, int] = {}
    if args.truth_jsonl is not None:
        real_cases, real_stats = extract_real_tap_cases(args.phone_db, args.truth_jsonl)

    with tempfile.TemporaryDirectory(prefix="typed-words-") as temp:  # mode 0700
        path = Path(temp) / "input.json"
        path.write_text(json.dumps({
            "layouts": args.layouts.split(","),
            "phoneTextsBefore": [written_runs(toks) for _, toks, _ in phone_before],
            "importBefore": backfill.typed_language_payload(past, mail_before[0]).decode("utf-8"),
            "contactsBefore": [row["display"] for row in past["contact_names"]],
            "words": scored,
            "realTaps": real_cases,
            "useGrammar": bool(args.with_grammar),
        }), encoding="utf-8")
        proc = subprocess.run(
            ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
             '--tests com.fuseki.mcpheekeyboard.TypedWordScoreTest', str(SCRIPTS / "toolchain-env.sh")],
            cwd=SCRIPTS.parent, env={**os.environ, "MCPHEE_TYPED_WORDS": str(path)}, capture_output=True, text=True)
        if proc.returncode != 0:
            print(proc.stdout[-3000:] + proc.stderr[-3000:], file=sys.stderr)
            return proc.returncode
        rows = json.loads(Path(f"{path}.scores").read_text(encoding="utf-8"))
        real_rows = json.loads(Path(f"{path}.realtaps").read_text(encoding="utf-8")) if real_cases else []

    typed = len(scored) + sum(left_out.values())
    print(f"Words the keyboard wrote in phone texts since "
          f"{time.strftime('%Y-%m-%d %H:%M', time.localtime(cutoff / 1000))}: {typed}. "
          f"Scored {len(scored)} ({len(scored) / typed:.1%}); left out "
          + ", ".join(f"{n} {why}" for why, n in left_out.most_common()) + ".")
    partly = phone_left_out["words_the_keyboard_did_not_write"]
    print("Phone texts left out whole: " + ", ".join(
        f"{n['texts']} {why.replace('_', ' ')} ({n['words']} words)" for why, n in phone_left_out.items()
        if why != "words_the_keyboard_did_not_write")
          + f"; and {partly['words']} words the keyboard did not write from {partly['texts']} texts it partly wrote.")
    print(f"Mail known before the cutoff: {mail_before[2]}.")
    print(f"Scored words outside the dictionaries: {sum(w['group'] == 'own' for w in scored)} uses of {len(own)} "
          f"words, {len(own & learnable)} of them accepted from the text before.")
    totals: Dict[tuple, List[int]] = collections.defaultdict(lambda: [0, 0, 0])
    for row in rows:
        for group in (row["group"], "all"):
            cell = totals[row["layout"], row["knowledge"], group]
            for i, key in enumerate(("words", "space", "offered")):
                cell[i] += row[key]
    for layout in args.layouts.split(","):
        print(f"\n{layout}: Space leaves the typed word / the word is left or offered")
        for knowledge, title in KNOWLEDGE:
            cells = [f"{name} {c[1] / c[0]:6.2%} / {c[2] / c[0]:6.2%} of {c[0]}" for group, name in GROUPS
                     if (c := totals.get((layout, knowledge, group)))]
            print(f"  {title:28} " + " | ".join(cells))

    if real_rows:
        print(
            f"\nReal-tap truth replay ({args.truth_jsonl}): scored {real_stats.get('scored_cases', 0)}/{real_stats.get('truth_total', 0)} "
            f"(with_exact_coords={real_stats.get('with_exact_coords', 0)}, "
            f"without_coords={real_stats.get('without_exact_coords', 0)}, "
            f"skipped_empty={real_stats.get('skipped_empty_accepted', 0)}, "
            f"skipped_no_key_event={real_stats.get('skipped_no_key_event', 0)})"
        )
        by_mode = collections.defaultdict(list)
        for rr in real_rows:
            by_mode[rr["mode"]].append(rr)
        for mode, mrows in by_mode.items():
            print(f"\n  [{mode}]")
            for rr in mrows:
                tot = rr["total"]
                if not tot:
                    continue
                apost_str = ""
                if rr.get("apostropheCases", 0):
                    ac = rr["apostropheCases"]
                    asp = rr.get("apostropheSpace", 0)
                    aof = rr.get("apostropheOffered", 0)
                    apost_str = (
                        f" | apostrophe: space {asp}/{ac} ({asp/ac:.1%}), "
                        f"offered {aof}/{ac} ({aof/ac:.1%})"
                    )
                print(
                    f"    {rr['bucket']:16s} space {rr['spaceRight']:4d}/{tot:4d} ({rr['spaceRight']/tot:6.2%}) | "
                    f"offered {rr['offeredRight']:4d}/{tot:4d} ({rr['offeredRight']/tot:6.2%}) | "
                    f"coords {rr['withCoords']}/{tot}{apost_str}"
                )
            if args.show_misses:
                all_row = next((r for r in mrows if r["bucket"] == "all"), None)
                if all_row and all_row.get("misses"):
                    print("    Sample misses:")
                    for m in all_row["misses"][:25]:
                        print(f"      - {m}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
