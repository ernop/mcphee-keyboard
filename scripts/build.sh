#!/usr/bin/env bash
# Runs all JVM unit tests (native Kotlin McPhee + TapWordSuggester + SwipeDecoder)
# and builds the debug APK.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain

./gradlew :app:testDebugUnitTest :app:assembleDebug "$@"
echo "APK ready: $ROOT/app/build/outputs/apk/debug/app-debug.apk"
