#!/usr/bin/env python3
"""Splits the telemetry snapshot stream from `content read` into its status header and SQLite bytes.

Stream format (TelemetrySnapshotProvider): one ASCII line, `SNAPSHOT_OK k=v ...` or
`SNAPSHOT_ERROR <reason>`, then on success exactly `bytes=` snapshot bytes. Anything else (for
example the `content` tool's own error text) is reported as a failure.

Usage: snapshot_stream.py <request_id> <stream_file> <out_db>
Prints a tab-separated line: v, sessions, keys, bytes, sha256, stale_removed.
"""

import re
import shutil
import sys

NUMERIC_FIELDS = ("v", "sessions", "keys", "bytes", "stale_removed")


class SnapshotStreamError(Exception):
    pass


def _leading_text(first_line: bytes, stream) -> str:
    """Text lines up to the first status line, never snapshot bytes.

    `exec-out` carries the device command's stderr in the same stream, so a diagnostic can sit
    ahead of the header (and ahead of snapshot data). Reading stops at the first `SNAPSHOT_`
    line, which is ASCII metadata and is included, or at the first line that is not text.
    """
    shown = []
    line = first_line
    while line:
        if line.startswith(b"SNAPSHOT_"):
            shown.append(line.decode("ascii", errors="replace").strip())
            break
        try:
            text = line.decode("utf-8")
        except UnicodeDecodeError:
            text = None
        if text is None or "\x00" in text:
            shown.append("(binary data follows; not shown)")
            break
        shown.append(text.rstrip("\r\n"))
        line = stream.readline()
    return "\n".join(shown).strip()


def split_snapshot_stream(req_id: str, stream_path: str, out_db: str) -> dict:
    with open(stream_path, "rb") as stream:
        header = stream.readline()
        if not header.startswith(b"SNAPSHOT_OK "):
            text = _leading_text(header, stream)
            raise SnapshotStreamError(f"On-device snapshot export failed: {text or '(empty stream)'}")
        kv = {}
        for token in header.decode("ascii").split()[1:]:
            key, sep, value = token.partition("=")
            if sep:
                kv[key] = value
        if kv.get("request_id") != req_id:
            raise SnapshotStreamError(f"Snapshot request_id mismatch: expected={req_id} got={kv.get('request_id')}")
        if not re.fullmatch(r"[0-9a-f]{64}", kv.get("sha256", "")):
            raise SnapshotStreamError(f"Invalid snapshot sha256 metadata: {kv.get('sha256')!r}")
        for key in NUMERIC_FIELDS:
            if not kv.get(key, "").isdigit():
                raise SnapshotStreamError(f"Missing or invalid numeric field {key}={kv.get(key)!r}")
        with open(out_db, "wb") as out:
            shutil.copyfileobj(stream, out)
    return kv


def main(argv: list) -> int:
    req_id, stream_path, out_db = argv[1:4]
    try:
        kv = split_snapshot_stream(req_id, stream_path, out_db)
    except SnapshotStreamError as e:
        print(f"ERROR: {e}", file=sys.stderr)
        return 1
    print("\t".join([kv["v"], kv["sessions"], kv["keys"], kv["bytes"], kv["sha256"], kv["stale_removed"]]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
