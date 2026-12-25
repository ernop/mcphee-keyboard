#!/usr/bin/env python3
"""Tests for scripts/replay-space.py and scripts/recorded_typing.py on a made-up recording."""

import array
import contextlib
import datetime
import importlib.util
import io
import json
import math
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_DIR = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("replay_space", SCRIPT_DIR / "replay-space.py")
replay = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(replay)
recorded, free_boards = replay.typing_log, replay.free_boards

DESIGNS = json.loads((SCRIPT_DIR.parent / "eval/layout-geometry.json").read_text(encoding="utf-8"))["designs"]
DESIGNS["classic"] = DESIGNS["qwerty_classic"]
DICTIONARIES = replay.backfill.load_bundled_dictionaries(replay.backfill.ASSETS_DIR)
START = int(datetime.datetime(2026, 12, 20, 9).timestamp() * 1000)
MINUTE = 60_000
HOUR = 60 * MINUTE
SPACE_KEY = (5.0, 3.75)
BOARDS = SCRIPT_DIR.parent / "app/src/test/resources/boards"
WIDTH_PX = 1000

TABLES = """
    CREATE TABLE typing_sessions(id INTEGER PRIMARY KEY, started_at_ms, ended_at_ms, app_package, session_origin,
        git_ref, version_code, qwerty_design, height_preset, profile, auto_correct_enabled, auto_cap_enabled, input_type,
        message_id, final_text, content_withheld, schema_version);
    CREATE TABLE key_events(id INTEGER PRIMARY KEY, session_id, ts_ms, event_type, key_code, key_label, canonical_x,
        canonical_y, down_x, down_y, key_center_x, key_center_y, key_width_px, key_height_px, kb_width_px, active_word_before,
        suggestions_json, word_seq, merged_chars, qwerty_design, geometry_id, survived, tap_token, key_changed, rule_json);
    CREATE TABLE correction_events(id INTEGER PRIMARY KEY, session_id, ts_ms, kind, before_word, after_word, context_after,
        outcome, operation_id, target_operation_id, offered_json, chosen_rank, rule_json);
    CREATE TABLE message_revisions(id INTEGER PRIMARY KEY, session_id, message_id, ts_ms, text, text_len, caret_end, reason,
        base_revision_id, prefix_len, suffix_len);
    CREATE TABLE ui_events(id INTEGER PRIMARY KEY, session_id, ts_ms, control_id, outcome);
    CREATE TABLE draft_commits(id INTEGER PRIMARY KEY, session_id, ts_ms, trigger, message_id, text);
    PRAGMA user_version = 10;
"""


def verdict(letters, other, margin, version="0123456789ab"):
    """How the rule decided about a word (RuleVerdict)."""
    return {"version": version, "letters": letters, "other": other, "margin": margin, "chance": 0.5}


def recorded_as(*words):
    """The column of the row that ended the word."""
    return {"rule_json": json.dumps(verdict(*words))}


class Phone:
    """A made-up phone: a text field, and the recording its keyboard makes of what is typed into it."""

    def __init__(self, path):
        self.path, self.now, self.session, self.count = Path(path), START, None, 0
        self.before, self.after = "", ""  # the text on both sides of the caret
        self.added_space = False  # by a tapped suggestion just now; punctuation takes its place
        self.stored = None, None, ""  # the text recorded last: of which message, in which row
        self.designs = dict(DESIGNS)
        self.con = sqlite3.connect(path)
        self.con.executescript(TABLES)

    @property
    def text(self):
        return self.before + self.after

    def _add(self, table, **row):
        return self.con.execute(f"INSERT INTO {table}({', '.join(row)}) VALUES ({', '.join('?' * len(row))})",
                                tuple(row.values())).lastrowid

    def has_board(self, geometry_id, file):
        """The board without rows of this file is typed on from now on, in the place of the one with the same id. The recording
        keeps the file of each geometry once."""
        self.con.execute("CREATE TABLE IF NOT EXISTS boards(geometry_id PRIMARY KEY, first_used_at_ms, file)")
        self.con.execute("INSERT OR IGNORE INTO boards VALUES (?, ?, ?)", (geometry_id, self.now, file))
        space = next(key for key in json.loads(file)["keys"] if key.get("does") == "space")
        self.designs[free_boards.id_of(file)] = {
            **free_boards.design(file), "rowWidth": free_boards.WIDTH, "recordedAs": geometry_id,
            "space": (space["x"] * free_boards.WIDTH, space["y"] * free_boards.KEY_HEIGHT)}
        return self

    def open(self, at=None, layout="qwerty_classic", build=200, **session):
        """A new empty field gets the focus."""
        if self.session:
            self.close()
        self.now = max(self.now + 1000, at or 0)
        self.count += 1
        self.message = session.pop("message_id", f"message {self.count}")
        self.build, self.layout, self.before, self.after = build, layout, "", ""
        self.session = self._add("typing_sessions", **{
            "started_at_ms": self.now, "app_package": "com.example.notes", "session_origin": "organic", "git_ref": "abc",
            "version_code": build, "qwerty_design": layout, "height_preset": "normal", "profile": "standard",
            "auto_correct_enabled": 1, "auto_cap_enabled": 1, "input_type": 0x4001, "message_id": self.message, **session})
        return self

    def switches(self, layout):
        """Another layout is chosen in the same field: a new session of the same message."""
        before, after = self.before, self.after
        self.open(layout=layout, message_id=self.message)
        self.before, self.after = before, after
        return self

    def close(self, **stored):
        """The session ends, with the text of the field unless `stored` has another."""
        self.now += 1000
        stored = {"ended_at_ms": self.now, "final_text": self.text, **stored}
        self.con.execute(f"UPDATE typing_sessions SET {', '.join(f'{name} = ?' for name in stored)} WHERE id = ?",
                         (*stored.values(), self.session))
        self.con.commit()
        self.session = None

    def _word(self):
        return self.before[len(self.before.rstrip("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ'")):]

    def type(self, keys, step=100, off=(0.0, 0.0), offered=(), **key):
        """Presses a key for each character, `<` for Backspace, `off` from the middle of the key."""
        for ch in keys:
            self.now += step
            design = self.designs[self.layout or "classic"]
            at = design.get("space", SPACE_KEY) if ch == " " else design["keys"].get(ch.lower())
            kind = "backspace" if ch == "<" else "boundary" if ch in " .,!?" else "enter" if ch == "\n" else "tap"
            if self.added_space and ch in ".,!?":
                self.before = self.before[:-1]
                key = {"active_word_before": None, **key}
            self.added_space = False
            self._add("key_events", **{
                "session_id": self.session, "ts_ms": self.now, "event_type": kind, "key_label": "" if ch == "<" else ch,
                "canonical_x": at and at[0] + off[0], "canonical_y": at and at[1] + off[1],
                "down_x": at and (at[0] + off[0]) / design["rowWidth"] * WIDTH_PX,
                "key_center_x": at and at[0] / design["rowWidth"] * WIDTH_PX, "kb_width_px": WIDTH_PX,
                "active_word_before": self._word() or None, "qwerty_design": self.layout,
                "merged_chars": design["mergedGroups"].get(ch.lower()),
                "suggestions_json": json.dumps(list(offered)) if kind == "boundary" else None,
                "key_changed": 0, "tap_token": self.now, "geometry_id": design.get("recordedAs"), **key})
            self.before = self.before[:-1] if ch == "<" else self.before + ch
        return self

    def corrects(self, before, after, outcome="applied"):
        """The key just pressed, a Space say, has changed the word before it."""
        assert self.before[:-1].endswith(before)
        self.before = self.before[:-len(before) - 1] + after + self.before[-1]
        self._add("correction_events", session_id=self.session, ts_ms=self.now, kind="auto_correct", before_word=before,
                  after_word=after, outcome=outcome)
        return self

    def undoes(self, before, after):
        """Backspace takes the correction back, and the Space with it."""
        assert self.before[:-1].endswith(before)
        self.now += 100
        self.before = self.before[:-len(before) - 1] + after
        self._add("key_events", session_id=self.session, ts_ms=self.now, event_type="backspace", key_label="")
        self.now += 5 * (self.build >= recorded.ENTER_CHECKS_FROM)
        self._add("correction_events", session_id=self.session, ts_ms=self.now, kind="auto_correct_reverted",
                  before_word=before, after_word=after, outcome="applied")
        return self

    def restores(self, before, after):
        """A tap on the typed letters puts them back in the place of the correction, and the Space stays."""
        assert self.before.endswith(before + " ")
        self.now += 100
        self.before = self.before[:-len(before) - 1] + after + " "
        self._add("correction_events", session_id=self.session, ts_ms=self.now, kind="auto_correct_reverted",
                  before_word=before, after_word=after, context_after=" ", outcome="applied")
        return self

    def fixes(self, before, after):
        """A correction offered for text further back is taken."""
        self.now += 100
        self.before = after.join(self.before.rsplit(before, 1))
        self._add("correction_events", session_id=self.session, ts_ms=self.now, kind="issue_chip_accepted", before_word=before,
                  after_word=after, outcome="applied")
        return self

    def picks(self, before, after, wait=100, **row):
        """A suggestion is tapped for the word."""
        assert self.before.endswith(before)
        self.now += wait
        self.before, self.added_space = self.before[:len(self.before) - len(before)] + after + " ", True
        self._add("correction_events", session_id=self.session, ts_ms=self.now, kind="tap_suggestion_accepted",
                  before_word=before, after_word=after, outcome="applied", **row)
        return self

    def sends(self):
        """The app sends the text and empties the field; the keyboard sees that when it next reads the text."""
        self.before = self.after = ""
        return self

    def pauses(self, text=None, caret=None):
        """The keyboard records the whole text, which the app may have changed, and the caret, which may have moved."""
        self.now += 500
        text = self.text if text is None else text
        caret = len(text) if caret is None else caret
        self.before, self.after = text[:caret], text[caret:]
        message, base, old = self.stored
        change = {"text": text}
        if message == self.message:
            start, end = recorded.common_ends(old, text)
            change = {"text": text[start:len(text) - end], "base_revision_id": base, "prefix_len": start, "suffix_len": end}
        row = self._add("message_revisions", session_id=self.session, message_id=self.message, ts_ms=self.now, text_len=len(text),
                        caret_end=caret, reason="analyze", **change)
        self.stored = self.message, row, text
        return self


def board_file(board, **changed):
    """The file of a board that the app's tests have, with other values for these of its fields."""
    return json.dumps({**json.loads((BOARDS / f"{board}.json").read_text(encoding="utf-8")), **changed})


class RecordingTest(unittest.TestCase):
    script = replay  # as the test loaded it

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.phone = Phone(self.folder / "phone.db")
        self.addCleanup(self.phone.con.close)
        for patch in (mock.patch.object(self.script.Boards, "_designs", staticmethod(lambda commit: DESIGNS)),
                      mock.patch.object(self.script.Boards, "had_the_rule", staticmethod(lambda git_ref: git_ref == "abc")),
                      mock.patch.object(self.script.backfill, "load_bundled_dictionaries", lambda assets: DICTIONARIES)):
            patch.start()
            self.addCleanup(patch.stop)
        # What an import from the computer reads besides the phone's recording.
        self.private, self.pc = self.folder / "import", self.folder / "pc.db"
        self.private.mkdir()
        with contextlib.closing(sqlite3.connect(self.pc)) as con:
            con.execute("CREATE TABLE edit_episodes(ts_us, word_before_erase, retyped_word)")

    def rebuild(self):
        if self.phone.session:
            self.phone.close()
        self.recording = recorded.load(self.phone.path)
        self.boards = replay.Boards(self.recording)
        self.typist = recorded.rebuild(self.recording, self.boards.of_session)
        self.cases, self.left_out = recorded.cases_of(self.typist.messages)
        return self.cases

    def has_sent(self, *mails):
        """The sent mails fetched for the import: the time of each, `None` when it is unknown, and the text."""
        self.private.joinpath("gmail-sent-cache.json").write_text(json.dumps({
            "query": "in:sent", "fetched_at_ms": START + 90 * 24 * HOUR, "messages": [
                {"id": str(i), "body": text, **({} if ts is None else {"internalDate": str(ts)})}
                for i, (ts, text) in enumerate(mails)]}), encoding="utf-8")

    def decides_at(self, ts, word):
        """The word is put into the list of the user's own decisions."""
        overrides = self.private / "overrides.json"
        overrides.write_text(json.dumps({"custom_words": [word]}), encoding="utf-8")
        os.utime(overrides, (ts / 1000, ts / 1000))

    def evidence(self):
        return replay.Evidence(self.pc, self.phone.path, self.private)

    def replayed(self, saved=None, evidence=None):
        self.rebuild()
        return replay.Replay(self.recording, self.typist, self.boards, replay.own_records(self.phone.path),
                             saved or replay.phone_words(None),
                             evidence or (lambda ts: {"typedLanguage": None, "words": [], "contacts": []}))


class WhatBecameOfAWordTest(RecordingTest):
    def judged(self):
        """(class, typed letters, word meant) of each judged word, then the others with their reasons."""
        cases = self.rebuild()
        return [(c.kind, c.typed, c.meant) for c in cases], [(w.typed, why) for w, why in self.left_out]

    def test_what_space_left_and_what_it_changed(self):
        self.phone.open().type("the cta ").corrects("cta", "cat").type("sat ").type("kno ").corrects("kno", "know")
        self.phone.undoes("know", "kno").type(" wins ")
        self.assertEqual(([("kept", "the", "the"), ("auto_kept", "cta", "cat"), ("kept", "sat", "sat"),
                           ("auto_undone", "kno", "kno"), ("kept", "wins", "wins")], []), self.judged())
        self.assertEqual({"kno"}, set(self.cases[-1].word.taken_back))

    def test_the_typed_letters_put_back_with_a_tap(self):
        # The next key follows at once: a Backspace of its own.
        self.phone.open().type("the kno ").corrects("kno", "know").restores("know", "kno").type("<", step=30).type(" wins ")
        self.assertEqual(([("kept", "the", "the"), ("auto_undone", "kno", "kno"), ("kept", "wins", "wins")], []), self.judged())
        self.assertEqual({"kno"}, set(self.cases[-1].word.taken_back))
        self.assertEqual("the kno wins ", self.typist.messages[0].field.text())
        # Its letters are still the ones that were pressed.
        self.phone.open().type("kno ").corrects("kno", "know").restores("know", "kno").type("<").type("b ")
        self.rebuild()
        word = self.typist.messages[-1].words[-1]
        self.assertEqual(("knob", True), (word.typed, all(press and press.known for press in word.presses + word.held)))

    def test_a_word_fixed_after_space_is_one_word(self):
        # Typed again at once, and again later, after two more words.
        self.phone.open().type("the car <<<<cat ").type("sta in <<<<<<<sat in ")
        found, left_out = self.judged()
        self.assertEqual([("kept", "the", "the"), ("fixed_after", "car", "cat"), ("fixed_after", "sta", "sat"),
                          ("kept", "in", "in")], found)
        self.assertEqual([], left_out)

    def test_deleted_words_come_again_from_the_first_one_on(self):
        for typed, meant, others in (
            ("sta <<<<we sat ", {"sta": "sat"}, []),  # one other word may slip in before it
            ("sta <<<<we both sat ", {}, ["sta"]),  # but not two
            ("we sta <<<<<<<we sat ", {"we": "we", "sta": "sat"}, []),
            ("we sta <<<<<<<you sat ", {}, ["we", "sta"]),  # the first word did not come back: another text
        ):
            with self.subTest(typed):
                self.phone.open().type(typed)
                self.rebuild()
                message = {id(word) for word in self.typist.messages[-1].words}
                again = {c.typed: c.meant for c in self.cases if id(c.word) in message and c.word.fate == "retyped"}
                self.assertEqual(meant, again)
                self.assertEqual([(word, "deleted and not typed again") for word in others],
                                 [(w.typed, why) for w, why in self.left_out if id(w) in message])
        # Of two that fit, the nearer one is the new attempt.
        self.phone.open().type("sta <<<<sat sat ")
        self.rebuild()
        first, second, third = self.typist.messages[-1].words
        self.assertEqual((first, None), (second.earlier, third.earlier))

    def test_a_tapped_suggestion_counts_only_for_a_finished_word(self):
        self.phone.open().type("a keybord").picks("keybord", "keyboard").type("and pic").picks("pic", "picture")
        found, left_out = self.judged()
        self.assertIn(("picked", "keybord", "keyboard"), found)
        self.assertEqual([("pic", "a suggestion completed an unfinished word")], left_out)

    def test_a_missing_space_is_a_class_of_its_own(self):
        self.phone.open().type("inthe <<<<<<in the ")
        self.assertEqual(([("joined", "inthe", "in the")], []), self.judged())

    def test_words_that_were_run_together_afterwards_are_left_out(self):
        self.phone.open().type("we met them ").pauses(caret=3).type("<").pauses()
        reason = "run together with another word in the end"
        self.assertEqual(([("kept", "them", "them")], [("we", reason), ("met", reason)]), self.judged())

    def test_a_word_fixed_before_space_is_replayed_as_if_typed_on(self):
        self.phone.open().type("the wprd<<<ord is fibe<<ne ")
        found, left_out = self.judged()
        self.assertEqual([("kept", "the", "the"), ("fixed_inside", "wprd", "word"), ("kept", "is", "is"),
                          ("fixed_inside", "fibe", "fine")], found)
        # The presses are those before the first deletion, then the ones that were typed for the rest.
        case = found and self.cases[1]
        self.assertEqual("wprd", "".join(p.ch for p in case.presses))
        self.assertEqual("the wprd", case.before)
        self.assertEqual([], left_out)

    def test_a_slip_is_only_replayed_when_the_rest_of_the_word_is_clear(self):
        for typed, asked in {
            "wp<ord ": "wprd",  # one wrong letter, then the letters not reached yet
            "quuck<<<ick ": "quuck",  # noticed after the whole word
            "wrod<<<ord ": "wrod",  # two letters in the wrong order
            "hous<<use ": "house",  # deleted too far: nothing was wrong
            "tl<ell ": None,  # `l` for `e`, or `e` left out?
            "thrt<ee ": None,  # `t` for `e`, or a letter too many?
            "zzz<<<word ": None,  # no attempt at this word
        }.items():
            with self.subTest(typed):
                self.phone.open().type(typed)
                self.rebuild()
                last = max([*((c.word.ts, c.typed) for c in self.cases), *((w.ts, None) for w, _ in self.left_out)])
                self.assertEqual(asked, last[1])
        self.assertEqual({"fixed before Space, the slip is not clear"}, {why for _, why in self.left_out})

    def test_words_that_cannot_be_judged_are_left_out_with_the_reason(self):
        self.phone.open().type("one two <<<<").pauses().type("cat <<<<window ").type("some").type("thing ", canonical_x=None)
        found, left_out = self.judged()
        self.assertEqual([("kept", "one", "one"), ("kept", "window", "window")], found)
        self.assertEqual([("two", "deleted and not typed again"), ("cat", "deleted and not typed again"),
                          ("something", "some of its letters have no recorded press")], left_out)

    def test_letters_too_many_for_a_word_are_not_asked_about(self):
        # 24 letters, the most the app looks at, with one too many before the word was fixed.
        self.phone.open().type("wobbleglimmmerzorblatfish" + "<" * 14 + "erzorblatfish ")
        self.assertEqual(([], [("wobbleglimmerzorblatfish", "too long for the app to take it for a word")]), self.judged())

    def test_a_word_typed_on_two_layouts_is_left_out(self):
        self.phone.open().type("we ca").switches("compact_16_astra").type("ts sat on").switches("qwerty_classic").type(" ")
        self.assertEqual(([("kept", "we", "we"), ("kept", "sat", "sat")],
                          [("cats", "typed on two layouts"), ("on", "typed on two layouts")]), self.judged())

    def test_a_word_no_key_deleted_is_not_called_deleted(self):
        self.phone.open().type("we met friday in town ").pauses(text="we met in town ").type("the lamp <<<<<")
        found, left_out = self.judged()
        self.assertEqual(["we", "met", "in", "town", "the"], [typed for _, typed, _ in found])
        self.assertEqual([("friday", "missing from its place in the next recorded text"),
                          ("lamp", "deleted and not typed again")], left_out)

    def test_the_text_before_a_word_holds_nothing_put_into_it_later(self):
        field = recorded.FieldText()
        field.write("see ", 1)
        word = field.write("inthe", 2)
        field.chars.insert(field.chars.index(word[2]), recorded.Char(" ", 2))
        self.assertEqual("see inthe", field.stood_before(word, 3))
        field.replace(word, "in the", 3)
        self.assertEqual("see inthe", field.stood_before(word, 3))

    def test_a_piece_of_a_token_or_of_a_word_with_an_accent_is_no_word(self):
        """As TypingShadowTest.kt has it: the app does not judge the letters behind a digit or an accent."""
        def at_the_caret(text, after=""):
            field = recorded.FieldText()
            field.write(text + after, 1)
            field.caret = len(text)
            word = field.active_word()
            return word and "".join(c.ch for c in word)

        for text, after in (("in 1990s", ""), ("x_y", ""), ("ma\u00f1ana", ""), ("caf\u00e9s", ""), ("caf", "\u00e9"), ("the", "1")):
            self.assertIsNone(at_the_caret(text, after), text)
        # Scripts that are written without spaces end a word.
        self.assertEqual(["hello", "hello", "don't"], [at_the_caret(t) for t in ("\u6211\u7528hello", "\u3053\u308c\u306fhello", "I don't")])

    def test_letters_that_never_end_as_a_word_are_counted(self):
        self.phone.open().type("yes\nno")
        self.phone.open().type("ok dro<<<<")
        self.assertEqual(([("kept", "ok", "ok")], [("yes", "ended by Enter")]), self.judged())
        self.assertEqual([("the field was left without a Space behind it", 2), ("deleted before the word was finished", 3)],
                         [(attempt.why, attempt.letters) for attempt in self.typist.unfinished])

    def test_enter_ends_a_word_like_space_from_the_build_that_checks_it_there(self):
        new, old = recorded.ENTER_CHECKS_FROM, recorded.ENTER_CHECKS_FROM - 1
        self.phone.open(build=new).type("meet hosue\n").corrects("hosue", "house").type("later\n")
        self.phone.open(build=old).type("see hosue\n")
        self.phone.open(build=new, input_type=0x11).type("two hosue\n")  # a web address
        self.assertEqual(([("kept", "meet", "meet"), ("auto_kept", "hosue", "house"), ("kept", "later", "later"),
                           ("kept", "see", "see"), ("kept", "two", "two")], [("hosue", "ended by Enter")] * 2), self.judged())
        self.assertEqual([" ", "\n", "\n"], [word.boundary for word in self.typist.messages[0].words])

    def test_a_mark_from_a_popup_ends_a_word_like_a_tapped_one(self):
        for build, ended in ((recorded.ENTER_CHECKS_FROM, ["see", "hosue", "keybord", "on"]),
                             (recorded.ENTER_CHECKS_FROM - 1, ["see", "keybord", "on"])):
            with self.subTest(build):
                self.phone.open(build=build).type("see ").type("hosue").type("!", event_type="long_press")
                if len(ended) == 4:
                    self.phone.corrects("hosue", "house")
                # It takes the place of the Space behind a tapped suggestion.
                self.phone.type("keybord").picks("keybord", "keyboard").type("?", event_type="long_press").type("on ").pauses()
                self.rebuild()
                self.assertEqual(ended, [word.typed for word in self.typist.messages[-1].words])
        self.assertEqual("see house!keyboard?on ", self.typist.messages[0].field.text())

    def test_every_mark_ends_a_word_where_keys_carry_several_letters(self):
        since = recorded.EVERY_MARK_CHECKS_FROM
        for layout, build, ended in (("compact_16_astra", since, ["see", "hosue", "keybord", "on"]),
                                     ("compact_16_astra", since - 1, ["see", "on"]), ("qwerty_classic", since, ["see", "on"])):
            with self.subTest(layout, build=build):
                self.phone.open(build=build, layout=layout).type("see hosue").type("-", event_type="long_press")
                if len(ended) == 4:
                    self.phone.corrects("hosue", "house")
                # A digit or an apostrophe goes on with what stands before it.
                self.phone.type("keybord").type(")", event_type="boundary" if len(ended) == 4 else "tap")
                self.phone.type("a").type("4", event_type="long_press").type(" on ").pauses()
                self.rebuild()
                self.assertEqual(ended, [word.typed for word in self.typist.messages[-1].words])
        self.assertEqual("see house-keybord)a4 on ", self.typist.messages[0].field.text())

    def test_letters_typed_directly_in_front_of_another_word_are_a_word(self):
        def typed_in_front(build, *more):
            self.phone.open(build=build).type("we met house ").pauses(caret=7).type("teh ").corrects("teh", "the")
            self.phone.type("on\n").type("smal").picks("smal", "small")
            for keys in more:
                self.phone.type(keys, active_word_before=None)
            self.phone.pauses()
            self.rebuild()
            return [(word.how, word.typed, word.end) for word in self.typist.messages[-1].words[3:]]

        self.assertEqual([("space", "teh", "the"), ("space", "on", "on"), ("pick", "smal", "small")],
                         typed_in_front(recorded.ENTER_CHECKS_FROM))
        self.assertEqual("we met the on\nsmall house ", self.typist.messages[-1].field.text())
        self.assertEqual([], self.typist.unfinished)
        # Letters that were not all typed there are not read as a word: the key parts them.
        self.assertEqual(3, len(typed_in_front(recorded.ENTER_CHECKS_FROM, "go ")))
        self.assertEqual(["the caret stood inside the word"], [attempt.why for attempt in self.typist.unfinished])

    def test_a_key_that_read_no_word_ended_none(self):
        # A touch that no row tells of can put the letters in front of others.
        for build, ended in ((recorded.ENTER_CHECKS_FROM, ["one", "on"]), (recorded.ENTER_CHECKS_FROM - 1, ["one", "hosue", "on"])):
            with self.subTest(build):
                self.phone.open(build=build).type("one hosue").type(" ", active_word_before=None).type("on ")
                self.rebuild()
                self.assertEqual(ended, [word.typed for word in self.typist.messages[-1].words])
        self.assertEqual([("the keyboard read no word before the key", 5)], [(a.why, a.letters) for a in self.typist.unfinished])

    def test_a_backspace_recorded_before_what_it_takes_back(self):
        # The next one follows at once and deletes a letter.
        for build in (recorded.ENTER_CHECKS_FROM, recorded.ENTER_CHECKS_FROM - 1):
            with self.subTest(build):
                self.phone.open(build=build).type("the kno ").corrects("kno", "know").undoes("know", "kno")
                self.phone.type("<", step=65).type("ow it ")
                self.rebuild()
                self.assertEqual("the know it ", self.typist.messages[-1].field.text())
                self.assertEqual(["the", "kno", "know", "it"], [word.typed for word in self.typist.messages[-1].words])

    def test_a_recorded_text_that_does_not_come_back_stops_the_run(self):
        self.phone.open().type("one two ").pauses().type("three ").pauses()
        self.phone.con.execute("UPDATE message_revisions SET text_len = text_len + 1 WHERE base_revision_id IS NOT NULL")
        with self.assertRaisesRegex(ValueError, "message_revisions 2 "):
            self.rebuild()

    def test_a_sent_message_is_not_a_deleted_one(self):
        self.phone.open().type("see you ").pauses().pauses(text="").type("later ")
        found, left_out = self.judged()
        self.assertEqual([("kept", "see", "see"), ("kept", "you", "you"), ("kept", "later", "later")], found)
        self.assertEqual(2, len(self.typist.messages))

    def test_a_sent_message_is_told_by_the_text_that_follows_it(self):
        self.phone.open().type("see you tomorow").picks("tomorow", "tomorrow").type(".").sends().type("later ").pauses()
        found, left_out = self.judged()
        self.assertEqual([("kept", "see", "see"), ("kept", "you", "you"), ("picked", "tomorow", "tomorrow"),
                          ("kept", "later", "later")], found)
        self.assertEqual(([], 2), (left_out, len(self.typist.messages)))

    def test_a_word_after_a_sent_message_keeps_the_text_it_was_typed_behind(self):
        self.phone.open().type("see you ").sends().type("my keybord").picks("keybord", "keyboard").type("is ").pauses()
        self.assertEqual(["see", "see you", "my", "my keybord", "my keyboard is"], [c.before for c in self.rebuild()])

    def test_a_text_that_was_being_deleted_is_not_a_sent_message(self):
        # Letters of it were deleted just before the rest was gone.
        self.phone.open().type("see you tomorrow ").pauses(caret=3).type("<<<").pauses(caret=14).sends().type("later ").pauses()
        self.assertEqual([("kept", "later", "later")], self.judged()[0])
        self.assertEqual(1, len(self.typist.messages))

    def test_a_word_changed_after_the_last_recorded_text_is_unknown(self):
        self.phone.open().type("one two ").close(final_text=None)
        self.assertEqual(([], [(word, "the text was not recorded after it") for word in ("one", "two")]), self.judged())

    def test_a_final_text_can_be_older_than_the_last_keys(self):
        # The app emptied the field, so the keyboard stored the last text it had read: before the last tap,
        self.phone.open().type("the hosue").pauses().picks("hosue", "house").close(final_text="the hosue")
        # before the last word,
        self.phone.open().type("on time now ").close(final_text="on time")
        # and before the text was deleted.
        self.phone.open().type("we met").pauses().type("<<<<<<").close(final_text="we met")
        self.assertEqual(([("kept", "the", "the"), ("kept", "on", "on"), ("kept", "time", "time")],
                          [("hosue", "the text was not recorded after it"), ("now", "the text was not recorded after it"),
                           ("we", "deleted and not typed again")]), self.judged())

    def test_a_field_that_is_empty_in_the_end_was_sent(self):
        self.phone.open().type("on<<on time ").close(final_text="")
        self.assertEqual([("fixed_inside", "on", "on"), ("kept", "time", "time")], self.judged()[0])

    def test_a_slid_press_has_a_letter_but_no_place(self):
        self.phone.open().type("ca").type("t", canonical_x=None, canonical_y=None, key_changed=1).type(" ")
        self.assertEqual(([("kept", "cat", "cat")], []), self.judged())
        self.assertEqual([False, False, True], [p.slid for p in self.cases[0].presses])

    def test_practice_and_text_that_is_not_stored_are_left_out(self):
        self.phone.open(app_package=replay.word_evidence.OWN_PACKAGE).type("practice ")
        self.phone.open(content_withheld="password").type("secret ")
        self.phone.open().type("word ")
        self.assertEqual([("kept", "word", "word")], self.judged()[0])
        self.assertEqual({"practice in the keyboard's own app": 1, "its text is not stored": 1}, dict(self.recording.left_out))


class WhatTheKeyboardRememberedTest(RecordingTest):
    def questions(self, **knowledge):
        asked = self.replayed(**knowledge)
        for case in self.cases:
            asked.ask(case, case.word)
        return asked, {typed["word"]: typed for group in asked.groups.values() for typed in group["typed"]}

    def test_the_words_and_presses_before_space(self):
        self.phone.open().type("the ").type("cat ", off=(0.25, 0.5)).pauses().type("sat. on ")
        _, asked = self.questions()
        x, y = DESIGNS["qwerty_classic"]["keys"]["c"]
        self.assertEqual({"x": x + 0.25, "y": y + 0.5, "chosen": False, "whole": False, "typed": True}, asked["cat"]["held"][0])
        self.assertEqual(["the", "the cat", "the cat sat", "the cat sat. on"], [asked[w]["before"] for w in ("the", "cat", "sat", "on")])
        # What the keyboard had analysed counts as context only from then on.
        self.assertEqual(["", "", "the cat"], [asked[w]["context"] for w in ("the", "cat", "sat")])

    def test_a_moved_caret_loses_the_presses(self):
        self.phone.open().type("cat").pauses(caret=0).pauses(caret=3).type("s ")
        _, asked = self.questions()
        self.assertEqual([(False, True)] * 3 + [(True, True)], [(held["x"] is not None, held["typed"]) for held in asked["cats"]["held"]])

    def test_letters_go_on_with_those_typed_before_a_late_report(self):
        # The keyboard took the report of its own letters for a moved caret. It knows them whether or not it has read them since.
        for pause in (200, 40):
            with self.subTest(pause=pause):
                self.phone.open().type("lett", word_seq=1).type("<", step=pause, word_seq=2).type("s ", word_seq=2)
                self.rebuild()
                self.assertEqual([("lets", [(True, True)] * 4)],
                                 [(word.typed, [(press.x is not None, press.typed) for press in word.held])
                                  for word in self.typist.messages[-1].words])

    def test_what_is_typed_between_two_reports_is_no_word_of_its_own(self):
        buffer = recorded.PressBuffer()
        for ch in "shot":
            buffer.add(recorded.Press(ch, 1.0, 1.0, 0, 1, chosen=ch == "t"))
            buffer.lose_caret()
        buffer.add_space()
        self.assertEqual({"s", "sh", "sho", "shot"}, set(buffer.kept), "what stood there at each report, and no piece of it")
        self.assertEqual([True] * 4, [press.typed for press in buffer.of("shot")])

    def test_the_letters_of_a_word_read_in_front_of_others_are_known(self):
        # Older builds still had it alone as the word at the caret when the Space behind it had just been deleted.
        self.phone.open().type("we met  house ").pauses(caret=7).type("teh").type("x", event_type="forward_delete")
        self.phone.before, self.phone.after = "we met teh", "house "
        self.phone.type(" ", step=300)
        self.rebuild()
        self.assertEqual([("teh", [(True, True)] * 3)],
                         [(word.typed, [(press.x is not None, press.typed) for press in word.held])
                          for word in self.typist.messages[-1].words[3:]])

    def test_what_was_not_known_of_a_letter_is_added_the_next_time(self):
        self.phone.open().type("see ").pauses(text="see lett", caret=8).type("er ").type("letter ").pauses(caret=10).type(" ")
        self.rebuild()
        words = self.typist.messages[0].words
        self.assertEqual(["see", "letter", "letter", "letter"], [word.typed for word in words])
        self.assertEqual([[False] * 4 + [True] * 2, [True] * 6, [True] * 6], [[press.typed for press in word.held] for word in words[1:]])

    def test_an_apostrophe_may_be_curved_by_the_app(self):
        buffer = recorded.PressBuffer()
        for ch in "don't":
            buffer.add(recorded.Press(ch, 1.0, 1.0, 0, 1))
        self.assertEqual([1.0] * 5, [press.x for press in buffer.of("don\u2019t")])
        buffer.add_space()
        self.assertEqual([(None, True)] * 5, [(press.x, press.typed) for press in buffer.of("Don\u2019t")])

    def test_letters_that_nobody_typed_here_are_told_from_those_without_a_place(self):
        # The caret goes behind a word that the app put there, and behind one that was typed and turned into capitals.
        self.phone.open().type("cat ").pauses(text="CAT dog ", caret=3).type("s ").pauses(caret=len("CATs  dog")).type("s ")
        self.rebuild()
        typed = {word.typed: [press.typed for press in word.held] for word in self.typist.messages[0].words}
        self.assertEqual({"cat": [True] * 3, "CATs": [True] * 4, "dogs": [False] * 3 + [True]}, typed)

    def test_a_picked_letter_is_kept_until_the_caret_comes_back(self):
        self.phone.open().type("ca").type("t", event_type="long_press").type(" on").pauses(caret=3).type("s ")
        asked = self.replayed()
        word = self.typist.messages[0].words[-1]
        self.assertEqual("cats", word.typed)
        asked.ask(word, word)
        held = list(asked.groups.values())[0]["typed"][0]["held"]
        self.assertEqual([False, False, True, False], [letter["chosen"] for letter in held])
        self.assertNotIn(None, [letter["x"] for letter in held])

    def test_a_word_put_in_whole_is_known_as_one(self):
        # The same word is typed later, and its presses are lost with a moved caret.
        self.phone.open().type("hosue").picks("hosue", "house").type("or house").pauses(caret=0).pauses(caret=14).type(" ")
        _, typed = self.questions()
        self.assertEqual([True] * 5, [letter["whole"] for letter in typed["house"]["held"]])
        self.assertIn("or", typed)

    def test_a_fix_puts_whole_words_in(self):
        # Also the letters beside it that were typed: together they are the word that was meant.
        self.phone.open().type("greenhosue ").fixes("hosue", "house").pauses(caret=0).pauses(caret=10).type("s")
        self.phone.pauses(caret=11).type(" ")
        self.rebuild()
        self.assertEqual([("greenhouses", [True] * 10 + [False])],
                         [(word.typed, [letter.whole for letter in word.held]) for word in self.typist.messages[0].words[1:]])
        service = (SCRIPT_DIR.parent / "app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt").read_text(encoding="utf-8")
        self.assertEqual([], [kind for kind in recorded._WHOLE_WORDS if f'kind = "{kind}"' not in service])

    def test_the_places_of_another_layout_are_forgotten(self):
        self.phone.open().type("ca").type("t", event_type="long_press").type(" do").switches("compact_16_astra").type("g on")
        # The caret goes back to the first word, whose picked letter is still known, and on to a word typed since.
        self.phone.pauses(caret=3).type("s ").pauses(caret=len("cats  dog")).type("s ")
        self.rebuild()
        words = {word.typed: word for word in self.typist.messages[0].words}
        # A letter that had a key of its own there is certain, and so is a picked one.
        self.assertEqual([(False, True)] * 3 + [(True, False)], [(p.x is not None, p.chosen) for p in words["cats"].held])
        self.assertEqual([(False, True)] * 2 + [(True, False)], [(p.x is not None, p.chosen) for p in words["dog"].held])
        self.phone.open(layout="compact_16_astra").type("cat ").switches("qwerty_classic").pauses(caret=3).type("s ")
        self.rebuild()
        self.assertEqual([("c", False), ("a", False), ("t", True), ("s", False)],
                         [(p.ch, p.chosen) for p in self.typist.messages[-1].words[-1].held])

    def test_a_slid_press_has_no_place(self):
        self.phone.open().type("ca").type("t", key_changed=1).type(" ")
        _, typed = self.questions()
        self.assertEqual([True, True, False], [letter["x"] is not None for letter in typed["cat"]["held"]])

    def test_nothing_from_after_the_session_began_is_known(self):
        self.phone.open().type("teh ").corrects("teh", "the").type("dog ")
        self.phone.open(at=START + HOUR).type("cat ")
        self.phone.open(at=START + 24 * HOUR).type("bird ")
        days = []

        def evidence(ts):
            days.append(ts)
            return {"typedLanguage": None, "words": [f"word of day {len(days)}"], "contacts": []}

        saved = {"custom_words": [(START + HOUR // 2, "glimmerbox")], "contact_names": [(START + 2 * HOUR, "Zyx")],
                 "ignored_words": [(START + 2 * HOUR, "quorl")]}
        asked, _ = self.questions(saved=saved, evidence=evidence)
        first, second, third = asked.groups.values()
        starts = [s["started_at_ms"] for s in self.recording.sessions]
        self.assertEqual([starts[0], starts[2]], days)
        self.assertEqual([(0, 0, 0, 0), (8, 1, 1, 1), (12, 1, 2, 1)],
                         [tuple(g[part] for part in ("keys", "writes", "texts", "corrections")) for g in (first, second, third)])
        self.assertEqual([{}, {"qwerty_classic": {"letters": "deghot", "onMergedKeys": ""}},
                          {"qwerty_classic": {"letters": "acdeghot", "onMergedKeys": ""}}],
                         [g["tapped"] for g in (first, second, third)])
        self.assertEqual([0, 2, 3], [g["spacePresses"]["count"] for g in (first, second, third)])
        asked.write(self.folder / "questions.jsonl")
        with (self.folder / "questions.jsonl").open(encoding="utf-8") as lines:
            pressed = json.loads(next(lines))["pressed"]
        # "teh" was taken for "the".
        self.assertEqual(["", "thedog", "thedogcat"], ["".join(p["meant"][-1]["letter"] for p in pressed[g["pressedOn"]][:g["letterPresses"]])
                                                       for g in (first, second, third)])
        known = list(asked.words.values())
        self.assertEqual([["word of day 1"], ["glimmerbox", "word of day 1"], ["glimmerbox", "word of day 2"]],
                         [known[g["words"]]["words"] for g in (first, second, third)])
        for part, word in (("contacts", "Zyx"), ("ignored", "quorl")):
            self.assertEqual([[], [], [word]], [known[g["words"]][part] for g in (first, second, third)])

    def test_when_the_keyboard_last_read_its_records(self):
        # The second field is still open when the minute after the first reading is over.
        self.phone.open().type("cat ").open(at=START + 40_000).type("dog ").type("on ", step=10_000).open(at=START + 90_000)
        self.phone.type("a ").open(at=START + 5 * MINUTE).type("bird ").open(at=START + 7 * MINUTE).type("sat ")
        self.phone.open(at=START + 10 * MINUTE, height_preset="tall").type("it ").close(ended_at_ms=None)
        self.phone.open(at=START + HOUR, height_preset="tall").type("is ")
        self.rebuild()
        started, ended = ([s[column] for s in self.recording.sessions] for column in ("started_at_ms", "ended_at_ms"))
        first, taller, restarted = started[0], *started[-2:]
        self.assertTrue(started[1] < first + MINUTE < ended[1] < started[2] < first + 2 * MINUTE)
        # When a field has closed, but a minute after the last time at the soonest; and as soon as the keys are others or the app
        # has been started again. A field keeps what was known when it opened.
        self.assertEqual([first, first, first + MINUTE, first + 2 * MINUTE, ended[3], taller, restarted],
                         list(replay.read_times(self.recording).values()))
        # The recorded builds read when a field opened.
        self.assertEqual([first, first, *started[2:]], list(replay.read_times(self.recording, as_then=True).values()))

    def test_a_word_changed_back_is_named_with_the_next_ones(self):
        self.phone.open().type("kno ").corrects("kno", "know").undoes("know", "kno").type(" it ")
        self.phone.open().type("dog ")
        _, asked = self.questions()
        self.assertEqual([[], ["kno"], []], [asked[word]["takenBack"] for word in ("kno", "it", "dog")])

    def test_letters_changed_back_after_enter_stay_too(self):
        self.phone.open(build=recorded.ENTER_CHECKS_FROM).type("teh\n").corrects("teh", "the").undoes("the", "teh").type(" dog ")
        self.phone.open().type("see teh\n", **recorded_as("teh", "the", 2.5)).corrects("teh", "the").pauses()
        self.rebuild()
        self.assertEqual([("teh", "\n", set()), ("teh", " ", {"teh"}), ("dog", " ", {"teh"})],
                         [(word.typed, word.boundary, set(word.taken_back)) for word in self.typist.messages[0].words])
        self.assertEqual("see the\n", self.typist.messages[1].field.text())
        self.assertEqual(verdict("teh", "the", 2.5), self.typist.messages[1].words[-1].verdict)

    def test_letters_tapped_as_typed_stay_like_a_word_changed_back(self):
        self.phone.open().type("Teh").picks("Teh", "Teh").type("on ").type("hosue").picks("hosue", "house").type("it ")
        # Where a tap only names a key, the word was picked and not the letters; one picked by its letters is spelled out.
        self.phone.open(layout="compact_16_astra").type("as").picks("as", "as").type("dog ")
        self.phone.open(layout="compact_16_astra").type("as", event_type="long_press").picks("as", "as").type("cat ")
        _, asked = self.questions()
        self.assertEqual([["teh"], ["teh"], [], ["as"]], [asked[word]["takenBack"] for word in ("on", "it", "dog", "cat")])

    def test_how_the_rule_decided_is_known_where_the_phone_recorded_it(self):
        self.phone.open().type("teh").type(" ", **recorded_as("teh", "the", 2.5)).corrects("teh", "the").type("dog ")
        self.phone.type("hosue").picks("hosue", "house", **recorded_as("hosue", "house", -0.5))
        self.rebuild()
        self.assertEqual([verdict("teh", "the", 2.5), None, verdict("hosue", "house", -0.5)],
                         [word.verdict for word in self.typist.messages[0].words])
        # An older database has no place for it.
        for table in ("key_events", "correction_events"):
            self.phone.con.execute(f"ALTER TABLE {table} DROP COLUMN rule_json")
        self.phone.con.commit()
        self.rebuild()
        self.assertEqual([None] * 3, [word.verdict for word in self.typist.messages[0].words])

    def test_practice_teaches_the_keyboard_nothing(self):
        for kind in ({}, {"app_package": "com.fuseki.mcpheekeyboard"}, {"session_origin": "playground"}, {"input_type": 2}):
            self.phone.open(**kind).type("teh ").corrects("teh", "the").type("dog ").pauses()
            self.phone._add("draft_commits", session_id=self.phone.session, ts_ms=self.phone.now, trigger="pause", text="the dog")
        self.phone.close()
        records = replay.own_records(self.phone.path)
        self.assertEqual({1}, {row["session"] for part in (records.keys, records.writes, records.texts) for _, row in part})
        self.assertEqual((8, 1, 2, 1), tuple(map(len, (records.keys, records.writes, records.texts, records.corrections))))

    def test_a_dictated_word_counts_unless_the_recognizer_never_finished_it(self):
        def dictate(words, **row):
            self.phone._add("correction_events", session_id=self.phone.session, ts_ms=self.phone.now, kind="voice_commit",
                            before_word="the", after_word=words, outcome="applied", **row)
        self.phone.open().type("teh ").corrects("teh", "the")
        dictate("store bricks")
        self.phone.con.commit()
        self.assertEqual(["the", "store bricks"], [row["word"] for _, row in replay.own_records(self.phone.path).writes])
        self.phone.con.execute("ALTER TABLE correction_events ADD COLUMN words_in_doubt")
        dictate("came by store  bricks today", words_in_doubt="[2, 3]")
        self.phone.close()
        self.assertEqual(["the", "store bricks", "came by today"],
                         [row["word"] for _, row in replay.own_records(self.phone.path).writes])

    def test_a_word_read_while_typing_is_written_once_and_known_by_its_field(self):
        """The letters touched, tapped in a field, take back the word that was read for them there, and in no other field."""
        self.phone.open().type("go gomr ").corrects("gomr", "home").pauses().open().type("gomr").picks("gomr", "gomr").close()
        records = replay.own_records(self.phone.path)
        self.assertEqual([(1, "home"), (2, "gomr")], [(row["session"], row["word"]) for _, row in records.writes])
        self.assertEqual([(1, "gomr", "home"), (2, "gomr", "gomr")],
                         [(row["session"], row["before"], row["after"]) for _, row in records.corrections])

    def test_the_layouts_fall_into_three_families(self):
        for layout in (None, "qwerty_nav", "compact_16_astra", "merge_06"):
            self.phone.open(layout=layout).type("cat ")
        self.assertEqual(["QWERTY", "QWERTY", "ten keys", "other merged"], [c.word.board.family for c in self.rebuild()])

    def test_the_width_of_a_layout_is_measured(self):
        """From where the fingers went down: older layout files do not state it, and the middle of a key is recorded as the key
        was drawn, which is not always where it is painted."""
        self.phone.open().type("q", key_center_x=35.0).type("p", key_center_x=970.0).type(" ")
        self.phone.open(layout="compact_16_astra").type("oak ").open(layout="merge_06").type("cat ", down_x=None)
        self.rebuild()
        self.assertEqual({"qwerty_classic": 10.0, "compact_16_astra": 4.878},
                         {board.name: round(width, 3) for board, width in self.boards.width.items()})


class TheKeysOfOldBuildsTest(unittest.TestCase):
    def test_a_build_gets_the_keys_that_it_painted(self):
        """Most keys have another place since build 58, and only build 62 (b3ceb2b) brought a file that says where. The rows of
        r2_merged_qwerty as they stand in KeyboardLayout.kt: Del and eight letter keys in the middle, and below them Shift and
        z·x before the keys that all others are measured by."""
        for commit, delete, letter, shift, first in (("ff1568e", 1.20, 0.975, 1.15, 0.95), ("0a0c0ed", 1.48, 0.94, 1.05, 0.90),
                                                     ("b3ceb2b", 1.48, 0.94, 1.05, 0.90)):
            with self.subTest(commit):
                keys = replay.Boards._designs(commit)["r2_merged_qwerty"]["keys"]
                middle = [(delete + letter * (n + 0.5)) / 0.98 for n in range(6)]
                lowest = [(shift + first) / 0.98 + n + 0.5 for n in range(5)]
                self.assertEqual([round(x, 3) for x in middle + lowest], [round(keys[ch][0], 3) for ch in "asdfghcvbnm"])


class WhatAPressWasMeantForTest(RecordingTest):
    """The letters that the keyboard stores with the presses (MeantLetters.kt, MeantLettersTest.kt)."""

    def meant(self):
        """For every letter pressed in the last field, the one it was meant for; `?` where that is unknown."""
        self.rebuild()
        return "".join(told[-1][1] or "?" if told else "?" for told in self.told())

    def told(self):
        """By press, from when on it was known to be meant for which letter."""
        presses = {c.press.key_id: c.press for c in self.typist.messages[-1].field.chars if c.press}
        return [presses[number].meant for number in sorted(presses)]

    def test_the_word_that_stands_there_when_it_has_ended(self):
        for end in (" ", ".", "\n"):
            self.phone.open().type("Cat" + end)
            self.assertEqual("cat", self.meant(), repr(end))
        self.phone.open(build=recorded.ENTER_CHECKS_FROM).type("cat").type("!", event_type="long_press")
        self.assertEqual("cat", self.meant())
        self.phone.open().type("the cat")  # the field is left in the middle of the word
        self.assertEqual("the???", self.meant())
        self.phone.open().type("ca").type("t", canonical_x=None).type(" ")
        self.assertEqual("cat", self.meant())

    def test_another_word_letter_by_letter_if_it_has_as_many(self):
        self.phone.open().type("teh ").corrects("teh", "the")
        self.assertEqual("the", self.meant())
        self.phone.open().type("dont ").corrects("dont", "don't")
        self.assertEqual("dont", self.meant())
        self.phone.open().type("teh kno alot ").corrects("alot", "a lot")
        self.assertEqual("tehkno????", self.meant())
        self.phone.open().type("the kno ").corrects("kno", "know")
        self.assertEqual("the???", self.meant())
        # Nobody knows whether the field took the word.
        self.phone.open().type("teh ").corrects("teh", "the", outcome="unverified")
        self.assertEqual("???", self.meant())

    def test_a_word_from_the_row(self):
        self.phone.open().type("hosue").picks("hosue", "house")
        self.assertEqual("house", self.meant())
        self.phone.open().type("keybord").picks("keybord", "keyboard")
        self.assertEqual("???????", self.meant())

    def test_a_word_taken_back(self):
        self.phone.open().type("teh ").corrects("teh", "the").undoes("the", "teh")
        self.assertEqual("teh", self.meant())
        # Space says what was typed and then what it wrote; from the Backspace on it is what was typed again.
        self.assertEqual([["t"], ["e", "h", "e"], ["h", "e", "h"]], [[letter for _, letter in told] for told in self.told()])
        space, written, backspace = (ts for ts, _ in self.told()[1])
        self.assertTrue(space == written < backspace)
        self.phone.open().type("kno ").corrects("kno", "know").restores("know", "kno")
        self.assertEqual("kno", self.meant())

    def test_a_word_changed_by_hand_or_by_a_fix(self):
        # The caret goes back into "cst": its "s" is deleted, an "a" typed for it, and the caret goes on.
        self.phone.open().type("cst sat ").pauses(caret=2).type("<").type("a").pauses()
        self.assertEqual("c?tsata", self.meant())
        self.phone.open().type("cst sat ").pauses(caret=2).type("<").type("a").pauses(caret=3).type(" ")
        self.assertEqual("c?tsata", self.meant())
        self.phone.open().type("hosue sat ").fixes("hosue", "house")
        self.assertEqual("housesat", self.meant())
        self.phone.open().type("inthe sat ").fixes("inthe", "in the")
        self.assertEqual("?????sat", self.meant())

    def test_a_deleted_letter_was_meant_for_nothing_known(self):
        self.phone.open().type("cat <<")
        self.assertEqual("ca?", self.meant())
        self.phone.open().type("cat sat ").pauses(caret=4).type("d", event_type="forward_delete").pauses()
        self.assertEqual("cat?at", self.meant())

    def test_an_earlier_session_keeps_what_was_told_in_it(self):
        self.phone.open().type("cat te").switches("compact_16_astra").type("n <<<<")
        # The second session ends "ten" with the "n" alone in its hands, and deletes "en " and the "t".
        self.assertEqual("cat???", self.meant())
        self.assertEqual([[], []], self.told()[3:5])

    def test_what_older_builds_took_a_press_for(self):
        def then(**column):
            self.phone.open().type("ca", **column)
            self.rebuild()
            presses = replay.presses_of(self.recording, self.typist, self.boards)[True]
            return [press["meant"][0]["letter"] for listed in presses.letters.values() for _, press in listed][-2:]

        self.assertEqual(["c", "a"], then(survived=1))
        self.assertEqual(["c", "a"], then(survived=None, tap_token=None))  # before the survival was recorded
        self.phone.con.execute("ALTER TABLE key_events ADD COLUMN meant_letter")
        self.assertEqual(["x", "x"], then(survived=0, meant_letter="x"))
        self.phone.con.execute("DELETE FROM key_events")
        self.assertEqual([], then(survived=1, meant_letter=None))


class TheLayoutsOfTheAppTest(RecordingTest):
    def test_a_layout_is_known_by_the_digest_recorded_with_its_presses(self):
        astra = DESIGNS["compact_16_astra"]["geometryId"]
        self.phone.open(layout="compact_16_astra").type("oak ", geometry_id=f"v2:{astra.rsplit(':', 1)[-1]}")
        self.phone.open(layout="merge_06").type("oak ", geometry_id="g1:0123456789abcdef")  # painted otherwise than it is now
        self.phone.open(layout="qwerty_classic").type("oak ")  # an older build recorded no digest
        self.rebuild()
        self.assertEqual({"compact_16_astra": "compact_16_astra", "merge_06": None, "qwerty_classic": None},
                         {board.name: self.boards.of_the_app(board) for board in self.boards.width})


class TheAnswersTest(unittest.TestCase):
    def test_each_answer_gets_the_evidence_of_its_candidates(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "input.jsonl"
            lines = ({"evidence": ["touch", "odds"], "estimates": ["own word"]},
                     {"id": 4, "candidates": ["sta", "sat"], "candidatesAsRead": ["sat"], "evidenceAt": 1},
                     {"id": 2, "candidates": ["the"], "evidenceAt": 0}, {"id": 3})
            Path(f"{path}.answers").write_text("".join(json.dumps(line) + "\n" for line in lines), encoding="utf-8")
            Path(f"{path}.evidence").write_bytes(array.array("f", [1, 2, 0, 3, 4, 5, 6, 0, 1, 7, 8, math.inf]).tobytes())
            answers = replay.read_answers(path)
        self.assertEqual((["touch", "odds"], ["own word"]), (answers.evidence, answers.estimates))
        self.assertEqual({2: ([1, 2], [0], [], []), 3: ([], [], [], []), 4: ([3, 4, 5, 6], [0, 1], [7, 8], [math.inf])},
                         {number: tuple(list(answer[part]) for part in ("evidence", "leads", "evidenceAsRead", "leadsAsRead"))
                          for number, answer in answers.of.items()})


class WhatAnImportKnewTest(RecordingTest):
    """The evidence for a day comes from what was typed, sent, corrected and decided before it, and from
    nothing later."""

    def known(self, day):
        """The words an import would have accepted on that morning."""
        return self.evidence().before(START + day * 24 * HOUR)["words"]

    def types_on(self, day, word):
        """Twice, between other words: that makes it a word of the user's."""
        self.phone.open(at=START + day * 24 * HOUR + HOUR).type(f"my {word} is here ")
        self.phone.open().type(f"the {word} was red ")

    def test_text_typed_on_the_phone(self):
        self.types_on(0, "glimmerbox")
        self.phone.close()
        self.assertEqual([[], ["glimmerbox"]], [self.known(0), self.known(1)])

    def test_words_corrected_by_hand(self):
        self.types_on(0, "glimmerbox")
        self.phone.close()
        with sqlite3.connect(self.pc) as con:
            con.executemany("INSERT INTO edit_episodes VALUES (?, 'glimmerbox', 'glitterbox')",
                            [((START + (24 + i) * HOUR) * 1000,) for i in range(1, 5)])
        # On the second day the word is corrected on the computer more often than it was used.
        self.assertEqual([["glimmerbox"], []], [self.known(1), self.known(2)])

    def test_sent_mail(self):
        self.has_sent((START + 25 * HOUR, "My wobblefish is here. The wobblefish was red."),
                      (None, "My quagglepot is here. The quagglepot was red."))
        self.assertEqual([[], ["wobblefish"]], [self.known(1), self.known(2)])

    def test_the_users_own_list(self):
        self.decides_at(START + 26 * HOUR, "zorblat")
        self.assertEqual([[], ["zorblat"]], [self.known(1), self.known(2)])


class TheKotlinHalfTest(RecordingTest):
    """SpaceReplayTest.kt answers app/src/test/resources/space-replay.jsonl in every build and says what Space must
    write. This is where the file comes from: two days of a made-up phone, as replay-space.py puts them to the app."""

    FILE = SCRIPT_DIR.parent / "app/src/test/resources/space-replay.jsonl"

    def two_made_up_days(self):
        # In UTC, so that the file is the same everywhere.
        day = int(datetime.datetime(2026, 12, 20, 9, tzinfo=datetime.timezone.utc).timestamp() * 1000)
        phone, astra, right = self.phone, "compact_16_astra", {"off": (0.2, 0.0)}
        phone.now = day

        def opens(layout="qwerty_classic", at=0, **session):
            """The keyboard reads its own records again when a minute has passed."""
            return phone.open(at=max(at, phone.now + 2 * MINUTE), layout=layout, **session)

        # A new word comes into three texts, the third time from a tapped suggestion, and "block" is tapped twice for
        # "blk", which looks more like "bulk". These presses are all a little to the right of their keys.
        opens().type("my glimmerbox is here inbthe blk blk", **right).picks("blk", "block")
        opens().type("the glimmerbox was red blk", **right).picks("blk", "block")
        # On ten keys a press shows the same letter for all letters of its key, so "qqaa" is no new word to the phone.
        # (To an import from the computer it is, once it has stood between other words twice: here nothing follows it.)
        opens(astra).type("imimmqqdoa my qqaa ")
        opens().type("one glimm", **right).picks("glimm", "glimmerbox").type("fell ", **right)
        opens().type("inbthe blk zorblst wobblefisg ")
        # The same letters with a press between two keys, a correction that is undone, a slip that only Space corrects.
        opens().type("so").type("n", off=(0.45, 0.0)).type("e ").type("s", off=(0.45, 0.0)).type("one ")
        phone.type("teh ").corrects("teh", "the").undoes("the", "teh").type(" teh is housr is housr.")
        opens(astra).type("imimmqqdoa it is qqaa ")
        opens(astra).type("doaqs qqaa ")
        # Until the next day two words are saved on the phone and one is to be ignored, and a mail is sent.
        saved = {"custom_words": [(phone.now, "zorblat")], "contact_names": [(phone.now, "Wexa")], "ignored_words": [(phone.now, "housr")]}
        self.has_sent((phone.now, "My wobblefish is here. The wobblefish was red. " + "We saw foxes. " * 20))
        opens(at=day + 24 * HOUR).type("zorblst wobblefisg housr ")
        # The word before one counts, also where the keyboard has to read it from the text, here because the app has put
        # "a" in the place of the last "to". A picked letter stays.
        opens(astra).type("doaqs qqaa a yqaq to yqaq to ").pauses("doaqs qqaa a yqaq to yqaq a ", caret=0).pauses().type("yqaq to ")
        phone.type("y", event_type="long_press").type("qaq ")
        # A word that is already in the text is likelier to come again, and one that was put in whole stays as it is.
        opens(astra).type("iomd ").corrects("iomd", "golf").pauses().type("iomd too").picks("too", "too")
        phone.type("to too").pauses(caret=0).pauses().type(" ")
        # A capital can be the sign of a name, but not in a field that begins every word with one.
        opens(astra).type("my Dqian ")
        opens(astra, input_type=0x6001).type("My Dqian ")
        # The second message is opened again and loses the new word, which was in three texts until now.
        opens(message_id="message 2").pauses("the glimmerbox was red block ").type("<" * 25 + "one ")
        asked = self.replayed(saved, self.evidence().before)
        for case in self.cases:
            asked.ask(case, case.word, meant=case.meant)
        asked.write(self.folder / "questions.jsonl", candidates=True)
        return (self.folder / "questions.jsonl").read_text(encoding="utf-8")

    def test_the_kotlin_half_is_asked_what_the_script_asks(self):
        questions = self.two_made_up_days()
        if os.environ.get("MCPHEE_UPDATE_SPACE_REPLAY") == "true":
            self.FILE.write_text(questions, encoding="utf-8")
        self.assertTrue(self.FILE.read_text(encoding="utf-8") == questions,
                        "replay-space.py asks the app something else now. MCPHEE_UPDATE_SPACE_REPLAY=true writes the file anew; "
                        "then see what SpaceReplayTest.kt says to it.")


class CountsTest(RecordingTest):
    def judged(self, *answers, known=(), accepted=None):
        """Each word of the recording with what Space writes for it, or (that, the suggestions shown)."""
        cases = self.rebuild()
        self.assertEqual(len(cases), len(answers))
        return [replay.Judged(case, {"written": written, "row": row, "known": case.typed in known},
                              (accepted or {}).get(case.typed, [case.meant]), None)
                for case, (written, row) in zip(cases, (a if isinstance(a, tuple) else (a, []) for a in answers))]

    def test_how_often_space_writes_the_word_that_was_meant(self):
        self.phone.open().type("cat teh kno wrng hrre ")
        # Three words were typed right, and two of these are changed; two were not, and one of these is corrected.
        judged = self.judged("Cat", "the", ("know", ["know", "kno"]), "wrong", "hrre", known=["cat"],
                             accepted={"wrng": ["wrong"], "hrre": ["here"]})
        self.assertEqual({"words": 5, "written": 2, "with_its_capitals": 1, "offered": 3, "typed_right": 3, "wrongly_changed": 2,
                          "known_and_right": 1, "to_fix": 3},
                         {k: n for k, n in replay.judge(judged)["QWERTY"]["kept"].items() if n})

    def test_words_that_their_letters_alone_do_not_tell(self):
        self.phone.open().type("dont its its b tinroof cat bar ids ")
        judged = [
            answer._replace(accepted=accepted) for answer, accepted in zip(
                self.judged("don't", ("it's", ["it's", "its"]), "it's", ("b", ["be"]), "tin roof", "ca t", "bar", ("id's", ["ID's"])),
                (["don\u2019t"], ["its"], ["it's", "its"], ["bee"], ["tin roof"], ["cat"], ["bars"], ["ids"]))]
        found = replay.by_spelling(judged)
        self.assertEqual({
            "meant with an apostrophe": {"words": 2, "written": 2, "offered": 2, "put_in_wrongly": 2},
            "meant without, as in \"its\" or \"were\"": {"words": 1, "offered": 1},
            "one letter typed": {"words": 1},
            "meant as two words": {"words": 1, "written": 1, "offered": 1, "put_in_wrongly": 1},
        }, {kind: {what: n for what, n in counts.items() if n} for kind, counts in found["QWERTY"].items()})
        self.assertFalse(any(n for counts in found["ten keys"].values() for n in counts.values()))

    def test_a_word_that_is_offered_is_priced_apart(self):
        self.phone.open().type("cst <<<<cat dpg <<<<dog ")
        found = replay.judge(self.judged(("cst", ["cat"]), "dig"))["QWERTY"]["fixed_after"]
        self.assertEqual((1, 1), (found["to_fix_offered"], found["to_fix"]))
        self.assertEqual(0, found["typed_right"])

    def test_the_comparison_with_the_recorded_build(self):
        self.phone.open(build=150).type("teh ").corrects("teh", "the").type("cta ").corrects("cta", "cat").type("kno ok ")
        self.rebuild()
        words = self.typist.messages[0].words
        found = replay.compare([(word, {"written": written}) for word, written in zip(words, ("the", "act", "know", "ok"))])
        self.assertEqual({150: {"words": 4, "QWERTY": 4, "same": 2, "changed_then": 2, "changed_alike": 1, "changed_only_now": 1}},
                         {build: dict(n) for build, n in found.items()})

    def test_the_recorded_verdicts_against_the_replayed_ones(self):
        def compared(*pairs):
            return replay.verdicts([(mock.Mock(verdict=then), {"verdict": now}) for then, now in pairs])

        teh = verdict("teh", "the", 2.5)
        self.assertEqual({"recorded": 0, "by_this_version": 0, "same_other_word": 0, "margin_off": None}, compared((None, teh)))
        found = compared(
            *((teh, verdict("teh", "the", 2.5 + off)) for off in (0.0, -0.25, 0.5, 4.0)),
            (verdict("zorp", None, None), verdict("zorp", None, None)),  # nothing else fits, here as there
            (teh, verdict("teh", "ten", 9.0)), (teh, None),  # the replay does not know all that the phone knew
            (verdict("teh", "the", -7.0, version="another"), teh), (None, teh))
        self.assertEqual({"recorded": 8, "by_this_version": 7, "same_other_word": 5, "margin_off": {"50%": 0.25, "95%": 4.0}}, found)

    def test_the_letters_on_the_screen(self):
        # By word typed: the meant one, what the app shows after each press, and what Space makes of the last of these.
        words = {"pver": ("over", ["p", "pv", "ove", "over"], "over"), "cat": ("cat", ["c", "cs", "cst"], "cat"),
                 "dog": ("dog", ["d", "do", "dog"], "dig"), "inthe": ("in the", ["i", "in", "int", "inth", "inthe"], "in the"),
                 "zorp": ("zorp", ["z", "zo", "zor", "zorb"], "zorb"), "don't": ("don't", ["d", "do", "don", "don'", "don't"], "don't"),
                 "zorpp": ("zorp", ["z", "zo", "zor", "zorp", "zorpp"], "zorpp"), "slid": ("slid", None, None)}
        self.phone.open()
        for ch in " ".join(words) + " ":
            self.phone.type(ch, **({"canonical_x": 9.0, "canonical_y": 2.5} if ch == "'" else {}))
        judged = self.judged(*("in the" if typed == "inthe" else typed for typed in words),
                             accepted={typed: [meant] for typed, (meant, _, _) in words.items()})
        for word in judged:
            _, word.answer["read"], word.answer["writtenAsRead"] = words[word.case.typed]
            in_list = {"zorp": [0.5, 0.0, 0.0], "zorpp": [0.5, 0.0, 0.0], "inthe": [0.0] * 3, "don't": [0.0, 0.0, 0.1]}
            word.answer["estimates"] = in_list.get(word.case.typed, [0.0, 0.2, 0.0])
        found = replay.on_screen(judged, ["own word", "general word", "known word"])
        self.assertEqual([0, 0], [found["ten keys"][words]["touched"]["words"] for words in ("all words", "in no list")])
        cells = {words: {way: {what: n for what, n in counts.items() if n} for way, counts in cell.items()}
                 for words, cell in found["QWERTY"].items()}
        # The letters of `zorpp` cannot be held against those of the meant word, which has one less.
        self.assertEqual({
            "touched": {"words": 7, "written_wrong": 2, "mended": 1, "compared": 6, "presses": 23, "wrong": 4,
                        "wrong_at_the_end": 1, "right_keys": 22},
            "read": {"words": 7, "written_wrong": 3, "spoiled": 1, "mended": 2, "back_to_touched": 1, "compared": 6,
                     "presses": 23, "wrong": 5, "changed": 1, "wrong_at_the_end": 2, "right_keys": 22, "hidden": 2,
                     "hidden_at_the_end": 2, "not_read": 1},
        }, cells["all words"])
        self.assertEqual({
            "touched": {"words": 2, "written_wrong": 1, "compared": 1, "presses": 4, "right_keys": 4},
            "read": {"words": 2, "written_wrong": 2, "compared": 1, "presses": 4, "wrong": 1, "wrong_at_the_end": 1,
                     "right_keys": 4, "hidden": 1, "hidden_at_the_end": 1},
        }, cells["in no list"])

    def test_the_time_of_a_decision_and_of_a_letter(self):
        self.phone.open().type("cat do ")
        judged = self.judged("cat", "do")
        for word, times in zip(judged, ([300.0, 400.0, 90.0, 50.0, 60.0], [200.0, 500.0, 80.0, 70.0])):
            word.answer["times"] = times
        self.assertEqual({"Space": (300.0, 300.0), "the row": (500.0, 500.0), "a first letter": (90.0, 90.0),
                          "a further letter": (60.0, 70.0)},
                         {place: (took["middle"], took["longest"]) for place, took in replay.time_spent(judged).items()})

    def test_what_a_word_costs_that_space_gets_wrong(self):
        phone = self.phone.open()
        # Typed without Backspace: 100 ms from the last letter to Space, and 100 ms from there to the next letter.
        phone.type("cat dog ")
        # A tap 900 ms after the last letter, and 300 ms to the next letter: 1.0 s longer.
        phone.type("hosue").picks("hosue", "house", wait=900).type("i", step=300).type("n ")
        # Noticed after Space, and again after the first new attempt: 16 keys, 100 ms each.
        phone.type("sta ", offered=["sat"]).type("<<<<sst <<<<sat ")
        # Fixed before Space: 2 more presses than the 400 ms of a word of three letters.
        phone.type("rub<n ")
        # Repairs of words that Space writes right by itself say nothing.
        phone.type("keybord").picks("keybord", "keyboard", wait=5000).type("kno ", offered=["know"]).type("<<<<know ", step=900)
        phone.type("rst<<at ", step=900)
        judged = self.judged("cat", "dog", ("hosue", ["house"]), "in", "sta", "rub", "keyboard", "know", "rat")
        prices = replay.repair_prices(self.typist.messages, judged, replay.judge(judged))["QWERTY"]
        self.assertEqual({"seconds": 1.0, "range": [1.0, 1.0], "count": 1}, prices["tap"])
        self.assertEqual({"seconds": 1.6, "range": [1.6, 1.6], "count": 1}, prices["again"])
        self.assertEqual({"seconds": 0.2, "range": [0.2, 0.2], "count": 1}, prices["inside"])
        # The meant word was offered twice: tapped once, and not seen once. By chance it could be always or never.
        self.assertEqual({"seconds": 1.3, "range": [1.0, 1.6], "tap": 1, "again": 1}, prices["offered"])
        # Of nine words, one is to be fixed with the meant one offered, and two without.
        self.assertEqual(round(100 * (1.3 + 2 * 1.6) / 9, 2), prices["for_100_words"]["seconds"])

    def test_the_range_of_a_price_is_that_of_new_draws(self):
        ranges = [replay.with_ranges({"before the tap": [0.8], "after the tap": [0.2], "inside": [], "offered": ["again"], "to_fix": ["again"] * 5 + ["nothing"] * 95,
                                      "again": [float(i % 25 + 1) for i in range(count)]}) for count in (25, 2500)]
        for wide, narrow in ((ranges[0][name], ranges[1][name]) for name in ("again", "offered")):
            self.assertEqual((13.0, 13.0), (wide["seconds"], narrow["seconds"]))
            # Half of 25 draws lie below the 8th value in 1 of 36 cases, and below the 7th in 1 of 120.
            self.assertTrue(7 <= wide["range"][0] <= 9 and 17 <= wide["range"][1] <= 19, wide)
            self.assertTrue(12 <= narrow["range"][0] <= 13 <= narrow["range"][1] <= 14, narrow)
        # The number of words to fix is a matter of chance too: 5 of 100 can be 1 to 10.
        low, high = ranges[1]["for_100_words"]["range"]
        self.assertTrue(13 <= low <= 26 and 117 <= high <= 143, (low, high))

    def test_every_letter_is_accounted_for(self):
        self.phone.open().type("cat sta <<<<sat ").type("gone <<<<<").pauses().type("yes\nno")
        cases = self.rebuild()
        covered = replay.coverage(self.typist.messages[0].words, cases, self.left_out, self.typist.unfinished, self.recording.left_out)
        self.assertEqual({"judged": 6, "new attempts": 3, "left out": 7, "never ended as a word": 2}, dict(covered["letters"]))
        self.assertEqual({"deleted and not typed again": 1, "ended by Enter": 1}, dict(covered["words_left_out"]))
        self.assertEqual({"the field was left without a Space behind it": 1}, dict(covered["attempts_left_out"]))


class RunTest(RecordingTest):
    writes = {}  # what the app makes of a word; any other stays as typed
    marks = {}  # what its row of suggestions marks, where that is not what it writes
    reads = {}  # the strings that it shows while the word is typed, where they are not the letters touched
    verdicts = {}  # how its rule decides, where that is asked for
    names, weighs = [], {}  # the kinds of evidence, and the words that a typed one could mean with theirs and their leads

    def run_script(self, *args):
        """Runs the script; returns (exit code, printed text)."""
        self.questions = []

        def answers(path):
            lines = [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines()]
            self.questions = [typed for group in lines[1:] for typed in group["typed"]]
            return replay.Answers({q["id"]: {
                "written": self.writes.get(q["word"], q["word"]), "marked": self.marks.get(q["word"], self.writes.get(q["word"])),
                "read": self.reads.get(q["word"], [q["word"][:i + 1] for i in range(len(q["word"]))]),
                "writtenAsRead": self.writes.get(q["word"], q["word"]), "estimates": [0.1, 0.0],
                "row": [], "known": True, "previous": "", "verdict": self.verdicts.get(q["word"]),
                "centers": [[0, 0]] * 26, "candidates": list(self.weighs.get(q["word"], {})),
                "evidence": [value for values in self.weighs.get(q["word"], {}).values() for value in values[:-1]],
                "leads": [values[-1] for values in self.weighs.get(q["word"], {}).values()]}
                for q in self.questions}, self.names, ["general word", "known word"])

        printed = io.StringIO()
        with (mock.patch.object(replay, "run_kotlin", answers),
              mock.patch.object(sys, "argv", ["replay-space.py", "--phone-db", str(self.phone.path), "--pc-db", str(self.pc),
                                              "--private-dir", str(self.private), *map(str, args)]),
              contextlib.redirect_stdout(printed), contextlib.redirect_stderr(printed)):
            return replay.main(), printed.getvalue()

    def two_days(self):
        self.phone.open().type("glimmerbox sta <<<<sat ")
        self.phone.open(at=START + 24 * HOUR).type("wobblefish ")
        self.phone.close()

    def words(self, *args):
        """The lines that --candidates writes."""
        path = self.folder / "words.jsonl"
        self.run_script(*args, "--candidates", path)
        return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


class WholeRunTest(RunTest):
    def test_the_period_is_that_of_the_words(self):
        self.two_days()
        for period, words in (((), ["glimmerbox", "sta", "wobblefish"]), (("--since", "2026-12-21"), ["wobblefish"]),
                              (("--until", "2026-12-21"), ["glimmerbox", "sta"])):
            self.assertEqual(words, [word["typed"] for word in self.words(*period, "--json", self.folder / "counts.json")])
            # What a repair costs comes from the whole recording, so that two periods are weighed alike.
            counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
            self.assertEqual(1, counts["repairs"]["QWERTY"]["again"]["count"])
        self.assertEqual((1, "No words typed in this period.\n"), self.run_script("--since", "2026-12-25"))

    def test_a_layout_family_can_have_a_period_of_its_own(self):
        for day, (layout, word) in enumerate((("qwerty_classic", "one"), ("compact_16_astra", "two"),
                                              ("qwerty_classic", "three"), ("compact_16_astra", "four"))):
            self.phone.open(at=START + day * 24 * HOUR, layout=layout).type(word + " bu")  # `bu` never ends as a word
        self.phone.close()
        for args, words in (
            ((), ["one", "two", "three", "four"]),
            (("--since", "2026-12-22"), ["three", "four"]),
            (("--since", "2026-12-22", "--since", "ten keys=2026-12-20"), ["two", "three", "four"]),
            (("--until", "ten keys=2026-12-22"), ["one", "two", "three"]),
        ):
            with self.subTest(args):
                self.assertEqual(words, [word["typed"] for word in self.words(*args, "--json", self.folder / "counts.json")])
                covered = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["coverage"]
                self.assertEqual({"judged": len(words)}, covered["words"])
                self.assertEqual({"the field was left without a Space behind it": len(words)}, covered["attempts_left_out"])
        _, printed = self.run_script("--until", "ten keys=2026-12-22")
        self.assertIn("QWERTY, typed from 2026-12-20 to 2026-12-22\n", printed)
        self.assertIn("ten keys, typed from 2026-12-21 to 2026-12-21\n", printed)
        with self.assertRaises(SystemExit):
            self.run_script("--since", "Dvorak=2026-12-22")

    def test_the_report_says_what_the_keyboard_knew(self):
        self.two_days()
        _, printed = self.run_script()
        for line in ("no sent mail: none is fetched that the import can read", "no overrides.json",
                     "not the words and names saved or ignored on the phone: --phone-words is not given"):
            self.assertIn(f"\n  {line}\n", printed)
        self.has_sent((START + HOUR, "The first."), (START + 25 * HOUR, "The second."), (None, "The third."))
        self.decides_at(START + 12 * HOUR, "zorblat")
        with contextlib.closing(sqlite3.connect(self.folder / "words.db")) as con:
            for table in ("custom_words", "contact_names"):
                con.execute(f"CREATE TABLE {table}(created_at_ms, display)")
                con.execute(f"INSERT INTO {table} VALUES (?, 'Quorl')", (START,))
            con.execute("CREATE TABLE ignored_words(created_at_ms, word_lower)")
            con.execute("INSERT INTO ignored_words VALUES (?, 'zorp')", (START,))
            con.commit()
        _, printed = self.run_script("--phone-words", self.folder / "words.db", "--json", self.folder / "counts.json")
        for line in ("1 sent mails, each from when it was sent. 1 without a time are left out",
                     "overrides.json from its last change on, 2026-12-20 21:00: for 1 of the words. When its entries were made "
                     "is not recorded", "3 words and names saved or ignored on the phone, each from then on"):
            self.assertIn(f"\n  {line}\n", printed)
        known = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["known"]
        self.assertEqual((1, 1, 3), (known["mail"]["messages_used"], known["words_with_overrides"], known["saved_on_phone"]))

    def test_the_report_says_on_what_it_rests(self):
        self.phone.open().type("one two ")
        self.phone.open(layout="compact_16_astra").type("three ")
        self.phone.open(app_package=replay.word_evidence.OWN_PACKAGE).type("four ")
        self.phone.open(git_ref="before the rule", build=190).type("five ")
        self.phone.open(layout="merge_06").type("six ", down_x=None)
        self.phone.close()
        _, printed = self.run_script("--json", self.folder / "counts.json")
        # Only a build with the same rule can be compared.
        self.assertIn("  build 200: the same for 3 of 3 words (100.0%; 2 on QWERTY, 1 on ten keys). ", printed)
        self.assertNotIn("build 190", printed)
        self.assertIn("\nNot counted: 1 sessions of the whole recording (1 practice in the keyboard's own app).\n", printed)
        covered = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["coverage"]
        self.assertEqual({"the width of its layout is not recorded": 1}, covered["words_left_out"])

    def test_words_that_the_build_decided_otherwise_are_not_compared(self):
        self.phone.open().type("one ").pauses("one bird").type(" ")  # "bird" was pasted, or the app put it in
        self.phone.open(auto_correct_enabled=0).type("two three ")
        self.phone.open(auto_correct_enabled=0, git_ref="before the rule", build=190).type("four ")
        self.phone.close()
        _, printed = self.run_script("--json", self.folder / "counts.json")
        self.assertIn("  build 200: the same for 1 of 1 words (100.0%; 1 on QWERTY). ", printed)
        self.assertIn("\n  3 words of such builds are not compared: 2 corrections were switched off, 1 how some of its letters came "
                      "into the text is not recorded\n", printed)
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        self.assertEqual({"corrections were switched off": 2, "how some of its letters came into the text is not recorded": 1},
                         counts["not_compared"])

    def test_the_report_says_how_near_the_replay_is_to_the_phone(self):
        self.verdicts = {"teh": verdict("teh", "the", 2.75), "hosue": verdict("hosue", "house", 0.5)}
        self.phone.open().type("teh").type(" ", **recorded_as("teh", "the", 2.5))
        self.phone.type("hosue").picks("hosue", "house", **recorded_as("hosue", "house", 2.5)).type("dog ")
        self.phone.open(git_ref="before the rule", build=190).type("teh ")
        self.phone.close()
        _, printed = self.run_script("--json", self.folder / "counts.json")
        # The tapped word is weighed like the others, but Space did not write it.
        self.assertIn("  build 200: the same for 2 of 2 words (100.0%; 2 on QWERTY). ", printed)
        self.assertIn("\n  The phone recorded how the rule weighed 2 words, 2 of them by the version replayed here. For 2 of these the "
                      "likeliest other word is the same, and its margin is at most 0.25 off for half of them and at most 2.00 for "
                      "95%\n", printed)
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        self.assertEqual({"recorded": 2, "by_this_version": 2, "same_other_word": 2, "margin_off": {"50%": 0.25, "95%": 2.0}},
                         counts["verdicts"])

    def test_the_row_is_held_against_what_space_writes(self):
        self.phone.open().type("teh cta kno ok ")
        self.phone.close()
        # The row marks one word where Space writes another, and one where Space leaves the letters.
        self.writes, self.marks = {"teh": "the", "cta": "cat"}, {"cta": "act", "kno": "know"}
        _, printed = self.run_script("--json", self.folder / "counts.json")
        self.assertIn("\nThe row of suggestions marks what Space writes for 2 of 4 words (50.0%); Space changes 2 of them.\n", printed)
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        self.assertEqual({"words": 4, "changed": 2, "alike": 2}, counts["row_and_space"])

    def test_the_letters_on_the_screen_are_reported(self):
        self.phone.open().type("pver cat ")
        self.phone.close()
        self.writes, self.reads = {"pver": "over"}, {"pver": ["p", "ov", "ove", "over"]}
        truth = self.folder / "truth.jsonl"
        pver = next(word for word in self.words() if word["typed"] == "pver")
        truth.write_text(json.dumps({**{name: pver[name] for name in ("session", "ts", "typed")}, "accepted": ["over"], "kind": "slip"}) + "\n",
                         encoding="utf-8")
        _, printed = self.run_script("--truth", truth, "--json", self.folder / "counts.json")
        lines = [" ".join(line.split()) for line in printed.splitlines()]
        for line in ("QWERTY all words: in no list:", "touched read touched read", "wrong letters after a press 57.1% 14.3% - -",
                     "wrong letters at the end of a word 50.0% 0.0% - -", "letters that stood there change 0.0% 14.3% - -",
                     "Space mends a wrong word 1 0 0 0"):
            self.assertIn(line, lines)
        self.assertNotIn("ten keys all words: in no list:", lines)
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        self.assertEqual([4, 1], [counts["on_screen"]["QWERTY"]["all words"][way]["wrong"] for way in ("touched", "read")])

    def test_the_counts_hold_no_typed_text(self):
        self.two_days()
        code, printed = self.run_script("--json", self.folder / "counts.json")
        text = (self.folder / "counts.json").read_text(encoding="utf-8")
        counts = json.loads(text)
        self.assertEqual({"words": 2, "written": 2, "with_its_capitals": 2, "offered": 2, "typed_right": 2,
                          "known_and_right": 2}, {k: n for k, n in counts["classes"]["QWERTY"]["kept"].items() if n})
        # The new attempt is no word of its own to judge, but its Space is compared.
        self.assertEqual({"words": 4, "QWERTY": 4, "same": 4}, {k: n for k, n in counts["agreement"]["200"].items() if n})
        for word in ("glimmerbox", "wobblefish", "sta", "sat"):
            self.assertNotRegex(printed + text, rf"\b{word}\b")

    def test_the_words_come_with_what_was_weighed(self):
        self.two_days()
        self.names = ["touch", "odds", "typed"]
        self.weighs = {"sta": {"sta": [-1.0, -30.0, 1.0, 0.0], "sat": [-2.0, -5.0, 0.0, 1.0]},
                       "wobblefish": {"wobblefish": [0.0, 0.0, 1.0, math.inf]}}
        rule = json.loads((SCRIPT_DIR.parent / replay.RULE).read_text(encoding="utf-8"))
        weight = rule["weights"]["one letter on each key"]
        words = {word["typed"]: word["candidates"] for word in self.words()}
        # Best first, only with the evidence there is, and with the lead that each needs over the typed one.
        self.assertEqual([("sat", 1.0, {"touch": -2.0, "odds": -5.0}), ("sta", 0.0, {"touch": -1.0, "odds": -30.0, "typed": 1.0})],
                         [(word["word"], word["lead"], word["evidence"]) for word in words["sta"]])
        for number, word in zip((-2 * weight["touch"] - 5 * weight["odds"], -weight["touch"] - 30 * weight["odds"] + weight["typed"]), words["sta"]):
            self.assertAlmostEqual(number, word["number"], delta=0.001)
        self.assertEqual([None], [word["lead"] for word in words["wobblefish"]], "this one never stays")
        self.assertEqual([], words["glimmerbox"])

    def test_the_words_come_with_the_letters_on_the_screen(self):
        self.two_days()
        self.writes, self.reads = {"sta": "sat"}, {"sta": ["s", "sr", "sra"]}
        words = {word["typed"]: (word["read"], word["written_as_read"]) for word in self.words()}
        self.assertEqual((["s", "sr", "sra"], "sat"), words["sta"])

    def test_the_words_go_only_to_a_private_file_outside_git(self):
        self.two_days()
        folder = self.folder / "private"
        self.run_script("--json", folder / "counts.json", "--candidates", folder / "words.jsonl")
        lines = [json.loads(line) for line in (folder / "words.jsonl").read_text(encoding="utf-8").splitlines()]
        self.assertEqual(["glimmerbox", "sat", "wobblefish"], [line["meant"] for line in lines])
        self.assertEqual((0o700, 0o600), (folder.stat().st_mode & 0o777, (folder / "words.jsonl").stat().st_mode & 0o777))
        subprocess.run(["git", "init", "-q", str(self.folder / "copy")], check=True)
        for inside in (self.folder / "copy/words.jsonl", self.folder / "copy/new/folder/words.jsonl"):
            with self.assertRaises(SystemExit):
                self.run_script("--candidates", inside)
            self.assertFalse(inside.parent.exists() and inside.exists())


class TheWordsThatWereMeantTest(RunTest):
    """--truth: a file by someone who read the words."""

    def truth(self, **by_typed):
        """A file with these answers, for the words as --candidates names them; `None` stands for unclear."""
        words = {word["typed"]: word for word in self.words()}
        path = self.folder / "truth.jsonl"
        path.write_text("".join(json.dumps({
            "session": words[typed]["session"], "ts": words[typed]["ts"], "typed": typed, "accepted": accepted or [],
            "kind": "slip" if accepted else "unclear"}) + "\n" for typed, accepted in by_typed.items()), encoding="utf-8")
        return path

    def test_the_file_goes_before_what_stood_there_in_the_end(self):
        self.two_days()
        truth = self.truth(wobblefish=["wobble-fish", "wabblefish"], sta=["sat", "Sta"], glimmerbox=None)
        with truth.open("a", encoding="utf-8") as more:
            more.write(json.dumps({"session": 1, "ts": 5, "typed": "zorp", "accepted": ["zorb"], "kind": "slip"}) + "\n")
        _, printed = self.run_script("--truth", truth, "--json", self.folder / "counts.json")
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))
        classes = {kind: {name: n for name, n in cell.items() if n} for kind, cell in counts["classes"]["QWERTY"].items() if cell}
        self.assertEqual({"kept": {"words": 1, "to_fix": 1},  # Space left a mistake, and nobody corrected it
                          "fixed_after": {"words": 1, "written": 1, "offered": 1, "typed_right": 1, "known_and_right": 1}}, classes)
        self.assertEqual({"by_file": {"slip": 2}, "by_final_text": 0, "lines_without_a_word": 1}, counts["judged"])
        self.assertEqual(1, counts["coverage"]["words_left_out"]["unclear, says the file of meant words"])
        self.assertIn("2 words are judged by the file of meant words (2 slip). 1 of its lines", printed)
        self.assertEqual([(["sat", "Sta"], "slip"), (["wobble-fish", "wabblefish"], "slip")],
                         [(word["accepted"], word["truth"]) for word in self.words("--truth", truth)])
        self.assertEqual([(["glimmerbox"], None), (["sat"], None), (["wobblefish"], None)],
                         [(word["accepted"], word["truth"]) for word in self.words()])

    def test_a_faulty_line_stops_the_run_and_is_named_without_its_word(self):
        word = {"session": 7, "ts": 8, "typed": "zorp", "accepted": ["zorb"], "kind": "slip"}
        for lines, message in (([word, {**word, "kind": "right"}], "line 2: this word has a line already"),
                               ([{**word, "kind": "typo"}], "session 7 at 8 needs a kind"),
                               ([{**word, "accepted": []}], "session 7 at 8 needs a kind")):
            path = self.folder / "truth.jsonl"
            path.write_text("".join(json.dumps(line) + "\n" for line in lines), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, message) as found:
                replay.read_truth(path)
            self.assertNotIn("zor", str(found.exception))


class TwoRunsTest(RunTest):
    """--against: another run on the same words."""

    def test_words_won_and_lost(self):
        self.phone.open().type("glimmerbox blorpt sta <<<<sat bitd <<<<<bird cta <<<<cat ")
        self.phone.open(at=START + 24 * HOUR).type("wobblefish ")
        self.phone.close()
        first = self.folder / "first.jsonl"
        self.writes = {"blorpt": "blorp", "bitd": "bite"}
        self.run_script("--candidates", first)
        self.writes = {"glimmerbox": "glimmer box", "sta": "sat", "bitd": "bits", "cta": "Cat"}
        code, printed = self.run_script("--against", first, "--json", self.folder / "counts.json",
                                        "--differing", self.folder / "private/differing.jsonl")
        counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["against"]
        classes = {kind: {name: n for name, n in cell.items() if n} for kind, cell in counts["classes"]["QWERTY"].items() if cell}
        self.assertEqual({
            # One word that was right is changed only now, another only then.
            "kept": {"words": 3, "written_differently": 2, "typed_right_won": 1, "typed_right_lost": 1},
            # Two mistakes are corrected now, and one word is wrong in both runs.
            "fixed_after": {"words": 3, "written_differently": 3, "mistake_won": 2}}, classes)
        self.assertEqual({"typed right": 1.0, "mistakes": 0.5, "together": 0.625}, counts["p"]["QWERTY"])
        self.assertEqual({"QWERTY": counts["p"]["QWERTY"], "all layouts": counts["p"]["QWERTY"]}, counts["p"])
        self.assertIn("Against first.jsonl: 6 words are in both runs, 0 only in this one, 0 only in that one. 5 are written "
                      "differently; 0 were put to Space", printed)
        self.assertIn("typed right 1 won, 1 lost (p = 1); mistakes 2 won, 0 lost (p = 0.5); together 3 won, 1 lost (p = 0.62)", printed)
        self.assertNotRegex(printed, "glimmer|blorp|sta |bit|wobble")

        path = self.folder / "private/differing.jsonl"
        self.assertEqual((0o700, 0o600), (path.parent.stat().st_mode & 0o777, path.stat().st_mode & 0o777))
        lines = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
        self.assertEqual([("glimmerbox", "lost", True, "glimmer box", "glimmerbox"), ("blorpt", "won", True, "blorpt", "blorp"),
                          ("sta", "won", False, "sat", "sta"), ("bitd", "both wrong", False, "bits", "bite"),
                          ("cta", "won", False, "Cat", "cta")],
                         [tuple(line[part] for part in ("typed", "result", "typed_right", "written", "written_there")) for line in lines])
        words = {word["typed"]: word for word in map(json.loads, first.read_text(encoding="utf-8").splitlines())}
        for line in lines:
            self.assertEqual([words[line["typed"]][part] for part in ("session", "ts")], [line["session"], line["ts"]])

    def test_only_the_same_words_are_compared(self):
        self.two_days()
        first = self.folder / "first.jsonl"
        self.run_script("--candidates", first)
        rows = [json.loads(line) for line in first.read_text(encoding="utf-8").splitlines()]
        glimmerbox, sta, wobblefish = rows

        def compared(rows, *args):
            first.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")
            self.run_script("--against", first, "--json", self.folder / "counts.json", *args)
            counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["against"]
            cells = counts["classes"]["QWERTY"].values()
            return tuple(sum(cell.get(name, 0) for cell in cells) for name in ("words", "asked_differently")) + (
                counts["only_here"], counts["only_there"])

        self.assertEqual((3, 0, 0, 0), compared(rows))
        # The time belongs to the word: the same letters at another moment are another word.
        self.assertEqual((2, 0, 1, 1), compared([{**glimmerbox, "ts": glimmerbox["ts"] + 1}, sta, wobblefish]))
        self.assertEqual((2, 1, 1, 0), compared([{**glimmerbox, "before": "a glimmerbox"}, sta]))
        # Which letters were to stay counts only for the word that they are.
        self.assertEqual((3, 1, 0, 0), compared([{**glimmerbox, "taken_back": ["glimmerbox"]}, {**sta, "taken_back": ["cta"]}, wobblefish]))
        # Neither the words of another time nor those that are unclear are missing here.
        self.assertEqual((1, 0, 0, 0), compared(rows, "--since", "2026-12-21"))
        truth = self.folder / "truth.jsonl"
        truth.write_text(json.dumps({**sta, "kind": "unclear"}) + "\n", encoding="utf-8")
        self.assertEqual((2, 0, 0, 0), compared(rows, "--truth", truth))

    def test_both_runs_are_judged_by_the_same_words(self):
        self.two_days()
        first, truth = self.folder / "first.jsonl", self.folder / "truth.jsonl"
        self.run_script("--candidates", first)
        word = next(w for w in map(json.loads, first.read_text(encoding="utf-8").splitlines()) if w["typed"] == "wobblefish")
        truth.write_text(json.dumps({**word, "accepted": ["wobble fish"], "kind": "slip"}) + "\n", encoding="utf-8")
        self.writes = {"wobblefish": "wobble fish"}
        for args, name in (((), "typed_right_lost"), (("--truth", truth), "mistake_won")):
            self.run_script("--against", first, "--json", self.folder / "counts.json", *args)
            counts = json.loads((self.folder / "counts.json").read_text(encoding="utf-8"))["against"]
            self.assertEqual({"words": 2, "asked_differently": 0, "written_differently": 1, name: 1},
                             counts["classes"]["QWERTY"]["kept"])

    def test_the_exact_test(self):
        for won, lost, chance in ((0, 0, 1), (4, 4, 1), (5, 0, 2 / 32), (1, 9, 22 / 1024), (7, 3, 352 / 1024), (3, 7, 352 / 1024)):
            self.assertEqual(chance, replay.by_chance(won, lost))

    def test_the_differing_words_need_another_run_and_a_private_file(self):
        self.two_days()
        self.run_script("--candidates", self.folder / "first.jsonl")
        subprocess.run(["git", "init", "-q", str(self.folder / "copy")], check=True)
        for args in (("--differing", self.folder / "differing.jsonl"),
                     ("--against", self.folder / "first.jsonl", "--differing", self.folder / "copy/differing.jsonl")):
            with self.assertRaises(SystemExit):
                self.run_script(*args)
            self.assertFalse(args[-1].exists())


if __name__ == "__main__":
    unittest.main()
