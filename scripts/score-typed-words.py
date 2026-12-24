#!/usr/bin/env python3
"""Scores the keyboard on every word typed on the phone and on the computer in the last days.

For the words of each session the keyboard knows what had been typed on both devices, and corrected
by hand, when that session began, as an import at that moment would have sent it; sent mail counts as
known throughout. Words outside the bundled dictionaries are scored as a group of their own, and the
spellings nobody can vouch for are counted in the report, so no typed word drops out unseen. The text
stays in a private temporary folder and is removed afterwards.
"""

from __future__ import annotations

import argparse
import collections
import importlib.util
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Callable, Counter, Dict, List, NamedTuple, Tuple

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
    ("words+phone+pc", "+ computer and mail counts"),
]
GROUPS = [("known", "In the dictionaries"), ("own", "Other accepted words"), ("all", "Both together")]

# What the typing evidence accepts, given (computer documents, phone documents, hand corrections).
Planner = Callable[[list, list, Counter[str]], Dict[str, object]]


def lower_words(plan, *keys: str) -> set:
    return {(row.get("display") or row["word"]).lower() if key == "contact_names" else row["word"].lower()
            for key in keys for row in plan[key]}


def words_to_score(doc: backfill.Doc, known: set, own: set) -> Tuple[List[dict], Counter[str]]:
    """Each scored word with the word before it, and how many typed words were left out and why."""
    scored: List[dict] = []
    left_out: Counter[str] = collections.Counter()
    previous = None
    for tok in doc[1]:
        low = tok.lower()
        group = "known" if low in known else "own" if low in own else None
        if not re.fullmatch(r"[a-z]+", low):
            left_out["with an apostrophe"] += 1
        elif group is None:
            left_out["typos and unproven spellings"] += 1
        else:
            scored.append({"previous": previous, "word": low, "group": group})
        previous = low if group else None
    return scored, left_out


class Replay(NamedTuple):
    sessions: List[dict]  # what TypedWordScoreTest reads, oldest session first
    left_out: Counter[str]  # typed words that are not scored, by reason
    accepted_before: int  # scored uses of a word outside the dictionaries that was accepted by then


def replay(
    pc: List[backfill.TypedDoc], phone: List[backfill.TypedDoc], corrections: List[Tuple[int, str]], mail: list,
    since_ms: int, known: set, own: set, plan_for: Planner,
) -> Replay:
    """The words of each session that began at `since_ms` or later, each with what the keyboard learned
    since the session before it. A session that had not ended when another began is not known to it."""
    to_score = sorted((t for t in pc + phone if t.start_ms >= since_ms), key=lambda t: t.start_ms)
    pc, phone = (sorted(source, key=lambda t: t.end_ms) for source in (pc, phone))
    sessions: List[dict] = []
    left_out: Counter[str] = collections.Counter()
    accepted_before = 0
    sent_texts, sent_language = 0, None
    for session in to_score:
        words, skipped = words_to_score(session.doc, known, own)
        left_out.update(skipped)
        if not words:
            continue
        pc_docs = [t.doc for t in pc if t.end_ms < session.start_ms]
        phone_docs = [t.doc for t in phone if t.end_ms < session.start_ms]
        past = plan_for(pc_docs, phone_docs,
                        collections.Counter(word for ts_ms, word in corrections if ts_ms < session.start_ms))
        typed_language = backfill.typed_language_payload(past, pc_docs + mail).decode("utf-8")
        sessions.append({
            "phoneTexts": [" ".join(toks) for _, toks, _ in phone_docs[sent_texts:]],
            "typedLanguage": typed_language if typed_language != sent_language else None,
            "contacts": [row["display"] for row in past["contact_names"]],
            "words": words,
        })
        accepted = lower_words(past, "custom_words", "contact_names")
        accepted_before += sum(w["group"] == "own" and w["word"] in accepted for w in words)
        sent_texts, sent_language = len(phone_docs), typed_language
    return Replay(sessions, left_out, accepted_before)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB)
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--days", type=float, default=3, help="Score the words typed in the last N days")
    parser.add_argument("--layouts", default=DEFAULT_LAYOUTS, help="Layout ids, comma-separated")
    args = parser.parse_args()

    dictionaries = backfill.load_bundled_dictionaries(backfill.ASSETS_DIR)
    overrides = backfill.load_overrides(args.private_dir / "overrides.json")
    broad_list = frozenset(word_evidence.load_broad_list())
    corrections = word_evidence.load_hand_corrections(args.pc_db, args.phone_db)
    # When a mail was written is not kept, so it counts as known from the start and is not scored.
    mail, recipients, _ = backfill.mine_gmail_sent(
        None, args.private_dir / "gmail-sent-cache.json", refresh=False, now_ms=0)
    phone_sessions = word_evidence.session_texts(args.phone_db)
    pc, phone = backfill.mine_pc_telemetry(args.pc_db), backfill.mine_phone_telemetry(phone_sessions)
    since_ms = int(time.time() * 1000 - args.days * DAY_MS)

    def plan_for(pc_docs, phone_docs, corrected):
        return backfill.classify_candidates(pc_docs, phone_docs, mail, recipients, *dictionaries, overrides=overrides,
                                            hand_corrections=corrected, broad_list=broad_list)

    # What counts as a word is judged on everything typed; what the keyboard knows, only on the past.
    everything = plan_for([t.doc for t in pc], [t.doc for t in phone],
                          collections.Counter(word for _, word in corrections))
    sessions, left_out, accepted_before = replay(
        pc, phone, corrections, mail, since_ms, lower_words(everything, "covered"),
        lower_words(everything, "custom_words", "contact_names"), plan_for)
    if not sessions:
        print("No words typed in this period.", file=sys.stderr)
        return 1
    layouts = args.layouts.split(",")

    with tempfile.TemporaryDirectory(prefix="typed-words-") as temp:  # mode 0700
        path = Path(temp) / "input.jsonl"
        path.write_text("".join(json.dumps(line) + "\n" for line in [layouts, *sessions]), encoding="utf-8")
        proc = subprocess.run(
            ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
             '--tests com.fuseki.mcpheekeyboard.TypedWordScoreTest', str(SCRIPTS / "toolchain-env.sh")],
            cwd=SCRIPTS.parent, env={**os.environ, "MCPHEE_TYPED_WORDS": str(path)}, capture_output=True, text=True)
        if proc.returncode != 0:
            print(proc.stdout[-3000:] + proc.stderr[-3000:], file=sys.stderr)
            return proc.returncode
        rows = json.loads(Path(f"{path}.scores").read_text(encoding="utf-8"))

    print(word_evidence.describe_coverage(s for s in phone_sessions if s.started_at_ms >= since_ms))
    scored = [word for session in sessions for word in session["words"]]
    own_uses = [word["word"] for word in scored if word["group"] == "own"]
    typed = len(scored) + sum(left_out.values())
    print(f"Words typed on the phone and the computer since "
          f"{time.strftime('%Y-%m-%d %H:%M', time.localtime(since_ms / 1000))}: {typed}. "
          f"Scored {len(scored)} ({len(scored) / typed:.1%}), from {len(sessions)} sessions; left out "
          + ", ".join(f"{n} {why}" for why, n in left_out.most_common()) + ".")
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
    return 0


if __name__ == "__main__":
    sys.exit(main())
