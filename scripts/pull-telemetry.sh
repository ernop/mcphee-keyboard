#!/usr/bin/env bash
# Pulls a verified, atomic, request-scoped local typing telemetry SQLite snapshot from an
# ADB-connected device into eval/data/ and runs offline evaluation summary.
# Uses one synchronous provider-call export protocol (no PID-check / raw WAL copy races, no
# broadcast deadline: `content call` waits on a binder thread until the snapshot is verified).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

DEVICE=""
REMOVE_LEFTOVERS=0
EXTRA_EVAL_ARGS=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    -d|--device)
      DEVICE="$2"
      shift 2
      ;;
    --show-samples)
      EXTRA_EVAL_ARGS+=("--show-samples")
      shift
      ;;
    --remove-leftover-snapshots)
      # Deletes every snapshot file on the phone; run only when no other pull is in progress.
      REMOVE_LEFTOVERS=1
      shift
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 2
      ;;
  esac
done

DEVICE_ARG=()
if [[ -n "$DEVICE" ]]; then
  DEVICE_ARG=(-s "$DEVICE")
fi

if ! adb "${DEVICE_ARG[@]}" get-state >/dev/null 2>&1; then
  echo "ERROR: No Android device connected over ADB." >&2
  exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 is required to verify SQLite snapshot integrity (no unverified fallback)." >&2
  exit 1
fi

PKG="com.fuseki.mcpheekeyboard"
AUTHORITY="$PKG.telemetry"

if [[ $REMOVE_LEFTOVERS -eq 1 ]]; then
  REMOVE_OUT="$(adb "${DEVICE_ARG[@]}" shell content call --uri "content://$AUTHORITY" --method remove_snapshots 2>&1)" || {
    echo "ERROR: Snapshot removal call failed:" >&2
    echo "$REMOVE_OUT" >&2
    exit 1
  }
  if [[ "$REMOVE_OUT" != *"result=SNAPSHOTS_REMOVED count="* ]]; then
    echo "ERROR: On-device snapshot removal failed: $REMOVE_OUT" >&2
    exit 1
  fi
  echo "$REMOVE_OUT"
  exit 0
fi
STAMP="$(date +%Y%m%d-%H%M%S)"
REQ_ID="$(python3 -c 'import secrets; print(secrets.token_hex(12))')"
DATA_DIR="$ROOT/eval/data"
OUT_DB="$DATA_DIR/telemetry-${STAMP}-${REQ_ID:0:8}.db"
TMP_OUT_DB="$DATA_DIR/.telemetry-${STAMP}-${REQ_ID}.db.tmp"
TMP_LATEST_DB="$DATA_DIR/.latest-${STAMP}-${REQ_ID}.db.tmp"
LATEST_DB="$DATA_DIR/latest.db"
# Derived from REQ_ID up front (the device must report exactly this path) so cleanup always
# targets this request's snapshot, even when the export call itself fails.
REMOTE_REL="telemetry_snapshots/telemetry_snapshot_${REQ_ID}.db"
mkdir -p "$DATA_DIR"

cleanup() {
  local status=$?
  rm -f "$TMP_OUT_DB" "$TMP_LATEST_DB"
  if ! adb "${DEVICE_ARG[@]}" shell "run-as $PKG rm -f files/$REMOTE_REL files/${REMOTE_REL}.tmp" >/dev/null; then
    echo "ERROR: Could not remove on-device snapshot files/$REMOTE_REL; later pulls will report it, and --remove-leftover-snapshots deletes it." >&2
    if [[ $status -eq 0 ]]; then status=1; fi
  fi
  exit "$status"
}
trap cleanup EXIT

# 1. Single synchronous export call: `content call` reaches TelemetrySnapshotProvider (DUMP-gated,
# starting the app process if it is cold), which drains TelemetryRepository's single-writer queue,
# counts other requests' snapshot files (never deleting them), and writes this request's snapshot.
CALL_OUT="$(adb "${DEVICE_ARG[@]}" shell content call \
  --uri "content://$AUTHORITY" \
  --method export_snapshot \
  --arg "$REQ_ID" 2>&1)" || {
  echo "ERROR: Snapshot export call failed:" >&2
  echo "$CALL_OUT" >&2
  exit 1
}

PARSED_META="$(python3 - "$REQ_ID" "$REMOTE_REL" "$CALL_OUT" <<'PY'
import re, sys

req_id, expected_rel, out = sys.argv[1], sys.argv[2], sys.argv[3]
# `content call` prints `Result: Bundle[{result=SNAPSHOT_OK k=v ...}]`; the status line has no braces.
m = re.search(r'result=(SNAPSHOT_[A-Z]+[^{}]*)\}\]', out)
data_str = m.group(1).strip() if m else ""

if not data_str.startswith("SNAPSHOT_OK "):
    print(f"ERROR: On-device snapshot export failed: {data_str or out.strip()}", file=sys.stderr)
    sys.exit(1)

kv = {}
for token in data_str.split()[1:]:
    if "=" in token:
        k, v = token.split("=", 1)
        kv[k] = v

if kv.get("request_id") != req_id:
    print(f"ERROR: Snapshot request_id mismatch: expected={req_id} got={kv.get('request_id')}", file=sys.stderr)
    sys.exit(1)
if kv.get("file") != expected_rel:
    print(f"ERROR: Unexpected snapshot path: expected={expected_rel} got={kv.get('file')}", file=sys.stderr)
    sys.exit(1)
sha = kv.get("sha256", "")
if not re.fullmatch(r"[0-9a-f]{64}", sha):
    print(f"ERROR: Invalid snapshot sha256 metadata: {sha!r}", file=sys.stderr)
    sys.exit(1)
for key in ("v", "sessions", "keys", "bytes", "other_snapshots"):
    if not kv.get(key, "").isdigit():
        print(f"ERROR: Missing or invalid numeric field {key}={kv.get(key)!r}", file=sys.stderr)
        sys.exit(1)

print(f"{kv['v']}\t{kv['sessions']}\t{kv['keys']}\t{kv['bytes']}\t{sha}\t{kv['other_snapshots']}")
PY
)"

IFS=$'\t' read -r EXPECT_UV EXPECT_SESSIONS EXPECT_KEYS EXPECT_BYTES EXPECT_SHA256 OTHER_SNAPSHOTS <<< "$PARSED_META"
echo "On-device atomic snapshot ready: request_id=$REQ_ID v=$EXPECT_UV sessions=$EXPECT_SESSIONS keys=$EXPECT_KEYS bytes=$EXPECT_BYTES"
if [[ "$OTHER_SNAPSHOTS" -gt 0 ]]; then
  echo "WARNING: $OTHER_SNAPSHOTS other snapshot file(s) are on the phone, from interrupted or still-running pulls." >&2
  echo "  When no other pull is running: ./scripts/pull-telemetry.sh --remove-leftover-snapshots" >&2
fi

MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" exec-out \
  "run-as $PKG cat files/$REMOTE_REL" > "$TMP_OUT_DB"

# 2. Mandatory byte-size, SHA-256 identity/freshness, SQLite integrity, and row-count verification
# BEFORE publishing to OUT_DB / latest.db.
PY_VERIFY="$(adb_host_path "$TMP_OUT_DB")"
python3 - "$PY_VERIFY" "$EXPECT_BYTES" "$EXPECT_SHA256" "$EXPECT_UV" "$EXPECT_SESSIONS" "$EXPECT_KEYS" <<'PY'
import hashlib, os, sqlite3, sys

db_path, exp_bytes, exp_sha, exp_uv, exp_sessions, exp_keys = sys.argv[1:7]
exp_bytes = int(exp_bytes)
exp_uv = int(exp_uv)
exp_sessions = int(exp_sessions)
exp_keys = int(exp_keys)

actual_bytes = os.path.getsize(db_path)
if actual_bytes != exp_bytes:
    print(f"ERROR: Pulled snapshot size mismatch: expected={exp_bytes} got={actual_bytes}", file=sys.stderr)
    sys.exit(1)

h = hashlib.sha256()
with open(db_path, "rb") as f:
    for chunk in iter(lambda: f.read(65536), b""):
        h.update(chunk)
actual_sha = h.hexdigest()
if actual_sha != exp_sha:
    print(f"ERROR: Pulled snapshot SHA-256 mismatch: expected={exp_sha} got={actual_sha}", file=sys.stderr)
    sys.exit(1)

conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
check = conn.execute("PRAGMA integrity_check").fetchall()
if check != [("ok",)]:
    print(f"ERROR: Pulled SQLite DB failed PRAGMA integrity_check: {check}", file=sys.stderr)
    sys.exit(1)
uv = conn.execute("PRAGMA user_version").fetchone()[0]
sessions = conn.execute("SELECT COUNT(*) FROM typing_sessions").fetchone()[0]
keys = conn.execute("SELECT COUNT(*) FROM key_events").fetchone()[0]
conn.close()

if uv != exp_uv or sessions != exp_sessions or keys != exp_keys:
    print(
        f"ERROR: Snapshot metadata mismatch: expected=(v={exp_uv}, sessions={exp_sessions}, keys={exp_keys}) "
        f"got=(v={uv}, sessions={sessions}, keys={keys})",
        file=sys.stderr,
    )
    sys.exit(1)

print(f"Verified SQLite integrity_check=ok sha256={actual_sha[:12]}.. (user_version={uv}, sessions={sessions}, key_events={keys})")
PY

# 3. Atomic publish so eval/data/latest.db is never half-written or corrupt.
cp "$TMP_OUT_DB" "$TMP_LATEST_DB"
mv -f "$TMP_OUT_DB" "$OUT_DB"
mv -f "$TMP_LATEST_DB" "$LATEST_DB"

echo "Telemetry saved to: $OUT_DB (also updated $LATEST_DB)"
echo "---"
python3 "$SCRIPT_DIR/eval-telemetry.py" "$OUT_DB" "${EXTRA_EVAL_ARGS[@]}"
