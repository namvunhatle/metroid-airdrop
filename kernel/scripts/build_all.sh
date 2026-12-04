#!/usr/bin/env bash
# Whole kernel-module pipeline: toolchain -> source -> config -> build -> ABI verification.
# Needs x86_64 Linux, ~25 GB free, case-sensitive filesystem. See docs/BUILDING.md.
set -euo pipefail
D="$(dirname "$0")"
bash "$D/fetch_toolchain.sh"; bash "$D/fetch_source.sh"; bash "$D/prep_kernel.sh"
bash "$D/build_module.sh" awdl; bash "$D/verify_abi.sh" awdl
