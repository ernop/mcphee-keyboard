#!/usr/bin/env bash
# Pulls a verified, atomic, request-scoped local typing telemetry SQLite snapshot from an
# ADB-connected device into eval/data/ and runs offline evaluation summary.
# One `content read` stream from TelemetrySnapshotProvider: a status header, then the snapshot
# bytes. The phone removes the snapshot's file name before sending, so concurrent or interrupted
# pulls cannot remove each other's data and nothing is left on the phone to clean up.
# Afterwards the accepted words and the counts of words typed on this computer go to the phone
# (`backfill-personal-dict.py --apply`); `--no-word-sync` leaves the phone unchanged.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

DEVICE=""
EXTRA_EVAL_ARGS=()
WORD_SYNC=true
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
    --no-word-sync)
      WORD_SYNC=false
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

STAMP="$(date +%Y%m%d-%H%M%S)"
REQ_ID="$(python3 -c 'import secrets; print(secrets.token_hex(12))')"
DATA_DIR="$ROOT/eval/data"
OUT_DB="$DATA_DIR/telemetry-${STAMP}-${REQ_ID:0:8}.db"
STREAM_TMP="$DATA_DIR/.stream-${STAMP}-${REQ_ID}.tmp"
TMP_OUT_DB="$DATA_DIR/.telemetry-${STAMP}-${REQ_ID}.db.tmp"
TMP_LATEST_DB="$DATA_DIR/.latest-${STAMP}-${REQ_ID}.db.tmp"
LATEST_DB="$DATA_DIR/latest.db"
mkdir -p "$DATA_DIR"
trap 'rm -f "$STREAM_TMP" "$TMP_OUT_DB" "$TMP_LATEST_DB"' EXIT

# 1. `content read` reaches TelemetrySnapshotProvider (DUMP-gated, starting the app process if it
# is cold), which drains TelemetryRepository's single-writer queue, writes and checks a snapshot,
# removes its file name, and streams `SNAPSHOT_OK ...` followed by the bytes. `exec-out` keeps the
# stream binary-safe (no terminal line-ending conversion).
MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" exec-out \
  content read --uri "content://$AUTHORITY/snapshot/$REQ_ID" > "$STREAM_TMP"

PARSED_META="$(python3 "$SCRIPT_DIR/snapshot_stream.py" "$REQ_ID" \
  "$(adb_host_path "$STREAM_TMP")" "$(adb_host_path "$TMP_OUT_DB")")"
rm -f "$STREAM_TMP"

IFS=$'\t' read -r EXPECT_UV EXPECT_SESSIONS EXPECT_KEYS EXPECT_BYTES EXPECT_SHA256 STALE_REMOVED <<< "$PARSED_META"
echo "Received atomic snapshot: request_id=$REQ_ID v=$EXPECT_UV sessions=$EXPECT_SESSIONS keys=$EXPECT_KEYS bytes=$EXPECT_BYTES"
if [[ "$STALE_REMOVED" -gt 0 ]]; then
  echo "The phone removed $STALE_REMOVED stale snapshot file(s) left by an export that stopped mid-way."
fi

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

if [[ "$WORD_SYNC" == "true" ]]; then
  echo "---"
  python3 "$SCRIPT_DIR/backfill-personal-dict.py" --phone-db "$OUT_DB" --apply ${DEVICE:+--device "$DEVICE"}
fi
