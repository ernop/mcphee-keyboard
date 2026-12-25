#!/usr/bin/env python3
"""Scores the keyboard on every word typed on the phone in the last days.

For the words of each phone text the keyboard knows what had been typed on the phone, corrected by
hand and sent as mail when that text was begun, as an import at that moment would have sent it. Words
outside the bundled dictionaries are scored as a group of their own, and the spellings nobody can
vouch for are counted in the report, so no typed word drops out unseen. Phone texts are the words the
import learns from: written by the keyboard in another app, in messages begun within the period.
overrides.json records no dates, so it judges which spellings are words but teaches the keyboard
nothing. The text stays in a private temporary folder and is removed afterwards.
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
from typing import Callable, Counter, Dict, List, NamedTuple, Optional, Tuple

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPTS / "backfill-personal-dict.py")
backfill = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(backfill)
import word_evidence  # noqa: E402  (backfill puts this folder on the path)

DAY_MS = 86_400_000
# Classic QWERTY, and the boards in use to compare it with.
DEFAULT_LAYOUTS = "qwerty_classic,compact_16_astra,compact_16_local"
KNOWLEDGE = [
    ("bundled", "Bundled dictionaries only"),
    ("words", "+ accepted words and names"),
    ("words+phone", "+ phone text"),
    ("words+phone+mail", "+ mail counts"),
]
GROUPS = [("known", "In the dictionaries"), ("own", "Other accepted words"), ("all", "Both together")]

# Sent mail: its documents, and the names it was sent to.
Mail = Tuple[List[backfill.Doc], List[str]]
# What the typing evidence accepts, given (phone documents, mail, hand corrections).
Planner = Callable[[List[backfill.Doc], Mail, Counter[str]], Dict[str, object]]


def lower_words(plan, *keys: str) -> set:
    return {(row.get("display") or row["word"]).lower() if key == "contact_names" else row["word"].lower()
            for key in keys for row in plan[key]}


def words_to_score(doc: backfill.Doc, known: set, own: set) -> Tuple[List[dict], Counter[str]]:
    """Each scored word with the word before it, and how many typed words were left out and why."""
    scored: List[dict] = []
    left_out: Counter[str] = collections.Counter()
    previous = None
    for tok in doc.tokens:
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


class Replay(NamedTuple):
    texts: List[dict]  # what TypedWordScoreTest reads, oldest text first
    left_out: Counter[str]  # typed words that are not scored, by reason
    accepted_before: int  # scored uses of a word outside the dictionaries that was accepted by then


def replay(
    to_score: List[backfill.TypedDoc], phone: List[backfill.TypedDoc], corrections: List[Tuple[int, str]],
    mail_before: Callable[[int], Mail], known: set, own: set, plan_for: Planner,
) -> Replay:
    """The words of each text in `to_score`, each with what the keyboard learned since the text before it.

    A text of `phone` that had not ended when another began is not known to it."""
    phone = sorted(phone, key=lambda t: t.end_ms)
    texts: List[dict] = []
    left_out: Counter[str] = collections.Counter()
    accepted_before = 0
    sent_texts, sent_language = 0, None
    for text in sorted(to_score, key=lambda t: t.start_ms):
        words, skipped = words_to_score(text.doc, known, own)
        left_out.update(skipped)
        if not words:
            continue
        phone_docs = [t.doc for t in phone if t.end_ms < text.start_ms]
        mail = mail_before(text.start_ms)
        past = plan_for(phone_docs, mail,
                        collections.Counter(word for ts_ms, word in corrections if ts_ms < text.start_ms))
        typed_language = backfill.typed_language_payload(past, mail[0]).decode("utf-8")
        texts.append({
            "phoneTexts": [written_runs(doc.tokens) for doc in phone_docs[sent_texts:]],
            "typedLanguage": typed_language if typed_language != sent_language else None,
            "contacts": [row["display"] for row in past["contact_names"]],
            "words": words,
        })
        accepted = lower_words(past, "custom_words", "contact_names")
        accepted_before += sum(w["group"] == "own" and w["word"] in accepted for w in words)
        sent_texts, sent_language = len(phone_docs), typed_language
    return Replay(texts, left_out, accepted_before)


def extract_real_tap_cases(phone_db: Path, truth_path: Path) -> Tuple[List[dict], Dict[str, int]]:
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

        session_corrs = [c for c in corr_by_sess.get(r["session"], []) if c[1] < bnd[2]]
        used_corrs = set()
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
                for ci2, c2 in enumerate(session_corrs):
                    if ci2 > matched_ci and c2[2] == "auto_correct_reverted" and c2[1] - ek[2] <= 4000:
                        if c2[3] and committed_w and c2[3].lower() == committed_w.lower() and c2[4]:
                            committed_w = c2[4]
                            used_corrs.add(ci2)
                        break
            clears = (ek[4] in (".", "!", "?", "\n") or ek[3] == "enter")
            timeline.append((ek[2], "bnd", committed_w, clears))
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
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB,
                        help="PC telemetry SQLite path; only its erased-and-retyped words are read")
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--days", type=float, default=3, help="Score the words typed in the last N days")
    parser.add_argument("--layouts", default=DEFAULT_LAYOUTS, help="Layout ids, comma-separated")
    parser.add_argument("--truth-jsonl", type=Path, default=None,
                        help="Optional labeled truth.jsonl to replay with real recorded tap coordinates & sentence context")
    parser.add_argument("--show-misses", action="store_true", help="Print sample misses on --truth-jsonl")
    args = parser.parse_args()

    dictionaries = backfill.load_bundled_dictionaries(backfill.ASSETS_DIR)
    broad_list = frozenset(word_evidence.load_broad_list())
    corrections = word_evidence.load_hand_corrections(args.pc_db, args.phone_db)
    now_ms = int(time.time() * 1000)
    since_ms = int(now_ms - args.days * DAY_MS)
    phone, _ = backfill.mine_phone_telemetry(args.phone_db)
    to_score, phone_left_out = backfill.mine_phone_telemetry(args.phone_db, (since_ms, backfill.ALL_TIME[1]))

    def sent_mail(window: backfill.Window):
        return backfill.mine_gmail_sent(
            None, args.private_dir / "gmail-sent-cache.json", refresh=False, now_ms=0, window=window)

    def plan_for(phone_docs, mail, corrected, overrides=None):
        return backfill.classify_candidates(phone_docs, *mail, *dictionaries, overrides=overrides,
                                            hand_corrections=corrected, broad_list=broad_list)

    # What counts as a word is judged on everything typed; what the keyboard knows, only on the past.
    # An override may have been made after a text, and its words then taught the answer.
    everything = plan_for([t.doc for t in phone], sent_mail(backfill.ALL_TIME)[:2],
                          collections.Counter(word for _, word in corrections),
                          backfill.load_overrides(args.private_dir / "overrides.json"))
    texts, left_out, accepted_before = replay(
        to_score, phone, corrections, lambda ms: sent_mail((0, ms))[:2], lower_words(everything, "covered"),
        lower_words(everything, "custom_words", "contact_names"), plan_for)
    if not texts:
        print("No words typed in this period.", file=sys.stderr)
        return 1
    layouts = args.layouts.split(",")

    real_cases: List[dict] = []
    real_stats: Dict[str, int] = {}
    if args.truth_jsonl is not None:
        real_cases, real_stats = extract_real_tap_cases(args.phone_db, args.truth_jsonl)

    with tempfile.TemporaryDirectory(prefix="typed-words-") as temp:  # mode 0700
        path = Path(temp) / "input.jsonl"
        path.write_text("".join(json.dumps(line) + "\n" for line in [layouts, *texts]), encoding="utf-8")
        env = {**os.environ, "MCPHEE_TYPED_WORDS": str(path)}
        if real_cases:
            real_path = Path(temp) / "realtaps.json"
            phone_before = [t.doc for t in phone if t.end_ms < since_ms]
            mail_before = sent_mail((0, since_ms))[:2]
            past = plan_for(phone_before, mail_before,
                            collections.Counter(word for ts_ms, word in corrections if ts_ms < since_ms))
            real_path.write_text(json.dumps({
                "phoneTextsBefore": [written_runs(doc.tokens) for doc in phone_before],
                "importBefore": backfill.typed_language_payload(past, mail_before[0]).decode("utf-8"),
                "contactsBefore": [row["display"] for row in past["contact_names"]],
                "realTaps": real_cases,
            }), encoding="utf-8")
            env["MCPHEE_REAL_TAPS"] = str(real_path)
        proc = subprocess.run(
            ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
             '--tests com.fuseki.mcpheekeyboard.TypedWordScoreTest', str(SCRIPTS / "toolchain-env.sh")],
            cwd=SCRIPTS.parent, env=env, capture_output=True, text=True)
        if proc.returncode != 0:
            print(proc.stdout[-3000:] + proc.stderr[-3000:], file=sys.stderr)
            return proc.returncode
        rows = json.loads(Path(f"{path}.scores").read_text(encoding="utf-8"))
        real_rows = json.loads(Path(f"{path}.realtaps").read_text(encoding="utf-8")) if real_cases else []

    scored = [word for text in texts for word in text["words"]]
    own_uses = [word["word"] for word in scored if word["group"] == "own"]
    typed = len(scored) + sum(left_out.values())
    print(f"Words the keyboard wrote in phone texts begun since "
          f"{time.strftime('%Y-%m-%d %H:%M', time.localtime(since_ms / 1000))}: {typed}. "
          f"Scored {len(scored)} ({len(scored) / typed:.1%}), from {len(texts)} texts; left out "
          + ", ".join(f"{n} {why}" for why, n in left_out.most_common()) + ".")
    partly = phone_left_out["words_the_keyboard_did_not_write"]
    print("Phone texts left out whole: " + ", ".join(
        f"{n['texts']} {why.replace('_', ' ')} ({n['words']} words)" for why, n in phone_left_out.items()
        if why != "words_the_keyboard_did_not_write")
          + f"; and {partly['words']} words the keyboard did not write from {partly['texts']} texts it partly wrote.")
    print(f"Sent mail, known from when it was sent: {sent_mail((0, now_ms))[2]}.")
    print(f"Scored words outside the dictionaries: {len(own_uses)} uses of {len(set(own_uses))} words; "
          f"{accepted_before} of the uses came after the word was accepted.")
    totals: Dict[tuple, List[int]] = collections.defaultdict(lambda: [0, 0, 0])
    for row in rows:
        for group in (row["group"], "all"):
            cell = totals[row["layout"], row["knowledge"], group]
            for i, key in enumerate(("words", "space", "offered")):
                cell[i] += row[key]
    for layout in layouts:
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
