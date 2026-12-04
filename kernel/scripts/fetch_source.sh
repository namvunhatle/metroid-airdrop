#!/usr/bin/env bash
# Fetch the Nothing kernel source at one exact commit (shallow, blobless + sparse to keep the runner disk small).
# NOTHING_REF may be a commit SHA, branch or tag (needed again after an OTA). Must run on a case-sensitive filesystem.
set -euo pipefail
. "$(dirname "$0")/common.sh"
mkdir -p "$K"; cd "$K"
[ -d .git ] || git init -q
git config core.ignoreCase false
git remote remove origin 2>/dev/null || true
git remote add origin "$NOTHING_URL"
git sparse-checkout init --no-cone
# Not needed to build one out-of-tree module: device trees only; Documentation/Kconfig and other arches are referenced by Kconfig (other architectures must stay: Kconfig files cross-reference them).
printf '%s\n' '/*' '!/arch/*/boot/dts/' > .git/info/sparse-checkout
git fetch -q --depth 1 --filter=blob:none origin "$NOTHING_REF"
git checkout -q -f FETCH_HEAD
echo "source commit: $(git rev-parse HEAD)"
du -sh "$K" | tail -1
