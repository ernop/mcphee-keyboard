#!/usr/bin/env bash
# Pulls local typing telemetry SQLite database from an ADB-connected device into eval/data/
# and runs offline evaluation summary if python3 is available. Works on Linux, macOS, and Windows Git Bash.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

DEVICE=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    -d|--device)
      DEVICE="$2"
      shift 2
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

PKG="com.fuseki.mcpheekeyboard"
STAMP="$(date +%Y%m%d-%H%M%S)"
DATA_DIR="$ROOT/eval/data"
STAGE_DIR="$DATA_DIR/raw-$STAMP"
OUT_DB="$DATA_DIR/telemetry-$STAMP.db"
LATEST_DB="$DATA_DIR/latest.db"
mkdir -p "$STAGE_DIR"

MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" exec-out \
  "run-as $PKG sh -c 'cd databases && tar cf - mcphee_telemetry.db*'" \
  | tar xf - -C "$STAGE_DIR"

if [[ ! -f "$STAGE_DIR/mcphee_telemetry.db" ]]; then
  echo "ERROR: mcphee_telemetry.db not found inside $PKG (type at least once first)." >&2
  exit 1
fi

if command -v python3 >/dev/null 2>&1; then
  PY_STAGE="$(adb_host_path "$STAGE_DIR/mcphee_telemetry.db")"
  PY_OUT="$(adb_host_path "$OUT_DB")"
  python3 -c '
import shutil, sqlite3, sys
src_db, out_db = sys.argv[1], sys.argv[2]
# Open read-write on temporary copy of pulled files (db + -wal + -shm) to consolidate WAL cleanly.
conn = sqlite3.connect(src_db)
conn.execute("PRAGMA wal_checkpoint(TRUNCATE)")
dst = sqlite3.connect(out_db)
conn.backup(dst)
dst.close()
conn.close()
' "$PY_STAGE" "$PY_OUT"
  cp "$OUT_DB" "$LATEST_DB"
  rm -rf "$STAGE_DIR"
  echo "Telemetry saved to: $OUT_DB (also updated $LATEST_DB)"
  echo "---"
  python3 "$SCRIPT_DIR/eval-telemetry.py" "$OUT_DB"
else
  cp "$STAGE_DIR/mcphee_telemetry.db" "$OUT_DB"
  cp "$OUT_DB" "$LATEST_DB"
  rm -rf "$STAGE_DIR"
  echo "Telemetry saved to: $OUT_DB (python3 not found; skipping eval report)."
fi
