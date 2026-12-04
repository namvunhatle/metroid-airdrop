# Technical journey

How AWDL (the protocol under AirDrop) was brought up on the Nothing Phone (3) (SM8735, WCN7750 Wi-Fi).

## 1. Gate 0: can this radio do it at all?
A small probe (`tools/gate0probe`) showed the WCN7750 firmware transmits Apple-OUI action frames and gets ACKed.
Open risks: firmware support for the RX MAC filter used for hardware ACK, and for receiving AWDL data frames with no BSS.

## 2. ABI: matching a prebuilt kernel
The phone runs a GKI kernel (`6.6.127-android15-8`) and loads a vendor WLAN module. An out-of-tree module must match
the kernel's vermagic, symbol CRCs and struct layouts exactly. We rebuild the module from Nothing's published source
with the stock `config.gz` plus the vendor config fragments (these set `CONFIG_NL80211_TESTMODE`, which changes
`sizeof(struct cfg80211_ops)`; the Razr port was once off by 16 bytes for lack of it). Checks: vermagic, 527 CRCs,
`this_module`, ops struct sizes, and a from-source `cfg80211.ko` whose export CRCs equal stock byte for byte.
The stock driver is newer than the published source by ~35 functions (cached scan report, zero-power scan, ...), so
the rebuilt driver lacks those features; it is only used in AirDrop mode.

## 3. Porting the patches
The upstream patches (SM8750/WCN7851) apply cleanly to the Nothing tree. One real change was needed: the monitor filter
code tested `target_type == TARGET_TYPE_PEACH`; on this phone the HAL reports `TARGET_TYPE_WCN7750`, so the AWDL RX
filters were silently skipped. Patch 0002 accepts both.

## 4. Kernel panic on `awdl_enable=1` (netdev_ops)
First load panicked with a NULL dereference in `register_netdevice` while creating the `awdlmon0` monitor netdev
(a monitor adapter was registered without valid `netdev_ops`). Fixed in the AWDL setup path; subsequent runs were stable.

## 5. No DBS: "AirDrop mode"
WCN7750 has no dual-band simultaneous operation: AWDL and a connected Wi-Fi station cannot coexist. AirDrop therefore
runs exclusively: `airdrop-mode on` turns Wi-Fi off, loads the AWDL driver, brings up `awdlmon0`; `off` restores the
stock driver and Wi-Fi. Patch 0003 keeps the power-save "psoc" alive while AWDL is on with no station.

## 6. RX and TX
RX: the firmware delivers real AWDL action frames from a Mac on 2.4 GHz channel 6, with the Mac visible as a peer.
TX: with the transmit-capable `owly`, firmware completes every frame (`tx_acc == tx_cmp`, no drops); the Mac elects the
phone master and the schedule synchronises. A Mac-to-phone AirDrop transfer of 78.5 MB completed with a matching
SHA-256 and the phone appears in Finder as an AirDrop target.

## 7. Speed
About 218 KB/s Mac to phone. Raw UDP shows a ceiling near 380 KB/s Mac to phone, but only ~30% of phone-to-Mac packets
arrive (saturating at ~25–40 KB/s). TX defaults to legacy OFDM 6 Mbps. Changing rate/PHY/retry did not give a
change distinguishable from noise. The AWDL schedule state on the Mac (idle vs. infrastructure priority) strongly
affects measurements. Not yet done: channel hopping (44/149), firmware-peer data path, Mac-side packet capture.

## 8. Phone to Mac
Blocked: macOS does not open its AirDrop receiver until it hears the sender's BLE advertisement, and a rooted phone
without an app has no way to emit it. The Android app in `android/` addresses this.
The Mac also logs `AWDL AF parse error` correlated with owly changing its election/channel-sequence TLVs; unresolved.
