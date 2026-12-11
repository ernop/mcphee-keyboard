#!/usr/bin/env bash
# Builds, installs, activates, and opens McPhee Keyboard Settings/Playground on an ADB-connected device.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/opt/jdk-21.0.12.1+1}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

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
adb "${DEVICE_ARG[@]}" install -r "$APK_PATH"

if [[ "$FULL" == "true" ]]; then
  IME_ID="com.fuseki.mcpheekeyboard/.KeyboardService"
  registered=false
  for _ in $(seq 1 20); do
    if adb "${DEVICE_ARG[@]}" shell ime list -s -a | grep -qF "$IME_ID"; then
      registered=true
      break
    fi
    sleep 0.25
  done
  if [[ "$registered" != "true" ]]; then
    echo "ERROR: $IME_ID did not register in InputMethodManager within 5s." >&2
    exit 1
  fi
  adb "${DEVICE_ARG[@]}" shell ime enable "$IME_ID"
  adb "${DEVICE_ARG[@]}" shell ime set "$IME_ID"
  adb "${DEVICE_ARG[@]}" shell am start -n com.fuseki.mcpheekeyboard/.SettingsActivity
fi

echo "Deploy complete."
