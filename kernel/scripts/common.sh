# Shared environment for the kernel build scripts. Source it, do not execute it.
# Everything is relative to the repository checkout; override with environment variables.
P3_ROOT="${P3_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
P3_WORK="${P3_WORK:-$HOME/p3work}"          # scratch space (needs ~25 GB, must be a case-sensitive FS)
P3_OUT="${P3_OUT:-$P3_ROOT/out}"            # build products
# Nothing OSS kernel source: branch sm8735/b/mr, the commit the stock C5.0-260924 build was derived from.
NOTHING_URL="${NOTHING_URL:-https://github.com/NothingOSS/android_kernel_msm-6.6_nothing_sm8735}"
NOTHING_REF="${NOTHING_REF:-5f6161492828015935da9f041ca1b968fc00c88f}"
K="$P3_WORK/nothing"; KOUT="$P3_WORK/out"; TC="$P3_WORK/tc"; W="$P3_WORK/w"
CLANG_DIR="$TC/clang-r510928"; BT="$TC/build-tools"; PBT="$TC/plat-build-tools"
setup_toolchain_env() {
  export PATH="$CLANG_DIR/bin:$PBT/bin:$BT/bin:$PATH" LD_LIBRARY_PATH="$BT/lib64:$PBT/lib64:${LD_LIBRARY_PATH:-}"
  export BISON_PKGDATADIR="$PBT/share/bison" M4="$PBT/bin/m4"
}
