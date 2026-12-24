#!/usr/bin/env python3
"""Tests for what a telemetry pull leaves in eval/data: scripts/publish_snapshot.py and scripts/pull-telemetry.sh.

No device takes part: a stand-in for adb sends the snapshot. Synthetic data only."""

import io
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))
import publish_snapshot  # noqa: E402
from test_eval_telemetry import create_v4_fixture_db  # noqa: E402
from test_which_phone import CABLE, EMULATOR, NOT_ALLOWED, WIFI, WIFI_NAME  # noqa: E402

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
        return sorted(path.name for path in self.data.iterdir() if path.name != publish_snapshot.LOCK_NAME)

    def dated(self):
        return self.data / publish_snapshot.dated_name(self.latest).name


class PublishSnapshotTest(SnapshotFolder):
    def publish(self, session_starts, new=None):
        new = new or snapshot(self.new, session_starts)
        with publish_snapshot.folder_lock(self.data) as lock:
            return publish_snapshot.publish(new, self.latest, lock)

    def test_a_snapshot_with_every_earlier_session_replaces_the_file(self):
        self.previous([100, 200])
        self.assertEqual((3, 0, (), None), self.publish([100, 200, 300]))
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100, 200, 300], starts(self.latest))
        self.assertFalse(self.new.exists())

    def test_a_pull_without_new_typing_leaves_no_copy(self):
        self.previous([100, 200])
        self.assertEqual((2, 0, (), None), self.publish([100, 200]))
        self.assertEqual(["latest.db"], self.files())

    def test_the_first_pull_needs_no_earlier_file(self):
        self.assertEqual((1, 0, (), None), self.publish([100]))
        self.assertEqual(["latest.db"], self.files())

    def test_after_a_reset_the_earlier_file_stays_under_its_date(self):
        self.previous([100, 200])
        dated = self.dated()
        # The app numbers sessions from 1 again, so only the start times tell the two recordings apart.
        self.assertEqual((3, 2, (), dated), self.publish([900, 910, 920]))
        self.assertEqual(sorted(["latest.db", dated.name]), self.files())
        self.assertEqual([100, 200], starts(dated))
        self.assertEqual([900, 910, 920], starts(self.latest))
        # The next pull has everything again and adds no further copy.
        self.assertEqual((4, 0, (), None), self.publish([900, 910, 920, 930]))
        self.assertEqual(sorted(["latest.db", dated.name]), self.files())

    def test_one_missing_session_is_enough_to_keep_the_earlier_file(self):
        self.previous([100, 200, 300])
        dated = self.dated()
        self.assertEqual((3, 1, (), dated), self.publish([100, 200, 301]))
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
        with self.assertRaises(publish_snapshot.NotStandalone):
            self.publish(None, new=self.new)
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100], starts(self.latest))

    def test_the_same_sessions_with_fewer_events_keep_the_earlier_file(self):
        # An export can have every session of an earlier one and still lack some of what it recorded.
        self.previous([100, 200])
        dated = self.dated()
        new = snapshot(self.new, [100, 200])
        con = sqlite3.connect(new)
        con.execute("DELETE FROM key_events WHERE id = (SELECT max(id) FROM key_events)")
        con.commit()
        con.close()
        self.assertEqual((2, 0, ("key_events",), dated), self.publish(None, new=new))
        self.assertEqual(sorted(["latest.db", dated.name]), self.files())
        self.assertEqual(7, sqlite3.connect(dated).execute("SELECT count(*) FROM key_events").fetchone()[0])
        self.assertIn("has fewer rows of key_events than the one pulled on",
                      publish_snapshot.describe(publish_snapshot.Published(2, 0, ("key_events",), dated), self.latest))

    def test_a_file_whose_rows_may_be_in_another_file_is_not_compared_or_replaced(self):
        for name in ("latest.db-wal", "latest.db-journal"):
            with self.subTest(name):
                self.previous([100])
                before = self.latest.read_bytes()
                beside = self.data / name
                beside.write_bytes(b"pages")
                with self.assertRaises(publish_snapshot.NotStandalone):
                    self.publish([100, 200])
                # Not opened either: SQLite would read those pages as part of it.
                self.assertEqual(sorted(["latest.db", name]), self.files())
                self.assertEqual(before, self.latest.read_bytes())
                for path in (beside, self.latest, self.new):
                    path.unlink()
        self.previous([100])
        con = sqlite3.connect(self.latest)
        self.assertEqual("wal", con.execute("PRAGMA journal_mode=WAL").fetchone()[0])
        con.close()
        with self.assertRaises(publish_snapshot.NotStandalone):
            self.publish([100, 200])
        self.assertEqual([100], starts(self.latest))

    def test_log_files_left_from_an_earlier_file_do_not_stop_a_pull(self):
        # As in eval/data: an empty -wal and a -shm from a write-ahead-log file the name once had, and
        # an empty -journal; outside that mode SQLite reads none of them.
        self.previous([100])
        for name, data in (("latest.db-wal", b""), ("latest.db-shm", b"\0" * 32768), ("latest.db-journal", b"")):
            (self.data / name).write_bytes(data)
        self.assertEqual((2, 0, (), None), self.publish([100, 200]))
        self.assertEqual([100, 200], starts(self.latest))

    def test_publishing_needs_the_folders_pull_lock(self):
        snapshot(self.new, [100])
        with publish_snapshot.folder_lock(self.data) as lock:
            pass
        with self.assertRaises(RuntimeError):
            publish_snapshot.publish(self.new, self.latest, lock)
        with publish_snapshot.folder_lock(self.root) as other_folder:
            with self.assertRaises(RuntimeError):
                publish_snapshot.publish(self.new, self.latest, other_folder)
        self.assertEqual([], self.files())


STAND_IN_ADB = f'''#!{sys.executable}
import hashlib, os, sqlite3, sys
args = sys.argv[1:]
with open(os.environ["ADB_LOG"], "a") as log:
    print(" ".join(args), file=log)
if args == ["devices", "-l"]:
    print("List of devices attached", os.environ["ADB_LISTS"], "", sep="\\n")
    sys.exit()
assert args.pop(0) == "-s" and args.pop(0)
if args == ["get-state"]:
    print("device")
elif args[:4] == ["exec-out", "content", "read", "--uri"] and os.environ.get("ADB_SAYS"):
    print("adb: starting the content tool", file=sys.stderr)
    print(os.environ["ADB_SAYS"], file=sys.stderr)
    sys.exit(1)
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

    def start_pull(self, session_starts, bytes_lost=0, adb_says="", connections=(CABLE,), options=()):
        snapshot(self.new, session_starts)
        env = {name: value for name, value in os.environ.items() if name != "ANDROID_SERIAL"}
        # Without --copy-only the script goes on to the word import, which reads this computer's own records.
        return subprocess.Popen(
            ["bash", str(self.root / "scripts/pull-telemetry.sh"), "--copy-only", *options], stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, text=True,
            env={**env, "ANDROID_HOME": str(self.root / "sdk"), "SNAPSHOT": str(self.new),
                 "BYTES_LOST": str(bytes_lost), "ADB_LOG": str(self.root / "adb.log"), "ADB_SAYS": adb_says,
                 "ADB_LISTS": "\n".join(connections)})

    def pull(self, session_starts, **more):
        running = self.start_pull(session_starts, **more)
        stdout, stderr = running.communicate()
        self.new.unlink()
        return subprocess.CompletedProcess(running.args, running.returncode, stdout, stderr)

    def adb_calls(self):
        return (self.root / "adb.log").read_text().splitlines()

    def test_a_pull_waits_for_one_that_is_running_before_it_asks_the_phone(self):
        self.previous([100])
        with publish_snapshot.folder_lock(self.data):
            running = self.start_pull([100, 200])
            self.assertIn(f"Another telemetry pull into {self.data} is running", running.stdout.readline())
            self.assertEqual(["devices -l"], self.adb_calls())
            self.assertEqual([100], starts(self.latest))
        stdout, stderr = running.communicate()
        self.assertEqual(0, running.returncode, stderr)
        self.assertEqual(2, len(self.adb_calls()))
        self.assertIn("Telemetry saved to", stdout)
        self.assertEqual([100, 200], starts(self.latest))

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

    def test_adbs_own_reason_ends_the_error_a_caller_shows(self):
        # input-stats shows the last line of the error output.
        self.previous([100])
        done = self.pull([100, 200], adb_says="error: device unauthorized.")
        self.assertEqual(1, done.returncode)
        self.assertEqual("ERROR: adb could not read the snapshot (code 1): adb: starting the content tool; "
                         "error: device unauthorized.", done.stderr.strip().splitlines()[-1])
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100], starts(self.latest))
        self.assertEqual([], [p.name for p in self.data.iterdir() if p.name.startswith((".stream", ".snapshot"))])

    def test_a_pull_reaches_a_phone_that_has_two_connections(self):
        for connections, name in (((CABLE, WIFI), "MADEUPNUMBER1"), ((NOT_ALLOWED, WIFI), WIFI_NAME)):
            with self.subTest(name=name):
                done = self.pull([100], connections=connections)
                self.assertEqual(0, done.returncode, done.stderr)
                asked, read = self.adb_calls()
                self.assertEqual("devices -l", asked)
                self.assertTrue(read.startswith(f"-s {name} exec-out content read --uri "), read)
                (self.root / "adb.log").unlink()

    def test_a_pull_from_the_named_device_asks_for_no_other(self):
        done = self.pull([100], connections=(CABLE, EMULATOR), options=["--device", "emulator-5554"])
        self.assertEqual(0, done.returncode, done.stderr)
        self.assertEqual({"-s emulator-5554"}, {" ".join(call.split()[:2]) for call in self.adb_calls()})

    def test_the_word_import_goes_to_the_phone_of_the_copy(self):
        import pull_snapshot
        steps = []
        with mock.patch.object(pull_snapshot, "DATA_DIR", self.data), \
                mock.patch.object(pull_snapshot, "which_phone", return_value=WIFI_NAME) as asked, \
                mock.patch.object(pull_snapshot, "pull") as pull, \
                mock.patch.object(pull_snapshot, "run_script", lambda path, argv: steps.append((path.name, argv))), \
                mock.patch.object(sys, "stdout", io.TextIOWrapper(io.BytesIO())):
            self.assertEqual(0, pull_snapshot.main([]))
        asked.assert_called_once_with(None)
        self.assertEqual(WIFI_NAME, pull.call_args.args[0])
        self.assertEqual(("backfill-personal-dict.py",
                          ["--phone-db", str(self.latest), "--apply", "--device", WIFI_NAME]), steps[-1])

    def test_the_summary_and_the_word_import_run_in_the_pulls_own_process(self):
        # Killing the pull then ends them too, so none goes on after its lock is free.
        script = self.root / "step-script.py"
        script.write_text("import os\ndef main(argv):\n    return (os.getpid(), argv)\n", encoding="utf-8")
        import pull_snapshot
        self.assertEqual((os.getpid(), ["a", "b"]), pull_snapshot.run_script(script, ["a", "b"]))

    def test_an_incomplete_snapshot_leaves_the_earlier_one_in_place(self):
        self.previous([100])
        done = self.pull([100, 200], bytes_lost=1)
        self.assertEqual(1, done.returncode)
        self.assertIn("size mismatch", done.stderr)
        self.assertEqual(["latest.db"], self.files())
        self.assertEqual([100], starts(self.latest))


if __name__ == "__main__":
    unittest.main()
