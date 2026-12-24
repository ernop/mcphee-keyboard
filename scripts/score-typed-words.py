#!/usr/bin/env python3
"""Scores the keyboard on every word typed on the phone, on the computer and in sent mail after a cutoff.

The keyboard is given only what was typed before the cutoff, as the phone import would send it. Words
outside the bundled dictionaries are scored as a group of their own, and the spellings nobody can
vouch for are counted in the report, so no typed word drops out unseen. The text stays in a private
temporary folder and is removed afterwards.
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
from typing import Dict, List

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
    ("words+phone+pc", "+ computer and mail counts"),
]
GROUPS = [("known", "In the dictionaries"), ("own", "Other accepted words"), ("all", "Both together")]


def plan_for(docs, corrections, dictionaries, overrides) -> Dict[str, object]:
    pc, phone, (gmail, recipients) = docs
    return backfill.classify_candidates(
        pc, phone, gmail, recipients, *dictionaries, overrides=overrides, hand_corrections=corrections,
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


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB)
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--days", type=float, default=3, help="Score the words typed in the last N days")
    parser.add_argument("--layouts", default="qwerty_classic,compact_16_astra", help="Layout ids, comma-separated")
    args = parser.parse_args()

    dictionaries = backfill.load_bundled_dictionaries(backfill.ASSETS_DIR)
    overrides = backfill.load_overrides(args.private_dir / "overrides.json")
    corrections = word_evidence.load_hand_corrections(args.pc_db, args.phone_db)
    # Mail has no usable cutoff here: it counts as known before, and is not scored.
    mail, recipients, _ = backfill.mine_gmail_sent(
        None, args.private_dir / "gmail-sent-cache.json", refresh=False, now_ms=0)
    cutoff = int(time.time() * 1000 - args.days * DAY_MS)
    before, after = (0, cutoff), (cutoff, 2**62)
    pc_before, pc_after = (backfill.mine_pc_telemetry(args.pc_db, window) for window in (before, after))
    sessions = word_evidence.session_texts(args.phone_db)
    sessions_after = [session for session in sessions if session.started_at_ms >= cutoff]
    phone_before = backfill.mine_phone_telemetry(s for s in sessions if s.started_at_ms < cutoff)
    phone_after = backfill.mine_phone_telemetry(sessions_after)

    # What counts as a word is judged on everything typed; what the keyboard knows, only on the past.
    everything = plan_for((pc_before + pc_after, phone_before + phone_after, (mail, recipients)),
                          corrections, dictionaries, overrides)
    past = plan_for((pc_before, phone_before, (mail, recipients)),
                    word_evidence.load_hand_corrections(args.pc_db, args.phone_db, before), dictionaries, overrides)
    scored, left_out = words_to_score(
        pc_after + phone_after, lower_words(everything, "covered"),
        lower_words(everything, "custom_words", "contact_names"))
    if not scored:
        print("No words typed in this period.", file=sys.stderr)
        return 1
    own = {w["word"] for w in scored if w["group"] == "own"}
    learnable = lower_words(past, "custom_words", "contact_names")

    with tempfile.TemporaryDirectory(prefix="typed-words-") as temp:  # mode 0700
        path = Path(temp) / "input.json"
        path.write_text(json.dumps({
            "layouts": args.layouts.split(","),
            "phoneTextsBefore": [" ".join(toks) for _, toks, _ in phone_before],
            "importBefore": backfill.typed_language_payload(past, pc_before + mail).decode("utf-8"),
            "contactsBefore": [row["display"] for row in past["contact_names"]],
            "words": scored,
        }), encoding="utf-8")
        proc = subprocess.run(
            ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
             '--tests com.fuseki.mcpheekeyboard.TypedWordScoreTest', str(SCRIPTS / "toolchain-env.sh")],
            cwd=SCRIPTS.parent, env={**os.environ, "MCPHEE_TYPED_WORDS": str(path)}, capture_output=True, text=True)
        if proc.returncode != 0:
            print(proc.stdout[-3000:] + proc.stderr[-3000:], file=sys.stderr)
            return proc.returncode
        rows = json.loads(Path(f"{path}.scores").read_text(encoding="utf-8"))

    print(word_evidence.describe_coverage(sessions_after))
    typed = len(scored) + sum(left_out.values())
    print(f"Words typed since {time.strftime('%Y-%m-%d %H:%M', time.localtime(cutoff / 1000))}: {typed}. "
          f"Scored {len(scored)} ({len(scored) / typed:.1%}); left out "
          + ", ".join(f"{n} {why}" for why, n in left_out.most_common()) + ".")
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
    return 0


if __name__ == "__main__":
    sys.exit(main())
