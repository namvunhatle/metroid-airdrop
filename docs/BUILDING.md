# Building

## Kernel module (`qca_cld3_wcn7750.ko`)

Requirements: x86_64 Linux, ~25 GB free disk, a case-sensitive filesystem (do **not** build on macOS/APFS: the
kernel tree has files that differ only by case), `build-essential flex bc libssl-dev libelf-dev cpio rsync xz-utils
lz4 zlib1g-dev python3 git curl`.

```bash
export P3_WORK=$HOME/p3work          # scratch dir
bash kernel/scripts/build_all.sh     # toolchain -> source -> config -> build -> ABI check
```

Steps (each script can be run on its own):

| Script | What it does |
|---|---|
| `fetch_toolchain.sh` | downloads AOSP `clang-r510928` + kernel build-tools (~3.3 GB) |
| `fetch_source.sh` | shallow, blobless fetch of the Nothing kernel at `NOTHING_REF` (default: the pinned commit) |
| `prep_kernel.sh` | `.config` = phone `config.gz` + `sun_perf.config` + `Metroid.config`, `prepare scripts`, synthesises `Module.symvers` from the committed CRC table |
| `build_module.sh awdl` | copies the WLAN tree, applies patches 0001–0003, generates Kbuild for WCN7750, builds, strips |
| `verify_abi.sh awdl` | compares vermagic, the 527-symbol CRC table, `this_module` and ops-struct sizes with `kernel/abi/`; non-zero exit on mismatch |

Rebuilding after an OTA: find the new Nothing source commit/tag for your build, then
`NOTHING_REF=<commit> bash kernel/scripts/build_all.sh` (or run the `kernel` workflow with the `nothing_ref` input),
and replace `kernel/abi/` with data extracted from *your* new stock module. Patches may need adjusting.

### What the ABI check does and does not prove
The phone has no `Module.symvers`, so the CRCs come from the stock module's own `__versions`. A "0 mismatches" result
for those CRCs is therefore partly tautological; the independent evidence is vermagic, the struct sizes
(`cfg80211_ops` = 1032 etc.) and the fact that `cfg80211.ko` built from this tree with this config reproduces the stock
export CRCs byte for byte.

## Userspace
`userspace/scripts/build_owly.sh [out_dir]` builds static aarch64-musl `owly`, `owlyd`, `omdrop-owl`
(and `owly-listen`, which never transmits). `tools/*` are plain `cargo build --release --target aarch64-unknown-linux-musl`.
