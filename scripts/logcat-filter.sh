#!/usr/bin/env bash
# Streams McPhee Keyboard logs (errors and structured diagnostics only; no user text).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk
use_phone

LEVEL="${1:-D}"
PACKAGE="com.fuseki.mcpheekeyboard"

PID="$(MSYS_NO_PATHCONV=1 adb shell pidof -s "$PACKAGE" 2>/dev/null | tr -d '\r\n' || true)"
if [[ -n "$PID" ]]; then
  echo "Streaming logcat for PID $PID..."
  exec adb logcat --pid="$PID" -v time
else
  echo "Streaming KeyboardService, PrefsStore, BoardFiles, McPheeEngine, SwipeEngine & VoiceDictation tags..."
  exec adb logcat -v time \
    "KeyboardService:$LEVEL" \
    "PrefsStore:$LEVEL" \
    "BoardFiles:$LEVEL" \
    "McPheeEngine:$LEVEL" \
    "SwipeEngine:$LEVEL" \
    "VoiceDictation:$LEVEL" \
    "SpeechRecognizer:$LEVEL" \
    "AndroidRuntime:E" \
    "*:S"
fi
