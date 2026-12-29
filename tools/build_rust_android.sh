#!/usr/bin/env bash
# Cross-compiles crates/audio-driver-jni (wrapping #![forbid(unsafe_code)] audio-driver-core)
# into app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libaudio_driver_jni.so.
# Uses cargo-ndk if installed, or direct Android NDK clang linkers (zero crates.io deps required).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CRATES_DIR="$ROOT_DIR/crates"
OUT_JNI="$ROOT_DIR/app/src/main/jniLibs"

mkdir -p "$OUT_JNI/arm64-v8a" "$OUT_JNI/armeabi-v7a"

if command -v cargo-ndk >/dev/null 2>&1; then
    echo "Building Android .so libraries via cargo-ndk..."
    (cd "$CRATES_DIR" && cargo ndk -t arm64-v8a -t armeabi-v7a -o "$OUT_JNI" build --release -p audio-driver-jni)
    ls -lh "$OUT_JNI/arm64-v8a/libaudio_driver_jni.so" "$OUT_JNI/armeabi-v7a/libaudio_driver_jni.so"
    exit 0
fi

# Fallback: direct Android NDK clang cross-compilation without needing cargo-ndk
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$NDK_DIR" ]] && [[ -n "${ANDROID_HOME:-}" ]] && [[ -d "$ANDROID_HOME/ndk" ]]; then
    NDK_DIR="$(find "$ANDROID_HOME/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
fi

if [[ -z "$NDK_DIR" ]] || [[ ! -d "$NDK_DIR" ]]; then
    echo "ERROR: Neither cargo-ndk nor Android NDK found (set ANDROID_NDK_HOME or install ndk via sdkmanager)." >&2
    exit 1
fi

HOST_TAG="linux-x86_64"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"

echo "Using Android NDK toolchain: $TOOLCHAIN"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TOOLCHAIN/armv7a-linux-androideabi26-clang"

(cd "$CRATES_DIR" && cargo build --release -p audio-driver-jni --target aarch64-linux-android)
(cd "$CRATES_DIR" && cargo build --release -p audio-driver-jni --target armv7-linux-androideabi)

cp "$CRATES_DIR/target/aarch64-linux-android/release/libaudio_driver_jni.so" "$OUT_JNI/arm64-v8a/"
cp "$CRATES_DIR/target/armv7-linux-androideabi/release/libaudio_driver_jni.so" "$OUT_JNI/armeabi-v7a/"

ls -lh "$OUT_JNI/arm64-v8a/libaudio_driver_jni.so" "$OUT_JNI/armeabi-v7a/libaudio_driver_jni.so"
