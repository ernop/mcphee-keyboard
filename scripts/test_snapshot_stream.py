#!/usr/bin/env python3
"""Tests for scripts/snapshot_stream.py (the pull side of TelemetrySnapshotProvider's stream)."""

import importlib.util
import os
import tempfile
import unittest

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location("snapshot_stream", os.path.join(SCRIPT_DIR, "snapshot_stream.py"))
snapshot_stream = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(snapshot_stream)

REQ = "abcdef0123456789"
SHA = "a" * 64
# Same field order as TelemetryStore.formatSnapshotOkLine (pinned in TelemetrySnapshotAndFencingTest).
OK_HEADER = f"SNAPSHOT_OK request_id={REQ} v=5 sessions=3 keys=40 bytes=21 sha256={SHA} stale_removed=1\n"
# SQLite bytes may contain newlines and NULs; only the first line is the header.
DB_BYTES = b"SQLite format 3\x00\n\x01\n\xff"


class SnapshotStreamTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.stream = os.path.join(self.tmp.name, "stream")
        self.db = os.path.join(self.tmp.name, "out.db")

    def tearDown(self):
        self.tmp.cleanup()

    def write_stream(self, data: bytes):
        with open(self.stream, "wb") as f:
            f.write(data)

    def test_ok_header_is_split_from_the_exact_snapshot_bytes(self):
        self.write_stream(OK_HEADER.encode("ascii") + DB_BYTES)
        kv = snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)
        self.assertEqual(kv["bytes"], "21")
        self.assertEqual(kv["stale_removed"], "1")
        with open(self.db, "rb") as f:
            self.assertEqual(f.read(), DB_BYTES)

    def test_device_error_line_is_reported(self):
        self.write_stream(b"SNAPSHOT_ERROR locked\n")
        with self.assertRaisesRegex(snapshot_stream.SnapshotStreamError, "SNAPSHOT_ERROR locked"):
            snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)
        self.assertFalse(os.path.exists(self.db))

    def test_content_tool_failure_text_is_reported_whole(self):
        self.write_stream(b"Error while accessing provider:com.fuseki.mcpheekeyboard.telemetry\njava.lang.SecurityException: x\n")
        with self.assertRaisesRegex(snapshot_stream.SnapshotStreamError, "SecurityException"):
            snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)

    def test_empty_stream_is_a_failure(self):
        self.write_stream(b"")
        with self.assertRaisesRegex(snapshot_stream.SnapshotStreamError, "empty stream"):
            snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)

    def test_header_for_another_request_is_rejected(self):
        self.write_stream(OK_HEADER.replace(REQ, "ffffffff00000000").encode("ascii") + DB_BYTES)
        with self.assertRaisesRegex(snapshot_stream.SnapshotStreamError, "request_id mismatch"):
            snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)

    def test_missing_numeric_field_is_rejected(self):
        self.write_stream(OK_HEADER.replace(" stale_removed=1", "").encode("ascii") + DB_BYTES)
        with self.assertRaisesRegex(snapshot_stream.SnapshotStreamError, "stale_removed"):
            snapshot_stream.split_snapshot_stream(REQ, self.stream, self.db)


if __name__ == "__main__":
    unittest.main()
