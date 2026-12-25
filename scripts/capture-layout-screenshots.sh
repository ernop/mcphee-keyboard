#!/usr/bin/env bash
# Safely renders real on-device PNG screenshots of every McPhee Keyboard layout
# using `assembleDebugAndroidTest` + `am instrument` WITHOUT uninstalling the
# main app or wiping user data. (`./gradlew connectedDebugAndroidTest` can do both, so the build
# refuses it on a phone.)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
OUT_DIR="${1:-$ROOT/eval/screenshots}"
PKG="com.fuseki.mcpheekeyboard"
TEST_PKG="${PKG}.test"

cd "$ROOT"
# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain
use_phone

mkdir -p "$OUT_DIR"

./gradlew assembleDebugAndroidTest
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

trap 'adb shell "run-as $PKG rm -rf files/layout_screenshots" >/dev/null 2>&1 || true; adb uninstall "$TEST_PKG" >/dev/null 2>&1 || true' EXIT

# `am instrument` itself ends well when the test fails.
RESULT="$(adb shell am instrument -w \
  -e class com.fuseki.mcpheekeyboard.LayoutScreenshotTest \
  "$TEST_PKG/androidx.test.runner.AndroidJUnitRunner")"
echo "$RESULT"
if [[ "$RESULT" != *"OK ("* ]]; then
  echo "ERROR: the test that renders the pictures failed; none was copied" >&2
  exit 1
fi

# The test names the pictures: all that it left are copied.
adb exec-out "run-as $PKG tar -cf - -C files/layout_screenshots ." | tar -xf - -C "$OUT_DIR"

ls -lh "$OUT_DIR"/*.png
echo "Screenshots saved to $OUT_DIR (main app and user data untouched)."
