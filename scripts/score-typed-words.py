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


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB,
                        help="PC telemetry SQLite path; only its erased-and-retyped words are read")
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--days", type=float, default=3, help="Score the words typed in the last N days")
    parser.add_argument("--layouts", default=DEFAULT_LAYOUTS, help="Layout ids, comma-separated")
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

    with tempfile.TemporaryDirectory(prefix="typed-words-") as temp:  # mode 0700
        path = Path(temp) / "input.jsonl"
        path.write_text("".join(json.dumps(line) + "\n" for line in [layouts, *texts]), encoding="utf-8")
        proc = subprocess.run(
            ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
             '--tests com.fuseki.mcpheekeyboard.TypedWordScoreTest', str(SCRIPTS / "toolchain-env.sh")],
            cwd=SCRIPTS.parent, env={**os.environ, "MCPHEE_TYPED_WORDS": str(path)}, capture_output=True, text=True)
        if proc.returncode != 0:
            print(proc.stdout[-3000:] + proc.stderr[-3000:], file=sys.stderr)
            return proc.returncode
        rows = json.loads(Path(f"{path}.scores").read_text(encoding="utf-8"))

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
    return 0


if __name__ == "__main__":
    sys.exit(main())
