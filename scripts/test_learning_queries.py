#!/usr/bin/env python3
"""Runs the phone's learning queries in real SQLite: whose typing, and which texts, may teach.

The SQL comes from LearningQueries.kt through eval/telemetry-schema/learning-queries.json
(LearningQueriesTest keeps the two equal).
"""
import json
import unittest

from test_telemetry_schema import NEWEST, SCHEMA_DIR, DatabaseTest

QUERIES = json.loads((SCHEMA_DIR / "learning-queries.json").read_text())

TEXT_FIELD = 0x20001
OWN_PACKAGE = "com.fuseki.mcpheekeyboard"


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

    def session(self, typed="", version=8, **values):
        """A session in which the keys of [typed] were pressed."""
        values = {"app_package": "org.example.chat", "input_type": TEXT_FIELD, "schema_version": version, **values}
        sid = insert(self.db, "typing_sessions", **values)
        for char in typed:
            insert(self.db, "key_events", session_id=sid, event_type="boundary" if char == " " else "tap", key_label=char)
        return sid

    def draft(self, sid, text, **values):
        return insert(self.db, "draft_commits", session_id=sid, text=text, **{"trigger": "enter_send", **values})

    def correction(self, sid, kind, before, after):
        return insert(self.db, "correction_events", session_id=sid, kind=kind, before_word=before, after_word=after)

    def texts(self):
        """(session, source, text) of every text that teaches; no source means entered_text."""
        cursor = self.db.execute(QUERIES["entered_texts"])
        names = [column[0] for column in cursor.description]
        self.assertEqual(names[:6], ["session_id", "is_final", "row_id", "source", "text", "message_id"])
        return [(row[0], row[3], row[4]) for row in cursor]

    def test_a_session_teaches_what_was_entered_and_nothing_that_was_there(self):
        sid = self.session("see you", version=9, entered_text="see you", entered_text_basis="measured",
                           final_text="a long quoted text, see you")
        self.draft(sid, "a long quoted text, see you")
        self.assertEqual(self.texts(), [(sid, None, "see you")])

    def test_a_session_that_only_opened_a_draft_teaches_nothing(self):
        self.session(version=9, entered_text="", entered_text_basis="measured", final_text="written yesterday")
        self.assertEqual(self.texts(), [])

    def test_a_session_whose_entered_text_is_unknown_teaches_nothing(self):
        # As many keys as the text has: only sessions from before v9 are judged by that.
        sid = self.session("written", version=9, entered_text_basis="unknown:app_changed_text", final_text="written")
        self.draft(sid, "written")
        self.assertEqual(self.texts(), [])

    def test_a_withheld_session_teaches_nothing(self):
        self.session(version=9, content_withheld="no_learning", entered_text_basis="unknown:content_withheld")
        self.assertEqual(self.texts(), [])

    def test_an_older_session_teaches_the_texts_its_keys_can_have_typed(self):
        expected = []
        for version in (None, 6, 8):
            sid = self.session("see you soon", version=version, final_text="see you\nsoon")
            self.draft(sid, "see you soon")
            expected += [(sid, "DRAFT_COMMIT", "see you soon"), (sid, "SESSION_FINAL_TEXT", "see you\nsoon")]
        self.assertEqual(self.texts(), expected)

    def test_an_older_text_longer_than_what_was_typed_teaches_nothing(self):
        sid = self.session("soon", final_text="see you soon")
        self.draft(sid, "see you soon")
        self.draft(sid, "soon")
        self.assertEqual(self.texts(), [(sid, "DRAFT_COMMIT", "soon")])

    def test_what_a_correction_added_was_put_in_by_the_keyboard(self):
        grown = self.session("tomo", final_text="tomorrow")
        self.correction(grown, "tap_suggestion_accepted", "tomo", "tomorrow")
        swapped = self.session("teh", final_text="the car")
        self.correction(swapped, "auto_correct", "teh", "the")
        offered = self.session("teh", final_text="teh car")
        self.correction(offered, "suggestion_ignored", "teh", "teh")
        spoken = self.session(final_text="see you soon")
        self.correction(spoken, "voice_commit", None, "see you soon")
        self.assertEqual([sid for sid, _, _ in self.texts()], [grown, spoken])

    def test_a_swiped_word_counts_once(self):
        once = self.session(final_text="hello")
        twice = self.session(final_text="hello hello")
        for sid in (once, twice):
            insert(self.db, "key_events", session_id=sid, event_type="swipe", key_label="hello")
            self.correction(sid, "swipe_commit", None, "hello")
        self.assertEqual([sid for sid, _, _ in self.texts()], [once])

    def test_deleting_types_nothing(self):
        sid = self.session("ab", final_text="abcd")
        for label in ("⌫", "Del"):
            insert(self.db, "key_events", session_id=sid, event_type="backspace", key_label=label)
        self.assertEqual(self.texts(), [])

    def test_an_old_closing_draft_has_the_sessions_message(self):
        sid = self.session("see you", message_id="opened with", final_text="see you")
        self.draft(sid, "see you", trigger="session_close", message_id="closed with")
        self.draft(sid, "see you", trigger="enter_send", message_id="sent as")
        rows = self.db.execute(QUERIES["entered_texts"]).fetchall()
        self.assertEqual([(row[3], row[5]) for row in rows], [
            ("LEGACY_SESSION_CLOSE_DRAFT", "opened with"),
            ("DRAFT_COMMIT", "sent as"),
            ("SESSION_FINAL_TEXT", "opened with"),
        ])

    def test_practice_and_number_fields_teach_nothing(self):
        elsewhere = {
            "trainer": {"session_origin": "trainer"},
            "own app": {"app_package": OWN_PACKAGE},
            "number": {"input_type": 2},
            "number with a decimal point": {"input_type": 0x2002},
            "phone": {"input_type": 3},
            "date-time": {"input_type": 4},
        }
        for where, values in elsewhere.items():
            for version in (8, 9):
                sid = self.session("4111", version=version, final_text="4111",
                                   entered_text="4111" if version == 9 else None, **values)
                self.draft(sid, "4111")
                self.correction(sid, "auto_correct", "4111", "4112")
        self.assertEqual(self.texts(), [])
        self.assertEqual(self.db.execute(QUERIES["corrections"]).fetchall(), [])
        organic = f"SELECT count(*) FROM typing_sessions s WHERE {QUERIES['organic_session']}"
        self.assertEqual(self.db.execute(organic).fetchone(), (0,))

    def test_ordinary_fields_teach_their_corrections(self):
        fields = ({}, {"app_package": None}, {"input_type": 0})
        for values in fields:
            sid = self.session("teh", version=None, final_text="the", **values)
            self.correction(sid, "auto_correct", "teh", "the")
        self.correction(sid, "auto_correct", None, "the")
        self.assertEqual([row[1:3] for row in self.db.execute(QUERIES["corrections"])], [("teh", "the")] * len(fields))
        self.assertEqual(len(self.texts()), len(fields))


if __name__ == "__main__":
    unittest.main()
