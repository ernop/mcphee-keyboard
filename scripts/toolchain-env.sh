#!/usr/bin/env bash
# Shared JDK 21 and Android SDK toolchain resolver for Linux, macOS, and Windows Git Bash.
# Source this file after setting ROOT (repo root directory).

_is_windows_bash() {
  case "$(uname -s 2>/dev/null || true)" in
    MINGW*|MSYS*|CYGWIN*) return 0 ;;
    *) return 1 ;;
  esac
}

_to_posix_path() {
  local p="$1"
  if [[ -z "$p" ]]; then
    printf ''
  elif _is_windows_bash && command -v cygpath >/dev/null 2>&1; then
    cygpath -u "$p"
  else
    printf '%s' "$p"
  fi
}

_to_native_mixed_path() {
  local p="$1"
  if [[ -z "$p" ]]; then
    printf ''
  elif _is_windows_bash && command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$p"
  else
    printf '%s' "$p"
  fi
}

adb_host_path() {
  local p="$1"
  if _is_windows_bash && command -v cygpath >/dev/null 2>&1; then
    cygpath -w "$p"
  else
    printf '%s' "$p"
  fi
}

_java_major_version() {
  local java_bin="$1"
  local ver_line
  ver_line="$("$java_bin" -version 2>&1 | head -n 1 || true)"
  if [[ "$ver_line" =~ \"([0-9]+)(\.([0-9]+))? ]]; then
    local major="${BASH_REMATCH[1]}"
    if [[ "$major" == "1" && -n "${BASH_REMATCH[3]}" ]]; then
      printf '%s' "${BASH_REMATCH[3]}"
    else
      printf '%s' "$major"
    fi
  else
    printf '0'
  fi
}

_resolve_jdk21() {
  local cand_posix=""
  if [[ -n "${JAVA_HOME:-}" ]]; then
    cand_posix="$(_to_posix_path "$JAVA_HOME")"
    if [[ -x "$cand_posix/bin/java" ]]; then
      local ver
      ver="$(_java_major_version "$cand_posix/bin/java")"
      if (( ver >= 21 )); then
        printf '%s' "$cand_posix"
        return 0
      fi
    fi
  fi

  local opt_dir="$HOME/.local/opt"
  if [[ -d "$opt_dir" ]]; then
    local d
    while IFS= read -r d; do
      [[ -n "$d" && -x "$d/bin/java" ]] || continue
      local ver
      ver="$(_java_major_version "$d/bin/java")"
      if (( ver >= 21 )); then
        printf '%s' "$d"
        return 0
      fi
    done < <(find "$opt_dir" -maxdepth 1 -mindepth 1 -type d -name 'jdk-21*' 2>/dev/null | sort -r)
  fi

  return 1
}

_resolve_android_sdk() {
  local cand_posix=""
  if [[ -n "${ANDROID_HOME:-}" ]]; then
    cand_posix="$(_to_posix_path "$ANDROID_HOME")"
    if [[ -d "$cand_posix" ]]; then
      printf '%s' "$cand_posix"
      return 0
    fi
  fi

  if [[ -n "${ROOT:-}" && -f "$ROOT/local.properties" ]]; then
    local raw_sdk
    raw_sdk="$(grep -E '^sdk\.dir=' "$ROOT/local.properties" | head -n 1 | cut -d= -f2- | tr -d '\r' || true)"
    if [[ -n "$raw_sdk" ]]; then
      raw_sdk="${raw_sdk//\\:/:}"
      raw_sdk="${raw_sdk//\\\\/\\}"
      cand_posix="$(_to_posix_path "$raw_sdk")"
      if [[ -d "$cand_posix" ]]; then
        printf '%s' "$cand_posix"
        return 0
      fi
    fi
  fi

  local candidate
  for candidate in "$HOME/Android/Sdk" "$HOME/AppData/Local/Android/Sdk"; do
    if [[ -d "$candidate" ]]; then
      printf '%s' "$candidate"
      return 0
    fi
  done

  return 1
}

init_android_toolchain() {
  local require_jdk="true"
  if [[ "${1:-}" == "--no-jdk" ]]; then
    require_jdk="false"
  fi

  local sdk_posix
  if ! sdk_posix="$(_resolve_android_sdk)"; then
    echo "ERROR: Android SDK not found (checked ANDROID_HOME, local.properties, ~/Android/Sdk, ~/AppData/Local/Android/Sdk)" >&2
    exit 1
  fi
  export ANDROID_HOME="$(_to_native_mixed_path "$sdk_posix")"

  local extra_path="$sdk_posix/platform-tools"

  if [[ "$require_jdk" == "true" ]]; then
    local jdk_posix
    if ! jdk_posix="$(_resolve_jdk21)"; then
      echo "ERROR: JDK 21+ not found (JAVA_HOME='${JAVA_HOME:-}', checked $HOME/.local/opt/jdk-21*)" >&2
      exit 1
    fi
    export JAVA_HOME="$(_to_native_mixed_path "$jdk_posix")"
    extra_path="$jdk_posix/bin:$extra_path"
  fi

  export PATH="$extra_path:$PATH"
}

# All adb commands after this go to one phone: the one named in $1 or ANDROID_SERIAL, else the one that
# which_phone.py finds. Call it after init_android_toolchain.
use_phone() {
  local python=(python3)
  if _is_windows_bash; then
    python=(py -3)  # python3 can be the Microsoft Store's stand-in there
  fi
  ANDROID_SERIAL="$("${python[@]}" "$ROOT/scripts/which_phone.py" "${1:-}")" || exit 1
  export ANDROID_SERIAL
}
