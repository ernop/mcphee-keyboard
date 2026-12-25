#!/usr/bin/env python3
"""Runs the phone's telemetry schema in real SQLite: a new installation, and every upgrade to it.

The statements come from TelemetrySchema.kt through eval/telemetry-schema/v<n>.json
(TelemetrySchemaParityTest keeps the newest file equal to the code).
"""
import hashlib
import json
import re
import sqlite3
import unittest
from pathlib import Path

import word_evidence

SCHEMA_DIR = Path(__file__).resolve().parent.parent / "eval" / "telemetry-schema"
SCHEMAS = {
    schema["version"]: schema
    for schema in (json.loads(path.read_text()) for path in SCHEMA_DIR.glob("v*.json"))
}
NEWEST = max(SCHEMAS)
# Every version that databases have, as they have it. One that got another column afterwards would leave
# those databases without it, since no upgrade starts from the version they already say they are.
IN_USE = {
    8: "9b45761765673f0b91574913cb383b9a3ffdaee7371a609ad8f1a65c2ed32c94",
    9: "9f26036219f01136c0f842faf4c7b621e827441c6e5bf2d1b1cf8f65583ca68a",
    10: "f95830e12ee2a82c89d571f3c15068db56dece30dcda521757112fb7b185eea9",
    11: "148cb6fbc06c48ed4b81874e9ce3c61a91d340c766008999a5c60cd79e03b27c",
}
# What `key_events.event_type` and `correction_events.kind` can say.
KEY_EVENTS = sorted(word_evidence.EDITOR_EVENTS | word_evidence._LABEL_KEYS | word_evidence._DELETE_KEYS
                    | word_evidence._NO_TEXT_KEYS | word_evidence._LENGTH_UNKNOWN_KEYS | {"enter"})
CORRECTIONS = sorted(word_evidence._REPLACING | word_evidence._INSERTING | word_evidence._DELETING
                     | word_evidence._LENGTH_UNKNOWN | word_evidence._SAME_LENGTH)


class DatabaseTest(unittest.TestCase):
    def create(self, version):
        """The database a new installation of [version] starts with."""
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        for sql in SCHEMAS[version]["create"]:
            db.execute(sql)
        db.execute(f"PRAGMA user_version = {version}")
        return db


def upgrade(db):
    """TelemetryStore.onUpgrade with the newest statements."""
    old = db.execute("PRAGMA user_version").fetchone()[0]
    for step in SCHEMAS[NEWEST]["steps"]:
        if step["version"] <= old:
            continue
        for table, definition in step["columns"]:
            if definition.split(" ")[0] not in column_names(db, table):
                db.execute(f"ALTER TABLE {table} ADD COLUMN {definition}")
        for sql in step["statements"]:
            db.execute(sql)
    db.execute(f"PRAGMA user_version = {NEWEST}")


def tables(db):
    return sorted(
        name for (name,) in db.execute("SELECT name FROM sqlite_master WHERE type = 'table'")
        if not name.startswith("sqlite_")
    )


def column_names(db, table):
    return [row[1] for row in db.execute(f"PRAGMA table_info({table})")]


def shape(db):
    """Every table's columns (order, type, NOT NULL, default, key) and every index."""
    return {
        "tables": {t: db.execute(f"PRAGMA table_info({t})").fetchall() for t in tables(db)},
        "indexes": {
            name: re.sub(r"\s+", " ", sql)
            for name, sql in db.execute("SELECT name, sql FROM sqlite_master WHERE type = 'index' AND sql IS NOT NULL")
        },
    }


def fill(db):
    """Rows in every table with a distinct value in every column, among them one for each key event and correction there is."""
    known = {("key_events", "event_type"): KEY_EVENTS, ("correction_events", "kind"): CORRECTIONS,
             ("layout_lineage", "disposition"): ["renamed"] * 3}
    for table in tables(db):
        info = db.execute(f"PRAGMA table_info({table})").fetchall()
        said = next((words for (place, _), words in known.items() if place == table), range(3))
        for n in range(1, len(said) + 1):
            values = []
            for cid, name, kind, _notnull, _default, key in info:
                if (table, name) in known:
                    values.append(said[n - 1])
                elif kind == "INTEGER":
                    values.append(n if key else 1000 * n + cid)
                elif kind == "REAL":
                    values.append(n + cid / 100)
                else:
                    values.append(f"{table}.{name}.{n}")
            db.execute(f"INSERT INTO {table} VALUES ({', '.join('?' * len(values))})", values)


def rows_by_column(db, table):
    cursor = db.execute(f"SELECT * FROM {table} ORDER BY rowid")
    names = [d[0] for d in cursor.description]
    return [dict(zip(names, row)) for row in cursor]


class TelemetrySchemaTest(DatabaseTest):
    def test_a_version_that_databases_have_is_never_rewritten(self):
        written = {
            version: hashlib.sha256((SCHEMA_DIR / f"v{version}.json").read_bytes()).hexdigest()
            for version in SCHEMAS if version in IN_USE or version != NEWEST
        }
        self.assertEqual(IN_USE, written)

    def test_every_upgrade_ends_with_the_tables_of_a_new_installation(self):
        fresh = shape(self.create(NEWEST))
        self.assertIn("typing_sessions", fresh["tables"])
        for version in SCHEMAS:
            with self.subTest(version=version):
                db = self.create(version)
                upgrade(db)
                self.assertEqual(fresh, shape(db))

    def test_every_upgrade_keeps_every_row_and_leaves_new_columns_empty(self):
        for version in SCHEMAS:
            with self.subTest(version=version):
                db = self.create(version)
                fill(db)
                before = {table: rows_by_column(db, table) for table in tables(db)}
                upgrade(db)
                for table, old_rows in before.items():
                    new_rows = rows_by_column(db, table)
                    self.assertEqual(len(old_rows), len(new_rows), table)
                    for old, new in zip(old_rows, new_rows):
                        added = {name: value for name, value in new.items() if name not in old}
                        self.assertEqual(old, {name: new[name] for name in old}, table)
                        self.assertTrue(all(value is None for value in added.values()), (table, added))
                self.assertEqual("ok", db.execute("PRAGMA integrity_check").fetchone()[0])

    def test_a_recorded_tap_gets_the_letter_typed_where_the_word_stayed_as_typed(self):
        rows = [
            # event_type, key_label, survived, and the letter it was meant for
            ("tap", "T", 1, "t"),
            ("tap", "h", 1, "h"),
            ("tap", "e", 0, None),
            ("tap", "e", None, None),
            ("tap", "'", 1, None),
            ("tap", "\u00e9", 1, None),
            ("long_press", "e", 1, None),
            ("boundary", "a", 1, None),
        ]
        for version in SCHEMAS:
            if version >= 11:
                continue
            with self.subTest(version=version):
                db = self.create(version)
                db.executemany(
                    "INSERT INTO key_events (session_id, ts_ms, key_code, event_type, key_label, survived) VALUES (1, 1, 0, ?, ?, ?)",
                    [row[:3] for row in rows],
                )
                upgrade(db)
                found = db.execute("SELECT event_type, key_label, survived, meant_letter FROM key_events ORDER BY id")
                self.assertEqual(rows, found.fetchall())

    def test_the_table_of_boards_has_one_file_for_each_geometry(self):
        for version in SCHEMAS:
            with self.subTest(version=version):
                db = self.create(version)
                upgrade(db)
                # As BoardTable.KEEP: the keys of the second board are where those of the first one are, only its name is another.
                for row in (("b1:1", 10, "first"), ("b1:1", 20, "renamed"), ("b1:2", 30, "moved")):
                    db.execute("INSERT OR IGNORE INTO boards (geometry_id, first_used_at_ms, file) VALUES (?, ?, ?)", row)
                self.assertEqual([("b1:1", 10, "first"), ("b1:2", 30, "moved")], db.execute("SELECT * FROM boards").fetchall())

    def test_a_database_of_the_newest_version_opens_as_it_is(self):
        db = self.create(NEWEST)
        fill(db)
        before = "\n".join(db.iterdump())
        upgrade(db)
        self.assertEqual(before, "\n".join(db.iterdump()))


if __name__ == "__main__":
    unittest.main()
