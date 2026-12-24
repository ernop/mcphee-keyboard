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
if (not url or not model) and not img:
    raise SystemExit("ERROR: settings.json must set text LLM ('endpointUrl' + 'model') and/or 'imageGen'")
print(
    f"Validated config: text_model={model or '(unset)'} actions={len(actions)} "
    f"hasTextKey={'yes' if bool(data.get('apiKey')) else 'no'} "
    f"imageProvider={img_provider or '(default)'} imageKeys={len(img_keys)} imagePrompts={len(img_prompts)}"
)
PY

# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain
use_phone

adb exec-in "run-as $PKG sh -c 'cat > files/settings.json.tmp && chmod 600 files/settings.json.tmp && mv files/settings.json.tmp files/settings.json'" < "$SRC"
echo "Pushed settings.json to device app-private storage."
