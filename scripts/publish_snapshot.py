"""Puts a newly pulled telemetry snapshot in the place of latest.db without losing recordings.

A snapshot holds everything the app recorded since its data was last cleared, so normally it contains
all the previous one did and replaces it. When it lacks a session of the previous one, or has fewer
rows of any table, the previous file also stays, under a name with the date it was pulled.

Only one pull at a time works on a folder (`folder_lock`): it holds the lock from before it asks the
phone for a snapshot until its last reader is done, so the snapshot it compares with, replaces and
reads was exported before its own, and nothing replaces latest.db meanwhile.
"""

import contextlib
import itertools
import os
import sqlite3
import time
from pathlib import Path
from typing import Dict, Iterator, NamedTuple, Optional, Set, Tuple

LOCK_NAME = ".pull.lock"


class Published(NamedTuple):
    sessions: int  # in the new snapshot
    lacking: int  # sessions of the previous snapshot that the new one lacks
    fewer_rows: Tuple[str, ...]  # tables of which the new snapshot has fewer rows than the previous one
    kept: Optional[Path]  # the previous snapshot, when it stays


class NotStandalone(Exception):
    """A file that is not a whole SQLite database in one file, so comparing or replacing it could lose rows."""


class HeldLock:
    def __init__(self, folder: Path):
        self.folder = folder
        self.held = True


if os.name == "nt":
    import ctypes
    import msvcrt
    from ctypes import wintypes

    class _Overlapped(ctypes.Structure):
        _fields_ = [("Internal", ctypes.c_void_p), ("InternalHigh", ctypes.c_void_p),
                    ("Offset", wintypes.DWORD), ("OffsetHigh", wintypes.DWORD), ("hEvent", wintypes.HANDLE)]

    _kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    _kernel32.LockFileEx.argtypes = [wintypes.HANDLE, wintypes.DWORD, wintypes.DWORD, wintypes.DWORD,
                                     wintypes.DWORD, ctypes.POINTER(_Overlapped)]
    _kernel32.LockFileEx.restype = wintypes.BOOL
    _LOCKFILE_FAIL_IMMEDIATELY = 0x1
    _LOCKFILE_EXCLUSIVE_LOCK = 0x2
    _ERROR_LOCK_VIOLATION = 33

    def _lock(file, wait: bool) -> bool:
        """Locks the file's first byte; False when another process holds it and `wait` is off."""
        flags = _LOCKFILE_EXCLUSIVE_LOCK | (0 if wait else _LOCKFILE_FAIL_IMMEDIATELY)
        if _kernel32.LockFileEx(msvcrt.get_osfhandle(file.fileno()), flags, 0, 1, 0, ctypes.byref(_Overlapped())):
            return True
        error = ctypes.get_last_error()
        if not wait and error == _ERROR_LOCK_VIOLATION:
            return False
        raise ctypes.WinError(error)
else:
    import fcntl

    def _lock(file, wait: bool) -> bool:
        """Locks the file; False when another process holds it and `wait` is off."""
        try:
            fcntl.flock(file.fileno(), fcntl.LOCK_EX | (0 if wait else fcntl.LOCK_NB))
        except BlockingIOError:
            return False
        return True


@contextlib.contextmanager
def folder_lock(folder: Path) -> Iterator[HeldLock]:
    """Holds the folder's pull lock, waiting for a pull that holds it to end. The system frees it when
    the process ends, however it ends."""
    with open(folder / LOCK_NAME, "a+b") as file:
        if not _lock(file, wait=False):
            print(f"Another telemetry pull into {folder} is running; this one starts when it ends.", flush=True)
            _lock(file, wait=True)
        held = HeldLock(folder.resolve())
        try:
            yield held
        finally:
            held.held = False


def standalone(db: Path) -> None:
    """Fails unless `db` is a SQLite database wholly in its own file. SQLite reads a -wal file with
    content beside a database in any mode, and in write-ahead-log mode committed rows can be there; a
    -journal file with content (left by a program that stopped while writing) is rolled back into
    whichever file has the name next. Empty ones, and a -shm, left from an earlier file with the name
    do not matter."""
    with open(db, "rb") as file:
        header = file.read(20)
    if header[:16] != b"SQLite format 3\x00":
        raise NotStandalone(f"{db} is no SQLite database")
    # Bytes 18 and 19 are 2 in write-ahead-log mode, 1 otherwise.
    if header[18:20] != b"\x01\x01":
        raise NotStandalone(f"{db} is in write-ahead-log mode, so part of it may be in its -wal file")
    for suffix in ("-wal", "-journal"):
        beside = db.with_name(db.name + suffix)
        if beside.exists() and beside.stat().st_size:
            raise NotStandalone(f"{beside} holds pages that SQLite would read as part of {db.name}, so "
                                f"{db.name} is left as it is")


def _connect(db: Path) -> sqlite3.Connection:
    return sqlite3.connect(f"{db.resolve().as_uri()}?mode=ro", uri=True)


def sessions(db: Path) -> Set[Tuple[int, int]]:
    """Every session with its start time: after a reset the phone counts sessions from 1 again."""
    con = _connect(db)
    try:
        return set(con.execute("SELECT id, started_at_ms FROM typing_sessions"))
    finally:
        con.close()


def row_counts(db: Path) -> Dict[str, int]:
    con = _connect(db)
    try:
        tables = [name for (name,) in con.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'")]
        return {table: con.execute(f'SELECT count(*) FROM "{table}"').fetchone()[0] for table in tables}
    finally:
        con.close()


def pull_time(db: Path) -> time.struct_time:
    return time.localtime(db.stat().st_mtime)


def dated_name(latest: Path) -> Path:
    """A free name beside `latest` that says when it was pulled."""
    stem = f"{latest.stem}-{time.strftime('%Y%m%d-%H%M%S', pull_time(latest))}"
    names = itertools.chain([stem], (f"{stem}-{n}" for n in itertools.count(2)))
    return next(path for path in (latest.with_name(name + latest.suffix) for name in names) if not path.exists())


def publish(new: Path, latest: Path, lock: HeldLock) -> Published:
    """Compares, keeps the previous file when needed, and replaces it, all under the folder's pull lock."""
    if not lock.held or lock.folder != latest.parent.resolve():
        raise RuntimeError(f"publish needs the pull lock of {latest.parent}")
    standalone(new)
    found = sessions(new)
    lacking, fewer = 0, ()
    if latest.exists():
        standalone(latest)
        lacking = len(sessions(latest) - found)
        counts = row_counts(new)
        fewer = tuple(sorted(table for table, n in row_counts(latest).items() if counts.get(table, 0) < n))
    kept = None
    if lacking or fewer:
        kept = dated_name(latest)
        # A second name for the same file, and an error if that name exists: latest.db is never missing.
        os.link(latest, kept)
    os.replace(new, latest)
    return Published(len(found), lacking, fewer, kept)


def describe(done: Published, latest: Path) -> str:
    lines = [f"Telemetry saved to: {latest} ({done.sessions:,} sessions)"]
    if done.kept:
        when = time.strftime('%Y-%m-%d %H:%M', pull_time(done.kept))
        if done.lacking:
            lack = f"lacks {done.lacking:,} sessions of the one pulled on {when}"
            if done.fewer_rows:
                lack += f" and has fewer rows of {', '.join(done.fewer_rows)}"
            lines.append(f"This snapshot {lack}: the app's data was reset, or this is another device.")
        else:
            lines.append(f"This snapshot has fewer rows of {', '.join(done.fewer_rows)} than the one pulled on "
                         f"{when}: the app removed some of its recordings, or this is another device.")
        lines.append(f"The earlier recordings stay in: {done.kept}")
    return "\n".join(lines)
