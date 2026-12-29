#!/usr/bin/env bash
# Push local gitignored settings.json to the connected Android device's app-private files/settings.json.
# Never prints API keys or secrets.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
SRC="${1:-$ROOT/settings.json}"
PKG="com.fuseki.mcpheekeyboard"

if [[ ! -f "$SRC" ]]; then
  echo "ERROR: Config file not found at $SRC" >&2
  echo "Copy settings.example.json to settings.json and edit it first." >&2
  exit 1
fi

python3 - "$SRC" <<'PY'
import json, sys
with open(sys.argv[1], 'r', encoding='utf-8') as f:
    data = json.load(f)
url = (data.get('endpointUrl') or '').strip()
model = (data.get('model') or '').strip()
actions = data.get('actions') or []
img = data.get('imageGen') or {}
img_provider = img.get('activeProvider') or ''
img_keys = [k for k, v in (img.get('apiKeysByProvider') or {}).items() if (v or '').strip()]
img_prompts = img.get('prompts') or []
voice = data.get('voiceTranscribe') or {}
voice_model = (voice.get('model') or '').strip()
has_voice_key = bool((voice.get('apiKey') or '').strip())
if (not url or not model) and not img and not voice:
    raise SystemExit("ERROR: settings.json must set text LLM ('endpointUrl' + 'model'), 'imageGen', and/or 'voiceTranscribe'")
print(
    f"Validated config: text_model={model or '(unset)'} actions={len(actions)} "
    f"hasTextKey={'yes' if bool(data.get('apiKey')) else 'no'} "
    f"voiceModel={voice_model or '(default)'} hasVoiceKey={'yes' if has_voice_key else 'no'} "
    f"imageProvider={img_provider or '(default)'} imageKeys={len(img_keys)} imagePrompts={len(img_prompts)}"
)
PY

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain
use_phone

SUM="$(python3 -c 'import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$SRC")"

# `adb exec-in` would end the phone's shell as soon as the file is sent, before the commands after cat. An app that was
# never opened has no folder files yet. The phone compares what arrived before it replaces the file it has.
adb shell "run-as $PKG sh -c 'mkdir -p files && cat > files/settings.json.tmp && chmod 600 files/settings.json.tmp &&
  case \"\$(sha256sum files/settings.json.tmp)\" in
    $SUM*) mv files/settings.json.tmp files/settings.json ;;
    *) rm files/settings.json.tmp; echo \"ERROR: settings.json did not arrive whole. The phone keeps the one it had.\" >&2; exit 1 ;;
  esac'" < "$SRC"
echo "Pushed settings.json to device app-private storage."
