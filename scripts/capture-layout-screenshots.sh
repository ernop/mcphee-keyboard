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

if ! adb get-state >/dev/null 2>&1; then
  echo "ERROR: No Android device connected over ADB." >&2
  exit 1
fi

mkdir -p "$OUT_DIR"

./gradlew assembleDebugAndroidTest
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

trap 'adb shell "run-as $PKG rm -rf files/layout_screenshots" >/dev/null 2>&1 || true; adb uninstall "$TEST_PKG" >/dev/null 2>&1 || true' EXIT

adb shell am instrument -w \
  -e class com.fuseki.mcpheekeyboard.LayoutScreenshotTest \
  "$TEST_PKG/androidx.test.runner.AndroidJUnitRunner"

for f in c1_comb_1.png c2_comb_2.png c3_comb_3.png c3s_rare_super.png c4_comb_4.png c6_comb_6.png c8_comb_8.png c9_super_nav.png c9_voice_listening.png c10_c9_6col.png c11_c9_6col_15k.png c12_c9_6col_14k.png c13_c9_5col_13k.png c14_c9_5col_12k.png c15_c9_4col_10k.png c16_c9_10k.png c16_astra_c.png c16_astra_c_styled.png c16b_centered.png c16b_centered_styled.png c16c_astra.png c16c_astra_styled.png c17_c9_9k.png c18_c9_8k.png c19_c9_7k.png c20_c9_6k.png c21_c9_5k.png c16_alphabetical_minimal.png a2_voronoi_fixed.png r1_big8_quasi.png r2_merged_qwerty.png r3_split_qwerty.png r4_kalq.png r5_ernest_split.png layout_changer_bar.png; do
  adb exec-out "run-as $PKG cat files/layout_screenshots/$f" > "$OUT_DIR/$f"
done

ls -lh "$OUT_DIR"/*.png
echo "Screenshots saved to $OUT_DIR (main app and user data untouched)."
