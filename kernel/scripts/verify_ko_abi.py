#!/usr/bin/env python3
"""Verify a built qca_cld3_wcn7750.ko against the ABI data derived from the stock module (kernel/abi/stock_ko_abi.json)."""
import argparse
import hashlib
import json
import struct
import sys
from pathlib import Path


WATCH = ("wlan_hdd_cfg80211_ops", "wlan_drv_ops", "wlan_mon_drv_ops", "pld_ipci_ops", "wlan_hdd_cfg80211_ops")


def cstring(data: bytes, offset: int = 0) -> str:
    return data[offset:].split(b"\0", 1)[0].decode("utf-8", errors="replace")


def parse_ko(path: Path) -> dict:
    data = path.read_bytes()
    if data[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"{path}: not little-endian ELF64")
    e_type, e_machine, _, _, _, e_shoff, _, _, _, _, e_shentsize, e_shnum, e_shstrndx = (
        struct.unpack_from("<HHIQQQIHHHHHH", data, 16)
    )
    if e_type != 1 or e_machine != 183:
        raise ValueError(f"{path}: not AArch64 relocatable module (type={e_type}, machine={e_machine})")
    sections = [
        struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + i * e_shentsize)
        for i in range(e_shnum)
    ]

    def payload(sec):
        off, sz = sec[4], sec[5]
        return data[off : off + sz]

    shstr = payload(sections[e_shstrndx])
    named = {cstring(shstr, s[0]): s for s in sections}

    modinfo_raw = [
        e.decode("utf-8", errors="replace")
        for e in payload(named[".modinfo"]).split(b"\0")
        if b"=" in e
    ]
    modinfo = {}
    for entry in modinfo_raw:
        k, v = entry.split("=", 1)
        modinfo.setdefault(k, []).append(v)

    comment = payload(named[".comment"]).replace(b"\0", b"\n").decode("utf-8", errors="replace").strip()

    this_mod_sec = named.get(".gnu.linkonce.this_module")
    this_mod_size = this_mod_sec[5] if this_mod_sec else 0
    this_mod_name_offset = -1
    if this_mod_sec:
        tm_bytes = payload(this_mod_sec)
        mod_name = modinfo.get("name", [""])[0].encode("utf-8")
        if mod_name:
            this_mod_name_offset = tm_bytes.find(mod_name + b"\0")

    versions = {}
    if "__versions" in named:
        raw = payload(named["__versions"])
        if len(raw) % 64 != 0:
            raise ValueError(f"{path}: unexpected __versions record size")
        for off in range(0, len(raw), 64):
            crc = struct.unpack_from("<Q", raw, off)[0]
            name = cstring(raw[off + 8 : off + 64])
            if name:
                versions[name] = f"0x{crc:08x}"
    if "__version_ext_names" in named and "__version_ext_crcs" in named:
        raw_names = payload(named["__version_ext_names"]).rstrip(b"\0").split(b"\0")
        raw_crcs = payload(named["__version_ext_crcs"])
        for i, rn in enumerate(raw_names):
            if rn:
                crc = struct.unpack_from("<I", raw_crcs, i * 4)[0]
                versions[rn.decode("utf-8", errors="replace")] = f"0x{crc:08x}"

    undefined = []
    cfi_undef = []
    symbol_sizes = {}
    if ".symtab" in named:
        sec = named[".symtab"]
        raw = payload(sec)
        strtab = payload(sections[sec[6]])
        for off in range(0, len(raw), 24):
            st_name, st_info, _, st_shndx, _, st_size = struct.unpack_from("<IBBHQQ", raw, off)
            name = cstring(strtab, st_name)
            if name and st_shndx == 0 and (st_info >> 4) in (1, 2):
                undefined.append(name)
                if name.startswith("__cfi_"):
                    cfi_undef.append(name)
            if name and st_shndx != 0 and (st_info & 0xF) == 1:  # STT_OBJECT
                base_name = name.split(".", 1)[0]
                if base_name in WATCH:
                    symbol_sizes.setdefault(base_name, []).append(st_size)

    for k in symbol_sizes:
        symbol_sizes[k] = sorted(symbol_sizes[k])

    return {
        "file": str(path),
        "file_size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "comment": comment,
        "vermagic": modinfo.get("vermagic", [""])[0],
        "name": modinfo.get("name", [""])[0],
        "depends": modinfo.get("depends", [""])[0],
        "this_module_size": this_mod_size,
        "this_module_name_offset": this_mod_name_offset,
        "symbol_sizes": symbol_sizes,
        "versions_count": len(versions),
        "versions": versions,
        "undefined_count": len(set(undefined)),
        "cfi_undefined": sorted(set(cfi_undef)),
        "signature_trailer_present": data.endswith(b"~Module signature appended~\n"),
    }



def main() -> int:
    ap = argparse.ArgumentParser(description="Compare a built .ko against the stock ABI data (WCN7750)")
    ap.add_argument("ko", type=Path)
    ap.add_argument("--stock-ko", type=Path, help="stock .ko (you must extract it yourself; not shipped)")
    ap.add_argument("--stock-json", type=Path, help="ABI JSON of the stock module (read; written if --stock-ko is also given)")
    ap.add_argument("--out", type=Path)
    args = ap.parse_args()
    if args.stock_ko:
        stock = parse_ko(args.stock_ko)
        if args.stock_json:
            args.stock_json.write_text(json.dumps(stock, indent=2) + "\n")
    elif args.stock_json:
        stock = json.loads(args.stock_json.read_text())
    else:
        ap.error("need --stock-json or --stock-ko")
    built = parse_ko(args.ko)
    bv, sv = built["versions"], stock["versions"]
    crc_mismatch = {k: {"built": bv[k], "stock": sv[k]} for k in bv if k in sv and bv[k] != sv[k]}
    extra = sorted(set(bv) - set(sv))      # built dùng thêm symbol so với stock
    missing = sorted(set(sv) - set(bv))    # stock dùng mà built không dùng
    checks = {
        "vermagic_match": built["vermagic"] == stock["vermagic"],
        "name_match": built["name"] == stock["name"],
                "this_module_size_match": built["this_module_size"] == stock["this_module_size"],
        "this_module_name_offset_match": built["this_module_name_offset"] == stock["this_module_name_offset"],
        "zero_crc_mismatch_vs_stock": not crc_mismatch,
        "zero_cfi_external_symbols": not built["cfi_undefined"],
        "symbol_count_match": built["versions_count"] == stock["versions_count"],
        "symbol_sizes_match": built["symbol_sizes"] == stock["symbol_sizes"],
    }
    info = {"extra_symbols_vs_stock": extra, "missing_symbols_vs_stock": missing,
            "depends_match (informational)": built["depends"] == stock["depends"]}
    if extra or missing:
        checks["same_symbol_set"] = False
    report = {
        "status": "PASS" if all(checks.values()) else "FAIL",
        "checks": checks,
        "built": {k: v for k, v in built.items() if k != "versions"},
        "stock": {k: v for k, v in stock.items() if k != "versions"},
        "crc_mismatch": crc_mismatch, **info,
    }
    text = json.dumps(report, indent=2) + "\n"
    if args.out:
        args.out.write_text(text)
    print(text, end="")
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
