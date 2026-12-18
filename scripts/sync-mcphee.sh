#!/usr/bin/env bash
# Syncs or checks canonical McPhee linguistic data and shared spec files from sibling ../mcphee
# into app/src/main/assets/mcphee (without copying retired web JS/CSS runtime bundles).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
MCPHEE_SYNC="$ROOT/../mcphee/scripts/sync-hosts.sh"
TARGET="$ROOT/app/src/main/assets/mcphee"

if [[ ! -x "$MCPHEE_SYNC" ]]; then
  echo "ERROR: McPhee sync script not found at $MCPHEE_SYNC" >&2
  exit 1
fi

if [[ "${1:-}" == "--check" ]]; then
  exec "$MCPHEE_SYNC" --data-only --check "$TARGET"
fi

exec "$MCPHEE_SYNC" --data-only "$TARGET"
