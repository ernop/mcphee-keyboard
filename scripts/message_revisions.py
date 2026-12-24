#!/usr/bin/env python3
"""Whole texts of `message_revisions`, whose rows can hold only what changed.

In a session of schema 9 or later a row with a `base_revision_id` stores what differs from that
earlier revision: its text starts with the first `prefix_len` characters of the base's text, ends
with its last `suffix_len`, and `text` stands between them. A row without one stores all of its text.
Rows of earlier sessions (`typing_sessions.schema_version` below 9 or NULL) store the text itself,
which the keyboard cut at 8,192 characters. Lengths count UTF-16 units, as the phone does.

As a command it checks a pulled database and prints counts, never text:
  python3 scripts/message_revisions.py eval/data/latest.db
"""

import sqlite3
import sys
from collections import namedtuple
from pathlib import Path

FIRST_DELTA_SCHEMA = 9
OLD_CUT = 8192

# `text` is None when the row does not give back a text of its recorded length; `may_be_cut` marks an
# earlier row of exactly the length the keyboard cut at, whose full length was not recorded.
Revision = namedtuple("Revision", "id session_id message_id text is_change may_be_cut")


def _units(text):
    return text.encode("utf-16-le", "surrogatepass")


def _text(units):
    return units.decode("utf-16-le", "surrogatepass")


def _schema(conn):
    return conn.execute("PRAGMA user_version").fetchone()[0]


def revisions(conn):
    """Every revision in the order it was written, with its whole text."""
    texts = {}
    # An earlier database has no columns for changes, for it holds none.
    change = "r.base_revision_id, r.prefix_len, r.suffix_len" if _schema(conn) >= FIRST_DELTA_SCHEMA else "NULL, NULL, NULL"
    rows = conn.execute(
        f"""
        SELECT r.id, r.session_id, r.message_id, r.text, r.text_len, {change}, s.schema_version
        FROM message_revisions r LEFT JOIN typing_sessions s ON s.id = r.session_id
        ORDER BY r.id
        """
    )
    for id_, session_id, message_id, text, text_len, base_id, prefix, suffix, schema in rows:
        units = _units(text)
        is_change = base_id is not None
        if is_change:
            base = texts.get(base_id)
            units = None if base is None else base[: 2 * prefix] + units + base[len(base) - 2 * suffix:]
        if units is not None and len(units) != 2 * text_len:
            units = None
        texts[id_] = units
        may_be_cut = (schema or 0) < FIRST_DELTA_SCHEMA and text_len == OLD_CUT
        yield Revision(id_, session_id, message_id, None if units is None else _text(units), is_change, may_be_cut)


def main(argv):
    if len(argv) != 2:
        print("Usage: message_revisions.py <telemetry.db>", file=sys.stderr)
        return 2
    conn = sqlite3.connect(Path(argv[1]).resolve().as_uri() + "?mode=ro", uri=True)
    if _schema(conn) < FIRST_DELTA_SCHEMA:
        print(f"ERROR: schema {_schema(conn)}; revisions are stored as changes from schema {FIRST_DELTA_SCHEMA}", file=sys.stderr)
        return 1
    found = list(revisions(conn))
    broken = [r for r in found if r.text is None]
    stored = conn.execute("SELECT COALESCE(SUM(length(text)), 0) FROM message_revisions").fetchone()[0]
    whole = sum(len(r.text) for r in found if r.text is not None)
    print(
        f"Revisions: {len(found)} of {len({r.message_id for r in found})} messages, "
        f"{sum(r.is_change for r in found)} stored as changes"
    )
    print(f"Texts given back: {len(found) - len(broken)}/{len(found)} ({stored:,} characters stored, {whole:,} in full)")
    print(f"May be cut at {OLD_CUT:,} characters: {sum(r.may_be_cut for r in found)}")
    return 1 if broken else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
