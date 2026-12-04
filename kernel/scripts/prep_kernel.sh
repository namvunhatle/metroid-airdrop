#!/usr/bin/env bash
# Build .config + "prepare scripts" so the kernel tree matches the phone's vermagic.
# config = the phone's /proc/config.gz (kernel/abi/stock_kernel_config.txt)
#        + vendor fragments sun_perf.config and Metroid.config from the source tree
# (cfg80211 is a vendor module, absent from config.gz; sun_perf.config sets CFG80211=m and NL80211_TESTMODE=y,
#  which changes sizeof(struct cfg80211_ops) to the stock 1032).
set -euo pipefail
. "$(dirname "$0")/common.sh"; setup_toolchain_env
mkdir -p "$KOUT"
cat "$P3_ROOT/kernel/abi/stock_kernel_config.txt" \
    "$K/arch/arm64/configs/vendor/sun_perf.config" \
    "$K/arch/arm64/configs/vendor/Metroid.config" > "$KOUT/.config"
sed -i 's|^CONFIG_LOCALVERSION_AUTO=y|# CONFIG_LOCALVERSION_AUTO is not set|' "$KOUT/.config"
sed -i 's|^CONFIG_MODULE_SIG_ALL=y|# CONFIG_MODULE_SIG_ALL is not set|' "$KOUT/.config"
sed -i 's|^CONFIG_UNUSED_KSYMS_WHITELIST=.*|CONFIG_UNUSED_KSYMS_WHITELIST=""|' "$KOUT/.config"
sed -i 's|^CONFIG_TRIM_UNUSED_KSYMS=y|# CONFIG_TRIM_UNUSED_KSYMS is not set|' "$KOUT/.config"
printf '%s\n' '-android15-8-maybe-dirty' > "$KOUT/localversion-android"
MK=(make -C "$K" O="$KOUT" ARCH=arm64 LLVM=1 LLVM_IAS=1 LOCALVERSION=""
    HOSTCC="$CLANG_DIR/bin/clang" HOSTCFLAGS="-I$BT/include"
    HOSTLDFLAGS="-L$BT/lib64 -Wl,-rpath,$BT/lib64")
"${MK[@]}" olddefconfig
# resolve_btfids fails for lack of host headers; that is expected (upstream builds with -k as well).
"${MK[@]}" -k -j"$(nproc)" prepare scripts || true
"${MK[@]}" kernelrelease
python3 "$(dirname "$0")/mk_symvers.py" "$P3_ROOT/kernel/abi/stock_ko_abi.json" "$P3_ROOT/kernel/abi/cfg80211_ksymtab.txt" "$KOUT/Module.symvers"
