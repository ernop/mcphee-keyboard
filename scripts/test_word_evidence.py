#!/usr/bin/env python3
"""Tests for scripts/word_evidence.py: which text of the phone's recordings the writer entered. Synthetic data only."""

import re
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import word_evidence  # noqa: E402

SERVICE = SCRIPT_DIR.parent / "app/src/main/java/com/fuseki/mcpheekeyboard/KeyboardService.kt"


def presses(text):
    """The key events of typing `text`: Space and Enter as the app records them, the rest as taps."""
    return [("enter", "") if ch == "\n" else ("boundary", ch) if ch in " .,!?" else ("tap", ch) for ch in text]


class PhoneDb:
    """A stand-in for the pulled database with the columns `word_evidence` reads."""

    def __init__(self, path, schema=9):
        self.path = Path(path)
        self.con = sqlite3.connect(path)
        v9 = ", entered_text TEXT, start_text_len INTEGER, entered_text_basis TEXT, content_withheld TEXT"
        self.con.executescript(f"""
            CREATE TABLE typing_sessions(id INTEGER PRIMARY KEY, started_at_ms INTEGER, ended_at_ms INTEGER,
                app_package TEXT, session_origin TEXT, input_type INTEGER, auto_cap_enabled INTEGER,
                final_text TEXT{v9 if schema >= 9 else ''});
            CREATE TABLE key_events(id INTEGER PRIMARY KEY, session_id INTEGER, ts_ms INTEGER, event_type TEXT,
                key_label TEXT);
            CREATE TABLE correction_events(id INTEGER PRIMARY KEY, session_id INTEGER, ts_ms INTEGER, kind TEXT,
                before_word TEXT, after_word TEXT, outcome TEXT);
            CREATE TABLE ui_events(id INTEGER PRIMARY KEY, session_id INTEGER, ts_ms INTEGER, control_id TEXT,
                action TEXT, outcome TEXT);
        """)

    def session(self, final_text, events=(), package="com.example.notes", origin="organic", **v9):
        """Adds a session. An event is (key event, label), (correction, before, after[, outcome]) or
        ("ui", control, action, outcome); each comes one millisecond after the one before."""
        start = 1_000_000 * (1 + self.con.execute("SELECT count(*) FROM typing_sessions").fetchone()[0])
        row = {"started_at_ms": start, "ended_at_ms": start + 1000, "app_package": package, "session_origin": origin,
               "input_type": 1, "auto_cap_enabled": 1, "final_text": final_text, **v9}
        sid = self.con.execute(
            f"INSERT INTO typing_sessions({', '.join(row)}) VALUES ({', '.join('?' * len(row))})",
            tuple(row.values())).lastrowid
        for ts, event in enumerate(events, start):
            if event[0] == "ui":
                self.con.execute("INSERT INTO ui_events(session_id, ts_ms, control_id, action, outcome) "
                                 "VALUES (?, ?, ?, ?, ?)", (sid, ts, *event[1:]))
            elif len(event) == 2:
                self.con.execute("INSERT INTO key_events(session_id, ts_ms, event_type, key_label) "
                                 "VALUES (?, ?, ?, ?)", (sid, ts, *event))
            else:
                self.con.execute("INSERT INTO correction_events(session_id, ts_ms, kind, before_word, after_word, "
                                 "outcome) VALUES (?, ?, ?, ?, ?, ?)", (sid, ts, *(*event, "applied")[:4]))
        self.con.commit()
        return sid


class SessionTextsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)

    def db(self, schema=9):
        db = PhoneDb(f"{self.tmp.name}/v{schema}.db", schema)
        self.addCleanup(db.con.close)
        return db

    def judge(self, final_text, events=(), schema=8, **session):
        """(text, reason it is left out) of one session."""
        with tempfile.TemporaryDirectory() as folder:
            db = PhoneDb(f"{folder}/one.db", schema)
            db.session(final_text, events, **session)
            db.con.close()
            (found,) = word_evidence.session_texts(db.path)
        return found.text, found.left_out

    def test_a_measured_session_gives_the_entered_text_and_nothing_that_was_there(self):
        db = self.db()
        db.session("a long note from last week and two words", presses("two words"),
                   entered_text="two words", start_text_len=30, entered_text_basis="measured")
        # Measured text counts even when the recorded presses would not account for it, as after a paste.
        db.session("pasted words", [("ui", "utility_paste", "paste", "applied")],
                   entered_text="pasted words", start_text_len=0, entered_text_basis="measured")
        found = word_evidence.session_texts(db.path)
        self.assertEqual(["two words", "pasted words"], [s.text for s in found])
        self.assertEqual([None, None], [s.left_out for s in found])
        self.assertEqual([2, 2], [s.words for s in found])

    def test_a_session_whose_text_is_unknown_or_withheld_is_left_out_with_its_reason(self):
        db = self.db()
        db.session("typed here", presses("typed here"), entered_text_basis="unknown:field_unreadable")
        db.session(None, presses("typed here"), entered_text_basis="unknown:field_unreadable")
        db.session(None, content_withheld="password")
        found = word_evidence.session_texts(db.path)
        self.assertEqual([None] * 3, [s.text for s in found])
        self.assertEqual(["entered text unknown:field_unreadable", "entered text unknown:field_unreadable",
                          "content not stored (password)"], [s.left_out for s in found])
        # Words that were not stored are unknown, not zero.
        self.assertEqual([2, None, None], [s.words for s in found])

    def test_before_v9_a_text_counts_up_to_exactly_the_length_its_events_account_for(self):
        typed = presses("hello there")
        self.assertEqual(("hello there", None), self.judge("hello there", typed))
        self.assertEqual((None, "longer than the recorded events account for"), self.judge("hello there!", typed))
        # White space at the ends does not count: some editors add it on their own.
        self.assertEqual(("hello there\n", None), self.judge("hello there\n", typed))
        # A shorter text is the writer's too: part of it was sent or deleted by the app.
        self.assertEqual(("there", None), self.judge("there", typed))

    def test_a_reopened_document_is_left_out_whole(self):
        document = "words that were already there " * 200
        self.assertEqual((None, "longer than the recorded events account for"),
                         self.judge(document + "and one more", presses("and one more")))

    def test_deleted_characters_do_not_account_for_text(self):
        gone = presses("hello") + [("backspace", "")] * 5
        self.assertEqual("longer than the recorded events account for", self.judge("hello", gone)[1])
        self.assertEqual("hello", self.judge("hello", gone + presses("hello"))[0])
        # Deleting what was there before does not take away from what is typed afterwards.
        self.assertEqual("new", self.judge("new", [("backspace", "")] * 50 + presses("new"))[0])
        self.assertEqual("new", self.judge("new", [("forward_delete", "")] * 50 + presses("new"))[0])

    def test_every_way_of_entering_text_accounts_for_its_length(self):
        # An automatic correction that makes the word longer, and one taken back with Backspace.
        self.assertEqual("because ", self.judge("because ", [*presses("becuse"), ("auto_correct", "becuse", "because"),
                                                              ("boundary", " ")])[0])
        taken_back = [*presses("teh"), ("auto_correct", "teh", "then"), ("boundary", " "), ("backspace", ""),
                      ("auto_correct_reverted", "then", "teh")]
        self.assertEqual("teh", self.judge("teh", taken_back)[0])
        self.assertEqual("longer than the recorded events account for", self.judge("then", taken_back)[1])
        # A tapped suggestion with the space the keyboard adds, before the next word.
        self.assertEqual("keyboard a", self.judge("keyboard a", [
            *presses("key"), ("tap_suggestion_accepted", "key", "keyboard"), *presses("a")])[0])
        # Swiped words with the space in front of the second one.
        self.assertEqual("good morning", self.judge("good morning", [
            ("swipe", "good"), ("swipe_commit", None, "good"), ("swipe", "morning"),
            ("swipe_commit", "good", "morning")])[0])
        # Dictated text, and a predicted word: the word before it is only its context.
        self.assertEqual("we met at noon", self.judge("we met at noon", [
            *presses("we "), ("voice_commit", "we", "met at noon")])[0])
        self.assertEqual("see you", self.judge("see you", [*presses("see "), ("next_word_accepted", "see", "you")])[0])
        # A line break, and characters chosen explicitly via long-press popup, merged-key flick, or literal QWERTY.
        self.assertEqual(
            "a\nb\u00e9cx",
            self.judge("a\nb\u00e9cx", [*presses("a\nb"), ("long_press", "\u00e9"), ("literal_flick", "c"), ("literal_qwerty", "x")])[0],
        )

    def test_a_correction_that_was_not_applied_accounts_for_nothing(self):
        aborted = [*presses("becuse"), ("backward_fix_accepted", "becuse", "because", "aborted")]
        self.assertEqual("longer than the recorded events account for", self.judge("because", aborted)[1])
        self.assertEqual("because", self.judge("because", [*aborted[:-1], (*aborted[-1][:3], "unverified")])[0])

    def test_text_of_unrecorded_length_leaves_the_session_out(self):
        reason = "text of unrecorded length was put in"
        for event in (("clip_paste", None), ("ui", "utility_paste", "paste", "dispatched"),
                      ("ui", "active_strip_snippet", "accept", "applied"),
                      ("ui", "strip_writer_return", "auto_apply", "applied"), ("ai_replace", "shorten", "a-model"),
                      ("fix_all_accepted", "2w/0s", "ok then"), ("edit_undone", None, None)):
            with self.subTest(event=event):
                self.assertEqual((None, reason), self.judge("ok then", [*presses("ok then"), event]))
        # A paste that failed put nothing in, and neither a panel nor a moved caret is text.
        for event in (("ui", "utility_paste", "paste", "aborted"), ("ui", "strip_clip", "open", "applied"),
                      *((report, None) for report in sorted(word_evidence.EDITOR_EVENTS))):
            with self.subTest(event=event):
                self.assertEqual(("ok then", None), self.judge("ok then", [*presses("ok then"), event]))

    def test_practice_and_this_apps_own_fields_are_left_out(self):
        typed = presses("quick brown")
        self.assertEqual((None, "typed in this app (trainer)"), self.judge("quick brown", typed, origin="trainer"))
        self.assertEqual((None, "typed in this app (playground)"),
                         self.judge("quick brown", typed, package=word_evidence.OWN_PACKAGE))
        self.assertEqual((None, "typed in this app (trainer)"), self.judge(
            "quick brown", typed, schema=9, origin="trainer", entered_text="quick brown", entered_text_basis="measured"))

    def test_number_fields_are_left_out_whoever_recorded_them(self):
        typed = presses("4111 1111")
        for input_type in (2, 0x2002, 3, 4):
            self.assertEqual((None, "typed in a number field"), self.judge("4111 1111", typed, input_type=input_type))
        # Since v9 the app stores nothing of them but this row.
        self.assertEqual((None, "content not stored (number)"),
                         self.judge(None, schema=9, input_type=2, content_withheld="number"))

    def test_sessions_in_which_nothing_was_entered_are_not_listed(self):
        db = self.db()
        db.session("", ())
        db.session(None, [("modifier", "Shift"), ("backspace", "")])
        db.session("an old note", (), entered_text="", start_text_len=11, entered_text_basis="measured")
        db.session("an old note", [("backspace", "")], entered_text_basis="unknown:session_not_closed")
        kept = db.session("", presses("sent"))
        found = word_evidence.session_texts(db.path)
        # Something typed whose text was not recorded is a gap to report, not nothing.
        self.assertEqual([(kept, None, "no text recorded", None)],
                         [(s.session_id, s.text, s.left_out, s.words) for s in found])

    def test_a_database_from_before_v9_reads_like_rows_without_the_new_values(self):
        found = []
        for schema in (8, 9):
            db = self.db(schema)
            db.session("hello", presses("hello"))
            db.session("an old note", presses("note"))
            found.append(word_evidence.session_texts(db.path))
        self.assertEqual(found[0], found[1])
        self.assertEqual(["hello", None], [s.text for s in found[0]])

    def test_the_coverage_states_what_was_used_and_what_was_left_out_and_why(self):
        db = self.db()
        for _ in range(2):
            db.session("two words", presses("two words"))
        db.session("an old note with more", presses("more"))
        db.session(None, content_withheld="password")
        sessions = word_evidence.session_texts(db.path)
        self.assertEqual({
            "used": {"sessions": 2, "words": 4},
            "left_out": {"longer than the recorded events account for": {"sessions": 1, "words": 5},
                         "content not stored (password)": {"sessions": 1, "words": None}},
        }, word_evidence.text_coverage(sessions))
        self.assertEqual("Phone text used: 2 sessions, 4 words. Left out:\n"
                         "  longer than the recorded events account for: 1 sessions, 5 words\n"
                         "  content not stored (password): 1 sessions, words not stored",
                         word_evidence.describe_coverage(sessions))

    def test_the_effect_of_every_recorded_event_on_the_text_is_listed(self):
        source = SERVICE.read_text(encoding="utf-8")

        def names(function: str, argument: str, elsewhere: dict[str, set[str]]) -> set[str]:
            """The names every call gives; `elsewhere` holds those of the expressions without a literal one."""
            found = set()
            for expression in re.findall(rf"(?<!fun ){function}\(\s*(?:{argument} = )?([^,]+),", source):
                here = set(re.findall(r'"([a-z_]+)"', expression)) or elsewhere.get(expression)
                self.assertTrue(here, f"{function} is called with names this test cannot read: {expression}")
                found |= here
            return found

        reverts = set(re.findall(r'revertKind(?:: String)? = "([a-z_]+)"', source))
        selections = set(re.findall(
            r'-> "([a-z_]+)"', source.split("val selectionEvent = when {", 1)[1].split("\n        }\n", 1)[0]))
        self.assertEqual(3, len(selections))
        kinds = names("recordCorrectionTelemetry", "kind", {"state.revertKind": reverts})
        # What ends a word: Enter, Space, and a mark, tapped or picked from the popup of a held key.
        word_ends = set(re.findall(r'"([a-z_]+)"', "".join(
            re.findall(r"eventType: String = ([^\n]+)", source) + re.findall(r"(?<!fun )commitMark\(([^\n]+)", source))))
        self.assertEqual({"enter", "boundary", "long_press"}, word_ends)
        field_typing = (SCRIPT_DIR.parent / "app/src/main/java/com/fuseki/mcpheekeyboard/suggest/FieldTyping.kt").read_text(encoding="utf-8")
        letter_origins = set(re.findall(r'\b[A-Z_]+\("([a-z_]+)"\)', field_typing.split("enum class LetterInputOrigin", 1)[1].split("}", 1)[0]))
        self.assertLessEqual({"tap", "long_press", "literal_flick", "literal_qwerty"}, letter_origins)
        events = names("recordKeyTelemetry", "eventType", {"selectionEvent": selections, "eventType": word_ends, "effectiveOrigin.eventType": letter_origins}) | letter_origins
        self.assertLessEqual(word_evidence.EDITOR_EVENTS, events)
        self.assertLess(20, len(kinds))
        self.assertLess(10, len(events))
        for kind in kinds:
            word_evidence.correction_length_change(kind, "before", "after")
        for event in events:
            word_evidence.key_length_change(event, "x")
        with self.assertRaises(ValueError):
            word_evidence.correction_length_change("a_kind_nobody_listed", "before", "after")
        with self.assertRaises(ValueError):
            word_evidence.key_length_change("an_event_nobody_listed", "x")

    def test_the_own_package_is_the_apps_id(self):
        gradle = (SCRIPT_DIR.parent / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn(f'applicationId = "{word_evidence.OWN_PACKAGE}"', gradle)

    def test_both_forms_of_the_rule_for_ordinary_typing_agree(self):
        db = self.db()
        for origin in ("organic", "trainer", "playground"):
            for package in ("com.example.notes", word_evidence.OWN_PACKAGE, None):
                db.session("hello", package=package, origin=origin)
        for number_field in (2, 0x2002, 3, 4, 0x24):
            db.session("4111", input_type=number_field)
        db.con.row_factory = sqlite3.Row
        columns = word_evidence._session_columns(db.con)
        ordinary = {row["id"] for row in db.con.execute(
            f"SELECT id FROM typing_sessions s WHERE {word_evidence.organic_session('s')}")}
        self.assertEqual({1, 3}, ordinary)
        self.assertEqual(ordinary, {row["id"] for row in db.con.execute("SELECT * FROM typing_sessions")
                                    if word_evidence.session_origin(row, columns) == "organic"})

    def test_corrections_made_in_practice_are_no_evidence_about_words(self):
        db = self.db()
        fix = ("tap_suggestion_accepted", "wrold", "world")
        db.session("world", [*presses("wrold"), fix])
        db.session("world", [*presses("wrold"), fix], origin="trainer")
        db.session("world", [*presses("wrold"), fix], package=word_evidence.OWN_PACKAGE)
        pc = f"{self.tmp.name}/pc.db"
        with sqlite3.connect(pc) as con:
            con.execute("CREATE TABLE edit_episodes(ts_us INTEGER, word_before_erase TEXT, retyped_word TEXT)")
            con.execute("INSERT INTO edit_episodes VALUES (7000999, 'Teh', 'the'), (8000000, 'walk', 'walking')")
        con.close()
        # Each correction says when it was made: 5 presses after its session began, or at 7 s.
        self.assertEqual([(7000, "teh"), (1_000_005, "wrold")], word_evidence.load_hand_corrections(pc, db.path))


if __name__ == "__main__":
    unittest.main()
