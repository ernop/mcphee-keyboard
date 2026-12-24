#!/usr/bin/env bash
# Pulls a verified, atomic, request-scoped local typing telemetry SQLite snapshot from an
# ADB-connected device into eval/data/latest.db and runs offline evaluation summary. The previous
# latest.db is replaced, or kept beside it under its date when the snapshot lacks recordings of it.
# One `content read` stream from TelemetrySnapshotProvider: a status header, then the snapshot
# bytes. The phone removes the snapshot's file name before sending, so concurrent or interrupted
# pulls cannot remove each other's data and nothing is left on the phone to clean up. Pulls into the
# same folder run one at a time: a second one waits until the first has ended.
# Afterwards the accepted words and the counts of words in sent mail go to the phone
# (`backfill-personal-dict.py --apply`). With `--copy-only` it stops after the copy: no summary,
# and the phone stays unchanged. Options: -d/--device <serial>, --show-samples, --copy-only.
# The steps are in scripts/pull_snapshot.py; this sets up the Android tools for it.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 is required to verify SQLite snapshot integrity (no unverified fallback)." >&2
  exit 1
fi

exec python3 "$SCRIPT_DIR/pull_snapshot.py" "$@"
