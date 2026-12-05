# Metroid AirDrop (Android app)

Small root app that turns on AirDrop (AWDL) on the **Nothing Phone (3)** (Metroid, SM8735, WCN7750),
sends files to nearby Apple devices and receives their files. UI follows shadcn/ui (zinc, flat, thin borders).

It wraps the kernel module and `owly` userspace from this repository; it does not work without them.

## Features
- **One screen**: a big AirDrop switch, "Visible as <name>" (tap to rename), **Nearby** devices, **Received** files, and a collapsed **Diagnostics & settings** section (root, driver, `awdlmon0`, `owly`, kernel, compat check, activity log).
- **Send from any app**: Share → **Metroid AirDrop** opens a bottom sheet. It turns AirDrop on if needed, lists nearby devices, sends with progress on the device row, and offers to turn AirDrop off again if it turned it on.
- **Send from the app**: tap a nearby device → system file picker (opens in Downloads, multi-select) → send.
  A Bluetooth LE "AirDrop wake" beacon (Apple Continuity, type 0x05) is broadcast while scanning and sending so Macs and iPhones open their receiver.
- **Receive without opening the app**: while AirDrop is on, an incoming request shows a heads-up notification "<name> wants to send N files · size" with **Accept** / **Decline** (works on the lock screen). Finished transfers notify "Saved to Download/AirDrop". Optional auto-accept from devices you accepted before.
- **Mode lifecycle**: an ongoing notification "AirDrop is on · Wi-Fi off" with **Turn off**; AirDrop turns itself off after 1/5/10/30 min idle (default 10) or never, restoring the stock driver and Wi-Fi.
- **Quick Settings tile** to toggle the mode.
- **Safety**: refuses to load the module unless the phone matches what the ABI was verified against (`kernel/abi/supported.json`): `uname -r` is a known kernel, the stock `/vendor_dlkm` `qca_cld3_wcn7750.ko` and `cfg80211.ko` have the recorded sha256, and our `.ko` vermagic equals the stock wlan module's (enforced by the root script; GKI vendor modules never match `uname -r`); every root command has a timeout; turning off, a failed start, an app crash, or the app process disappearing (root-side watchdog, ~30 s) restores the stock driver and Wi-Fi.

## Limits (read these)
- **Wi-Fi is turned off while AirDrop mode is on.** The WCN7750 setup here has no DBS; AirDrop and Wi-Fi cannot run together.
- **Needs root** (KernelSU / Magisk), SELinux stays Enforcing. The app only runs `su -c`; it never changes SELinux.
- **Exact kernel build only**: the bundled `.ko` matches one kernel (`6.6.127-android15-8`, build C5.0-260924). After an OTA, rebuild the module with the `kernel` workflow, verify it with `kernel/scripts/verify_abi.sh` and update `kernel/abi/supported.json`; until then the app keeps AirDrop mode disabled and says which check failed (kernel / stock wlan module / cfg80211).
- **Slow**: roughly 150-400 KB/s, much slower on phone to Mac.
- Phone to Mac/iPhone relies on the BLE beacon; Bluetooth must be on.

## Build
The APK embeds two payload files, which are not committed: `android/payload/metroid-airdrop.ko` and `android/payload/owly`.

Locally (JDK 17, Android SDK 35):
```bash
cp <patched>.ko android/payload/metroid-airdrop.ko
cp <owly-aarch64-musl> android/payload/owly
cd android && ./gradlew :app:assembleDebug
```
`-Ppayload.dir=/path` changes the payload folder; `-PallowEmptyPayload` builds a UI-only APK.

CI: `.github/workflows/android.yml` downloads `qca_cld3_wcn7750-awdl` (from `kernel.yml`) and `owly-aarch64-musl`
(from `userspace.yml`) from the latest successful runs on `main` (or run ids given to `workflow_dispatch`),
builds the release APK and uploads `metroid-airdrop-apk`. It is signed with the debug key unless the secrets
`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` exist. No keystore is committed.
Assumption: artifact file names are `qca_cld3_wcn7750-awdl.ko` and `owly-aarch64-musl` as in those workflows.

## Install
```bash
adb install -r metroid-airdrop.apk
```
Open the app, grant root in your root manager, allow notifications and Bluetooth. Add the "AirDrop" Quick Settings tile if you like.

## Credits
Based on ideas and the BLE wake payload of [Th0rgal/qualcomm-airdrop](https://github.com/Th0rgal/qualcomm-airdrop) (MIT, (c) 2026 Thomas Marchand);
`owly` is from [t4t5/omdrop-owl](https://github.com/t4t5/omdrop-owl). This app is MIT licensed like the repository.
