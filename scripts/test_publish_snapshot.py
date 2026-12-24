#!/usr/bin/env python3
"""Tests for what a telemetry pull leaves in eval/data: scripts/publish_snapshot.py and scripts/pull-telemetry.sh.

No device takes part: a stand-in for adb sends the snapshot. Synthetic data only."""

import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import publish_snapshot  # noqa: E402
from test_eval_telemetry import create_v4_fixture_db  # noqa: E402

PULLED = 1_765_000_000  # when the previous snapshot was pulled, in seconds


def snapshot(path, starts):
    """A recording whose sessions began at `starts` (ms), numbered from 1 as the app does."""
    create_v4_fixture_db(str(path))
    con = sqlite3.connect(path)
    con.execute("DELETE FROM typing_sessions")
    con.executemany("INSERT INTO typing_sessions(id, started_at_ms, profile, version_code, git_ref, height_preset) "
                    "VALUES (?, ?, 'mcphee', 1, 'abc', 'normal')", enumerate(starts, 1))
    con.commit()
    con.close()
    return path


def starts(db):
    return sorted(ms for _, ms in publish_snapshot.sessions(db))


class SnapshotFolder(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.data = self.root / "eval/data"
        self.data.mkdir(parents=True)
        self.latest = self.data / "latest.db"
        self.new = self.root / "new.db"

    def previous(self, session_starts):
        snapshot(self.latest, session_starts)
        os.utime(self.latest, (PULLED, PULLED))

    def files(self):
        return sorted(path.name for path in self.data.iterdir())

    def dated(self):
        return self.data / publish_snapshot.dated_name(self.latest).name


class PublishSnapshotTest(SnapshotFolder):
    def publish(self, session_starts):
        return publish_snapshot.publish(snapshot(self.new, session_starts), self.latest)

    def test_a_snapshot_with_every_earlier_session_replaces_the_file(self):
        self.previous([100, 200])
        self.assertEqual((3, 0, None), self.publish([100, 200, 300]))
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100, 200, 300], starts(self.latest))
        self.assertFalse(self.new.exists())

    def test_a_pull_without_new_typing_leaves_no_copy(self):
        self.previous([100, 200])
        self.assertEqual((2, 0, None), self.publish([100, 200]))
        self.assertEqual(["latest.db"], self.files())

    def test_the_first_pull_needs_no_earlier_file(self):
        self.assertEqual((1, 0, None), self.publish([100]))
        self.assertEqual(["latest.db"], self.files())

    def test_after_a_reset_the_earlier_file_stays_under_its_date(self):
        self.previous([100, 200])
        dated = self.dated()
        # The app numbers sessions from 1 again, so only the start times tell the two recordings apart.
        self.assertEqual((3, 2, dated), self.publish([900, 910, 920]))
        self.assertEqual(sorted(["latest.db", dated.name]), self.files())
        self.assertEqual([100, 200], starts(dated))
        self.assertEqual([900, 910, 920], starts(self.latest))
        # The next pull has everything again and adds no further copy.
        self.assertEqual((4, 0, None), self.publish([900, 910, 920, 930]))
        self.assertEqual(sorted(["latest.db", dated.name]), self.files())

    def test_one_missing_session_is_enough_to_keep_the_earlier_file(self):
        self.previous([100, 200, 300])
        dated = self.dated()
        self.assertEqual((3, 1, dated), self.publish([100, 200, 301]))
        self.assertEqual([100, 200, 300], starts(dated))

    def test_no_existing_file_is_overwritten(self):
        self.previous([100])
        first = self.dated()
        first.write_bytes(b"something else")
        (self.data / "telemetry-20261201-120000.db").write_bytes(b"an earlier copy")
        published = self.publish([900])
        self.assertNotEqual(first, published.kept)
        self.assertEqual([100], starts(published.kept))
        self.assertEqual(b"something else", first.read_bytes())
        self.assertEqual(b"an earlier copy", (self.data / "telemetry-20261201-120000.db").read_bytes())

    def test_a_file_that_is_no_recording_changes_nothing(self):
        self.previous([100])
        self.new.write_bytes(b"")
        with self.assertRaises(sqlite3.OperationalError):
            publish_snapshot.publish(self.new, self.latest)
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100], starts(self.latest))


STAND_IN_ADB = f'''#!{sys.executable}
import hashlib, os, sqlite3, sys
args = sys.argv[1:]
if args == ["get-state"]:
    print("device")
elif args[:4] == ["exec-out", "content", "read", "--uri"]:
    path = os.environ["SNAPSHOT"]
    with open(path, "rb") as f:
        data = f.read()
    con = sqlite3.connect(path)
    version, sessions, keys = (con.execute(sql).fetchone()[0] for sql in (
        "PRAGMA user_version", "SELECT count(*) FROM typing_sessions", "SELECT count(*) FROM key_events"))
    print(f"SNAPSHOT_OK request_id={{args[4].rsplit('/', 1)[1]}} v={{version}} sessions={{sessions}} keys={{keys}} "
          f"bytes={{len(data)}} sha256={{hashlib.sha256(data).hexdigest()}} stale_removed=0", flush=True)
    sys.stdout.buffer.write(data[:len(data) - int(os.environ["BYTES_LOST"])])
else:
    sys.exit(f"adb was called with {{args}}")
'''


class PullTelemetryTest(SnapshotFolder):
    """The whole pull script, in a copy of the repository folders it uses."""

    def setUp(self):
        super().setUp()
        shutil.copytree(SCRIPT_DIR, self.root / "scripts", ignore=shutil.ignore_patterns("__pycache__"))
        for manifest in (SCRIPT_DIR.parent / "eval").glob("layout-geometry*.json"):
            shutil.copy(manifest, self.root / "eval")
        adb = self.root / "sdk/platform-tools/adb"
        adb.parent.mkdir(parents=True)
        adb.write_text(STAND_IN_ADB, encoding="utf-8")
        adb.chmod(0o755)

    def pull(self, session_starts, bytes_lost=0):
        snapshot(self.new, session_starts)
        # Without --copy-only the script goes on to the word import, which reads this computer's own records.
        done = subprocess.run(
            ["bash", str(self.root / "scripts/pull-telemetry.sh"), "--copy-only"], capture_output=True, text=True,
            env={**os.environ, "ANDROID_HOME": str(self.root / "sdk"), "SNAPSHOT": str(self.new),
                 "BYTES_LOST": str(bytes_lost)})
        self.new.unlink()
        return done

    def test_pulls_leave_one_file_until_the_app_was_reset(self):
        for session_starts in ([100], [100, 200], [100, 200]):
            done = self.pull(session_starts)
            self.assertEqual(0, done.returncode, done.stderr)
            self.assertEqual(["latest.db"], self.files())
            self.assertEqual(session_starts, starts(self.latest))
            self.assertNotIn("lacks", done.stdout)
            self.assertNotIn("---", done.stdout)  # nothing after the copy
        dated = self.dated()
        done = self.pull([900])
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertIn("This snapshot lacks 2 sessions of the one pulled on", done.stdout)
        self.assertIn(str(dated), done.stdout)
        self.assertEqual(([100, 200], [900]), (starts(dated), starts(self.latest)))

    def test_an_incomplete_snapshot_leaves_the_earlier_one_in_place(self):
        self.previous([100])
        done = self.pull([100, 200], bytes_lost=1)
        self.assertEqual(1, done.returncode)
        self.assertIn("size mismatch", done.stderr)
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100], starts(self.latest))


if __name__ == "__main__":
    unittest.main()
