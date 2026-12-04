#!/usr/bin/env bash
# Build static aarch64-musl owly / owlyd / omdrop-owl from t4t5/omdrop-owl with the patches in userspace/patches/.
# Also produces owly-listen-aarch64-musl (patch 0007: never transmits; for passive tests) when LISTEN=1.
# usage: build_owly.sh [out_dir]   needs: rustup (installed on demand), clang, lld
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT_DIR="${1:-$ROOT/out}"; WORK="${WORK_DIR:-$HOME/p3work-owly}"
OMDROP_OWL_URL="${OMDROP_OWL_URL:-https://github.com/t4t5/omdrop-owl.git}"
mkdir -p "$WORK" "$OUT_DIR"
command -v cargo >/dev/null || { curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --no-modify-path --default-toolchain stable; . "$HOME/.cargo/env"; }
rustup target add aarch64-unknown-linux-musl
SRC="$WORK/omdrop-owl"
if [ ! -d "$SRC/.git" ]; then   # $SRC may already exist (restored cargo target cache), so init in place instead of cloning
  mkdir -p "$SRC"; git -C "$SRC" init -q; git -C "$SRC" remote add origin "$OMDROP_OWL_URL"
  git -C "$SRC" fetch -q --depth 1 origin HEAD; git -C "$SRC" checkout -q -f FETCH_HEAD
fi
git -C "$SRC" reset -q --hard HEAD; git -C "$SRC" clean -fdq -e target
for p in "$ROOT"/userspace/patches/upstream/*.patch; do git -C "$SRC" apply "$p"; done
CLANG_BIN="${CLANG_BIN:-$(command -v clang-18 || command -v clang)}"
AR_BIN="${AR_BIN:-$(command -v llvm-ar-18 || command -v llvm-ar)}"
build() {
  ( cd "$SRC"
    CC_aarch64_unknown_linux_musl="$CLANG_BIN" CFLAGS_aarch64_unknown_linux_musl="--target=aarch64-unknown-linux-musl" \
    AR_aarch64_unknown_linux_musl="$AR_BIN" \
    CARGO_TARGET_AARCH64_UNKNOWN_LINUX_MUSL_RUSTFLAGS="-C linker=rust-lld -C linker-flavor=ld.lld -C target-feature=+crt-static -C link-self-contained=yes" \
      cargo build --release --target aarch64-unknown-linux-musl -p owly-cli -p owlyd -p omdrop-owl )
}
build
for b in owly owlyd omdrop-owl; do cp "$SRC/target/aarch64-unknown-linux-musl/release/$b" "$OUT_DIR/$b-aarch64-musl"; done
if [ "${LISTEN:-1}" = 1 ]; then
  git -C "$SRC" apply "$ROOT/userspace/patches/0007-owly-listen-only.diff"
  build
  cp "$SRC/target/aarch64-unknown-linux-musl/release/owly" "$OUT_DIR/owly-listen-aarch64-musl"
fi
ls -lh "$OUT_DIR"/*aarch64-musl
