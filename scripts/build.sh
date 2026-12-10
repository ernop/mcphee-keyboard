#!/usr/bin/env bash
# Runs canonical McPhee asset parity check (when sibling ../mcphee is present),
# JVM unit tests (with real QuickJS + mcphee.js), and builds the debug APK.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
cd "$ROOT"

export JAVA_HOME="${JAVA_HOME:-$HOME/.local/opt/jdk-21.0.12.1+1}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"

if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
  echo "ERROR: JDK 21 not found at $JAVA_HOME" >&2
  exit 1
fi
if [[ ! -d "$ANDROID_HOME" ]]; then
  echo "ERROR: Android SDK not found at $ANDROID_HOME" >&2
  exit 1
fi

if [[ -x "$ROOT/../mcphee/scripts/sync-hosts.sh" ]]; then
  "$SCRIPT_DIR/sync-mcphee.sh" --check
fi

./gradlew :app:testDebugUnitTest :app:assembleDebug "$@"
echo "APK ready: $ROOT/app/build/outputs/apk/debug/app-debug.apk"
