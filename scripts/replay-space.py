#!/usr/bin/env python3
"""Replays every word typed on the phone through the app's Space check, with the recorded presses.

`recorded_typing.py` rebuilds what was typed and which word was meant: the one that stood there in the
end. `SpaceReplayTest.kt` then asks the check what it writes for the same presses, given only what the
keyboard knew before the session began. Three things come out: how often the replay decides as the
recorded build did, how often Space writes the word that was meant, by layout family and by what happened
to the word, and what the wrong ones cost. The typed text stays in a private temporary folder and is
removed afterwards; only `--candidates` keeps it, outside git.
"""

from __future__ import annotations

import argparse
import bisect
import collections
import datetime
import functools
import importlib.util
import json
import os
import sqlite3
import statistics
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Callable, Counter, Dict, List, NamedTuple, Optional, Tuple, Union

SCRIPTS = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("backfill_personal_dict", SCRIPTS / "backfill-personal-dict.py")
backfill = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(backfill)
import recorded_typing as typing_log  # noqa: E402  (backfill puts this folder on the path)
import word_evidence  # noqa: E402

FAMILIES = ("QWERTY", "ten keys", "other merged")
# The first commit with a file of the painted layouts; the builds before it painted the same keys.
OLDEST_GEOMETRY = "b3ceb2b"
# The first commit that also has the reach of the Space key below them.
OLDEST_SPACE_REACH = "801c292"
CAPITALIZING_FIELD = 0x3000  # InputType.TYPE_TEXT_FLAG_CAP_WORDS and TYPE_TEXT_FLAG_CAP_CHARACTERS
REFRESH_MS = 60_000  # KeyboardService.TOUCH_CALIBRATION_REFRESH_MS
MAX_DX, MAX_DY = 0.85, 0.95  # TouchCalibration.MAX_CLEAN_ABS_DX, MAX_CLEAN_ABS_DY
COMPARE_FROM = 112  # the first build whose Space check is close to today's


# --- layouts --------------------------------------------------------------------------------------------


class Boards:
    """The layout each session was typed on, as its own build painted it."""

    def __init__(self, recording: typing_log.Recording):
        self.all: List[typing_log.Board] = []
        self._by_keys: Dict[str, typing_log.Board] = {}
        self.of = functools.lru_cache(None)(self._of)
        self.tapped: Dict[Tuple[typing_log.Board, str], Counter[str]] = collections.defaultdict(collections.Counter)
        for s in recording.sessions:
            for _, what, r in recording.events[s["id"]]:
                if what == "key" and r["event_type"] == "tap" and r["merged_chars"]:
                    group = "".join(sorted(r["merged_chars"].lower()))
                    self.tapped[self.of_session(s), group][r["key_label"].lower()] += 1

    @staticmethod
    @functools.lru_cache(None)
    def _designs(commit: str) -> dict:
        git = ["git", "-C", str(SCRIPTS.parent)]
        if subprocess.run([*git, "merge-base", "--is-ancestor", commit, OLDEST_GEOMETRY]).returncode == 0:
            commit = OLDEST_GEOMETRY
        return json.loads(subprocess.check_output([*git, "show", f"{commit}:eval/layout-geometry.json"]))["designs"]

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
            self.all.append(self._by_keys[keys])
        return self._by_keys[keys]

    def of_session(self, session: sqlite3.Row) -> typing_log.Board:
        return self.of(session["git_ref"], session["qwerty_design"])

    def to_kotlin(self, board: typing_log.Board) -> dict:
        groups = {ch: group for ch, group in board.design["mergedGroups"].items() if len(group) > 1}
        # A key that was never tapped types its first letter, as every merged key's label does.
        types = {ch: max(group, key=self.tapped[board, "".join(sorted(group))].__getitem__)
                 for ch, group in groups.items()}
        return {
            "keys": {ch: list(at) for ch, at in board.center.items()},
            "mergedGroups": groups,
            "spaceBelowX": board.design["spaceBelowX"],
            "maxLetterRowY": board.design["maxLetterRowY"],
            "tapLetters": "".join(types.get(ch, ch) for ch in sorted(board.center)),
        }


# --- what the keyboard knew -----------------------------------------------------------------------------


class Sums:
    """Presses in the order they became known, summed up to any moment."""

    def __init__(self):
        self.times: List[int] = []
        self.sums: List[Tuple[float, ...]] = [(0, 0.0, 0.0, 0.0, 0.0)]

    def add(self, ts: int, dx: float, dy: float = 0.0) -> None:
        n, x, y, xx, yy = self.sums[-1]
        self.times.append(ts)
        self.sums.append((n + 1, x + dx, y + dy, xx + dx * dx, yy + dy * dy))

    def until(self, ts: int) -> Tuple[float, ...]:
        return self.sums[bisect.bisect_right(self.times, ts)]


class Presses:
    """Where the keys of each layout and keyboard height were pressed: TelemetryStore.computeTouchCalibration."""

    def __init__(self):
        self.letters: Dict[tuple, Dict[str, Sums]] = collections.defaultdict(lambda: collections.defaultdict(Sums))
        self.spaces: Dict[tuple, Sums] = collections.defaultdict(Sums)

    def add_letter(self, painted: tuple, board: typing_log.Board, ts: int, ch: str, x: float, y: float) -> None:
        (cx, cy), low = board.center[ch], board.design["spacebarOutlierY"]
        if y <= low and abs(x - cx) <= MAX_DX and abs(y - cy) <= MAX_DY:
            self.letters[painted][ch].add(ts, x - cx, y - cy)

    def until(self, painted: tuple, ts: int) -> dict:
        found = {ch: sums.until(ts) for ch, sums in sorted(self.letters[painted].items())}
        n, x, _, xx, _ = self.spaces[painted].until(ts)
        return {
            "letterPresses": [{"ch": ch, "count": n, "sumDx": x, "sumDy": y, "sumDxSq": xx, "sumDySq": yy}
                              for ch, (n, x, y, xx, yy) in found.items() if n],
            "spacePresses": {"count": n, "sumX": x, "sumXSq": xx},
        }


def went_down_on_its_key(r: sqlite3.Row, board: typing_log.Board) -> bool:
    """TouchCalibration.wentDownOnItsKey. Before build 57 the finger's place was only recorded in units of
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


def survived(word: typing_log.Word) -> bool:
    """TapSurvivalTracker: whether the letters of a finished word count as pressed on the right keys. A
    correction or suggestion keeps them only when it writes a letter of each pressed key."""
    if word.written == word.typed:
        return True
    typed, written = word.typed.lower(), word.written.lower()
    if len(written) < len(typed) or (word.changed_to and len(written) != len(typed)):
        return False
    key = word.board.key
    return all(a == b or (a in key and b in key and key[a] == key[b]) for a, b in zip(typed, written))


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
        writes = [(c["ts_ms"], {"session": c["session_id"], "word": c["after_word"]})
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
            "rank": c["chosen_rank"], "ts": c["ts_ms"],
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
    """The words and names saved on the phone, with when they were saved: its mcphee_personal_knowledge.db."""
    if path is None:
        return {"custom_words": [], "contact_names": []}
    con = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    try:
        return {table: con.execute(f"SELECT created_at_ms, display FROM {table} ORDER BY 1").fetchall()
                for table in ("custom_words", "contact_names")}
    finally:
        con.close()


class Evidence:
    """The accepted words, names and counts an import from the computer would have sent on a given day,
    as `score-typed-words.py` works them out, from what was typed before the day's first session.

    Mail counts from when it was sent. overrides.json records no dates, only when it was last changed:
    from then on it is known as it stands, and before then not at all."""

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


def day_of(ts: int) -> datetime.date:
    return datetime.datetime.fromtimestamp(ts / 1000).date()


# --- the replay -----------------------------------------------------------------------------------------


class Replay:
    """Collects questions to the Space check, grouped by what the keyboard knew at the time."""

    def __init__(self, recording: typing_log.Recording, typist: typing_log.Typist, boards: Boards, records: Records,
                 saved: Dict[str, List[Tuple[int, str]]], evidence: Callable[[int], dict]):
        self.sessions, self.events = {s["id"]: s for s in recording.sessions}, recording.events
        self.typist, self.boards, self.records, self.saved = typist, boards, records, saved
        self.evidence = functools.lru_cache(None)(evidence)
        self.words: Dict[tuple, dict] = {}
        self.groups: Dict[tuple, dict] = {}
        self.count = 0
        self.first_of_day: Dict[datetime.date, int] = {}
        # When the keyboard last read its own records: at the start of a session, at most once a minute.
        self.read_at: Dict[int, int] = {}
        last, layout = 0, None
        for s in recording.sessions:
            start = s["started_at_ms"]
            self.first_of_day.setdefault(day_of(start), start)
            if start - last >= REFRESH_MS or (s["qwerty_design"], s["height_preset"]) != layout:
                last, layout = start, (s["qwerty_design"], s["height_preset"])
            self.read_at[s["id"]] = last
        self.presses, self.presses_then = self._presses(recording)
        # By field and analysed text, the words the field had not shown before.
        self.new_words: List[List[List[str]]] = []
        for texts in typist.texts:
            seen: set = set()
            self.new_words.append([])
            for text in texts:
                words = [w for w in dict.fromkeys(typing_log.WORDS.findall(text)) if w not in seen]
                seen.update(words)
                self.new_words[-1].append(words)

    def _presses(self, recording: typing_log.Recording) -> Tuple[Presses, Presses]:
        """By today's rules, from the presses of every build on the same painted keys; and as the recorded
        builds counted them, by the marks they left on the letters that turned out right."""
        today, then = Presses(), Presses()
        right = {p.key_id for m in self.typist.messages for w in m.words if survived(w) for p in w.presses if p}
        for s in recording.sessions:
            board = self.boards.of_session(s)
            for ts, what, r in recording.events[s["id"]]:
                if what != "key" or r["canonical_x"] is None:
                    continue
                painted, named = (board, s["height_preset"]), (layout_then(r), s["height_preset"])
                if r["event_type"] == "boundary" and r["key_label"] == " ":
                    if went_down_on_its_key(r, board):
                        today.spaces[painted].add(ts, r["canonical_x"])
                    then.spaces[named].add(ts, r["canonical_x"])
                elif r["event_type"] == "tap" and r["key_label"].lower() in board.center:
                    press = board, ts, r["key_label"].lower(), r["canonical_x"], r["canonical_y"]
                    if r["id"] in right and went_down_on_its_key(r, board):
                        today.add_letter(painted, *press)
                    if r["survived"] == 1 or (r["survived"] is None and r["tap_token"] is None):
                        then.add_letter(named, *press)
        return today, then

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
                               "contacts": on_phone["contact_names"] + known["contacts"]}
        return list(self.words).index(key)

    def _group(self, session: sqlite3.Row, as_then: bool) -> dict:
        board, height, at = self.boards.of_session(session), session["height_preset"], self.read_at[session["id"]]
        words = self._words(session, as_then)
        key = (as_then, board, height, at, words)
        if key not in self.groups:
            if as_then:
                layout = next(layout_then(r) for _, what, r in self.events[session["id"]] if what == "key")
                presses = self.presses_then.until((layout, height), at)
            else:
                presses = self.presses.until((board, height), at)
            tapped: Dict[str, Tuple[set, set]] = collections.defaultdict(lambda: (set(), set()))
            for ts, design, letter, merged in self.records.tapped:
                if ts <= at:
                    tapped[design][0].add(letter)
                    if merged:
                        tapped[design][1].add(letter)
            self.groups[key] = {
                "board": self.boards.all.index(board), "words": words,
                **{part: bisect.bisect_right(getattr(self.records, part), at, key=lambda row: row[0])
                   for part in LEARNED_FROM},
                "tapped": {design: {"letters": "".join(sorted(a)), "onMergedKeys": "".join(sorted(b))}
                           for design, (a, b) in tapped.items()},
                **presses, "typed": [],
            }
        return self.groups[key]

    def ask(self, asked: Union[typing_log.Case, typing_log.Word], word: typing_log.Word, as_then: bool = False) -> int:
        """Adds the question what Space writes for `asked`, and returns its number. With `as_then` the
        keyboard knows what the build of that day did: only the phone's own records, and also where a
        finger lifted that had slid over from another key."""
        session = self.sessions[word.session]

        def point(press: Optional[typing_log.Press]) -> Optional[List[float]]:
            return None if press is None or press.x is None or (press.slid and not as_then) else [press.x, press.y]

        field, seen = word.texts_seen
        number, self.count = self.count, self.count + 1
        self._group(session, as_then)["typed"].append({
            "id": number, "word": asked.typed, "before": asked.before, "boundary": word.boundary,
            "previous": asked.previous, "previousFromText": asked.previous_from_text,
            "trace": None if asked.trace is None else [point(p) for p in asked.trace],
            "held": [dict(zip("xy", point(p) or (None, None)), chosen=p.chosen, whole=p.whole and not as_then)
                     for p in asked.held],
            "context": " ".join(w for words in self.new_words[field][:seen] for w in words),
            "takenBack": sorted(word.taken_back),
            "automaticCapitals": session["auto_cap_enabled"] != 0
            and bool((session["input_type"] or 0) & CAPITALIZING_FIELD),
            "profile": session["profile"] or "standard",
        })
        return number

    def write(self, path: Path, candidates: bool) -> None:
        """What SpaceReplayTest reads."""
        first = {"boards": [self.boards.to_kotlin(b) for b in self.boards.all], "words": list(self.words.values()),
                 **{part: [row for _, row in getattr(self.records, part)] for part in LEARNED_FROM},
                 "candidates": candidates}
        with path.open("w", encoding="utf-8") as out:
            for line in (first, *sorted(self.groups.values(), key=lambda g: -len(g["typed"]))):
                out.write(json.dumps(line) + "\n")


def run_kotlin(path: Path) -> Dict[int, dict]:
    """Puts the questions in `path` to the app's code: its answers, by number."""
    proc = subprocess.run(
        ["bash", "-c", 'source "$0"; init_android_toolchain; exec ./gradlew :app:testDebugUnitTest '
         '--tests com.fuseki.mcpheekeyboard.SpaceReplayTest', str(SCRIPTS / "toolchain-env.sh")],
        cwd=SCRIPTS.parent, env={**os.environ, "MCPHEE_SPACE_REPLAY": str(path)}, capture_output=True, text=True)
    if proc.returncode != 0:
        raise SystemExit(proc.stdout[-3000:] + proc.stderr[-3000:])
    with Path(f"{path}.answers").open(encoding="utf-8") as lines:
        return {answer["id"]: answer for answer in map(json.loads, lines)}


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

# What a repair costs: the seconds a word takes longer than one typed right, as medians (some of these
# times hold a pause to think), for each layout family and always over the whole recording, so that two
# periods are weighed alike.
#   tap     a suggestion was tapped instead of pressing Space: the waits before and after the tap, less the
#           waits before and after Space at words typed right.
#   again   the word was fixed after Space, whether Space had changed it or not: from that Space to the
#           Space or tap behind the last new attempt, where the attempts were the next words typed.
#   inside  letters were deleted and typed again before Space: from the first letter to Space, less the
#           median for words of as many letters typed right.
# Now each word Space gets wrong is weighed. Letters that were right and that Space changes cost "again",
# and so does a word whose meant form is not offered. Where it is offered, it was not always tapped: that
# costs the average of "tap" and "again" by how often each was done with such words in the recording.
# "inside" is only reported: Space cannot know that a word will be fixed before it.
REPAIRS = ("tap", "again", "inside")


def repair_prices(messages: List[typing_log.Message], cases: List[typing_log.Case]) -> Dict[str, Dict[str, dict]]:
    """By family: the median seconds of each repair and how many were measured, and what a wrong word costs
    whose meant form is offered."""
    case_of = {id(case.word): case for case in cases}
    waits: Dict[tuple, List[int]] = collections.defaultdict(list)
    lengths: Dict[tuple, List[int]] = collections.defaultdict(list)
    took: Dict[tuple, List[int]] = collections.defaultdict(list)
    inside = []
    done_when_offered: Counter[tuple] = collections.Counter()
    for message in messages:
        words = sorted(message.words, key=lambda w: w.ts)
        for i, word in enumerate(words):
            case, family = case_of.get(id(word)), word.board.family
            if case is None:
                continue
            following = words[i + 1] if i + 1 < len(words) else None
            fixed_later = case.kind in ("fixed_after", "auto_undone")
            if case.kind == "picked":
                done_when_offered[family, "tap"] += 1
            elif fixed_later and any(typing_log.same_word(case.meant, w) for w in word.offered):
                done_when_offered[family, "again"] += 1
            if fixed_later and following and following.earlier is word:
                last = i + 1
                while last + 1 < len(words) and words[last + 1].earlier is word:
                    last += 1
                took[family, "again"].append(words[last].ts - word.ts)
            if not word.whole:
                continue
            count = len(typing_log.letters(case.meant))
            if case.kind == "fixed_inside":
                inside.append((family, count, word.ts - word.first_ts))
            elif case.kind == "picked" or case.kind in ("kept", "auto_kept") and all(op == "+" for op, _ in word.steps):
                key = "tap" if case.kind == "picked" else "Space"
                waits[family, key, "before"].append(word.ts - max(c.press.ts for op, c in word.steps if op == "+"))
                if following and following.earlier is None and following.first_ts >= word.ts:
                    waits[family, key, "after"].append(following.first_ts - word.ts)
                if key == "Space":
                    lengths[family, count].append(word.ts - word.first_ts)
    for family, count, ms in inside:
        if lengths[family, count]:
            took[family, "inside"].append(ms - statistics.median(lengths[family, count]))
    prices: Dict[str, Dict[str, dict]] = {family: {} for family in FAMILIES}
    for family, found in prices.items():
        parts = [waits[family, key, part] for key in ("tap", "Space") for part in ("before", "after")]
        if all(parts):
            tap_before, tap_after, before, after = map(statistics.median, parts)
            found["tap"] = {"seconds": (tap_before + tap_after - before - after) / 1000, "count": len(parts[0])}
        for kind in ("again", "inside"):
            if took[family, kind]:
                found[kind] = {"seconds": statistics.median(took[family, kind]) / 1000, "count": len(took[family, kind])}
        if "tap" in found and "again" in found:
            tapped, again = (done_when_offered[family, kind] for kind in ("tap", "again"))
            seconds = (tapped * found["tap"]["seconds"] + again * found["again"]["seconds"]) / (tapped + again)
            found["offered"] = {"seconds": seconds, "tap": tapped, "again": again}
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


def compare(words: List[Tuple[typing_log.Word, dict]]) -> Dict[int, Counter[str]]:
    """By build: how often the replayed Space writes what the build wrote then, in all and for the words
    the build changed."""
    found: Dict[int, Counter[str]] = collections.defaultdict(collections.Counter)
    for word, answer in words:
        did, now = word.changed_to or word.typed, answer["written"]
        cell = found[word.build]
        cell["words"] += 1
        cell["same"] += now == did
        cell["changed_then"] += did != word.typed
        cell["changed_alike"] += now == did != word.typed
        cell["changed_only_now"] += now != did == word.typed
    return found


def coverage(words: List[typing_log.Word], judged: List[typing_log.Case], left_out: List[Tuple[typing_log.Word, str]],
             unfinished: List[Tuple[int, str, int]]) -> dict:
    """What became of every letter typed in the period, and why words were left out."""
    reasons = {id(word): why for word, why in left_out}
    counts = {part: collections.Counter() for part in ("words", "letters", "words_left_out", "attempts_left_out")}
    of_judged = {id(case.word) for case in judged}
    for word in words:
        part = "judged" if id(word) in of_judged else "left out" if id(word) in reasons else "new attempts"
        counts["words"][part] += 1
        counts["letters"][part] += sum(op == "+" for op, _ in word.steps)
        if part == "left out":
            counts["words_left_out"][reasons[id(word)]] += 1
    for _, why, typed in unfinished:
        counts["letters"]["never ended as a word"] += typed
        counts["attempts_left_out"][why] += 1
    return counts


def share(count: int, of: int) -> str:
    return f"{count / of:6.1%}" if of else "     -"


def report(found, prices, agreement, covered, truth) -> dict:
    """Prints the tables; returns the seconds of repair for 100 words by family, None where unknown."""
    if agreement:
        print("Today's code, knowing what the recorded build knew, against what that build did at Space:")
    for build, n in sorted(agreement.items()):
        print(f"  build {build}: the same for {n['same']} of {n['words']} words ({n['same'] / n['words']:.1%}). "
              f"Of the {n['changed_then']} the build changed, {n['changed_alike']} are changed to the same word; "
              f"{n['changed_only_now']} others are changed only now")
    row = "{:14} {:>7} {:>16} {:>17} {:>16} {:>12}".format
    seconds = {}
    for family in FAMILIES:
        total, price = sum(found[family].values(), collections.Counter()), prices[family]
        if not total["words"]:
            continue
        print("\n" + row(family, "words", "Space writes it", "or it is offered", "wrongly changed", "known words"))
        for kind, n in (*found[family].items(), ("all", total)):
            if n["words"]:
                print(row("  " + kind, n["words"], share(n["written"], n["words"]), share(n["offered"], n["words"]),
                          share(n["wrongly_changed"], n["typed_right"]), share(n["known_and_changed"], n["known_and_right"])))
        print("  a repair takes: " + ", ".join(f"{kind} {price[kind]['seconds']:.2f} s ({price[kind]['count']})"
                                               for kind in REPAIRS if kind in price))
        seconds[family] = None
        if "offered" in price:
            offered, again = price["offered"], price["again"]["seconds"]
            spent = total["to_fix_offered"] * offered["seconds"] + total["to_fix"] * again
            seconds[family] = round(100 * spent / total["words"], 1)
            print(f"  repairs for 100 words: {seconds[family]} s. {total['to_fix_offered']} words to fix with the meant one "
                  f"offered, {offered['seconds']:.2f} s each (tapped {offered['tap']} times, fixed after Space "
                  f"{offered['again']} times), and {total['to_fix']} others, {again:.2f} s each")
    words, letters = covered["words"], covered["letters"]
    print(f"\n{sum(letters.values())} letters typed: "
          + ", ".join(f"{share(n, sum(letters.values())).strip()} {what}" for what, n in letters.most_common()) + ".")
    print(f"{words['judged']} words judged, {words['new attempts']} new attempts at them, {words['left out']} left out:")
    print(*(f"  {n:6} {why}" for why, n in covered["words_left_out"].most_common()), sep="\n")
    print(f"{sum(covered['attempts_left_out'].values())} attempts never ended as a word:")
    print(*(f"  {n:6} {why}" for why, n in covered["attempts_left_out"].most_common()), sep="\n")
    if truth["by_file"] or truth["lines_without_a_word"]:
        kinds = ", ".join(f"{n} {kind}" for kind, n in truth["by_file"].most_common())
        print(f"{sum(truth['by_file'].values())} words are judged by the file of meant words ({kinds or 'none'}). "
              f"{truth['lines_without_a_word']} of its lines are about no word that can be judged.")
    print(f"{truth['by_final_text']} words are judged by what stood there in the end: a wrong one nobody noticed counts as meant.")
    return seconds


def moment(text: str) -> int:
    return int(datetime.datetime.fromisoformat(text).timestamp() * 1000)


def private_file(text: str) -> Path:
    """A path for a file with typed words: never inside a git working copy."""
    path = Path(text).resolve()
    existing = next(folder for folder in path.parents if folder.is_dir())
    if subprocess.run(["git", "-C", str(existing), "rev-parse"], capture_output=True).returncode == 0:
        raise argparse.ArgumentTypeError(f"{path} is inside a git repository, and this file holds typed words")
    return path


def dump(path: Path, judged: List[Judged]) -> None:
    """One line for each word: what was pressed, what was meant and everything the Space check weighed."""
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as out:
        for case, answer, accepted, truth in judged:
            word = case.word
            out.write(json.dumps({
                "class": case.kind, "family": word.board.family, "layout": word.board.name, "build": word.build,
                "session": word.session, "ts": word.ts, "typed": case.typed, "meant": case.meant, "accepted": accepted,
                "truth": truth, "boundary": word.boundary,
                "previous": answer["previous"], "before": case.before, "taken_back": sorted(word.taken_back),
                "presses": [{"x": p.x, "y": p.y, "ts": p.ts, "slid": p.slid, "chosen": p.chosen} for p in case.presses],
                "centers": dict(zip("abcdefghijklmnopqrstuvwxyz", answer["centers"])),
                "written": answer["written"], "checked": answer["weighed"] is not None, "row": answer["row"],
                "candidates": answer["candidates"]}) + "\n")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--phone-db", type=Path, default=backfill.DEFAULT_PHONE_DB)
    parser.add_argument("--pc-db", type=Path, default=backfill.DEFAULT_PC_DB)
    parser.add_argument("--private-dir", type=Path, default=backfill.DEFAULT_OUT_DIR,
                        help="Folder with the sent-mail cache and overrides.json")
    parser.add_argument("--phone-words", type=Path, help="A copy of the phone's mcphee_personal_knowledge.db: the words and "
                        "names saved on it. Without it they are unknown and some recorded decisions cannot be repeated")
    parser.add_argument("--since", type=moment, help="Judge the words typed from this day or minute on (local time): "
                        "2026-12-20 or '2026-12-20 14:30'")
    parser.add_argument("--until", type=moment, help="... and before this one")
    parser.add_argument("--compare-from", type=int, default=COMPARE_FROM, metavar="BUILD",
                        help="Compare the replay with what the builds from this one on wrote")
    parser.add_argument("--truth", type=Path, metavar="FILE", help="The words that were really meant, as JSON lines: "
                        '{"session": 1, "ts": 2, "typed": "teh", "accepted": ["the"], "kind": "slip"}, with the first three as '
                        f"in the file of --candidates, and the kind one of {', '.join(TRUTH_KINDS)}. A word that is not in it "
                        "is judged by what stood there in the end")
    parser.add_argument("--json", type=Path, help="Write the counts here; they hold no words")
    parser.add_argument("--candidates", type=private_file,
                        help="Write every word with all the check weighed for it here: private text")
    args = parser.parse_args()

    truth = read_truth(args.truth) if args.truth else {}
    recording = typing_log.load(args.phone_db)
    boards = Boards(recording)
    typist = typing_log.rebuild(recording, boards.of_session)
    cases, left_out = typing_log.cases_of(typist.messages)
    lines_without_a_word = len(truth.keys() - set(map(id_of, cases)))
    meant = {id(case): truth.get(id_of(case), {"accepted": [case.meant], "kind": None}) for case in cases}
    left_out += [(case.word, "unclear, says the file of meant words") for case in cases if meant[id(case)]["kind"] == "unclear"]
    cases = [case for case in cases if meant[id(case)]["kind"] != "unclear"]

    def in_period(ts: int) -> bool:
        return (args.since is None or ts >= args.since) and (args.until is None or ts < args.until)

    replay = Replay(recording, typist, boards, own_records(args.phone_db), phone_words(args.phone_words),
                    Evidence(args.pc_db, args.phone_db, args.private_dir).before)
    words = [word for message in typist.messages for word in message.words if in_period(word.ts)]
    asked = {replay.ask(case, case.word): case for case in cases if in_period(case.word.ts)}
    spaces = {replay.ask(word, word, as_then=True): word for word in words
              if word.how == "space" and word.build >= args.compare_from}
    if not asked:
        print("No words typed in this period.", file=sys.stderr)
        return 1
    with tempfile.TemporaryDirectory(prefix="space-replay-") as temp:  # mode 0700
        path = Path(temp) / "input.jsonl"
        replay.write(path, candidates=args.candidates is not None)
        answers = run_kotlin(path)
    judged = [Judged(case, answers[number], meant[id(case)]["accepted"], meant[id(case)]["kind"])
              for number, case in asked.items()]
    found, prices = judge(judged), repair_prices(typist.messages, cases)
    agreement = compare([(word, answers[number]) for number, word in spaces.items()])
    unfinished = [attempt for attempt in typist.unfinished if in_period(attempt[0])]
    covered = coverage(words, list(asked.values()), left_out, unfinished)
    kinds = collections.Counter(word.truth for word in judged)
    by = {"by_final_text": kinds.pop(None, 0), "by_file": kinds, "lines_without_a_word": lines_without_a_word}
    seconds = report(found, prices, agreement, covered, by)
    if args.candidates:
        dump(args.candidates, judged)
    if args.json:
        counts = {"since_ms": args.since, "until_ms": args.until, "classes": found, "repairs": prices,
                  "repair_seconds_for_100_words": seconds, "agreement": agreement, "coverage": covered, "judged": by,
                  "sessions_left_out": recording.left_out}
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(counts, indent=1) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
