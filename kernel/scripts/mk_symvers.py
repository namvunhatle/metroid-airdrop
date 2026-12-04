#!/usr/bin/env python3
"""Build a Module.symvers (6.6 format, 5 TAB-separated columns) from the CRC table recorded in
kernel/abi/stock_ko_abi.json (the __versions section of the stock module).

The phone ships no Module.symvers, so the CRCs the stock module was linked against are the only
ground truth for the running kernel. Symbols exported by cfg80211.ko (names listed in
kernel/abi/cfg80211_ksymtab.txt) are attributed to net/wireless/cfg80211, everything else to vmlinux.

usage: mk_symvers.py stock_ko_abi.json cfg80211_ksymtab.txt out/Module.symvers"""
import json, sys
abi, cfg_list, out = sys.argv[1:4]
v = json.load(open(abi))["versions"]
cfg = {l.strip() for l in open(cfg_list) if l.strip()}
with open(out, "w") as f:
    for name, crc in sorted(v.items()):
        mod = "net/wireless/cfg80211" if name in cfg else "vmlinux"
        f.write(f"0x{int(crc,16):08x}\t{name}\t{mod}\tEXPORT_SYMBOL\t\n")
print(len(v), "symbols;", sum(1 for n in v if n in cfg), "from cfg80211")
