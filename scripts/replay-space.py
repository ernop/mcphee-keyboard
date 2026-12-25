#!/usr/bin/env python3
"""Replays every word typed on the phone through the rule by which the app chooses the word that was meant.

`recorded_typing.py` rebuilds what was typed and which word was meant: the one that stood there in the
end, unless a file of `--truth` knows better. `SpaceReplayTest.kt` then asks the app what Space writes for
the same presses, given only what the keyboard knew before the session began. Four things come out: how
often the replay decides as the recorded build did, how often Space writes the word that was meant, by
layout family and by what happened to the word, what the wrong ones cost, and which letters stand on the
screen until then, as they were touched and as the app reads them with the whole word. The typed text stays in a
private temporary folder and is removed afterwards; only `--candidates` and `--differing` keep it, outside git.
`fit-meant-word.py` fits the rule to the same words.
"""

from __future__ import annotations

import argparse
import bisect
import collections
import datetime
import functools
import importlib.util
import json
import math
import os
import random
import sqlite3
import statistics
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Callable, Counter, Dict, Iterable, List, NamedTuple, Optional, Tuple, Union

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPTS / "backfill-personal-dict.py")
backfill = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(backfill)
import free_boards  # noqa: E402  (backfill puts this folder on the path)
import recorded_typing as typing_log  # noqa: E402
import word_evidence  # noqa: E402

FAMILIES = ("QWERTY", "ten keys", "other merged")
# Until this commit (build 57) there was no file of the painted layouts, and on many of them the keys have other places since.
# This file has them as they were, worked out later from the rows in the KeyboardLayout.kt of that commit.
OLD_KEYS_UNTIL, OLD_KEYS = "ff1568e", SCRIPTS.parent / "eval/layout-geometry-until-build-57.json"
# The first commit with a file of its own. The builds between the two painted the same keys as this one.
OLDEST_GEOMETRY = "b3ceb2b"
# The first commit whose file has the reach of the Space key below the letters. It is taken for the builds between the two as
# well. On some of their layouts Space was a little wider or narrower; that changes next to nothing in what the replay writes.
OLDEST_SPACE_REACH = "801c292"
# The numbers of the app's rule (MeantWordRule.kt); a build whose commit has this file chose by the rule too.
RULE = "app/src/main/assets/meant-word-rule.json"
# It has a set of weights for each kind of keys (MeantWordRule.Keys).
KEYS = {"one letter on each key": FAMILIES[:1], "several letters on a key": FAMILIES[1:]}
CAPITALIZING_FIELD = 0x3000  # InputType.TYPE_TEXT_FLAG_CAP_WORDS and TYPE_TEXT_FLAG_CAP_CHARACTERS
REFRESH_MS = 60_000  # KeyboardService.TOUCH_CALIBRATION_REFRESH_MS


# --- layouts --------------------------------------------------------------------------------------------


class Boards:
    """The layout each session was typed on, as its own build painted it. Of a board without rows the recording has the file."""

    def __init__(self, recording: typing_log.Recording):
        self._by_keys: Dict[str, typing_log.Board] = {}
        self._files = recording.files
        self.of = functools.lru_cache(None)(self._of)
        self._of_file = functools.lru_cache(None)(lambda file: typing_log.Board(free_boards.id_of(file), free_boards.design(file)))
        self.tapped: Dict[Tuple[typing_log.Board, str], Counter[str]] = collections.defaultdict(collections.Counter)
        self._painted_as: Dict[typing_log.Board, set] = collections.defaultdict(set)
        for s in recording.sessions:
            for _, what, r in recording.events[s["id"]]:
                if what == "key" and r["event_type"] == "tap" and r["geometry_id"]:
                    self._painted_as[self.of_session(s)].add(layout_then(r))
                if what == "key" and r["event_type"] == "tap" and r["merged_chars"]:
                    group = "".join(sorted(r["merged_chars"].lower()))
                    self.tapped[self.of_session(s), group][r["key_label"].lower()] += 1
        self.width = self._widths(recording)  # only words on these layouts can be put to the app

    def _widths(self, recording: typing_log.Recording) -> Dict[typing_log.Board, float]:
        """The width of each layout in its units, from where the fingers went down, which is recorded in pixels and in units: the
        older layout files do not state it. Until build 120 the units of QWERTY did not begin at the edge of the screen, so there
        it is only right to about one part in a hundred. Layouts without recorded pixels are missing."""
        found: Dict[typing_log.Board, List[float]] = collections.defaultdict(list)
        for s in recording.sessions:
            for _, what, r in recording.events[s["id"]]:
                if what == "key" and r["event_type"] == "tap" and r["canonical_x"] and r["down_x"] and r["kb_width_px"]:
                    found[self.of_session(s)].append(r["kb_width_px"] * r["canonical_x"] / r["down_x"])
        return {board: statistics.median(widths) for board, widths in found.items()}

    def of_the_app(self, board: typing_log.Board) -> Optional[str]:
        """The layout of the app with exactly these painted keys, by what builds from 134 on recorded with the presses; None
        when it has none any more, and for the layouts that only older builds have painted."""
        designs = json.loads((SCRIPTS.parent / "eval/layout-geometry.json").read_text(encoding="utf-8"))["designs"]
        return next((name for name, design in designs.items() if design["geometryId"].rsplit(":", 1)[-1] in self._painted_as[board]), None)

    @staticmethod
    @functools.lru_cache(None)
    def _designs(commit: str) -> dict:
        git = ["git", "-C", str(SCRIPTS.parent)]

        def no_later_than(other: str) -> bool:
            return subprocess.run([*git, "merge-base", "--is-ancestor", commit, other]).returncode == 0

        if no_later_than(OLD_KEYS_UNTIL):
            return json.loads(OLD_KEYS.read_text(encoding="utf-8"))["designs"]
        if no_later_than(OLDEST_GEOMETRY):
            commit = OLDEST_GEOMETRY
        return json.loads(subprocess.check_output([*git, "show", f"{commit}:eval/layout-geometry.json"]))["designs"]

    @staticmethod
    @functools.lru_cache(None)
    def had_the_rule(git_ref: str) -> bool:
        """Whether the build made from this commit chose by the rule."""
        commit = git_ref.replace("-dirty", "")
        return subprocess.run(["git", "-C", str(SCRIPTS.parent), "cat-file", "-e", f"{commit}:{RULE}"], capture_output=True).returncode == 0

    def _of(self, git_ref: str, layout: Optional[str]) -> typing_log.Board:
        # Before 2026-12-18 no layout was recorded: there was only the plain one.
        name = layout or "classic"
        design = dict(self._designs(git_ref.replace("-dirty", ""))[name])
        if "spaceBelowX" not in design:
            design["spaceBelowX"] = self._designs(OLDEST_SPACE_REACH)[name]["spaceBelowX"]
        # Layouts were renamed; the same painted keys are the same layout.
        keys = json.dumps([design[part] for part in ("keys", "mergedGroups", "maxLetterRowY")], sort_keys=True)
        if keys not in self._by_keys:
            self._by_keys[keys] = typing_log.Board(name, design)
        return self._by_keys[keys]

    def of_session(self, session: sqlite3.Row) -> typing_log.Board:
        file = self._files.get(session["id"])
        return self._of_file(file) if file else self.of(session["git_ref"], session["qwerty_design"])

    def to_kotlin(self, board: typing_log.Board) -> dict:
        if "file" in board.design:
            return {"file": board.design["file"]}
        groups = {ch: group for ch, group in board.design["mergedGroups"].items() if len(group) > 1}
        # A key that was never tapped types its first letter, as every merged key's label does.
        types = {ch: max(group, key=self.tapped[board, "".join(sorted(group))].__getitem__)
                 for ch, group in groups.items()}
        return {
            "keys": {ch: list(at) for ch, at in board.center.items()},
            "mergedGroups": groups,
            "spaceBelowX": board.design["spaceBelowX"],
            "maxLetterRowY": board.design["maxLetterRowY"],
            "rowWidth": round(self.width[board], 4),
            "tapLetters": "".join(types.get(ch, ch) for ch in sorted(board.center)),
        }


# --- what the keyboard knew -----------------------------------------------------------------------------


class Presses:
    """The presses that TelemetryStore.computeTouchCalibration reads, each list oldest first with the time of every one.
    `keys` tells the layouts and keyboard heights apart whose keys are pressed at places of their own. `meant` has the
    letter that a press was meant for, with the time from which on that was known, and "" from when it was not any more."""

    def __init__(self):
        self.letters: Dict[tuple, List[Tuple[int, dict]]] = collections.defaultdict(list)
        # With each Space how many there were until then, the sum of their places and that of the squares.
        self.spaces: Dict[tuple, List[Tuple[int, int, float, float]]] = collections.defaultdict(lambda: [(0, 0, 0.0, 0.0)])

    def add_letter(self, keys: tuple, ts: int, session: int, meant: List[Tuple[int, str]], x: float, y: float) -> None:
        self.letters[keys].append((ts, {"session": session, "x": x, "y": y,
                                        "meant": [{"since": since, "letter": letter} for since, letter in meant]}))

    def add_space(self, keys: tuple, ts: int, x: float) -> None:
        _, count, total, squares = self.spaces[keys][-1]
        self.spaces[keys].append((ts, count + 1, total + x, squares + x * x))

    def until(self, keys: tuple, ts: int) -> dict:
        def known(presses: list) -> int:
            return bisect.bisect_right(presses, ts, key=lambda press: press[0])

        _, count, total, squares = self.spaces[keys][known(self.spaces[keys]) - 1]
        return {"letterPresses": known(self.letters[keys]), "spacePresses": {"count": count, "sumX": total, "sumXSq": squares}}


def went_down_on_its_key(r: sqlite3.Row, board: typing_log.Board) -> bool:
    """LearningQueries.wentDownOnItsKey. Before build 57 the finger's place was only recorded in units of
    keys; then its key must be the nearest one."""
    if "key_changed" in r.keys() and r["key_changed"] is not None:
        return not r["key_changed"]
    if r["key_center_x"] is None or r["key_width_px"] is None or r["down_x"] is None:
        def off(ch):
            return (r["canonical_x"] - board.center[ch][0]) ** 2 + (r["canonical_y"] - board.center[ch][1]) ** 2
        typed = r["key_label"].lower()
        return typed not in board.center or board.key[min(board.center, key=off)] == board.key[typed]
    return (abs(r["down_x"] - r["key_center_x"]) <= r["key_width_px"] / 2
            and abs(r["down_y"] - r["key_center_y"]) <= r["key_height_px"] / 2)


def layout_then(r: sqlite3.Row) -> Optional[str]:
    """What the recorded builds told layouts apart by: from build 134 the digest of the painted keys."""
    return r["geometry_id"].rsplit(":", 1)[-1] if r["geometry_id"] else r["qwerty_design"]


def read_times(recording: typing_log.Recording, as_then: bool = False) -> Dict[int, int]:
    """By session, when the keyboard had last read its own records as the session began. It reads them when a session has
    ended, or as soon as the minute after the last time is over. The builds recorded so far (`as_then`) read them when a
    session began, if that minute was over. All read them at once when the layout or its height changes, and when they start:
    a session that has no end comes before a start."""
    found, last, due, keys = {}, 0, None, None
    for s in recording.sessions:
        start, end = s["started_at_ms"], s["ended_at_ms"]
        keys_before, keys = keys, (s["qwerty_design"], recording.files.get(s["id"]), s["height_preset"])
        if due is None or keys != keys_before:
            due = last = start
        elif due <= start:
            last = start if as_then else due
        found[s["id"]] = last
        if not as_then and end is not None and due <= end:
            last = due  # while the session was open, for the next one
        due = None if end is None else last + REFRESH_MS if as_then else max(end, last + REFRESH_MS)
    return found


def meant_then(r: sqlite3.Row) -> Optional[str]:
    """The letter that the recorded builds took a press for. Before version 11 of the database these were the letters typed
    in the words that stayed as typed, and first in all words."""
    if "meant_letter" in r.keys():
        return r["meant_letter"]
    stayed = r["survived"] == 1 or (r["survived"] is None and r["tap_token"] is None)
    return r["key_label"].lower() if stayed else None


def presses_of(recording: typing_log.Recording, typist: typing_log.Typist, boards: Boards) -> Dict[bool, Presses]:
    """By today's rules, from the presses of every build on the same painted keys; and, under True, as the recorded builds
    counted them (`meant_then`)."""
    today, then = Presses(), Presses()
    meant = {c.press.key_id: c.press.meant for m in typist.messages for c in m.field.chars if c.press and c.press.meant}
    for s in recording.sessions:
        board = boards.of_session(s)
        for ts, what, r in recording.events[s["id"]]:
            if what != "key" or r["canonical_x"] is None:
                continue
            painted, named = (board, s["height_preset"]), (layout_then(r), s["height_preset"])
            place = r["canonical_x"], r["canonical_y"]
            if r["event_type"] == "boundary" and r["key_label"] == " ":
                if went_down_on_its_key(r, board):
                    today.add_space(painted, ts, place[0])
                then.add_space(named, ts, place[0])
            elif r["event_type"] == "tap" and r["key_label"].lower() in board.center:
                if r["id"] in meant and went_down_on_its_key(r, board):
                    today.add_letter(painted, ts, s["id"], meant[r["id"]], *place)
                if meant_then(r):
                    then.add_letter(named, ts, s["id"], [(ts, meant_then(r))], *place)
    return {False: today, True: then}


class Records(NamedTuple):
    """What the keyboard reads of its own records to learn from, each list oldest first with the time of
    every row."""
    keys: List[Tuple[int, dict]]
    writes: List[Tuple[int, dict]]  # the words that corrections wrote
    texts: List[Tuple[int, dict]]
    corrections: List[Tuple[int, dict]]
    tapped: List[Tuple[int, str, str, bool]]  # (first time, layout, letter, on a merged key)


LEARNED_FROM = ("keys", "writes", "texts", "corrections")


def own_records(phone_db: Path) -> Records:
    """What TelemetryStore.computePersonalTypingModel reads, with the time each row was written."""
    organic = word_evidence.organic_session("s")

    def marks(kinds: Tuple[str, ...]) -> str:
        return ",".join("?" * len(kinds))

    con = sqlite3.connect(f"file:{phone_db}?mode=ro", uri=True)
    con.row_factory = sqlite3.Row
    try:
        events = backfill.PRESS_EVENTS + backfill.EDIT_EVENTS + backfill.DOUBT_EVENTS
        keys = [(k["ts_ms"], {"session": k["session_id"], "type": k["event_type"], "label": k["key_label"],
                              "word": k["active_word_before"]})
                for k in con.execute(f"SELECT k.* FROM key_events k JOIN typing_sessions s ON s.id = k.session_id "
                                     f"WHERE k.event_type IN ({marks(events)}) AND {organic} ORDER BY k.ts_ms, k.id", events)]
        writes = [(c["ts_ms"], {"session": c["session_id"], "word": backfill.counted_text(c)})
                  for c in con.execute(
                      f"SELECT c.* FROM correction_events c JOIN typing_sessions s ON s.id = c.session_id "
                      f"WHERE c.after_word IS NOT NULL AND COALESCE(c.outcome, 'applied') = 'applied' "
                      f"AND c.kind IN ({marks(backfill.WRITTEN_KINDS)}) AND {organic} ORDER BY c.ts_ms, c.id",
                      backfill.WRITTEN_KINDS)]
        # LearningQueries.fieldTexts: each draft, then the session's final text, written as it ended.
        texts = [(t["ts_ms"], {
            "session": t["session_id"], "source": t["source"], "message": t["message_id"], "text": t["text"],
            "inputType": t["input_type"], "autoCap": None if t["auto_cap_enabled"] is None else bool(t["auto_cap_enabled"]),
            "design": t["qwerty_design"] or "",
        }) for t in con.execute(f"""
            SELECT d.ts_ms, s.id AS session_id, 0 AS is_final, d.id AS row_id,
                   CASE d.trigger WHEN 'session_close' THEN 'LEGACY_SESSION_CLOSE_DRAFT' ELSE 'DRAFT_COMMIT' END AS source,
                   d.text, CASE d.trigger WHEN 'session_close' THEN s.message_id ELSE d.message_id END AS message_id,
                   s.input_type, s.auto_cap_enabled, s.qwerty_design
            FROM draft_commits d JOIN typing_sessions s ON s.id = d.session_id
            WHERE length(d.text) > 0 AND {organic}
            UNION ALL
            SELECT s.ended_at_ms, s.id, 1, s.id, 'SESSION_FINAL_TEXT', s.final_text, s.message_id,
                   s.input_type, s.auto_cap_enabled, s.qwerty_design
            FROM typing_sessions s WHERE length(s.final_text) > 0 AND s.ended_at_ms IS NOT NULL AND {organic}
            ORDER BY 1, 2, 3, 4""")]
        corrections = [(c["ts_ms"], {
            "kind": c["kind"], "before": c["before_word"], "after": c["after_word"], "operation": c["operation_id"],
            "target": c["target_operation_id"], "outcome": c["outcome"] or "applied", "offered": c["offered_json"],
            "rank": c["chosen_rank"], "ts": c["ts_ms"], "session": c["session_id"],
        }) for c in con.execute(
            f"SELECT c.* FROM correction_events c LEFT JOIN typing_sessions s ON s.id = c.session_id "
            f"WHERE ((c.before_word IS NOT NULL AND c.after_word IS NOT NULL) OR c.target_operation_id IS NOT NULL) "
            f"AND {organic} ORDER BY c.ts_ms, c.id")]
        tapped = [(r[0], r[1] or "", r[2], bool(r[3])) for r in con.execute(
            "SELECT min(ts_ms), qwerty_design, lower(key_label), coalesce(length(merged_chars), 0) > 1 FROM key_events "
            "WHERE event_type = 'tap' AND length(key_label) = 1 GROUP BY 2, 3, 4 ORDER BY 1")]
        return Records(keys, writes, texts, corrections, tapped)
    finally:
        con.close()


def phone_words(path: Optional[Path]) -> Dict[str, List[Tuple[int, str]]]:
    """The words and names saved on the phone and the words to ignore there, each with when that was said: its
    mcphee_personal_knowledge.db."""
    tables = {"custom_words": "display", "contact_names": "display", "ignored_words": "word_lower"}
    if path is None:
        return {table: [] for table in tables}
    con = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    try:
        return {table: con.execute(f"SELECT created_at_ms, {column} FROM {table} ORDER BY 1").fetchall()
                for table, column in tables.items()}
    finally:
        con.close()


class Evidence:
    """The accepted words, names and counts an import from the computer would have sent on a given day,
    as `score-typed-words.py` works them out, from what was typed before the day's first session.

    Mail counts from when it was sent, and not at all when that is unknown. overrides.json records no dates,
    only the file when it was last changed: from then on it is known as it stands, and before then not at all."""

    def __init__(self, pc_db: Path, phone_db: Path, private_dir: Path):
        self.dictionaries = backfill.load_bundled_dictionaries(backfill.ASSETS_DIR)
        self.broad_list = frozenset(word_evidence.load_broad_list())
        self.corrections = word_evidence.load_hand_corrections(pc_db, phone_db)
        self.phone, _ = backfill.mine_phone_telemetry(phone_db)
        self.mail = private_dir / "gmail-sent-cache.json"
        overrides = private_dir / "overrides.json"
        self.overrides = backfill.load_overrides(overrides)
        self.overrides_since = overrides.stat().st_mtime_ns // 1_000_000 if self.overrides else None

    def sent_before(self, ts: int):
        """The mail sent before `ts`, the names it was sent to, and what of the fetched mail that is."""
        return backfill.mine_gmail_sent(None, self.mail, refresh=False, now_ms=0, window=(0, ts))

    def before(self, ts: int) -> dict:
        mail, recipients, _ = self.sent_before(ts)
        plan = backfill.classify_candidates(
            [text.doc for text in self.phone if text.end_ms < ts], mail, recipients, *self.dictionaries,
            overrides=self.overrides if self.overrides and self.overrides_since < ts else None,
            hand_corrections=collections.Counter(word for at, word in self.corrections if at < ts),
            broad_list=self.broad_list)
        payload = backfill.typed_language_payload(plan, mail).decode("utf-8")
        return {"typedLanguage": payload, "words": json.loads(payload)["words"],
                "contacts": [row["display"] for row in plan["contact_names"]]}


def origins(evidence: Evidence, saved: Optional[Dict[str, List[Tuple[int, str]]]], mornings: List[int]) -> dict:
    """What the keyboard knew of the user's words besides the text typed on the phone. `mornings` has for each
    judged word the moment as of which its evidence was collected."""
    since = evidence.overrides_since
    return {"mail": evidence.sent_before(max(mornings))[2], "overrides_since_ms": since,
            "words_with_overrides": sum(since is not None and since < morning for morning in mornings),
            "saved_on_phone": None if saved is None else sum(map(len, saved.values()))}


def day_of(ts: int) -> datetime.date:
    return datetime.datetime.fromtimestamp(ts / 1000).date()


# --- the replay -----------------------------------------------------------------------------------------


class Answers(NamedTuple):
    """What the app answers. `evidence` holds the numbers of an answer's candidates one after another, as many for each as
    there are names here, and `leads` one for each: by how much it must be above the letters on the screen, which come first,
    to be written for them. `evidenceAsRead` and `leadsAsRead` are those of its `candidatesAsRead`."""
    of: Dict[int, dict]
    evidence: List[str]
    estimates: List[str]  # the names of what the odds of a meant word are made of


class Replay:
    """Collects questions to the app, grouped by what the keyboard knew at the time."""

    def __init__(self, recording: typing_log.Recording, typist: typing_log.Typist, boards: Boards, records: Records,
                 saved: Dict[str, List[Tuple[int, str]]], evidence: Callable[[int], dict]):
        self.sessions, self.events = {s["id"]: s for s in recording.sessions}, recording.events
        self.typist, self.boards, self.records, self.saved = typist, boards, records, saved
        self.evidence = functools.lru_cache(None)(evidence)
        self.words: Dict[tuple, dict] = {}
        self.groups: Dict[tuple, dict] = {}
        self.count = 0
        self.first_of_day: Dict[datetime.date, int] = {}  # as of when the evidence of a day is collected
        for s in recording.sessions:
            self.first_of_day.setdefault(day_of(s["started_at_ms"]), s["started_at_ms"])
        self.read_at = {as_then: read_times(recording, as_then) for as_then in (False, True)}
        self.presses = presses_of(recording, typist, boards)
        self.pressed_on: Dict[tuple, int] = {}  # the lists of letter presses that the app gets, by their place among these
        # By field and analysed text, the words the field had not shown before.
        self.new_words: List[List[List[str]]] = []
        for texts in typist.texts:
            seen: set = set()
            self.new_words.append([])
            for text in texts:
                words = [w for w in dict.fromkeys(typing_log.WORDS.findall(text)) if w not in seen]
                seen.update(words)
                self.new_words[-1].append(words)

    def _words(self, session: sqlite3.Row, as_then: bool) -> int:
        """The place in the list of the words and names known when the session began: those saved on the
        phone, and today those an import would have brought by the morning."""
        start = session["started_at_ms"]
        day = None if as_then else day_of(start)
        saved = {table: bisect.bisect_right(rows, start, key=lambda row: row[0]) for table, rows in self.saved.items()}
        key = (day, *saved.values())
        if key not in self.words:
            known = self.evidence(self.first_of_day[day]) if day else {"typedLanguage": None, "words": [], "contacts": []}
            on_phone = {table: [shown for _, shown in rows[:saved[table]]] for table, rows in self.saved.items()}
            self.words[key] = {**known, "words": on_phone["custom_words"] + known["words"],
                               "contacts": on_phone["contact_names"] + known["contacts"], "ignored": on_phone["ignored_words"]}
        return list(self.words).index(key)

    def _group(self, session: sqlite3.Row, as_then: bool) -> dict:
        board, height, at = self.boards.of_session(session), session["height_preset"], self.read_at[as_then][session["id"]]
        words = self._words(session, as_then)
        key = (as_then, board, height, at, words)
        if key not in self.groups:
            layout = next(layout_then(r) for _, what, r in self.events[session["id"]] if what == "key") if as_then else board
            tapped: Dict[str, Tuple[set, set]] = collections.defaultdict(lambda: (set(), set()))
            for ts, design, letter, merged in self.records.tapped:
                if ts <= at:
                    tapped[design][0].add(letter)
                    if merged:
                        tapped[design][1].add(letter)
            self.groups[key] = {
                "board": list(self.boards.width).index(board), "words": words,
                **{part: bisect.bisect_right(getattr(self.records, part), at, key=lambda row: row[0])
                   for part in LEARNED_FROM},
                "tapped": {design: {"letters": "".join(sorted(a)), "onMergedKeys": "".join(sorted(b))}
                           for design, (a, b) in tapped.items()},
                "readAt": at, "pressedOn": self.pressed_on.setdefault((as_then, layout, height), len(self.pressed_on)),
                **self.presses[as_then].until((layout, height), at), "typed": [],
            }
        return self.groups[key]

    def ask(self, asked: Union[typing_log.Case, typing_log.Word], word: typing_log.Word, as_then: bool = False,
            meant: Optional[str] = None) -> int:
        """Adds the question what Space writes for `asked`, and returns its number. With `as_then` the
        keyboard has learned what it had on that day: only from the phone's own records."""
        session = self.sessions[word.session]

        def point(press: Optional[typing_log.Press]) -> Optional[List[float]]:
            return None if press is None or press.x is None or press.slid else [press.x, press.y]

        field, seen = word.texts_seen
        number, self.count = self.count, self.count + 1
        self._group(session, as_then)["typed"].append({
            "id": number, "word": asked.typed, "before": asked.before, "meant": meant,
            "held": [dict(zip("xy", point(p) or (None, None)), chosen=p.chosen, whole=p.whole, typed=p.typed) for p in asked.held],
            "context": " ".join(w for words in self.new_words[field][:seen] for w in words),
            "takenBack": sorted(word.taken_back),
            "automaticCapitals": session["auto_cap_enabled"] != 0
            and bool((session["input_type"] or 0) & CAPITALIZING_FIELD),
            "profile": session["profile"] or "standard",
        })
        return number

    def write(self, path: Path, rule: Optional[dict] = None, candidates: bool = False, times: bool = False) -> None:
        """What SpaceReplayTest reads. Without `rule` it takes the numbers of the app."""
        first = {"boards": [self.boards.to_kotlin(board) for board in self.boards.width], "words": list(self.words.values()),
                 "pressed": [[press for _, press in self.presses[then].letters[layout, height]] for then, layout, height in self.pressed_on],
                 **{part: [row for _, row in getattr(self.records, part)] for part in LEARNED_FROM},
                 "rule": rule, "candidates": candidates, "times": times}
        with path.open("w", encoding="utf-8") as out:
            for line in (first, *sorted(self.groups.values(), key=lambda g: -len(g["typed"]))):
                out.write(json.dumps(line) + "\n")

    def put(self, **how) -> Answers:
        """The answers of the app to all questions; `how` as for `write`."""
        with tempfile.TemporaryDirectory(prefix="space-replay-") as temp:  # mode 0700
            path = Path(temp) / "input.jsonl"
            self.write(path, **how)
            return run_kotlin(path)


def run_kotlin(path: Path) -> Answers:
    """Puts the questions in `path` to the app's code."""
    run_test("SpaceReplayTest.answerForEveryRecordedWord", MCPHEE_SPACE_REPLAY=str(path))
    return read_answers(path)


def run_test(name: str, **environment: str) -> None:
    """Runs one test of the app, which reads what it is asked from the file named in its environment."""
    proc = subprocess.run(
        ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest --tests "$1"',
         str(SCRIPTS / "toolchain-env.sh"), f"com.fuseki.mcpheekeyboard.{name}"],
        cwd=SCRIPTS.parent, env={**os.environ, **environment}, capture_output=True, text=True)
    if proc.returncode != 0:
        raise SystemExit(proc.stdout[-3000:] + proc.stderr[-3000:])


def read_answers(path: Path) -> Answers:
    """What SpaceReplayTest wrote for the questions in `path`."""
    with Path(f"{path}.answers").open(encoding="utf-8") as lines:
        columns, *answers = map(json.loads, lines)
    numbers = memoryview(Path(f"{path}.evidence").read_bytes()).cast("f")
    size = len(columns["evidence"])
    for answer in answers:
        at = (answer.pop("evidenceAt", None) or 0) * (size + 1)
        for screen in ("", "AsRead"):
            count = len(answer.get(f"candidates{screen}") or [])
            for part, length in (("evidence", size * count), ("leads", count)):
                answer[part + screen] = numbers[at:at + length]
                at += length
    return Answers({answer["id"]: answer for answer in answers}, columns["evidence"], columns["estimates"])


# --- the words that were meant --------------------------------------------------------------------------

# What a reader of the words can say about one of them in the file for --truth:
#   right     the typed letters are the word that was meant
#   slip      they hold a typing mistake
#   keys      the right keys of a merged layout, which show other letters
#   reworded  another word was put in its place later
#   unclear   nobody can tell; the word is left out
TRUTH_KINDS = ("right", "slip", "keys", "reworded", "unclear")
WordId = Tuple[int, int, str]


def id_of(case: typing_log.Case) -> WordId:
    """What names a word in every file about it: its session, the time of the key or tap that ended it, and the
    letters that were typed."""
    return case.word.session, case.word.ts, case.typed


def read_words(path: Path) -> Dict[WordId, dict]:
    """The lines of a file about recorded words, by word."""
    found: Dict[WordId, dict] = {}
    with path.open(encoding="utf-8") as lines:
        for number, line in enumerate(lines, 1):
            row = json.loads(line)
            row.pop("candidates", None)  # by far the most of what --candidates writes, and not needed here
            word = row["session"], row["ts"], row["typed"]
            if word in found:
                raise ValueError(f"{path}, line {number}: this word has a line already")
            found[word] = row
    return found


def read_truth(path: Path) -> Dict[WordId, dict]:
    """The file for --truth."""
    truth = read_words(path)
    for (session, ts, _), row in truth.items():
        if row["kind"] not in TRUTH_KINDS or (row["kind"] != "unclear" and not row["accepted"]):
            raise ValueError(f"{path}: the word of session {session} at {ts} needs a kind out of {', '.join(TRUTH_KINDS)}, "
                             "and an accepted word unless it is unclear")
    return truth


class Judged(NamedTuple):
    """A word with the answer of today's code, and every word that counts as right for it."""
    case: typing_log.Case
    answer: dict
    accepted: List[str]
    truth: Optional[str]  # the kind in the file for --truth; None when the word that stood there in the end counts

    def right(self, text: str) -> bool:
        """Capitals and the form of an apostrophe aside."""
        return any(typing_log.same_word(text, word) for word in self.accepted)

    def right_with_capitals(self, text: str) -> bool:
        return text.replace("\u2019", "'") in [word.replace("\u2019", "'") for word in self.accepted]


# --- what repairs cost ----------------------------------------------------------------------------------

# What a word costs that Space gets wrong: the seconds it takes longer than one typed right, for each layout
# family and always over the whole recording, so that two periods are weighed alike. Words that Space gets right
# cost nothing and are not timed, also when a suggestion was tapped for them.
#   tap     a suggestion was tapped instead of pressing Space: the wait before the tap and the one after it, until
#           the next word begins, each less the median wait before or after Space at words typed without Backspace.
#   again   the word was fixed after Space, whether Space had changed it or not: from that Space to the Space or
#           tap behind the last new attempt, where the attempts were the next words typed.
#   inside  letters were deleted and typed again before Space: from the first letter to Space, less the median
#           for words of as many letters typed without Backspace.
# Letters that were right and that Space changes cost "again", and so does a word whose meant form is not
# offered. Where it is offered, it was not always tapped: that costs the average of "tap" and "again" by how
# often each was done with such words in the recording. "inside" is only reported: Space cannot know that a word
# will be fixed before it.
DRAWS = 2000  # for the ranges


def timed_repairs(messages: List[typing_log.Message], judged: List[Judged]) -> Dict[str, Dict[str, list]]:
    """By family: the seconds of each repair of a word that Space gets wrong; and under "offered", for those
    whose meant form was offered, which repair it was."""
    judged_of = {id(word.case.word): word for word in judged}
    usual: Dict[tuple, List[int]] = collections.defaultdict(list)
    took: List[Tuple[str, str, int, tuple]] = []  # with the key of what is usual
    found: Dict[str, Dict[str, list]] = {
        family: {part: [] for part in ("before the tap", "after the tap", "again", "inside", "offered")} for family in FAMILIES}
    for message in messages:
        words = sorted(message.words, key=lambda w: w.ts)
        for i, word in enumerate(words):
            known, family = judged_of.get(id(word)), word.board.family
            if known is None:
                continue
            kind, wrong = known.case.kind, not known.right(known.answer["written"])
            following = words[i + 1] if i + 1 < len(words) else None
            fixed_later = kind in ("fixed_after", "auto_undone") and wrong
            if fixed_later and following and following.earlier is word:
                last = i + 1
                while last + 1 < len(words) and words[last + 1].earlier is word:
                    last += 1
                found[family]["again"].append((words[last].ts - word.ts) / 1000)
            if wrong and not known.right(known.case.typed):
                if kind == "picked":
                    found[family]["offered"].append("tap")
                elif fixed_later and any(map(known.right, word.offered)):
                    found[family]["offered"].append("again")
            waits, typing = {}, word.ts - word.first_ts
            like = family, len(typing_log.letters(known.case.meant))
            if word.whole:
                waits["before"] = word.ts - max(c.press.ts for op, c in word.steps if op == "+")
            if following and following.earlier is None and following.first_ts >= word.ts:
                waits["after"] = following.first_ts - word.ts
            if kind == "picked" and wrong:
                took += [(family, f"{side} the tap", ms, (family, side)) for side, ms in waits.items()]
            elif kind == "fixed_inside" and wrong and word.whole:
                took.append((family, "inside", typing, like))
            elif kind in ("kept", "auto_kept") and word.whole and all(op == "+" for op, _ in word.steps):
                usual[like].append(typing)
                for side, ms in waits.items():
                    usual[family, side].append(ms)
    for family, part, ms, like in took:
        if usual[like]:
            found[family][part].append((ms - statistics.median(usual[like])) / 1000)
    return found


def costs(found: Dict[str, list]) -> Dict[str, float]:
    """The median seconds of each repair (some of these times hold a pause to think), what a wrong word costs
    whose meant form is offered, and the repairs that 100 words need: `to_fix` has the price of every word."""
    price = {}
    if found["before the tap"] and found["after the tap"]:
        price["tap"] = statistics.median(found["before the tap"]) + statistics.median(found["after the tap"])
    price.update((kind, statistics.median(found[kind])) for kind in ("again", "inside") if found[kind])
    if "tap" in price and "again" in price and found["offered"]:
        tapped = found["offered"].count("tap") / len(found["offered"])
        price["offered"] = tapped * price["tap"] + (1 - tapped) * price["again"]
        if found["to_fix"]:
            spent = sum(found["to_fix"].count(kind) * price[kind] for kind in ("offered", "again"))
            price["for_100_words"] = 100 * spent / len(found["to_fix"])
    return price


def with_ranges(found: Dict[str, list]) -> Dict[str, dict]:
    """What `costs` gives, each with the middle 95% of the results when as many values are drawn from every
    list anew: how far chance could have moved it."""
    draw = random.Random(0)  # the same draws in every run
    drawn = [costs({part: draw.choices(values, k=len(values)) for part, values in found.items()}) for _ in range(DRAWS)]
    prices = {}
    for name, seconds in costs(found).items():
        low, *_, high = statistics.quantiles([price[name] for price in drawn], n=40)
        prices[name] = {"seconds": round(seconds, 2), "range": [round(low, 2), round(high, 2)]}
    # A tap at the end of a message has no word after it.
    counts = {"tap": min(len(found["before the tap"]), len(found["after the tap"])), "again": len(found["again"]),
              "inside": len(found["inside"])}
    for name in prices.keys() & counts.keys():
        prices[name]["count"] = counts[name]
    return prices


def repair_prices(messages: List[typing_log.Message], recorded: List[Judged], classes: dict) -> Dict[str, Dict[str, dict]]:
    """By family, the prices from all recorded words and what they make of the words in `classes`, as `judge`
    counted them."""
    prices = {}
    for family, found in timed_repairs(messages, recorded).items():
        total = sum(classes[family].values(), collections.Counter())
        found["to_fix"] = ["offered"] * total["to_fix_offered"] + ["again"] * total["to_fix"] + ["nothing"] * total["written"]
        prices[family] = with_ranges(found)
        if "offered" in prices[family]:
            prices[family]["offered"].update(collections.Counter(found["offered"]))
    return prices


# --- judging --------------------------------------------------------------------------------------------


def judge(judged: List[Judged]) -> Dict[str, Dict[str, Counter[str]]]:
    """By family and class: how many words, how often Space writes the one that was meant, how often it is that
    word or a suggestion shown for the typed letters, and how often letters that were right are changed, in all
    and when they are a word the keyboard knows; and the repairs the rest would need."""
    found: Dict[str, Dict[str, Counter[str]]] = {
        family: {kind: collections.Counter() for kind in typing_log.CLASSES} for family in FAMILIES}
    for word in judged:
        case, answer = word.case, word.answer
        cell = found[case.word.board.family][case.kind]
        written, right = word.right(answer["written"]), word.right(case.typed)
        offered = written or any(map(word.right, answer["row"]))
        cell["words"] += 1
        cell["written"] += written
        cell["with_its_capitals"] += word.right_with_capitals(answer["written"])
        cell["offered"] += offered
        cell["typed_right"] += right
        cell["wrongly_changed"] += right and not written
        cell["known_and_right"] += right and answer["known"]
        cell["known_and_changed"] += right and answer["known"] and not written
        if not written:
            cell["to_fix_offered" if offered and not right else "to_fix"] += 1
    return found


# Words that their letters alone do not tell; one can be of two kinds.
SPELLINGS = ("meant with an apostrophe", "meant without, as in \"its\" or \"were\"", "one letter typed", "meant as two words")


def by_spelling(judged: List[Judged]) -> Dict[str, Dict[str, Counter[str]]]:
    """By family and kind of spelling: how often Space writes the word that was meant, how often it is that one or in the row, and
    how often Space puts an apostrophe or a gap into a word that was meant without."""
    spec = json.loads((backfill.ASSETS_DIR / "mcphee/spec/rules.json").read_text(encoding="utf-8"))
    of_contractions = {typing_log.letters(contraction["display"]) for contraction in spec["contractions"]}
    found: Dict[str, Dict[str, Counter[str]]] = {
        family: {kind: collections.Counter() for kind in SPELLINGS} for family in FAMILIES}
    for word in judged:
        typed, meant, text = (typing_log.letters_of(text) for text in (word.case.typed, word.accepted[0], word.answer["written"]))
        cells, right = found[word.case.word.board.family], word.right(text)
        kinds = "'" in meant, "'" not in meant and typing_log.letters(meant) in of_contractions, len(typed) == 1, " " in meant
        for kind, holds in zip(SPELLINGS, kinds):
            if holds:
                cells[kind].update(words=1, written=right, offered=right or any(map(word.right, word.answer["row"])))
        for kind, mark in ((SPELLINGS[0], "'"), (SPELLINGS[3], " ")):
            cells[kind]["put_in_wrongly"] += mark in text and mark not in typed + "".join(word.accepted) and not right
    return found


def row_and_space(judged: List[Judged]) -> Counter[str]:
    """How often the row of suggestions marks what Space then writes, or marks nothing where the letters stay. The app
    works out the one from the text it keeps while typing, and the other anew from the text in the field."""
    found: Counter[str] = collections.Counter()
    for word in judged:
        typed, marked, written = word.case.typed, word.answer["marked"], word.answer["written"]
        found["words"] += 1
        found["changed"] += written != typed
        found["alike"] += (typed if marked is None else marked) == written
    return found


# What can stand on the screen while a word is typed: the letters of the keys touched, or those that the app reads in the
# presses with the whole word, after each one anew (LiveReading.kt).
SCREENS = ("touched", "read")
Seen = Dict[str, Dict[str, Counter[str]]]  # for some words and each of the SCREENS


def on_screen(judged: List[Judged], estimates: List[str]) -> Dict[str, Seen]:
    """By family, for all words and once more for those that are in no list: how good the letters on the screen are, and
    what Space makes of them. Words in which the place of a press is not known are not read, and only counted."""
    lists = [estimates.index(name) for name in ("general word", "known word")]
    found = {family: {words: {way: collections.Counter() for way in SCREENS} for words in ("all words", "in no list")}
             for family in FAMILIES}
    for word in judged:
        answer, typed = word.answer, word.case.typed
        cells = [found[word.case.word.board.family]["all words"]]
        if " " not in word.accepted[0] and not any(answer["estimates"][place] for place in lists):
            cells.append(found[word.case.word.board.family]["in no list"])
        for cell in cells:
            if answer["read"] is None:
                cell["read"]["not_read"] += 1
                continue
            cell["touched"] += seen(word, [typed[:i + 1] for i in range(len(typed))], answer["written"])
            cell["read"] += seen(word, answer["read"], answer["writtenAsRead"])
    return found


def seen(word: Judged, shown: List[str], written: str) -> Counter[str]:
    """One word that stood on the screen as `shown`, a string after each press, and of which Space made `written`."""
    typed, last = word.case.typed, shown[-1]
    stood, stands = word.right(last), word.right(written)
    found = collections.Counter(
        words=1, written_wrong=not stands, spoiled=stood and not stands, mended=stands and not stood,
        back_to_touched=typing_log.same_word(written, typed) and not typing_log.same_word(last, typed))
    touched = typing_log.letters(typed)
    strings = [typing_log.letters(text) for text, ch in zip(shown, typed) if typing_log.letters(ch)]
    # With a letter too many or too few no press can be said to show a wrong one.
    as_long = [meant for meant in map(typing_log.letters, word.accepted) if len(meant) == len(touched)]
    if as_long:
        meant = min(as_long, key=lambda text: sum(a != b for a, b in zip(text, strings[-1])))
        right_keys = [i for i, letter in enumerate(meant) if touched[i] == letter]
        found.update(
            compared=1, wrong_at_the_end=strings[-1] != meant,
            presses=len(strings), wrong=sum(text != meant[:len(text)] for text in strings),
            changed=sum(not text.startswith(before) for before, text in zip(strings, strings[1:])),
            right_keys=len(right_keys), hidden=sum(strings[i][i] != meant[i] for i in right_keys),
            hidden_at_the_end=sum(strings[-1][i] != meant[i] for i in right_keys))
    return found


def against(judged: List[Judged], other: Dict[WordId, dict]) -> Tuple[Dict[str, Dict[str, Counter[str]]], List[dict]]:
    """This run beside the lines that another one wrote with --candidates, on the words in both, judged by the
    same meant words. By family and class: how many words are won (only this run writes the meant one) and lost
    (only the other does), apart for letters that were right, which the wrong run has changed, and for typing
    mistakes, which it has not corrected. And a line for every word that the two write differently."""
    found: Dict[str, Dict[str, Counter[str]]] = {
        family: {kind: collections.Counter() for kind in typing_log.CLASSES} for family in FAMILIES}
    differing = []
    for word in judged:
        there = other.get(id_of(word.case))
        if there is None:
            continue
        line = line_of(word)
        cell = found[line["family"]][line["class"]]
        cell["words"] += 1
        # Of the letters that stay in the field only its own matter to a word.
        here_asked, there_asked = ((row["before"], row["presses"], typing_log.letters_of(row["typed"]) in row["taken_back"])
                                   for row in (line, there))
        cell["asked_differently"] += here_asked != there_asked
        if line["written"] == there["written"]:
            continue
        cell["written_differently"] += 1
        here_right, there_right = word.right(line["written"]), word.right(there["written"])
        result = ("both right" if there_right else "won") if here_right else "lost" if there_right else "both wrong"
        typed_right = word.right(line["typed"])
        if here_right != there_right:
            cell[f"{'typed_right' if typed_right else 'mistake'}_{result}"] += 1
        differing.append({"result": result, "typed_right": typed_right, **{part: line[part] for part in (
            "family", "class", "session", "ts", "typed", "accepted", "before", "written")}, "written_there": there["written"]})
    return found, differing


def by_chance(won: int, lost: int) -> float:
    """The exact two-sided sign test: how often as many words split at least as unevenly, each as likely won as lost."""
    n = won + lost
    return min(1.0, 2 * sum(math.comb(n, k) for k in range(min(won, lost) + 1)) / 2 ** n)


def why_not_comparable(word: typing_log.Word, session: sqlite3.Row, boards: Boards) -> Optional[str]:
    """Why the app cannot be asked again what a build with the rule made of this word."""
    if word.how == "pick inside":
        return "a suggestion was tapped with the caret inside the word"
    if word.board not in boards.width:
        return "the width of its layout is not recorded"
    if session["auto_correct_enabled"] == 0:
        return "corrections were switched off"
    if any(press is None and not held.whole for press, held in zip(word.presses, word.held)):
        return "how some of its letters came into the text is not recorded"  # a pasted word stays, and any other need not
    return None


def compare(words: List[Tuple[typing_log.Word, dict]]) -> Dict[int, Counter[str]]:
    """By build: how often the replayed Space writes what the build wrote then, in all and for the words
    the build changed, and on how many words of each layout family that rests."""
    found: Dict[int, Counter[str]] = collections.defaultdict(collections.Counter)
    for word, answer in words:
        did, now = word.changed_to or word.typed, answer["written"]
        cell = found[word.build]
        cell["words"] += 1
        cell[word.board.family] += 1
        cell["same"] += now == did
        cell["changed_then"] += did != word.typed
        cell["changed_alike"] += now == did != word.typed
        cell["changed_only_now"] += now != did == word.typed
    return found


def verdicts(words: List[Tuple[typing_log.Word, dict]]) -> dict:
    """How the rule weighed the words here and on the phone, which recorded that (RuleVerdict): how many the version replayed
    here decided, for how many it finds the same likeliest other word, and how far its margins are off for half of these and
    for 95%."""
    both = [(word.verdict, answer["verdict"]) for word, answer in words if word.verdict]
    replayed = {now["version"] for _, now in both if now}
    of_it = [(then, now) for then, now in both if then["version"] in replayed]
    alike = [(then, now) for then, now in of_it if now and now["other"] == then["other"]]
    off = sorted(abs(now["margin"] - then["margin"]) for then, now in alike if now["other"])
    return {"recorded": len(both), "by_this_version": len(of_it), "same_other_word": len(alike),
            "margin_off": {f"{part}%": off[math.ceil(len(off) * part / 100) - 1] for part in (50, 95)} if off else None}


def coverage(words: List[typing_log.Word], judged: List[typing_log.Case], left_out: List[Tuple[typing_log.Word, str]],
             unfinished: List[typing_log.Attempt], sessions_left_out: Counter[str]) -> dict:
    """What became of every letter typed in the period, and why words were left out, and whole sessions of the recording."""
    reasons = {id(word): why for word, why in left_out}
    counts = {part: collections.Counter() for part in ("words", "letters", "words_left_out", "attempts_left_out")}
    of_judged = {id(case.word) for case in judged}
    for word in words:
        part = "judged" if id(word) in of_judged else "left out" if id(word) in reasons else "new attempts"
        counts["words"][part] += 1
        counts["letters"][part] += sum(op == "+" for op, _ in word.steps)
        if part == "left out":
            counts["words_left_out"][reasons[id(word)]] += 1
    for attempt in unfinished:
        counts["letters"]["never ended as a word"] += attempt.letters
        counts["attempts_left_out"][attempt.why] += 1
    return {**counts, "sessions_left_out": sessions_left_out}


def share(count: int, of: int) -> str:
    return f"{count / of:6.1%}" if of else "     -"


def in_seconds(price: dict) -> str:
    return f"{price['seconds']:.2f} s ({price['range'][0]:.2f} to {price['range'][1]:.2f})"


def report(found, row_marks, typed, prices, agreement, not_compared, weighed_then, covered, truth, known) -> None:
    if agreement:
        print("Today's code, knowing what the recorded build knew, against what a build that chose by the rule too did at Space:")
    for build, n in sorted(agreement.items()):
        boards = ", ".join(f"{n[family]} on {family}" for family in FAMILIES if n[family])
        print(f"  build {build}: the same for {n['same']} of {n['words']} words ({n['same'] / n['words']:.1%}; {boards}). "
              f"Of the {n['changed_then']} the build changed, {n['changed_alike']} are changed to the same word; "
              f"{n['changed_only_now']} others are changed only now")
    if not_compared:
        print(f"  {sum(not_compared.values())} words of such builds are not compared: "
              + ", ".join(f"{n} {why}" for why, n in not_compared.most_common()))
    if weighed_then["recorded"]:
        off = weighed_then["margin_off"]
        print(f"  The phone recorded how the rule weighed {weighed_then['recorded']} words, {weighed_then['by_this_version']} of "
              f"them by the version replayed here. For {weighed_then['same_other_word']} of these the likeliest other word is the "
              "same" + (f", and its margin is at most {off['50%']:.2f} off for half of them and at most {off['95%']:.2f} for 95%"
                        if off else ""))
    row = "{:14} {:>7} {:>16} {:>17} {:>16} {:>12}".format
    for family in FAMILIES:
        total, price = sum(found[family].values(), collections.Counter()), prices[family]
        if not total["words"]:
            continue
        print(f"\n{family}, typed from {day_of(typed[family][0])} to {day_of(typed[family][1])}")
        print(row("", "words", "Space writes it", "or it is offered", "wrongly changed", "known words"))
        for kind, n in (*found[family].items(), ("all", total)):
            if n["words"]:
                print(row("  " + kind, n["words"], share(n["written"], n["words"]), share(n["offered"], n["words"]),
                          share(n["wrongly_changed"], n["typed_right"]), share(n["known_and_changed"], n["known_and_right"])))
        print("  a repair takes: " + ("; ".join(f"{kind} {in_seconds(price[kind])}, {price[kind]['count']} timed"
                                                for kind in ("tap", "again", "inside") if kind in price) or "unknown"))
        if "for_100_words" in price:
            offered = price["offered"]
            print(f"  repairs for 100 words: {in_seconds(price['for_100_words'])}. {total['to_fix_offered']} words to fix with the "
                  f"meant one offered, {in_seconds(offered)} each (tapped {offered.get('tap', 0)} times, fixed after Space "
                  f"{offered.get('again', 0)} times), and {total['to_fix']} others, at the price of \"again\"")
        else:
            print(f"  repairs for 100 words: unknown, too few were timed. {total['to_fix'] + total['to_fix_offered']} words to fix")
    print("\nIn brackets: the middle 95% of the results when as many repairs and words are drawn anew from the recorded ones.")
    on_merged_keys = [prices[family].get("again", {"count": 0})["count"] for family in FAMILIES[1:]]
    print(f"The seconds on merged keys are rough: they rest on {on_merged_keys[0]} (ten keys) and {on_merged_keys[1]} "
          "(other merged) words fixed after Space.")
    mail, since = known["mail"], known["overrides_since_ms"]
    print(f"\nThe row of suggestions marks what Space writes for {row_marks['alike']} of {row_marks['words']} words "
          f"({row_marks['alike'] / row_marks['words']:.1%}); Space changes {row_marks['changed']} of them.")
    print("\nBesides the text typed on the phone before the day of a word, the keyboard knew:")
    if "messages_without_send_time" in mail:
        print(f"  {mail['messages_used']} sent mails, each from when it was sent. {mail['messages_without_send_time']} without a "
              "time are left out")
    else:
        print("  no sent mail: none is fetched that the import can read")
    if since:
        print(f"  overrides.json from its last change on, {datetime.datetime.fromtimestamp(since / 1000):%Y-%m-%d %H:%M}: for "
              f"{known['words_with_overrides']} of the words. When its entries were made is not recorded")
    else:
        print("  no overrides.json")
    if known["saved_on_phone"] is None:
        print("  not the words and names saved or ignored on the phone: --phone-words is not given")
    else:
        print(f"  {known['saved_on_phone']} words and names saved or ignored on the phone, each from then on")
    words, letters = covered["words"], covered["letters"]
    print(f"\n{sum(letters.values())} letters typed: "
          + ", ".join(f"{share(n, sum(letters.values())).strip()} {what}" for what, n in letters.most_common()) + ".")
    print(f"{words['judged']} words judged, {words['new attempts']} new attempts at them, {words['left out']} left out:")
    print(*(f"  {n:6} {why}" for why, n in covered["words_left_out"].most_common()), sep="\n")
    print(f"{sum(covered['attempts_left_out'].values())} attempts never ended as a word:")
    print(*(f"  {n:6} {why}" for why, n in covered["attempts_left_out"].most_common()), sep="\n")
    unused = covered["sessions_left_out"]
    if unused:
        print(f"Not counted: {sum(unused.values())} sessions of the whole recording ("
              + ", ".join(f"{n} {why}" for why, n in unused.most_common()) + ").")
    if truth["by_file"] or truth["lines_without_a_word"]:
        kinds = ", ".join(f"{n} {kind}" for kind, n in truth["by_file"].most_common())
        print(f"{sum(truth['by_file'].values())} words are judged by the file of meant words ({kinds or 'none'}). "
              f"{truth['lines_without_a_word']} of its lines are about no word that can be judged.")
    print(f"{truth['by_final_text']} words are judged by what stood there in the end: a wrong one nobody noticed counts as meant.")


def report_spellings(found: Dict[str, Dict[str, Counter[str]]]) -> None:
    print("\nWords that their letters alone do not tell, and how often Space puts an apostrophe or a gap where none was meant")
    row = "{:42}{:>8}{:>17}{:>18}{:>14}".format
    for family, cells in found.items():
        if not any(n["words"] or n["put_in_wrongly"] for n in cells.values()):
            continue
        print("\n" + row(family, "words", "Space writes it", "or it is offered", "not meant"))
        for kind, n in cells.items():
            print(row("  " + kind, n["words"], share(n["written"], n["words"]), share(n["offered"], n["words"]),
                      n["put_in_wrongly"] if "put_in_wrongly" in n else ""))


def report_screens(found: Dict[str, Seen]) -> None:
    print("\nThe letters on the screen while a word is typed: those touched, or those that the app reads in the presses with the "
          "whole word")
    row = "{:42}{:>10}{:>8}{:>14}{:>8}".format
    for family, cells in found.items():
        counts = [cells[words][way] for words in cells for way in SCREENS]
        if not counts[0]["words"]:
            continue
        print("\n" + row(family, "all words:", "", "in no list:", ""))
        print(row("", *SCREENS, *SCREENS))
        for what, part, of in (("wrong letters after a press", "wrong", "presses"),
                               ("wrong letters at the end of a word", "wrong_at_the_end", "compared"),
                               ("letters that stood there change", "changed", "presses"),
                               ("a key touched right shows another letter", "hidden", "right_keys"),
                               ("  also at the end of the word", "hidden_at_the_end", "right_keys")):
            print(row("  " + what, *(share(n[part], n[of]) for n in counts)))
        for what, part in (("words", "words"), ("Space writes a wrong word", "written_wrong"),
                           ("  where the right one stood there", "spoiled"), ("Space mends a wrong word", "mended"),
                           ("Space gives the touched letters back", "back_to_touched")):
            print(row("  " + what, *(n[part] for n in counts)))
        if counts[1]["not_read"]:
            print(f"  {counts[1]['not_read']} others are left out: the place of one of their presses is not known")


def time_spent(judged: List[Judged]) -> Dict[str, Dict[str, float]]:
    """The microseconds that one decision took on this computer: at Space, for the row of suggestions, and for a letter while
    the word is typed, where the first one also brings a new word before it."""
    places: Dict[str, List[float]] = collections.defaultdict(list)
    for word in judged:
        space, shown, *letters = word.answer["times"]
        places["Space"].append(space)
        places["the row"].append(shown)
        for place, time in enumerate(letters):
            places["a further letter" if place else "a first letter"].append(time)
    found = {}
    for name, times in places.items():
        times.sort()
        found[name] = {"middle": times[len(times) // 2], "99 of 100": times[len(times) * 99 // 100], "longest": times[-1]}
    return found


def report_against(name: str, classes: Dict[str, Dict[str, Counter[str]]], only_here: int, only_there: int) -> dict:
    """Prints the words won and lost against the other run; returns the results of the test."""
    totals = {family: sum(cells.values(), collections.Counter()) for family, cells in classes.items()}
    everywhere = sum(totals.values(), collections.Counter())
    print(f"\nAgainst {name}: {everywhere['words']} words are in both runs, {only_here} only in this one, {only_there} only in "
          f"that one. {everywhere['written_differently']} are written differently; {everywhere['asked_differently']} were put to "
          "Space differently: the text before them, their presses, or whether their letters were to stay.")
    print("Won: only this run writes the meant word. Lost: only that one does; this one has changed letters that were "
          "right, or not corrected a mistake.")
    tested: Dict[str, Dict[str, float]] = {}

    def test(where: str, n: Counter[str]) -> str:
        counts = {"typed right": (n["typed_right_won"], n["typed_right_lost"]), "mistakes": (n["mistake_won"], n["mistake_lost"])}
        counts["together"] = tuple(map(sum, zip(*counts.values())))
        tested[where] = {what: by_chance(*split) for what, split in counts.items()}
        return "; ".join(f"{what} {won} won, {lost} lost (p = {tested[where][what]:.2g})" for what, (won, lost) in counts.items())

    row = "{:14} {:>7} {:>17} {:>6} {:>15} {:>6}".format
    for family, cells in classes.items():
        if not totals[family]["words"]:
            continue
        print("\n" + row(family, "words", "typed right: won", "lost", "mistakes: won", "lost"))
        for kind, n in (*cells.items(), ("all", totals[family])):
            if n["words"]:
                print(row("  " + kind, n["words"], n["typed_right_won"], n["typed_right_lost"], n["mistake_won"], n["mistake_lost"]))
        print("  " + test(family, totals[family]))
    print("\nAll layouts: " + test("all layouts", everywhere))
    print("p: how often chance alone splits as many words at least as unevenly, each as likely won as lost (exact two-sided test).")
    return tested


def edge(text: str) -> Tuple[Optional[str], int]:
    """A day or minute, for one layout family or, with None, for all others."""
    family, _, moment = text.rpartition("=")
    if family not in ("", *FAMILIES):
        raise argparse.ArgumentTypeError(f"the layout families are {', '.join(FAMILIES)}, not {family!r}")
    return family or None, int(datetime.datetime.fromisoformat(moment).timestamp() * 1000)


def private_file(text: str) -> Path:
    """A path for a file with typed words: never inside a git working copy."""
    path = Path(text).resolve()
    existing = next(folder for folder in path.parents if folder.is_dir())
    if subprocess.run(["git", "-C", str(existing), "rev-parse"], capture_output=True).returncode == 0:
        raise argparse.ArgumentTypeError(f"{path} is inside a git repository, and this file holds typed words")
    return path


def line_of(judged: Judged) -> dict:
    """What was pressed, what was meant and what Space writes, as --candidates writes it."""
    case, answer, word = judged.case, judged.answer, judged.case.word
    return {
        "class": case.kind, "family": word.board.family, "layout": word.board.name, "build": word.build,
        "session": word.session, "ts": word.ts, "typed": case.typed, "meant": case.meant, "accepted": judged.accepted,
        "truth": judged.truth, "boundary": word.boundary,
        "previous": answer["previous"], "before": case.before, "taken_back": sorted(word.taken_back),
        "presses": [{"x": p.x, "y": p.y, "ts": p.ts, "slid": p.slid, "chosen": p.chosen} for p in case.presses],
        "written": answer["written"], "row": answer["row"], "read": answer["read"], "written_as_read": answer["writtenAsRead"]}


def weighed(judged: Judged, names: List[str], rule: dict) -> List[dict]:
    """The words that could have been meant, best first, each with its number, its lead and the evidence behind the number."""
    weights = next(rule["weights"][keys] for keys, families in KEYS.items() if judged.case.word.board.family in families)
    evidence, size, found = judged.answer["evidence"], len(names), []
    for i, text in enumerate(judged.answer["candidates"]):
        known = {name: value for name, value in zip(names, evidence[i * size:(i + 1) * size]) if value}
        number, lead = sum(weights[name] * value for name, value in known.items()), judged.answer["leads"][i]
        found.append({"word": text, "number": round(number, 3), "lead": round(lead, 3) if math.isfinite(lead) else None,
                      "evidence": {name: round(value, 3) for name, value in known.items()}})
    return sorted(found, key=lambda one: -one["number"])


def write_private(path: Path, lines: Iterable[dict]) -> None:
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as out:
        for line in lines:
            out.write(json.dumps(line) + "\n")


def add_inputs(parser: argparse.ArgumentParser) -> None:
    """The recording, the words that were meant, and what the keyboard knew besides."""
    add_recording(parser)
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--phone-words", type=Path, help="A copy of the phone's mcphee_personal_knowledge.db: the words and "
                        "names saved or ignored on it. Without it they are unknown and some recorded decisions cannot be repeated")


def add_recording(parser: argparse.ArgumentParser) -> None:
    """What `MeantWords` reads."""
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--truth", type=Path, metavar="FILE", help="The words that were really meant, as JSON lines: "
                        '{"session": 1, "ts": 2, "typed": "teh", "accepted": ["the"], "kind": "slip"}, with the first three as '
                        f"in the file of --candidates, and the kind one of {', '.join(TRUTH_KINDS)}. A word that is not in it "
                        "is judged by what stood there in the end")


class MeantWords:
    """The recorded words that can be judged, each with the line of the file for --truth that says what was meant."""

    def __init__(self, phone_db: Path, truth: Optional[Path]):
        self.truth = read_truth(truth) if truth else {}
        self.recording = typing_log.load(phone_db)
        self.boards = Boards(self.recording)
        self.typist = typing_log.rebuild(self.recording, self.boards.of_session)
        cases, self.left_out = typing_log.cases_of(self.typist.messages)
        self.lines_without_a_word = len(self.truth.keys() - set(map(id_of, cases)))
        self.cases: List[Tuple[typing_log.Case, dict]] = []
        for case in cases:
            meant = self.truth.get(id_of(case), {"accepted": [case.meant], "kind": None})
            if meant["kind"] == "unclear":
                self.left_out.append((case.word, "unclear, says the file of meant words"))
            elif case.word.board not in self.boards.width:
                self.left_out.append((case.word, "the width of its layout is not recorded"))
            else:
                self.cases.append((case, meant))


class Recorded(MeantWords):
    """These words as questions to the app."""

    def __init__(self, args: argparse.Namespace):
        super().__init__(args.phone_db, args.truth)
        self.evidence, self.saved = Evidence(args.pc_db, args.phone_db, args.private_dir), phone_words(args.phone_words)
        self.replay = Replay(self.recording, self.typist, self.boards, own_records(args.phone_db), self.saved, self.evidence.before)
        self.asked = {self.replay.ask(case, case.word, meant=meant["accepted"][0]): (case, meant) for case, meant in self.cases}

    def judged(self, answers: Answers) -> List[Judged]:
        return [Judged(case, answers.of[number], meant["accepted"], meant["kind"]) for number, (case, meant) in self.asked.items()]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    add_inputs(parser)
    parser.add_argument("--since", type=edge, action="append", default=[], metavar="[FAMILY=]DAY",
                        help="Judge the words typed from this day or minute on (local time): 2026-12-20 or '2026-12-20 14:30'. "
                        "Again for a layout family with a date of its own: 'ten keys=2026-12-21'")
    parser.add_argument("--until", type=edge, action="append", default=[], metavar="[FAMILY=]DAY", help="... and before this one")
    parser.add_argument("--against", type=Path, metavar="FILE", help="Compare with another run on the same words: the file it "
                        "wrote with --candidates. Both are judged by the meant words of this run")
    parser.add_argument("--differing", type=private_file, metavar="FILE", help="With --against: write every word that the two "
                        "runs write differently here, to be read: private text")
    parser.add_argument("--times", action="store_true", help="Also measure how long one decision takes on this computer: a few "
                        "minutes, best while it does nothing else")
    parser.add_argument("--json", type=Path, help="Write the counts here; they hold no words")
    parser.add_argument("--candidates", type=private_file,
                        help="Write every word with all the rule weighed for it here: private text")
    args = parser.parse_args()
    if args.differing and not args.against:
        parser.error("--differing needs --against")

    other = read_words(args.against) if args.against else {}
    recorded = Recorded(args)
    replay, typist = recorded.replay, recorded.typist

    since, until = dict(args.since), dict(args.until)
    period = {family: (since.get(family, since.get(None)), until.get(family, until.get(None))) for family in FAMILIES}

    def in_period(ts: int, family: str) -> bool:
        first, end = period[family]
        return (first is None or ts >= first) and (end is None or ts < end)

    words = [word for message in typist.messages for word in message.words if in_period(word.ts, word.board.family)]
    decided, not_compared = {}, collections.Counter()
    for word in words:
        session = replay.sessions[word.session]
        if recorded.boards.had_the_rule(session["git_ref"]):
            why = why_not_comparable(word, session, recorded.boards)
            if why:
                not_compared[why] += 1
            else:
                decided[replay.ask(word, word, as_then=True)] = word
    if not any(in_period(case.word.ts, case.word.board.family) for case, _ in recorded.asked.values()):
        print("No words typed in this period.", file=sys.stderr)
        return 1
    answers = replay.put(candidates=args.candidates is not None, times=args.times)
    # Also those outside the period: what a repair costs is taken from the whole recording.
    everything = recorded.judged(answers)
    judged = [word for word in everything if in_period(word.case.word.ts, word.case.word.board.family)]
    found, spellings, row_marks, screens = judge(judged), by_spelling(judged), row_and_space(judged), on_screen(judged, answers.estimates)
    prices = repair_prices(typist.messages, everything, found)
    then = [(word, answers.of[number]) for number, word in decided.items()]
    agreement, weighed_then = compare([(word, answer) for word, answer in then if word.how == "space"]), verdicts(then)
    unfinished = [attempt for attempt in typist.unfinished if in_period(attempt.ts, attempt.family)]
    covered = coverage(words, [word.case for word in judged], recorded.left_out, unfinished, recorded.recording.left_out)
    kinds = collections.Counter(word.truth for word in judged)
    by = {"by_final_text": kinds.pop(None, 0), "by_file": kinds, "lines_without_a_word": recorded.lines_without_a_word}
    times: Dict[str, List[int]] = collections.defaultdict(list)
    for word in judged:
        times[word.case.word.board.family].append(word.case.word.ts)
    typed = {family: (min(moments), max(moments)) for family, moments in times.items()}
    known = origins(recorded.evidence, recorded.saved if args.phone_words else None, [
        replay.first_of_day[day_of(replay.sessions[word.case.word.session]["started_at_ms"])] for word in judged])
    report(found, row_marks, typed, prices, agreement, not_compared, weighed_then, covered, by, known)
    report_spellings(spellings)
    report_screens(screens)
    comparison = None
    if args.against:
        here = {id_of(word.case) for word in judged}
        unclear = {word for word, row in recorded.truth.items() if row["kind"] == "unclear"}
        there = {word for word, row in other.items() if word not in unclear and in_period(row["ts"], row["family"])}
        classes, differing = against(judged, other)
        only_here, only_there = len(here - there), len(there - here)
        comparison = {"classes": classes, "only_here": only_here, "only_there": only_there,
                      "p": report_against(args.against.name, classes, only_here, only_there)}
        if args.differing:
            write_private(args.differing, differing)
    spent = time_spent(judged) if args.times else None
    for place, micros in (spent or {}).items():
        print(f"One decision for {place}: " + ", ".join(f"{part} {value / 1000:.2f} ms" for part, value in micros.items()))
    if args.candidates:
        rule = json.loads((SCRIPTS.parent / RULE).read_text(encoding="utf-8"))
        write_private(args.candidates, ({
            **line_of(word), "centers": dict(zip("abcdefghijklmnopqrstuvwxyz", word.answer["centers"])),
            "candidates": weighed(word, answers.evidence, rule)} for word in judged))
    if args.json:
        counts = {"period_ms": period, "typed_ms": typed, "classes": found, "spellings": spellings, "row_and_space": row_marks,
                  "on_screen": screens,
                  "repairs": prices, "agreement": agreement, "not_compared": not_compared, "verdicts": weighed_then,
                  "coverage": covered, "judged": by, "known": known,
                  "against": comparison, "microseconds": spent}
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(counts, indent=1) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
