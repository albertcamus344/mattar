#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles `mattar-ffi-uniffi` into Android JNI shared libraries (`libmattar_ffi.so`)
# and generates matching Kotlin UniFFI bindings inside `app/src/main/java/uniffi/`.
#
# Prerequisites:
#   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
#   cargo install cargo-ndk
#   ANDROID_NDK_HOME set to Android NDK r26+

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
JNI_OUT="$ROOT_DIR/app/src/main/jniLibs"
KOTLIN_OUT="$ROOT_DIR/app/src/main/java"

mkdir -p "$JNI_OUT" "$KOTLIN_OUT"
rm -rf "$JNI_OUT/x86" "$KOTLIN_OUT/uniffi/mattar_ffi"

if [[ -n "${CARGO_TARGET_DIR:-}" && "$CARGO_TARGET_DIR" != /* ]]; then
  TARGET_DIR="$ROOT_DIR/$CARGO_TARGET_DIR"
else
  TARGET_DIR="${CARGO_TARGET_DIR:-$RUST_DIR/target}"
fi

cd "$RUST_DIR"

echo "==> Building 16 KB page-aligned libmattar_ffi.so for Android ABIs (arm64-v8a, armeabi-v7a, x86_64)..."
ANDROID_PAGE_SIZE_FLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:-${RUSTFLAGS:-}} $ANDROID_PAGE_SIZE_FLAGS" \
CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS="${CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS:-${RUSTFLAGS:-}} $ANDROID_PAGE_SIZE_FLAGS" \
CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS="${CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS:-${RUSTFLAGS:-}} $ANDROID_PAGE_SIZE_FLAGS" \
cargo ndk \
  --platform 26 \
  -t arm64-v8a \
  -t armeabi-v7a \
  -t x86_64 \
  -o "$JNI_OUT" \
  build --release --locked -p mattar-ffi-uniffi

echo "==> Building unstripped host cdylib for UniFFI Kotlin binding generation..."
cargo build --locked -p mattar-ffi-uniffi
HOST_LIB=""
for candidate in \
  "$TARGET_DIR/debug/libmattar_ffi.so" \
  "$TARGET_DIR/debug/libmattar_ffi.dylib" \
  "$TARGET_DIR/debug/mattar_ffi.dll"; do
  if [[ -f "$candidate" ]]; then
    HOST_LIB="$candidate"
    break
  fi
done

if [[ -z "$HOST_LIB" ]]; then
  echo "ERROR: Could not locate host libmattar_ffi library for uniffi-bindgen." >&2
  exit 1
fi

echo "==> Generating Kotlin UniFFI bindings into $KOTLIN_OUT..."
cargo run --locked --manifest-path "$RUST_DIR/mattar-ffi-uniffi/Cargo.toml" \
  --features cli \
  --bin uniffi-bindgen -- generate \
  --library "$HOST_LIB" \
  --config "$RUST_DIR/mattar-ffi-uniffi/uniffi.toml" \
  --language kotlin \
  --out-dir "$KOTLIN_OUT"

echo "==> Android Mattar Core build complete."
