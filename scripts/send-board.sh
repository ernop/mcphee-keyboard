#!/usr/bin/env bash
# Opens the page of the app that shows a board from a file (docs/FREE-BOARDS.md) on the connected phone, by the link that a web
# page would use as well. The page says what is wrong with the file, and nothing is kept before the user adds the board there.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"

if [[ $# -ne 1 || ! -f "$1" ]]; then
  echo "ERROR: Usage: scripts/send-board.sh <file of a board>" >&2
  exit 2
fi
# base64url has no character that a link or the phone's shell reads as anything else.
LINK="mcphee-keyboard://board#$(base64 < "$1" | tr -d '\r\n=' | tr '+/' '-_')"

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

# `am start` can end well although no page has opened.
if ! RESULT="$(MSYS_NO_PATHCONV=1 adb shell "am start -W -a android.intent.action.VIEW -d '$LINK' com.fuseki.mcpheekeyboard" 2>&1)" ||
  [[ "$RESULT" != *"Status: ok"* ]]; then
  echo "ERROR: The phone does not say that the page has opened: $RESULT" >&2
  exit 1
fi
echo "Opened on the phone: $1"
