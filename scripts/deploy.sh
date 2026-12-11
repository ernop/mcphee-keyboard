#!/usr/bin/env bash
# Builds, installs, activates, and opens McPhee Keyboard Settings/Playground on an ADB-connected device.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain

FULL=false
SKIP_BUILD=false
DEVICE=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --full|-full)
      FULL=true
      shift
      ;;
    --skip-build|-skipBuild)
      SKIP_BUILD=true
      shift
      ;;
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

if [[ "$SKIP_BUILD" != "true" ]]; then
  "$SCRIPT_DIR/build.sh"
fi

APK_PATH="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
adb "${DEVICE_ARG[@]}" install -r "$(adb_host_path "$APK_PATH")"

if [[ "$FULL" == "true" ]]; then
  IME_ID="com.fuseki.mcpheekeyboard/.KeyboardService"
  registered=false
  for _ in $(seq 1 20); do
    if MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell ime list -s -a | tr -d '\r' | grep -qF "$IME_ID"; then
      registered=true
      break
    fi
    sleep 0.25
  done
  if [[ "$registered" != "true" ]]; then
    echo "ERROR: $IME_ID did not register in InputMethodManager within 5s." >&2
    exit 1
  fi
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell ime enable "$IME_ID"
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell ime set "$IME_ID"
  SPELL_ID="com.fuseki.mcpheekeyboard/.McPheeSpellCheckerService"
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell settings put secure spell_checker_enabled 1
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell settings put secure selected_spell_checker "$SPELL_ID"
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell settings put secure selected_spell_checker_subtype 0
  MSYS_NO_PATHCONV=1 adb "${DEVICE_ARG[@]}" shell am start -n com.fuseki.mcpheekeyboard/.SettingsActivity
fi

echo "Deploy complete."
