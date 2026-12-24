#!/usr/bin/env bash
# Builds libharper_jni.so for Android (arm64-v8a + optional x86_64) and host Linux JVM tests.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
CRATE_DIR="$ROOT/harper-jni"

export PATH="$HOME/.cargo/bin:$PATH"
# shellcheck source=scripts/toolchain-env.sh
source "$SCRIPT_DIR/toolchain-env.sh"
init_android_toolchain --no-jdk

NDK_DIR="$(find "$ANDROID_HOME/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
if [[ -z "$NDK_DIR" || ! -d "$NDK_DIR" ]]; then
  echo "ERROR: Android NDK not found under $ANDROID_HOME/ndk" >&2
  exit 1
fi
TOOLCHAIN_BIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ ! -d "$TOOLCHAIN_BIN" ]]; then
  echo "ERROR: NDK LLVM prebuilt toolchain missing at $TOOLCHAIN_BIN" >&2
  exit 1
fi

echo "Using NDK: $NDK_DIR"
cd "$CRATE_DIR"

# Nothing else runs the library's own tests
cargo test --release --lib

# 1. Host Linux x86_64 library for JVM unit tests
cargo build --release --lib

# 2. Android arm64-v8a (Pixel & modern Android devices) with 16KB page alignment
export CC_aarch64_linux_android="$TOOLCHAIN_BIN/aarch64-linux-android28-clang"
export AR_aarch64_linux_android="$TOOLCHAIN_BIN/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN_BIN/aarch64-linux-android28-clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$TOOLCHAIN_BIN/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"

cargo build --release --lib --target aarch64-linux-android

OUT_ARM64="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_ARM64"
cp "$CRATE_DIR/target/aarch64-linux-android/release/libharper_jni.so" "$OUT_ARM64/libharper_jni.so"

if [[ "${BUILD_ANDROID_X86_64:-0}" == "1" ]]; then
  export CC_x86_64_linux_android="$TOOLCHAIN_BIN/x86_64-linux-android28-clang"
  export AR_x86_64_linux_android="$TOOLCHAIN_BIN/llvm-ar"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN_BIN/x86_64-linux-android28-clang"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_AR="$TOOLCHAIN_BIN/llvm-ar"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
  cargo build --release --lib --target x86_64-linux-android
  OUT_X86="$ROOT/app/src/main/jniLibs/x86_64"
  mkdir -p "$OUT_X86"
  cp "$CRATE_DIR/target/x86_64-linux-android/release/libharper_jni.so" "$OUT_X86/libharper_jni.so"
fi

ls -lh "$CRATE_DIR/target/release/libharper_jni.so" "$OUT_ARM64/libharper_jni.so"
