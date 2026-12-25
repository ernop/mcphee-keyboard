#!/usr/bin/env python3
"""Runs the phone's learning queries in real SQLite: whose typing may teach, and with which texts.

The SQL comes from LearningQueries.kt through eval/telemetry-schema/learning-queries.json
(LearningQueriesTest keeps the two equal).
"""
import json
import re
import sqlite3
import unittest

from test_telemetry_schema import NEWEST, SCHEMA_DIR, DatabaseTest

QUERIES = json.loads((SCHEMA_DIR / "learning-queries.json").read_text())

TEXT_FIELD = 0x20001
OWN_PACKAGE = "com.fuseki.mcpheekeyboard"
SPACE_KEY = -3


def insert(db, table, **values):
    """A row with [values]; other columns that must not be NULL get a neutral value."""
    for _, name, kind, notnull, default, key in db.execute(f"PRAGMA table_info({table})"):
        if notnull and default is None and not key:
            values.setdefault(name, 0 if kind in ("INTEGER", "REAL") else "")
    columns = ", ".join(values)
    return db.execute(
        f"INSERT INTO {table} ({columns}) VALUES ({', '.join('?' * len(values))})", tuple(values.values())
    ).lastrowid


class LearningQueriesTest(DatabaseTest):
    def setUp(self):
        self.db = self.create(NEWEST)

    def session(self, version=8, **values):
        return insert(self.db, "typing_sessions", **{
            "app_package": "org.example.chat", "input_type": TEXT_FIELD, "schema_version": version, **values})

    def draft(self, sid, text, **values):
        return insert(self.db, "draft_commits", session_id=sid, text=text, **{"trigger": "enter_send", **values})

    def correction(self, sid, kind, before, after, **values):
        return insert(self.db, "correction_events", session_id=sid, kind=kind, before_word=before, after_word=after, **values)

    def written(self, *columns):
        """The [columns] of every text the keyboard wrote other than by single presses, in the order the model gets them."""
        self.db.row_factory = sqlite3.Row
        rows = self.db.execute(QUERIES["written_texts"]).fetchall()
        self.db.row_factory = None
        return [tuple(row[column] for column in columns) for row in rows]

    def press(self, sid, **values):
        return insert(self.db, "key_events", session_id=sid, **{
            "event_type": "tap", "key_code": ord("a"), "meant_letter": "a", "geometry_id": "a board",
            "height_preset": "normal", "canonical_x": 1.0, "canonical_y": 2.5, "key_changed": 0, **values})

    def presses(self, query):
        """What the phone reads for one layout and height."""
        return self.db.execute(QUERIES[query], ("a board", "normal")).fetchall()

    def texts(self, *columns):
        """The [columns] of every text the model reads, in its order."""
        self.db.row_factory = sqlite3.Row
        rows = self.db.execute(QUERIES["field_texts"]).fetchall()
        self.db.row_factory = None
        if rows:
            # TelemetryStore reads them by their place.
            self.assertEqual(rows[0].keys(), ["session_id", "is_final", "row_id", "source", "text", "message_id",
                                              "input_type", "auto_cap_enabled", "qwerty_design"])
        return [tuple(row[column] for column in columns) for row in rows]

    def test_every_session_gives_its_drafts_and_then_its_final_text(self):
        expected = []
        for version in (None, 6, 8, 9):
            sid = self.session(version=version, final_text="second message")
            for text in ("first message", "second message"):
                self.draft(sid, text)
                expected.append((sid, "DRAFT_COMMIT", text))
            expected.append((sid, "SESSION_FINAL_TEXT", "second message"))
        self.session(version=9, final_text="")
        self.assertEqual(self.texts("session_id", "source", "text"), expected)

    def test_whether_the_entered_text_is_known_does_not_matter(self):
        # The keys say which words the keyboard wrote; WrittenWordsTest has that rule.
        known = self.session(version=9, final_text="quoted, see you", entered_text="see you",
                             entered_text_basis="measured")
        unknown = self.session(version=9, final_text="quoted, see you", entered_text_basis="unknown:not_separable")
        self.assertEqual(self.texts("session_id", "text"), [(known, "quoted, see you"), (unknown, "quoted, see you")])

    def test_a_text_comes_with_its_field_and_its_board(self):
        # The board tells a word from letters that are only the keys pressed.
        sid = self.session(final_text="see you", qwerty_design="compact_16_astra", auto_cap_enabled=1)
        self.draft(sid, "see you")
        self.assertEqual(self.texts("input_type", "auto_cap_enabled", "qwerty_design"),
                         [(TEXT_FIELD, 1, "compact_16_astra")] * 2)

    def test_an_old_closing_draft_has_the_sessions_message(self):
        sid = self.session(message_id="opened with", final_text="see you")
        self.draft(sid, "see you", trigger="session_close", message_id="closed with")
        self.draft(sid, "see you", trigger="enter_send", message_id="sent as")
        self.assertEqual(self.texts("source", "message_id"), [
            ("LEGACY_SESSION_CLOSE_DRAFT", "opened with"),
            ("DRAFT_COMMIT", "sent as"),
            ("SESSION_FINAL_TEXT", "opened with"),
        ])

    def test_a_withheld_session_teaches_nothing(self):
        self.session(version=9, content_withheld="no_learning")
        self.assertEqual(self.texts("text"), [])

    def test_practice_and_number_fields_teach_nothing(self):
        elsewhere = {
            "trainer": {"session_origin": "trainer"},
            "own app": {"app_package": OWN_PACKAGE},
            "number": {"input_type": 2},
            "number with a decimal point": {"input_type": 0x2002},
            "phone": {"input_type": 3},
            "date-time": {"input_type": 4},
        }
        for values in elsewhere.values():
            sid = self.session(final_text="4111", **values)
            self.draft(sid, "4111")
            self.correction(sid, "auto_correct", "4111", "4112")
        self.assertEqual(self.texts("text"), [])
        self.assertEqual(self.db.execute(QUERIES["corrections"]).fetchall(), [])
        # The condition of the queries for calibration, statistics and the words the keyboard wrote.
        organic = f"SELECT count(*) FROM typing_sessions s WHERE {QUERIES['organic_session']}"
        self.assertEqual(self.db.execute(organic).fetchone(), (0,))

    def test_what_the_keyboard_wrote_comes_in_the_order_written(self):
        # The clock went back, and the sessions, kinds and times are in other orders.
        later, earlier = self.session(), self.session()
        self.correction(earlier, "voice_commit", "met", "the store bricks", ts_ms=30, words_in_doubt="[1,2]",
                        context_before="we met ", context_after=" today")
        self.correction(later, "auto_correct", "teh", "the", ts_ms=20)
        self.correction(earlier, "tap_suggestion_accepted", "zor", "zorbix", ts_ms=10)
        self.correction(later, "voice_commit", None, "see you", ts_ms=5)
        self.assertEqual(self.written("session_id", "kind", "after_word", "words_in_doubt", "context_before", "context_after"), [
            (earlier, "voice_commit", "the store bricks", "[1,2]", "we met ", " today"),
            (later, "auto_correct", "the", None, None, None),
            (earlier, "tap_suggestion_accepted", "zorbix", None, None, None),
            (later, "voice_commit", "see you", None, None, None),
        ])

    def test_only_text_that_reached_an_ordinary_field_was_written(self):
        sid = self.session()
        self.correction(sid, "voice_commit", None, "kept", outcome=None)
        self.correction(sid, "voice_commit", None, "not seen in the field", outcome="unverified")
        self.correction(sid, "voice_commit", None, None)
        self.correction(sid, "fix_all_accepted", None, "start of everything")
        self.correction(self.session(input_type=2), "voice_commit", None, "forty two")
        self.correction(self.session(app_package=OWN_PACKAGE), "voice_commit", None, "practice")
        self.assertEqual(self.written("after_word"), [("kept",)])

    def test_ordinary_fields_teach_their_corrections(self):
        fields = ({}, {"app_package": None}, {"input_type": 0})
        for values in fields:
            sid = self.session(version=None, final_text="the", **values)
            self.correction(sid, "auto_correct", "teh", "the")
        self.correction(sid, "auto_correct", None, "the")
        self.assertEqual([row[1:3] for row in self.db.execute(QUERIES["corrections"])], [("teh", "the")] * len(fields))
        self.assertEqual(self.texts("text"), [("the",)] * len(fields))

    def test_a_correction_comes_with_its_session(self):
        first, second = self.session(), self.session()
        self.correction(second, "auto_correct", "gomr", "home")
        self.correction(first, "tap_suggestion_accepted", "gomr", "gomr")
        rows = self.db.execute(QUERIES["corrections"])
        # TelemetryStore reads them by their place.
        self.assertEqual(["kind", "before_word", "after_word", "operation_id", "target_operation_id", "outcome", "offered_json",
                          "chosen_rank", "ts_ms", "session_id"], [column[0] for column in rows.description])
        self.assertEqual([(second, "home"), (first, "gomr")], [(row[9], row[2]) for row in rows])

    def test_aim_points_are_learned_from_taps_with_a_known_letter_in_the_order_of_typing(self):
        first, second = self.session(), self.session()
        self.press(first, meant_letter="h", canonical_x=5.0)
        self.press(second, meant_letter="t", canonical_x=4.0)
        self.press(first, meant_letter="e", canonical_x=3.0)
        no_letter_press = {
            "not known": {"meant_letter": None},
            "another key": {"event_type": "boundary"},
            "no place": {"canonical_x": None, "canonical_y": None},
            "another board": {"geometry_id": "another board"},
            "before the boards were recorded": {"geometry_id": None},
            "another height": {"height_preset": "tall"},
        }
        for values in no_letter_press.values():
            self.press(first, **values)
        self.press(self.session(session_origin="trainer"))
        self.assertEqual(self.presses("letter_presses"), [
            (first, "h", 5.0, 2.5), (second, "t", 4.0, 2.5), (first, "e", 3.0, 2.5)])

    def test_the_reach_for_space_is_learned_from_every_space_on_the_board(self):
        space = {"event_type": "boundary", "key_code": SPACE_KEY, "meant_letter": None}
        sid = self.session()
        self.press(sid, **space, canonical_x=4.5)
        self.press(sid, **{**space, "key_code": ord(".")})
        self.press(sid, **space, geometry_id="another board")
        self.press(self.session(session_origin="playground"), **space)
        self.press(sid)
        self.assertEqual(self.presses("space_presses"), [(1, 4.5, 20.25)])
        self.press(sid, **space, canonical_x=5.5)
        self.assertEqual(self.presses("space_presses"), [(2, 10.0, 50.5)])

    def test_a_finger_that_came_from_another_key_says_nothing_about_the_one_it_ended_on(self):
        self.assertEqual(self.presses("space_presses"), [(0, 0.0, 0.0)])
        # The box of a key as it was drawn, and touch-downs in it, in the gap beside it, and above it.
        box = {"key_center_x": 250.0, "key_center_y": 75.0, "key_width_px": 88.0, "key_height_px": 150.0}
        inside, beside, above = ({"down_x": x, "down_y": y} for x, y in ((210.0, 140.0), (204.0, 75.0), (250.0, -1.0)))
        space = {"event_type": "boundary", "key_code": SPACE_KEY, "meant_letter": None}
        sid = self.session()
        for number, (values, counts) in enumerate((
            ({"key_changed": 0, **box, **beside}, True),
            ({"key_changed": 1, **box, **inside}, False),
            # Before v9 only the place could say it.
            ({"key_changed": None, **box, **inside}, True),
            ({"key_changed": None, **box, **beside}, False),
            ({"key_changed": None, **box, **above}, False),
            ({"key_changed": None, **inside}, False),
            ({"key_changed": None, **box}, False),
        )):
            with self.subTest(values):
                letters, (spaces, *_), = self.presses("letter_presses"), self.presses("space_presses")[0]
                self.press(sid, **values, canonical_x=float(number))
                self.press(sid, **values, **space)
                self.assertEqual(self.presses("letter_presses"), letters + [(sid, "a", float(number), 2.5)] * counts)
                self.assertEqual(self.presses("space_presses")[0][0], spaces + counts)

    def test_only_the_newest_presses_of_each_letter_are_read(self):
        most = int(re.search(r"LIMIT (\d+)", QUERIES["letter_presses"])[1])
        sid, slid = self.session(), {"key_changed": 1}
        self.press(sid, meant_letter="q", canonical_x=0.5)
        for x in range(most + 3):
            self.press(sid, meant_letter="e", canonical_x=float(x))
            self.press(sid, meant_letter="e", canonical_x=float(x), **slid)
        found = self.presses("letter_presses")
        self.assertEqual(found[0], (sid, "q", 0.5, 2.5))
        self.assertEqual([x for _, _, x, _ in found[1:]], [float(x) for x in range(3, most + 3)])
        # The index leads to them, however many older ones there are.
        plan = " ".join(row[3] for row in self.db.execute("EXPLAIN QUERY PLAN " + QUERIES["letter_presses"], ("a board", "normal")))
        self.assertIn("(geometry_id=? AND height_preset=? AND event_type=? AND meant_letter=?)", plan)

    def test_a_board_can_have_been_recorded_under_several_names(self):
        sid = self.session()
        for x, board in enumerate(("its name", "a name before", "another board", "its name")):
            self.press(sid, geometry_id=board, canonical_x=float(x))
        two = QUERIES["letter_presses"].replace("(VALUES (?))", "(VALUES (?), (?))")
        self.assertEqual([x for _, _, x, _ in self.db.execute(two, ("its name", "a name before", "normal"))], [0.0, 1.0, 3.0])


if __name__ == "__main__":
    unittest.main()
