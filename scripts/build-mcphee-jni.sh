#!/usr/bin/env bash
# Builds unified libmcphee_jni.so (mcphee-core + harper-core + shared Hunspell)
# for host Linux x86_64 JVM tests and Android arm64-v8a (16KB page aligned).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(dirname "$SCRIPT_DIR")"
CRATE_DIR="$ROOT/mcphee-jni"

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

# Run crate unit tests first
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
cp "$CRATE_DIR/target/aarch64-linux-android/release/libmcphee_jni.so" "$OUT_ARM64/libmcphee_jni.so"

if [[ "${BUILD_ANDROID_X86_64:-0}" == "1" ]]; then
  export CC_x86_64_linux_android="$TOOLCHAIN_BIN/x86_64-linux-android28-clang"
  export AR_x86_64_linux_android="$TOOLCHAIN_BIN/llvm-ar"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN_BIN/x86_64-linux-android28-clang"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_AR="$TOOLCHAIN_BIN/llvm-ar"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
  cargo build --release --lib --target x86_64-linux-android
  OUT_X86="$ROOT/app/src/main/jniLibs/x86_64"
  mkdir -p "$OUT_X86"
  cp "$CRATE_DIR/target/x86_64-linux-android/release/libmcphee_jni.so" "$OUT_X86/libmcphee_jni.so"
fi

ls -lh "$CRATE_DIR/target/release/libmcphee_jni.so" "$OUT_ARM64/libmcphee_jni.so"
