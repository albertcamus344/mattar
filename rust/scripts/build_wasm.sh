#!/usr/bin/env bash
set -euo pipefail

# Builds `mattar-wasm` for browsers and bundlers via wasm-pack, outputting `.wasm` + TypeScript
# bindings into `rust/pkg/web/`.
#
# Prerequisites:
#   rustup target add wasm32-unknown-unknown
#   cargo install wasm-pack

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WASM_CRATE="$ROOT_DIR/rust/mattar-wasm"
OUT_DIR="$ROOT_DIR/rust/pkg/web"

mkdir -p "$OUT_DIR"

echo "==> Building mattar-wasm (wasm32-unknown-unknown) via wasm-pack..."
wasm-pack build "$WASM_CRATE" \
  --release \
  --target web \
  --out-dir "$OUT_DIR" \
  -- --locked

echo "==> WebAssembly package generated at $OUT_DIR"
