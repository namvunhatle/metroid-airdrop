# metroid-airdrop

Native **AirDrop (AWDL)** on the **Nothing Phone (3)** (codename **Metroid**, SM8735, Wi-Fi WCN7750), without
Apple hardware. A port of [Th0rgal/qualcomm-airdrop](https://github.com/Th0rgal/qualcomm-airdrop) (Razr 60 Ultra /
WCN7851) to the Nothing Phone (3): patched Qualcomm WLAN driver + a userspace AWDL/AirDrop stack.

> **Experimental. Needs a rooted phone. Only matches OS build `C5.0-260924` (kernel `6.6.127-android15-8`).**
> After an OTA the module must be rebuilt. Not affiliated with Apple, Nothing or Qualcomm.

## AirDrop works

Real devices, real transfers, a Nothing Phone (3) with no Apple hardware involved. Screenshots from a test on 2026-12-06.

<p align="center">
  <img src="docs/images/iphone-to-phone.jpg" alt="An iPhone finds the Phone (3) in its AirDrop sheet; the phone shows 'iPhone wants to send' with Accept and Decline" width="62%">
  <img src="docs/images/phone-share-sheet.jpg" alt="Phone (3) share sheet showing the file as sent to the Mac" width="30%">
</p>

- **iPhone sees the phone** in its AirDrop sheet as `namvunhatle Phone (3)`, and the phone raises the incoming-file prompt
  ("iPhone wants to send ...", Accept / Decline). Wi-Fi is off, as expected in AirDrop mode.
- **Phone → Mac:** the app's share sheet lists the nearby Macs ("Very close") and ends in "Sent ... · 1.1 MB" for the PNG sent to the Mac.

<p align="center">
  <img src="docs/images/mac-sending.png" alt="macOS AirDrop window sending to the Phone (3)" width="46%">
  <img src="docs/images/mac-incoming.png" alt="macOS notification: the Phone (3) would like to share a photo, Decline or Accept" width="46%">
</p>

- **Mac → phone:** Finder's AirDrop window shows the phone as a peer and sends to it.
- **Phone → Mac:** macOS shows "namvunhatle's Phone (3) would like to share a photo" with Accept / Decline.

The Mac and the phone each need the other in range and set to receive from **Everyone**. See [Status](#status) for what is
verified end to end and what is still slow or untested, and [Speed](#speed) for measured throughput; the screenshots show
the handshake, not speed.

## Status

| Area | State |
|---|---|
| Driver builds from Nothing's open source, ABI identical to stock (vermagic, 527 symbol CRCs, struct sizes) | works |
| AWDL RX/TX through firmware, Mac sees the phone as an AWDL peer and elects it master | works |
| **Mac → phone** AirDrop, SHA-256 verified | works: **2.81 MB/s average** (2.5–3.0 MB/s between runs; channel 149, VHT80, VHT MCS 7) |
| Phone shows up in Finder's AirDrop as "Nothing Phone 3" | works |
| **Phone → Mac** AirDrop through the Android app (with its BLE wake beacon), SHA-256 verified | works: **1.64 MB/s average** (1.6–1.7 MB/s between runs); about 58% of Mac → phone |
| Android app (`android/`: one-screen UI, share sheet, Accept/Decline notifications, auto-off, BLE beacon, embeds the `.ko` + owly) | builds in CI; tested on the phone (mode on/off, Mac → phone, phone → Mac) |
| Speed | works, but below native AirDrop: about 1.64 MB/s phone → Mac and 2.81 MB/s Mac → phone through the app. Phone → Mac saturates around 1.65 MB/s because the firmware sends one frame at a time (no A-MPDU). See [Speed](#speed) |
| **Device discovery (scan)** | works, **not stable yet**: `owly browse` found the Mac in 3/3 runs of 12 s, but in only 8/20 and 1/20 runs limited to 5–6 s; the app listed it about 10/10 times, with fewer than 20 runs and no timing (issue #16) |
| Wi-Fi while AirDrop runs | **off**: WCN7750 has no DBS, so "AirDrop mode" is exclusive |
| Boot persistence | none: temp root; the module lives in RAM and is gone after reboot |
| Mac log `AWDL AF parse error` | seen, correlated with owly election changes, not fixed |

## Speed

Measured through the app: one Phone (3) and one Mac, channel 149 (5 GHz), VHT80, VHT MCS 7, Mac idle, the same 45.8 MB
file, three runs per direction. SHA-256 matched in all six transfers and `tx_drop` stayed 0.

| Direction | Average | Between runs | Before |
|---|---|---|---|
| Mac → phone | **2.81 MB/s** | 2.5–3.0 MB/s | ~500 KB/s at 20 MHz |
| Phone → Mac | **1.64 MB/s** | 1.6–1.7 MB/s | ~264 KB/s with VHT80 and the old TX defaults |

Phone → Mac is about 58% of the reverse direction. The phone's firmware sends each frame through management TX and does not
use A-MPDU, so that direction saturates around 1.65 MB/s with the current runtime parameters (A-MSDU 2, TX window 4 on
5 GHz). In an older capture the Mac sends an ADDBA Request and the phone does not answer with an ADDBA Response, so the Mac
sends single MPDUs; this has not been re-checked during a real transfer. Average RTT is about 143 ms with the Mac idle; an
idle Mac is on channel 149 in only 5 of its 16 slots.

One phone and one Mac only, so results depend on the Mac's AWDL schedule. The 2.4 GHz channel-6 path has not been
re-measured after the 5 GHz defaults changed. The project goal is native AirDrop throughput; it is not reached yet.
Measurements and tuning: [docs/SPEED.md](docs/SPEED.md). Open work is tracked in the
[Speed — toward native AirDrop throughput](https://github.com/namvunhatle/metroid-airdrop/milestones) milestone.

## How it works

```
Mac/iPhone AWDL  <-- 5 GHz ch 149, VHT80 (ch 6 fallback) -->  WCN7750 firmware  <-- patched qca_cld3 driver -->  awdlmon0
                                                                                                                 │  (radiotap monitor)
                                                           owly (AWDL node, static aarch64) ── TAP awdl0 ── AirDrop (owly send/receive)
```

1. `kernel/patches/` add a concurrent AWDL monitor interface (`awdlmon0`) and firmware RX filters to the WLAN driver
   (0001 driver, 0002 monitor coexistence incl. the WCN7750 target-type fix, 0003 keeps the radio up with no station).
2. `owly` (from [t4t5/omdrop-owl](https://github.com/t4t5/omdrop-owl), [seemoo-lab/owl](https://github.com/seemoo-lab/owl)
   lineage) injects/receives frames on `awdlmon0`, runs the AWDL state machine and exposes an IPv6 TAP `awdl0`.
3. `userspace/airdrop-mode.sh` switches the phone between normal Wi-Fi and AirDrop mode. The app defaults to channel 149
   (VHT80) and falls back to channel 6; the manual commands below stay on channel 6.

Details and the debugging history: [docs/JOURNEY.md](docs/JOURNEY.md).

## Layout

| Path | Content |
|---|---|
| `kernel/patches/` | driver patches 0001–0003 (3 files, GPL-2.0) |
| `kernel/scripts/` | fetch source/toolchain, config, Kbuild generator, build, ABI verification |
| `kernel/abi/` | data derived from the stock module (CRC table, struct sizes, kernel config). **No Nothing binaries are included.** |
| `userspace/` | `airdrop-mode.sh`, owly patches (`0007` plus 11 upstream patches, 0003–0006 and 0008–0014), owly build script |
| `tools/` | `awdlsniff` (passive sniffer), `netblast` (UDP throughput), `gate0probe` |
| `android/` | Android app (BLE wake beacon + root helper) |
| `docs/` | building, speed measurements and tuning, technical journey |

## Build

See [docs/BUILDING.md](docs/BUILDING.md). CI (`kernel.yml`) builds the module on `ubuntu-latest` and fails if the ABI
deviates from `kernel/abi/`; `userspace.yml` builds owly and the tools; pushing a `v*` tag publishes a release.

## Install and use (root required)

The module is loaded into RAM only; nothing is written to a partition.

```bash
adb push qca_cld3_wcn7750-awdl.ko /data/local/tmp/qca_cld3_wcn7750-wlan-awdl-v3.ko
adb push userspace/airdrop-mode.sh /data/local/tmp/airdrop-mode && adb push owly-aarch64-musl /data/local/tmp/owly
adb shell su -c 'chmod +x /data/local/tmp/airdrop-mode /data/local/tmp/owly'
adb shell su -c '/data/local/tmp/airdrop-mode on'      # Wi-Fi off, AWDL driver loaded, awdlmon0 up
adb shell su -c 'mkdir -p /data/local/tmp/awdl'
adb shell su -c 'HOME=/data/local/tmp/awdl /data/local/tmp/owly standalone --monitor awdlmon0 --tap awdl0 --channel 6 --mac 02:00:00:00:00:01 --name "Nothing Phone 3"'
# on the phone, in a second shell: HOME=/data/local/tmp/awdl owly receive --iface awdl0 --dir /data/local/tmp/recv --accept
# on the Mac: Finder > AirDrop (Everyone), drag a file to the phone
# manual steps stay on channel 6; the app sets awdl_freq=149 before enable (see android/.../mode.sh)
adb shell su -c '/data/local/tmp/airdrop-mode off'     # stock driver back, Wi-Fi back
```

Recovery: `airdrop-mode off`, or simply reboot.

## Install the APK (experimental)

Download `metroid-airdrop.apk` from a [Release](../../releases) (or from the artifacts of the latest `android` run in
Actions), then:

```bash
adb install metroid-airdrop.apk
```

The app needs root (it loads the module and starts owly through `su`) and asks for Bluetooth / Nearby-devices
permission for the BLE wake beacon. The APK embeds the same `.ko` and owly as the Release. Debug-signed unless the
repository has a signing keystore secret. A CI-signed APK replaces a locally signed one only after uninstalling it, so grant root to the app again after that.

## Safety

- Loading a kernel module can crash the phone. An early build panicked the kernel (fixed); keep a way to reboot.
- The module is built against one exact kernel; loading it on another build may fail or panic.
- You are transmitting Apple-protocol frames on 5 GHz channel 149 (VHT80) by default, with channel 6 as fallback; use it on
  your own devices and respect local radio rules.
- Wi-Fi is off during AirDrop mode. The tools do not touch partitions, but rooting itself is your responsibility.

## Credits

- [Th0rgal/qualcomm-airdrop](https://github.com/Th0rgal/qualcomm-airdrop) (MIT, "Copyright (c) 2026 Thomas Marchand"): the original Qualcomm AWDL driver patches, build scripts and userspace patches this project ports.
- [NothingOSS/android_kernel_msm-6.6_nothing_sm8735](https://github.com/NothingOSS/android_kernel_msm-6.6_nothing_sm8735): Nothing's kernel/WLAN source (branch `sm8735/b/mr`, commit `5f61614…`).
- [t4t5/omdrop-owl](https://github.com/t4t5/omdrop-owl) and [seemoo-lab/owl](https://github.com/seemoo-lab/owl) (OWL, Open Wireless Link): AWDL/AirDrop userspace implementation.
- The research behind OWL ("One Billion Apples' Secret Sauce", Stute et al.), which reverse-engineered AWDL.

## License

- **MIT** for our own code: scripts, tools and `airdrop-mode.sh` ([LICENSE](LICENSE)).
- **GPL-2.0-only** for the kernel patches, because they modify Qualcomm's GPL-2.0 WLAN driver
  ([kernel/LICENSE.md](kernel/LICENSE.md)).
- **GPL-3.0-only** for the owly patches, because they are derived from the GPL-3.0 OWL implementation
  ([userspace/LICENSE.md](userspace/LICENSE.md)).
- Upstream components (the Qualcomm driver, Nothing's kernel source, OWL) keep their own licenses.

If you reuse or redistribute a patch, it stays under its own license: keep the corresponding license and
copyright notice, and credit the upstream projects listed above.
