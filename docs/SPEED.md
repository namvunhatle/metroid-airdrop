# Speed tuning: VHT 80 MHz, TX rate, rate adaptation (issue #9)

## Driver parameters (`/sys/module/qca_cld3_wcn7750/parameters/`)

| Parameter | Default | Meaning |
|---|---|---|
| `awdl_phy` | 3 | TX PHY of AWDL data frames: 0 OFDM, 3 VHT (5 GHz only; 2.4 GHz falls back to OFDM) |
| `awdl_mcs` | 7 | VHT MCS used for TX, capped at 7 (MCS 8/9 are refused) |
| `awdl_bw` | 80 | Width of the monitor and NDI vdevs: 80 or 20. Read at `awdl_enable=1`, so set it before. Channel 149 uses the block centred on 155. If firmware refuses 80 MHz the driver logs `falling back to 20 MHz` and runs at 20 |
| `awdl_tx_bw` | 0 | TX bandwidth: 0 follows the vdev, 20 or 80 forces it |
| `awdl_rate_adapt` | 0 | 1 lowers or raises the TX MCS within 0..`awdl_mcs` from completion status; 0 keeps `awdl_mcs` fixed |
| `awdl_ra_dbg` (read-only) | | Completion status histogram (status 0..7) per frame class, plus RA window counters |

`awdl_status` shows `bw=` (width the monitor vdev came up with) and `ra_mcs=`.

## Mac side: why the Mac sends VHT 80

owly's capability TLVs decide the rate the Mac picks. A Mac announces two TLVs: type 7 (HT capabilities) and type 17
(IEEE 802.11 container) holding a VHT Capabilities element (`bf 0c 32008003 faff0000 faff0000`: 80 MHz, SGI80, 2 streams MCS 0-9).
Type 17 is named `IEEE80211_CONTAINER` in the pinned owl source and in Wireshark's AWDL dissector.
`userspace/patches/upstream/0008` announces 2-stream HT with short GI; `0009` adds the VHT container.
With both, the Mac's data frames go out as VHT 80 MHz, 2 streams, MCS 8/9 (before: HT MCS 15 40 MHz).

## Measurements (channel 149, raw UDP, Mac idle)

| Setup | Mac to phone | Phone to Mac (100 pps) |
|---|---|---|
| 20 MHz vdev, HT caps 1SS | 201 KB/s at 1000 pps, 78% lost | ~90% |
| VHT80 vdev, HT 2SS TLV only (Mac sends HT MCS15 40 MHz) | 1121 KB/s, 2% lost | 96% |
| + VHT TLV 17 (Mac sends VHT80 2SS) | 1160-1210 KB/s, 0% lost; 2500 pps offered: 2.9 MB/s, 0-3% lost | 96-98% |

The UDP numbers are a ceiling for the data path, not AirDrop throughput.

## Rate adaptation

The firmware completes unicast data frames with WMI status 3 (`COMPLETE_NO_ACK`) even when the Mac receives them,
and status 1 (`DISCARD`) when it drops a frame. There is no per-frame ACK result, so the controller cannot see
radio loss; it only reacts to discards. It treats 0 and 3 as sent, 1 and 2 as lost. On the bench it stays at MCS 7
(no loss to react to), so it is not on by default. Test it with attenuation before enabling it.

## NDI vdev

`awdlndi0` is started with width 80 and centre 155 (dmesg: `AWDL: NDI start_bss freq=5745 width=80 seg0=155`).
The `des_chan freq=0 width=0` line printed afterwards reads the MLME desired channel, which the NDI start path never fills;
it does not describe what firmware received. Firmware accepted the start (no fallback message). The NDI carries no data yet.

## Known limits

- MCS 8/9 on the phone TX side are blocked.
- 80 MHz applies to 5 GHz blocks only; channel 6 stays 20 MHz.
- Phone to Mac is still far slower than Mac to phone: the phone sends one frame at a time (no A-MPDU, issue #10) and does not follow the AWDL schedule yet (#8).

## AirDrop through the app

Channel 149, VHT80, VHT MCS 7, Mac idle, about 50 MB file, both directions completed:

| Direction | Before (20 MHz) | VHT80 |
|---|---|---|
| Mac to phone | ~500 KB/s | ~1.9-2.3 MB/s (50 MB in ~25 s) |
| Phone to Mac | ~72 KB/s | ~265 KB/s, estimated from the interface byte counters |

`ra_mcs` stayed at 7 and `tx_drop` at 0 in both runs.
