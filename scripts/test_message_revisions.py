#!/usr/bin/env python3
"""Whole texts come back from message_revisions, whichever schema recorded them."""
import contextlib
import io
import sqlite3
import tempfile
import unittest
from pathlib import Path

import message_revisions
from test_telemetry_schema import SCHEMAS, DatabaseTest, upgrade

SMILE = "\U0001F600"
GRIN = "\U0001F601"


def utf16_len(text):
    return len(text.encode("utf-16-le")) // 2


def add_session(db, id_, schema_version):
    db.execute(
        "INSERT INTO typing_sessions (id, started_at_ms, profile, version_code, git_ref, height_preset, schema_version) "
        "VALUES (?, 0, 'standard', 1, 'test', 'medium', ?)",
        (id_, schema_version),
    )


def add_revision(db, session_id, text, text_len, message_id="m1", base=None, prefix=None, suffix=None):
    names = ["session_id", "message_id", "ts_ms", "event_mono_ms", "reason", "text_len", "text"]
    values = [session_id, message_id, 0, 0, "analyze", text_len, text]
    if base is not None:
        names += ["base_revision_id", "prefix_len", "suffix_len"]
        values += [base, prefix, suffix]
    return db.execute(
        f"INSERT INTO message_revisions ({', '.join(names)}) VALUES ({', '.join('?' * len(values))})", values
    ).lastrowid


def run(db):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "telemetry.db"
        with contextlib.closing(sqlite3.connect(path)) as copy:
            db.commit()
            db.backup(copy)
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = message_revisions.main(["message_revisions.py", str(path)])
    return code, out.getvalue() + err.getvalue()


class MessageRevisionsTest(DatabaseTest):
    def test_changes_give_back_whole_texts(self):
        db = self.create(9)
        add_session(db, 1, 9)
        first = add_revision(db, 1, "one two three", 13)
        second = add_revision(db, 1, "2", 11, base=first, prefix=4, suffix=6)
        add_revision(db, 1, "", 11, base=second, prefix=11, suffix=0)
        add_revision(db, 1, "", 0)
        texts = [r.text for r in message_revisions.revisions(db)]
        self.assertEqual(["one two three", "one 2 three", "one 2 three", ""], texts)

    def test_lengths_count_utf16_units(self):
        db = self.create(9)
        add_session(db, 1, 9)
        first = add_revision(db, 1, f"{SMILE} a", utf16_len(f"{SMILE} a"))
        add_revision(db, 1, GRIN, utf16_len(f"{SMILE}{GRIN} a"), base=first, prefix=2, suffix=2)
        self.assertEqual([f"{SMILE} a", f"{SMILE}{GRIN} a"], [r.text for r in message_revisions.revisions(db)])

    def test_rows_from_before_an_upgrade_stay_readable_next_to_new_ones(self):
        db = self.create(8)
        add_session(db, 1, None)
        add_session(db, 2, 8)
        cut = "x" * message_revisions.OLD_CUT
        add_revision(db, 1, "before", 6)
        add_revision(db, 2, cut, len(cut))
        upgrade(db)
        add_session(db, 3, 9)
        base = add_revision(db, 3, cut, len(cut), message_id="m2")
        add_revision(db, 3, "y", len(cut) + 1, message_id="m2", base=base, prefix=len(cut), suffix=0)
        found = list(message_revisions.revisions(db))
        self.assertEqual(["before", cut, cut, cut + "y"], [r.text for r in found])
        # A new row of exactly that length was not cut.
        self.assertEqual([False, True, False, False], [r.may_be_cut for r in found])

    def test_a_text_that_does_not_come_back_is_reported_not_guessed(self):
        db = self.create(9)
        add_session(db, 1, 9)
        first = add_revision(db, 1, "SECRETWORD", 11)
        add_revision(db, 1, "b", 12, base=first, prefix=11, suffix=0)
        add_revision(db, 1, "c", 1, base=999, prefix=0, suffix=0)
        add_revision(db, 1, "fine", 4)
        self.assertEqual([None, None, None, "fine"], [r.text for r in message_revisions.revisions(db)])
        code, printed = run(db)
        self.assertEqual(1, code)
        self.assertIn("Texts given back: 1/4", printed)
        self.assertNotIn("SECRETWORD", printed)

    def test_the_command_counts_and_never_prints_text(self):
        db = self.create(max(SCHEMAS))
        add_session(db, 1, 9)
        first = add_revision(db, 1, "SECRETWORD", 10)
        add_revision(db, 1, " more", 15, base=first, prefix=10, suffix=0)
        code, printed = run(db)
        self.assertEqual(0, code)
        self.assertIn("Revisions: 2 of 1 messages, 1 stored as changes", printed)
        self.assertIn("Texts given back: 2/2 (15 characters stored, 25 in full)", printed)
        self.assertNotIn("SECRETWORD", printed)

    def test_a_database_from_before_changes_gives_its_texts_and_leaves_nothing_to_check(self):
        db = self.create(8)
        add_session(db, 1, 8)
        add_revision(db, 1, "before", 6)
        self.assertEqual([("before", False)], [(r.text, r.is_change) for r in message_revisions.revisions(db)])
        code, printed = run(db)
        self.assertEqual(1, code)
        self.assertIn("schema 8", printed)


if __name__ == "__main__":
    unittest.main()
