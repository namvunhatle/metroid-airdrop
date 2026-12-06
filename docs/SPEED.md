# Speed tuning: VHT 80 MHz, TX rate, rate adaptation (issue #9)

## Driver parameters (`/sys/module/qca_cld3_wcn7750/parameters/`)

| Parameter | Default | Meaning |
|---|---|---|
| `awdl_phy` | 3 | TX PHY of AWDL data frames: 0 OFDM, 3 VHT (5 GHz only; 2.4 GHz falls back to OFDM) |
| `awdl_mcs` | 7 | VHT MCS used for TX, capped at 7 (MCS 8/9 are refused) |
| `awdl_bw` | 80 | Width of the monitor and NDI vdevs: 80 or 20. Read at `awdl_enable=1`, so set it before. Channel 149 uses the block centred on 155. If firmware refuses 80 MHz the driver logs `falling back to 20 MHz` and runs at 20 |
| `awdl_tx_bw` | 0 | TX bandwidth: 0 follows the vdev, 20 or 80 forces it |
| `awdl_rate_adapt` | 0 | 1 lowers or raises the TX MCS within 0..`awdl_mcs` from completion status; 0 keeps `awdl_mcs` fixed |
| `awdl_amsdu` | auto | A-MSDU aggregation of AWDL data frames: 0 off, 1 single-wrap, 2 multi-MSDU. Untouched it is 2 on 5 GHz and 0 on 2.4 GHz; a written value, including an explicit 0, is used as is |
| `awdl_tx_window` | auto | Max WMI mgmt-TX frames in flight; frames beyond it wait in the bridge queue where A-MSDU can merge them. Untouched it is 4 on 5 GHz and 0 (unlimited) on 2.4 GHz; a written value is used as is |
| `awdl_ra_dbg` (read-only) | | Completion status histogram (status 0..7) per frame class, plus RA window counters |

`awdl_status` shows `bw=` (width the monitor vdev came up with), `amsdu=`/`win=` (the values the TX path is using, defaults
resolved for the channel) and `ra_mcs=`.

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
- Phone to Mac is still slower than Mac to phone: the phone sends one frame at a time (no A-MPDU, issue #10) and does not yet send only in the Mac's listening windows (issue #11).

## AirDrop through the app

Channel 149, VHT80, VHT MCS 7, Mac idle, one Phone (3) and one Mac, the same 45.8 MB file, three runs per direction.
SHA-256 matched in all six transfers.

| Direction | Before | Current default (A-MSDU 2, TX window 4) |
|---|---|---|
| Mac to phone | ~500 KB/s (20 MHz) | 2.81 MB/s average (2.5-3.0 MB/s between runs) |
| Phone to Mac | ~264 KB/s (VHT80, old TX defaults) | 1.64 MB/s average (1.6-1.7 MB/s between runs) |

Phone to Mac is about 58% of Mac to phone. `ra_mcs` stayed at 7 and `tx_drop` at 0 in every run. The runtime parameters
are saturated at about 1.65 MB/s for Phone to Mac. In an older capture the Mac sends an ADDBA Request and the phone does
not answer with an ADDBA Response, so the Mac sends single MPDUs; this has not been re-checked during a real transfer.

## AWDL schedule in owly (issues #8, #16)

`userspace/patches/upstream/0010` and `0011`.

- **Election**: the shared-channel mode ranked masters by counter first, a Mac ranks by metric first, so the two could disagree and swap masters. Both modes now rank by metric first, and the node already followed is kept when another ties it on rank.
- **Sequence**: the phone is parked on channel 149, so it announces 149 in every slot except those where the master is on channel 6 (before: only the slots the master already spent on 149).
- **Clock**: it follows the master's sync, stepping only when the announced boundary differs by a TU or more.
- **Counters**: the `STATS` line shows `self_master`, election changes, sequence changes, clock steps and the number of 149 slots.
- **Discovery**: the mDNS browser asks with the QU bit and repeats early queries (250 ms, doubling to 2 s, was 1 s doubling to 10 s). The responder already answered queries at once.

Measured with Mac idle, channel 149, 400 s ping (Mac to phone) with the old and the new build:

| | old owly | new owly |
|---|---|---|
| ping loss | 1.2% | 0% |
| RTT min / avg / max | 4.7 / 141 / 409 ms | 5.1 / 143 / 415 ms |
| Mac parse errors | 1 | 0 |
| election / sequence changes | not counted | 1 / 1 (the start) |
| UDP phone to Mac, 100 pps | 96% | 98% |

The RTT did not move because the Mac itself is on 149 in only 5 of 16 slots when idle (slots 0, 1, 2, 9, 10; slot 8 on channel 6, the rest not available), and the longest gap is 5 slots. The phone cannot widen that; the Mac chooses its own sequence. Whether it widens during a transfer, and the AirDrop and scan numbers, still need a run through the app.

### Discovery (issue #16): why the phone did not list the Mac

A Mac answers an mDNS query from a peer on AWDL with a unicast packet to port 5353. The receiver that runs all the time holds that port with `SO_REUSEPORT`, and the kernel hands a unicast packet to only one of the sockets sharing it, so the `browse` process never saw the answer and listed nothing, while the Mac still saw the phone (it learns the phone from the phone's own announcements). Patch `0014` makes the browser ask from an ephemeral port (RFC 6762 §6.7), so the answer comes back to it. `0011` no longer sets QU, `0012` and `0013` print what the browser sees.

On the bench with the Mac in Finder > AirDrop (Everyone), `owly browse` found the Mac in 3 of 3 runs of 12 s and listed it after one `/Discover` of about 100 ms. Runs limited to 5 to 6 s found it 8 of 20 and 1 of 20 times, in long stretches either way, so the Mac is sometimes not answering at all (its AWDL schedule state flips between Idle, Data and Infra Priority). Gate 19 of 20 is not met yet.

## Phone to Mac TX ceiling (issue #18)

Measured with UDP 1200 B on channel 149, VHT80, MCS 7, Mac idle:

- The driver queue is not the limit (`tx_pend` ~0). The firmware serves WMI mgmt TX one frame at a time, about 2.7 ms plus 0.6 ms per
  attempt, independent of frame size. About 30 frames fit in its queue; the rest complete with status 1 (DISCARD) after 8-16 ms.
  Default driver: ~220 frames/s go out, 85% of the frames offered at 1500 pps are discarded, the Mac receives ~100-170 pps.
- The Mac receives in bursts (roughly 250 ms on, 300 ms off at 64 ms resolution), so about half of what is sent is lost on air.
- `awdl_amsdu=2` (already in the driver, default 0) merges up to 5 MSDUs per frame: ~95 to ~470 pps at 2000 pps offered.
- `awdl_tx_window=N` (default 0 = old behaviour) keeps at most N frames in the firmware; the rest wait in the bridge queue and aggregate.
  No discards, ~380 frames/s. With `awdl_amsdu=2 awdl_tx_window=4`: ~700 pps (about 850 KB/s UDP), 7x the default.
- `awdl_lat_dbg=1` then `awdl_lat_stats` show per-frame submit-to-completion latency, queue wait and frames in flight.
- `/data/local/tmp/awdl-tune.conf` (lines `awdl_amsdu=2`) is applied by the app before AWDL starts; no file = driver defaults.

AirDrop through the app with these defaults is 1.64 MB/s Phone to Mac (see "AirDrop through the app" above). Not yet
measured: TCP behaviour (cwnd, owly "radio full"), TX from the NDI data path (#10).
