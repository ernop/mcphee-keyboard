#!/usr/bin/env bash
# Pulls a verified, atomic local typing telemetry SQLite snapshot from an ADB-connected device
# into eval/data/ and runs offline evaluation summary. Works on Linux, macOS, and Windows Git Bash.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

DEVICE=""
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
ACTION_SNAPSHOT="com.fuseki.mcpheekeyboard.ACTION_EXPORT_TELEMETRY_SNAPSHOT"
STAMP="$(date +%Y%m%d-%H%M%S)"
DATA_DIR="$ROOT/eval/data"
STAGE_DIR="$DATA_DIR/raw-$STAMP"
OUT_DB="$DATA_DIR/telemetry-$STAMP.db"
TMP_OUT_DB="$DATA_DIR/.telemetry-$STAMP.db.tmp"
TMP_LATEST_DB="$DATA_DIR/.latest-$STAMP.db.tmp"
LATEST_DB="$DATA_DIR/latest.db"
mkdir -p "$STAGE_DIR"
cleanup() {
  rm -rf "$STAGE_DIR" "$TMP_OUT_DB" "$TMP_LATEST_DB"
}
trap cleanup EXIT

# 1. Primary path: ask the running KeyboardService (via DUMP-gated ordered broadcast) to flush its
# single-writer queue and emit a verified standalone VACUUM INTO snapshot at files/telemetry_snapshot.db.
BCAST_OUT="$(adb "${DEVICE_ARG[@]}" shell am broadcast -a "$ACTION_SNAPSHOT" -p "$PKG" 2>&1 || true)"

if [[ "$BCAST_OUT" == *"SNAPSHOT_OK"* ]]; then
  echo "On-device atomic snapshot ready: $(echo "$BCAST_OUT" | grep -o 'SNAPSHOT_OK[^"]*')"
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" exec-out \
    "run-as $PKG cat files/telemetry_snapshot.db" > "$TMP_OUT_DB"
  adb "${DEVICE_ARG[@]}" shell "run-as $PKG rm -f files/telemetry_snapshot.db" >/dev/null 2>&1 || true
else
  # Process not running (quiescent) -> safe to pull databases/mcphee_telemetry.db* and consolidate WAL.
  PID_OUT="$(adb "${DEVICE_ARG[@]}" shell "pidof $PKG || true" | tr -d '\r\n ')"
  if [[ -n "$PID_OUT" ]]; then
    echo "ERROR: $PKG is running (pid=$PID_OUT) but did not respond with SNAPSHOT_OK to $ACTION_SNAPSHOT." >&2
    echo "Broadcast output: $BCAST_OUT" >&2
    echo "Refusing unsafe live WAL copy. Focus a text field so KeyboardService is bound (or force-stop the app), then retry." >&2
    exit 1
  fi

  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" exec-out \
    "run-as $PKG sh -c 'cd databases && tar cf - mcphee_telemetry.db*'" \
    | tar xf - -C "$STAGE_DIR"

  if [[ ! -f "$STAGE_DIR/mcphee_telemetry.db" ]]; then
    echo "ERROR: mcphee_telemetry.db not found inside $PKG (type at least once first)." >&2
    exit 1
  fi

  PY_STAGE="$(adb_host_path "$STAGE_DIR/mcphee_telemetry.db")"
  PY_TMP_OUT="$(adb_host_path "$TMP_OUT_DB")"
  python3 -c '
import sqlite3, sys
src_db, out_db = sys.argv[1], sys.argv[2]
conn = sqlite3.connect(src_db)
conn.execute("PRAGMA wal_checkpoint(TRUNCATE)")
dst = sqlite3.connect(out_db)
conn.backup(dst)
dst.close()
conn.close()
' "$PY_STAGE" "$PY_TMP_OUT"
fi

# 2. Mandatory integrity & schema verification BEFORE publishing to OUT_DB / latest.db.
PY_VERIFY="$(adb_host_path "$TMP_OUT_DB")"
python3 -c '
import sqlite3, sys
db_path = sys.argv[1]
conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
check = conn.execute("PRAGMA integrity_check").fetchall()
if check != [("ok",)]:
    print(f"ERROR: Pulled SQLite DB failed PRAGMA integrity_check: {check}", file=sys.stderr)
    sys.exit(1)
uv = conn.execute("PRAGMA user_version").fetchone()[0]
sessions = conn.execute("SELECT COUNT(*) FROM typing_sessions").fetchone()[0]
keys = conn.execute("SELECT COUNT(*) FROM key_events").fetchone()[0]
conn.close()
print(f"Verified SQLite integrity_check=ok (user_version={uv}, sessions={sessions}, key_events={keys})")
' "$PY_VERIFY"

# 3. Atomic publish so eval/data/latest.db is never half-written or corrupt.
cp "$TMP_OUT_DB" "$TMP_LATEST_DB"
mv -f "$TMP_OUT_DB" "$OUT_DB"
mv -f "$TMP_LATEST_DB" "$LATEST_DB"

echo "Telemetry saved to: $OUT_DB (also updated $LATEST_DB)"
echo "---"
python3 "$SCRIPT_DIR/eval-telemetry.py" "$OUT_DB" "${EXTRA_EVAL_ARGS[@]}"
