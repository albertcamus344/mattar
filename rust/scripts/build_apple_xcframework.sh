#!/usr/bin/env bash
set -euo pipefail

# Builds universal iOS (device + simulator) and macOS static libraries for `mattar-ffi-uniffi`
# and packages them into `rust/dist/MattarCore.xcframework` plus Swift UniFFI bindings.
#
# Prerequisites (macOS host):
#   rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios aarch64-apple-darwin x86_64-apple-darwin

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
DIST_DIR="$RUST_DIR/dist"
SWIFT_OUT="$DIST_DIR/swift"

rm -rf "$DIST_DIR/MattarCore.xcframework" "$SWIFT_OUT"
mkdir -p "$DIST_DIR" "$SWIFT_OUT"

cd "$RUST_DIR"

TARGETS=(
  aarch64-apple-ios
  aarch64-apple-ios-sim
  x86_64-apple-ios
  aarch64-apple-darwin
  x86_64-apple-darwin
)

for target in "${TARGETS[@]}"; do
  echo "==> Building mattar-ffi-uniffi for $target..."
  cargo build --release --locked -p mattar-ffi-uniffi --target "$target"
done

mkdir -p "$DIST_DIR/ios-sim" "$DIST_DIR/macos"
lipo -create \
  "$RUST_DIR/target/aarch64-apple-ios-sim/release/libmattar_ffi.a" \
  "$RUST_DIR/target/x86_64-apple-ios/release/libmattar_ffi.a" \
  -output "$DIST_DIR/ios-sim/libmattar_ffi.a"

lipo -create \
  "$RUST_DIR/target/aarch64-apple-darwin/release/libmattar_ffi.a" \
  "$RUST_DIR/target/x86_64-apple-darwin/release/libmattar_ffi.a" \
  -output "$DIST_DIR/macos/libmattar_ffi.a"

echo "==> Generating Swift UniFFI bindings..."
cargo run --locked --manifest-path "$RUST_DIR/mattar-ffi-uniffi/Cargo.toml" \
  --features cli \
  --bin uniffi-bindgen -- generate \
  --library "$RUST_DIR/target/aarch64-apple-darwin/release/libmattar_ffi.dylib" \
  --language swift \
  --out-dir "$SWIFT_OUT"

echo "==> Packaging MattarCore.xcframework..."
xcodebuild -create-xcframework \
  -library "$RUST_DIR/target/aarch64-apple-ios/release/libmattar_ffi.a" -headers "$SWIFT_OUT" \
  -library "$DIST_DIR/ios-sim/libmattar_ffi.a" -headers "$SWIFT_OUT" \
  -library "$DIST_DIR/macos/libmattar_ffi.a" -headers "$SWIFT_OUT" \
  -output "$DIST_DIR/MattarCore.xcframework"

echo "==> Apple MattarCore.xcframework build complete."
