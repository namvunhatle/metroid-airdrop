#!/usr/bin/env bash
# Download the AOSP kernel toolchain used by the stock build: clang-r510928 + kernel build-tools + plat build-tools (~3.3 GB).
set -euo pipefail
. "$(dirname "$0")/common.sh"
mkdir -p "$TC"
if [[ ! -x "$CLANG_DIR/bin/clang" ]]; then mkdir -p "$CLANG_DIR"
  curl -fSL --retry 3 "https://android.googlesource.com/platform/prebuilts/clang/host/linux-x86/+archive/refs/heads/main-kernel-build-2024/clang-r510928.tar.gz" | tar -xz -C "$CLANG_DIR"; fi
if [[ ! -d "$BT/include" ]]; then mkdir -p "$BT"
  curl -fSL --retry 3 "https://android.googlesource.com/kernel/prebuilts/build-tools/+archive/refs/heads/main/linux-x86.tar.gz" | tar -xz -C "$BT"; fi
if [[ ! -x "$PBT/bin/bison" ]]; then mkdir -p "$PBT/share/bison"
  curl -fSL --retry 3 "https://android.googlesource.com/platform/prebuilts/build-tools/+archive/refs/heads/main-kernel-build-2024/linux-x86.tar.gz" | tar -xz -C "$PBT"
  curl -fSL --retry 3 "https://android.googlesource.com/platform/prebuilts/build-tools/+archive/refs/heads/main-kernel-build-2024/common/bison.tar.gz" | tar -xz -C "$PBT/share/bison"; fi
echo TOOLCHAIN_OK; "$CLANG_DIR/bin/clang" --version | head -1
