#!/usr/bin/env python3
"""Puts a newly pulled telemetry snapshot in the place of latest.db without losing recordings.

A snapshot holds everything the app recorded since its data was last cleared, so normally it contains
all the previous one did and replaces it. When it lacks a session of the previous one, the previous
file also stays, under a name with the date it was pulled.

Usage: publish_snapshot.py <new_db> <latest_db>
"""

import itertools
import os
import sqlite3
import sys
import time
from pathlib import Path
from typing import NamedTuple, Optional, Set, Tuple


class Published(NamedTuple):
    sessions: int  # in the new snapshot
    lacking: int  # sessions of the previous snapshot that the new one lacks
    kept: Optional[Path]  # the previous snapshot, when it stays


def sessions(db: Path) -> Set[Tuple[int, int]]:
    """Every session with its start time: after a reset the phone counts sessions from 1 again."""
    con = sqlite3.connect(f"{db.resolve().as_uri()}?mode=ro", uri=True)
    try:
        return set(con.execute("SELECT id, started_at_ms FROM typing_sessions"))
    finally:
        con.close()


def pull_time(db: Path) -> time.struct_time:
    return time.localtime(db.stat().st_mtime)


def dated_name(latest: Path) -> Path:
    """A free name beside `latest` that says when it was pulled."""
    stem = f"{latest.stem}-{time.strftime('%Y%m%d-%H%M%S', pull_time(latest))}"
    names = itertools.chain([stem], (f"{stem}-{n}" for n in itertools.count(2)))
    return next(path for path in (latest.with_name(name + latest.suffix) for name in names) if not path.exists())


def publish(new: Path, latest: Path) -> Published:
    found = sessions(new)
    lacking = len(sessions(latest) - found) if latest.exists() else 0
    kept = None
    if lacking:
        kept = dated_name(latest)
        # A second name for the same file, and an error if that name exists: latest.db is never missing.
        os.link(latest, kept)
    os.replace(new, latest)
    return Published(len(found), lacking, kept)


def main(argv) -> int:
    new, latest = map(Path, argv[1:3])
    done = publish(new, latest)
    print(f"Telemetry saved to: {latest} ({done.sessions:,} sessions)")
    if done.kept:
        print(f"This snapshot lacks {done.lacking:,} sessions of the one pulled on "
              f"{time.strftime('%Y-%m-%d %H:%M', pull_time(done.kept))}: the app's data was reset, or this is "
              f"another device. The earlier recordings stay in: {done.kept}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
