#!/usr/bin/env python3
"""A telemetry pull from an ADB-connected device into eval/data/latest.db (run by pull-telemetry.sh).

Under the folder's pull lock, held until the pull ends, so a second pull waits for it:
1. `content read` reaches TelemetrySnapshotProvider (DUMP-gated, starting the app process if it is
   cold), which drains TelemetryRepository's single-writer queue, writes and checks a snapshot,
   removes its file name, and streams `SNAPSHOT_OK ...` followed by the bytes (`snapshot_stream`).
2. The copy must match the header's size, SHA-256 and row counts and pass PRAGMA integrity_check.
3. It takes the place of latest.db in one rename (`publish_snapshot`), so latest.db is never half
   written; the previous file stays under its date when the snapshot lacks recordings of it.
4. Unless --copy-only, the summary (`eval-telemetry.py`) and the word import
   (`backfill-personal-dict.py --apply`, which sends accepted words and sent-mail word counts to the
   phone) read it, in this process, so they end with the pull and its lock.
"""

import argparse
import hashlib
import importlib.util
import os
import secrets
import sqlite3
import subprocess
import sys
from pathlib import Path
from typing import List

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import publish_snapshot  # noqa: E402
from snapshot_stream import SnapshotStreamError, split_snapshot_stream  # noqa: E402

DATA_DIR = SCRIPT_DIR.parent / "eval" / "data"
AUTHORITY = "com.fuseki.mcpheekeyboard.telemetry"


class PullError(Exception):
    pass


def verify(db: Path, header: dict) -> str:
    size = db.stat().st_size
    if size != int(header["bytes"]):
        raise PullError(f"Pulled snapshot size mismatch: expected={header['bytes']} got={size}")
    digest = hashlib.sha256()
    with open(db, "rb") as file:
        for chunk in iter(lambda: file.read(65536), b""):
            digest.update(chunk)
    sha = digest.hexdigest()
    if sha != header["sha256"]:
        raise PullError(f"Pulled snapshot SHA-256 mismatch: expected={header['sha256']} got={sha}")
    con = sqlite3.connect(f"{db.resolve().as_uri()}?mode=ro", uri=True)
    try:
        check = con.execute("PRAGMA integrity_check").fetchall()
        if check != [("ok",)]:
            raise PullError(f"Pulled SQLite DB failed PRAGMA integrity_check: {check}")
        found = tuple(con.execute(sql).fetchone()[0] for sql in (
            "PRAGMA user_version", "SELECT COUNT(*) FROM typing_sessions", "SELECT COUNT(*) FROM key_events"))
    finally:
        con.close()
    expected = tuple(int(header[key]) for key in ("v", "sessions", "keys"))
    if found != expected:
        raise PullError("Snapshot metadata mismatch: expected=(v={}, sessions={}, keys={}) got=(v={}, sessions={}, "
                        "keys={})".format(*expected, *found))
    return "Verified SQLite integrity_check=ok sha256={}.. (user_version={}, sessions={}, key_events={})".format(
        sha[:12], *found)


def pull(adb: list, lock: publish_snapshot.HeldLock) -> None:
    req_id = secrets.token_hex(12)
    stream = DATA_DIR / f".stream-{req_id}.tmp"
    new_db = DATA_DIR / f".snapshot-{req_id}.db.tmp"
    try:
        with open(stream, "wb") as out:
            # `exec-out` keeps the stream binary-safe; Git Bash's own programs would rewrite the URI as a path.
            done = subprocess.run([*adb, "exec-out", "content", "read", "--uri",
                                   f"content://{AUTHORITY}/snapshot/{req_id}"],
                                  stdout=out, stderr=subprocess.PIPE, env={**os.environ, "MSYS_NO_PATHCONV": "1"})
        if done.returncode:
            said = "; ".join(line.strip() for line in done.stderr.decode(errors="replace").splitlines() if line.strip())
            raise PullError(f"adb could not read the snapshot (code {done.returncode}): {said or 'adb gave no reason'}")
        header = split_snapshot_stream(req_id, str(stream), str(new_db))
        stream.unlink()
        print(f"Received atomic snapshot: request_id={req_id} v={header['v']} sessions={header['sessions']} "
              f"keys={header['keys']} bytes={header['bytes']}")
        if int(header["stale_removed"]):
            print(f"The phone removed {header['stale_removed']} stale snapshot file(s) left by an export that "
                  f"stopped mid-way.")
        print(verify(new_db, header))
        latest = DATA_DIR / "latest.db"
        print(publish_snapshot.describe(publish_snapshot.publish(new_db, latest, lock), latest))
    finally:
        stream.unlink(missing_ok=True)
        new_db.unlink(missing_ok=True)


def run_script(path: Path, argv: List[str]) -> int:
    """Runs a script's main(argv) in this process, so it cannot outlive the pull's lock."""
    spec = importlib.util.spec_from_file_location(path.stem.replace("-", "_"), path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.main(argv)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("-d", "--device", help="the device's ADB serial, when more than one is connected")
    parser.add_argument("--show-samples", action="store_true", help="passed to eval-telemetry.py")
    parser.add_argument("--copy-only", action="store_true",
                        help="stop after the copy: no summary, and the phone stays unchanged")
    args = parser.parse_args(argv)
    sys.stdout.reconfigure(line_buffering=True)  # in order with the steps' own output
    adb = ["adb", *(["-s", args.device] if args.device else [])]
    if subprocess.run([*adb, "get-state"], capture_output=True).returncode:
        print("ERROR: No Android device connected over ADB.", file=sys.stderr)
        return 1
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    latest = str(DATA_DIR / "latest.db")
    steps = [] if args.copy_only else [
        (SCRIPT_DIR / "eval-telemetry.py", [latest, *(["--show-samples"] if args.show_samples else [])]),
        (SCRIPT_DIR / "backfill-personal-dict.py",
         ["--phone-db", latest, "--apply", *(["--device", args.device] if args.device else [])]),
    ]
    with publish_snapshot.folder_lock(DATA_DIR) as lock:
        try:
            pull(adb, lock)
        except (PullError, SnapshotStreamError, publish_snapshot.NotStandalone) as e:
            print(f"ERROR: {e}", file=sys.stderr)
            return 1
        for script, script_args in steps:
            print("---")
            code = run_script(script, script_args)
            if code:
                return code
    return 0


if __name__ == "__main__":
    sys.exit(main())
