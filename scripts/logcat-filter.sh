#!/usr/bin/env bash
# Streams McPhee Keyboard logs (errors and structured diagnostics only; no user text).
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

LEVEL="${1:-D}"
PACKAGE="com.fuseki.mcpheekeyboard"

PID="$(adb shell pidof -s "$PACKAGE" 2>/dev/null || true)"
if [[ -n "$PID" ]]; then
  echo "Streaming logcat for PID $PID..."
  exec adb logcat --pid="$PID" -v time
else
  echo "Streaming KeyboardService, McPheeEngine & SwipeEngine tags..."
  exec adb logcat -v time \
    "KeyboardService:$LEVEL" \
    "McPheeEngine:$LEVEL" \
    "SwipeEngine:$LEVEL" \
    "AndroidRuntime:E" \
    "*:S"
fi
