#!/usr/bin/env bash
# Build qca_cld3_wcn7750.ko. usage: build_module.sh [awdl|orig]   (orig = unpatched baseline)
set -euo pipefail
. "$(dirname "$0")/common.sh"; setup_toolchain_env
VAR=${1:-awdl}
# Reproducible build: fixed identity/timestamp, and build-location-independent paths in __FILE__/debug info,
# so two builds in different directories or machines give the same sha256.
export KBUILD_BUILD_TIMESTAMP="Thu Jan  1 00:00:00 UTC 1970" KBUILD_BUILD_USER=metroid KBUILD_BUILD_HOST=metroid-ci
export SOURCE_DATE_EPOCH=0 LC_ALL=C TZ=UTC
export KCFLAGS="-ffile-prefix-map=$K=/src/kernel -ffile-prefix-map=$KOUT=/src/kout -ffile-prefix-map=$W=/src/wlan -fdebug-prefix-map=$K=/src/kernel -fdebug-prefix-map=$W=/src/wlan"
SRC="$K/vendor/qcom/opensource/wlan"
mkdir -p "$P3_OUT"
# module.lds: the prepare step stops at resolve_btfids, so generate it by hand like upstream does
[ -f "$KOUT/scripts/module.lds" ] || clang -E -P -D__KERNEL__ -D__ASSEMBLY__ -DLINKER_SCRIPT \
  -I"$K/arch/arm64/include" -I"$KOUT/arch/arm64/include/generated" -I"$K/include" -I"$KOUT/include" \
  -include "$K/include/linux/kconfig.h" "$K/scripts/module.lds.S" -o "$KOUT/scripts/module.lds"
rm -rf "$W"; mkdir -p "$W"; cp -a "$SRC/." "$W/"
if [ "$VAR" = awdl ]; then
  P="$P3_ROOT/kernel/patches"
  ( cd "$W/qcacld-3.0" && patch -p1 --no-backup-if-mismatch < "$P/0001-qcacld-3.0-wcn7750-concurrent-awdl.patch" \
                       && patch -p1 --no-backup-if-mismatch < "$P/0003-awdl-enable-restarts-psoc.patch" \
                       && patch -p1 --no-backup-if-mismatch < "$P/0004-qcacld-3.0-wondertap-probe-vdev-type.patch" )
  ( cd "$W/qca-wifi-host-cmn" && patch -p1 --no-backup-if-mismatch < "$P/0002-qca-wifi-host-cmn-wcn7750-awdl-mon-coexist.patch" )
fi
rm -f "$W"/qcacld-3.0/Kbuild.orig
python3 "$P3_ROOT/kernel/scripts/gen_kbuild_wcn7750.py" --qcacld-dir "$W/qcacld-3.0" --kernel-src "$K" --kernel-out "$KOUT" \
  --wlan-platform-inc "$W/platform/inc" \
  --dataipa-inc "$K/vendor/qcom/opensource/dataipa/drivers/platform/msm/include" \
  --disable-panic-on-bug \
  $(for d in cnss_utils cnss_prealloc cnss_genl icnss2; do echo --dep-defconfig "$W/platform/$d/sun_gki_defconfig"; done)
make -C "$K" O="$KOUT" M="$W/qcacld-3.0" ARCH=arm64 LLVM=1 LLVM_IAS=1 LOCALVERSION="" KBUILD_MODPOST_WARN=0 \
  -j"${JOBS:-$(nproc)}" modules
llvm-strip --strip-debug -o "$P3_OUT/qca_cld3_wcn7750-$VAR.ko" "$W/qcacld-3.0/qca_cld3_wcn7750.ko"
( cd "$P3_OUT" && sha256sum "qca_cld3_wcn7750-$VAR.ko" | tee "qca_cld3_wcn7750-$VAR.ko.sha256" )
