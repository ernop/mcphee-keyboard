#!/usr/bin/env bash
# Runs canonical McPhee asset parity check (when sibling ../mcphee is present),
# JVM unit tests (with real QuickJS + mcphee.js), and builds the debug APK.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain

if [[ -x "$ROOT/../mcphee/scripts/sync-hosts.sh" ]]; then
  "$SCRIPT_DIR/sync-mcphee.sh" --check
fi

./gradlew :app:testDebugUnitTest :app:assembleDebug "$@"
echo "APK ready: $ROOT/app/build/outputs/apk/debug/app-debug.apk"
