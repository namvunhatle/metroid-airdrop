// awdlsniff: PASSIVE listener. Opens AF_PACKET/SOCK_RAW/ETH_P_ALL on a monitor netdev (e.g. awdlmon0),
// parses radiotap + 802.11 and counts AWDL-related frames. NEVER transmits.
// Usage: awdlsniff <iface> <seconds> [-w out.pcap] [-m aa:bb:cc:dd:ee:ff]   (live)
//        awdlsniff --read file.pcap [-m mac]                                  (offline, linktype 127 or 105)
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::os::raw::{c_int, c_void};
use std::time::{Duration, Instant};

extern "C" {
    fn socket(domain: c_int, ty: c_int, proto: c_int) -> c_int;
    fn bind(fd: c_int, addr: *const c_void, len: u32) -> c_int;
    fn recv(fd: c_int, buf: *mut c_void, len: usize, flags: c_int) -> isize;
    fn setsockopt(fd: c_int, level: c_int, name: c_int, val: *const c_void, len: u32) -> c_int;
    fn if_nametoindex(name: *const u8) -> u32;
}
const AF_PACKET: c_int = 17;
const SOCK_RAW: c_int = 3;
const ETH_P_ALL: u16 = 3;
const SOL_SOCKET: c_int = 1;
const SO_RCVTIMEO: c_int = 20;

const AWDL_BSSID: [u8; 6] = [0x00, 0x25, 0x00, 0xFF, 0x94, 0x73];
const SNAP_AWDL: [u8; 8] = [0xaa, 0xaa, 0x03, 0x00, 0x17, 0xf2, 0x08, 0x00];

#[derive(Default, Clone)]
struct PerTa {
    n: u64,
    awdl_action: u64,
    awdl_data: u64,
    bssid_awdl: u64,
    rssi_sum: i64,
    rssi_n: u64,
    rssi_min: i8,
    rssi_max: i8,
    freqs: BTreeMap<u16, u64>,
}
#[derive(Default)]
struct Stats {
    total: u64,
    bad: u64,
    by_type: BTreeMap<String, u64>,
    awdl_action: u64,
    awdl_data: u64,
    bssid_awdl: u64,
    ta: BTreeMap<[u8; 6], PerTa>,
    freqs: BTreeMap<u16, u64>,
}

fn mac(m: &[u8; 6]) -> String {
    format!("{:02x}:{:02x}:{:02x}:{:02x}:{:02x}:{:02x}", m[0], m[1], m[2], m[3], m[4], m[5])
}
fn parse_mac(s: &str) -> Option<[u8; 6]> {
    let p: Vec<&str> = s.split(':').collect();
    if p.len() != 6 { return None; }
    let mut o = [0u8; 6];
    for i in 0..6 { o[i] = u8::from_str_radix(p[i], 16).ok()?; }
    Some(o)
}
fn type_name(t: u8, st: u8) -> String {
    let tn = match t { 0 => "mgmt", 1 => "ctrl", 2 => "data", _ => "ext" };
    let sn = match (t, st) {
        (0, 0) => "assoc-req", (0, 1) => "assoc-resp", (0, 4) => "probe-req", (0, 5) => "probe-resp",
        (0, 8) => "beacon", (0, 10) => "disassoc", (0, 11) => "auth", (0, 12) => "deauth",
        (0, 13) => "action", (0, 14) => "action-noack",
        (2, 0) => "data", (2, 4) => "null", (2, 8) => "qos-data", (2, 12) => "qos-null",
        (1, 11) => "rts", (1, 12) => "cts", (1, 13) => "ack", (1, 8) => "bar", (1, 9) => "ba",
        _ => "",
    };
    if sn.is_empty() { format!("{}/{}", tn, st) } else { format!("{}/{}", tn, sn) }
}

// Returns (rssi dBm, freq MHz, offset of 802.11 header, fcs_present)
fn parse_radiotap(b: &[u8]) -> Option<(Option<i8>, Option<u16>, usize, bool)> {
    if b.len() < 8 || b[0] != 0 { return None; }
    let len = u16::from_le_bytes([b[2], b[3]]) as usize;
    if len > b.len() || len < 8 { return None; }
    let mut present = u32::from_le_bytes([b[4], b[5], b[6], b[7]]);
    let mut off = 8;
    let mut first = present;
    while present & (1 << 31) != 0 {
        if off + 4 > len { return None; }
        present = u32::from_le_bytes([b[off], b[off + 1], b[off + 2], b[off + 3]]);
        off += 4;
    }
    let (mut rssi, mut freq, mut fcs) = (None, None, false);
    // Only bits 0..=5 are needed; stop afterwards (they come first in the field order).
    let al = |o: usize, a: usize| (o + a - 1) & !(a - 1);
    if first & 1 != 0 { off = al(off, 8) + 8; }
    if first & 2 != 0 { if off < len { fcs = b[off] & 0x10 != 0; } off += 1; }
    if first & 4 != 0 { off += 1; }
    if first & 8 != 0 {
        off = al(off, 2);
        if off + 2 <= len { freq = Some(u16::from_le_bytes([b[off], b[off + 1]])); }
        off += 4;
    }
    if first & 16 != 0 { off += 2; }
    if first & 32 != 0 { if off < len { rssi = Some(b[off] as i8); } }
    first = 0; let _ = first;
    Some((rssi, freq, len, fcs))
}

fn handle(st: &mut Stats, pkt: &[u8], radiotap: bool, my_mac: Option<[u8; 6]>, _t0: Instant) {
    st.total += 1;
    let (rssi, freq, off, fcs) = if radiotap {
        match parse_radiotap(pkt) { Some(x) => x, None => { st.bad += 1; return; } }
    } else { (None, None, 0, false) };
    let mut f = &pkt[off..];
    if fcs && f.len() > 4 { f = &f[..f.len() - 4]; }
    if f.len() < 10 { st.bad += 1; return; }
    let fc0 = f[0]; let fc1 = f[1];
    let t = (fc0 >> 2) & 3; let sub = (fc0 >> 4) & 0xf;
    let (tods, fromds) = (fc1 & 1 != 0, fc1 & 2 != 0);
    let order = fc1 & 0x80 != 0;
    *st.by_type.entry(type_name(t, sub)).or_default() += 1;
    if let Some(fr) = freq { *st.freqs.entry(fr).or_default() += 1; }
    let a1: [u8; 6] = f[4..10].try_into().unwrap();
    let a2: Option<[u8; 6]> = if f.len() >= 16 && !(t == 1 && !matches!(sub, 8 | 9 | 10 | 11 | 14 | 15)) {
        Some(f[10..16].try_into().unwrap()) } else { None };
    let a3: Option<[u8; 6]> = if f.len() >= 24 && t != 1 { Some(f[16..22].try_into().unwrap()) } else { None };
    let bssid = match t {
        0 => a3,
        2 => match (tods, fromds) { (false, false) => a3, (false, true) => a2, (true, false) => Some(a1), _ => None },
        _ => None,
    };
    let is_bssid = bssid == Some(AWDL_BSSID);
    let mut is_action = false; let mut is_data = false;
    if t == 0 && (sub == 13 || sub == 14) {
        let hl = 24 + if order { 4 } else { 0 };
        if f.len() >= hl + 4 && f[hl] == 127 && f[hl + 1] == 0x00 && f[hl + 2] == 0x17 && f[hl + 3] == 0xf2 { is_action = true; }
    }
    if t == 2 {
        let mut hl = 24;
        if tods && fromds { hl += 6; }
        if sub & 8 != 0 { hl += 2; }
        if order { hl += 4; }
        if f.len() >= hl + 8 && f[hl..hl + 8] == SNAP_AWDL { is_data = true; }
    }
    if is_bssid { st.bssid_awdl += 1; }
    if is_action { st.awdl_action += 1; }
    if is_data { st.awdl_data += 1; }
    // source: SA for data from STA, else TA
    let src = a2;
    if let Some(s) = src {
        let e = st.ta.entry(s).or_default();
        e.n += 1;
        if is_action { e.awdl_action += 1; }
        if is_data { e.awdl_data += 1; }
        if is_bssid { e.bssid_awdl += 1; }
        if let Some(r) = rssi {
            if e.rssi_n == 0 { e.rssi_min = r; e.rssi_max = r; }
            e.rssi_sum += r as i64; e.rssi_n += 1;
            if r < e.rssi_min { e.rssi_min = r; }
            if r > e.rssi_max { e.rssi_max = r; }
        }
        if let Some(fr) = freq { *e.freqs.entry(fr).or_default() += 1; }
    }
    let _ = my_mac;
}

fn print(st: &Stats, my_mac: Option<[u8; 6]>, label: &str) {
    println!("=== {} total={} bad={} awdl_action={} awdl_data={} bssid_awdl={}", label, st.total, st.bad, st.awdl_action, st.awdl_data, st.bssid_awdl);
    let types: Vec<String> = st.by_type.iter().map(|(k, v)| format!("{}={}", k, v)).collect();
    println!("  types: {}", types.join(" "));
    let fr: Vec<String> = st.freqs.iter().map(|(k, v)| format!("{}MHz={}", k, v)).collect();
    println!("  freq(radiotap): {}", fr.join(" "));
    let mut v: Vec<_> = st.ta.iter().collect();
    v.sort_by(|a, b| b.1.n.cmp(&a.1.n));
    for (m, e) in v.iter().take(12) {
        let rs = if e.rssi_n > 0 { format!("rssi avg={} min={} max={}", e.rssi_sum / e.rssi_n as i64, e.rssi_min, e.rssi_max) } else { "rssi n/a".into() };
        let fq: Vec<String> = e.freqs.iter().map(|(k, v)| format!("{}:{}", k, v)).collect();
        let hit = if my_mac == Some(**m) { " <== MATCH --mac" } else { "" };
        println!("  TA {} n={} awdl_action={} awdl_data={} bssid_awdl={} {} [{}]{}", mac(m), e.n, e.awdl_action, e.awdl_data, e.bssid_awdl, rs, fq.join(","), hit);
    }
    let _ = std::io::stdout().flush();
}

fn pcap_hdr(link: u32) -> Vec<u8> {
    let mut h = vec![];
    h.extend_from_slice(&0xa1b2c3d4u32.to_le_bytes());
    h.extend_from_slice(&2u16.to_le_bytes()); h.extend_from_slice(&4u16.to_le_bytes());
    h.extend_from_slice(&0u32.to_le_bytes()); h.extend_from_slice(&0u32.to_le_bytes());
    h.extend_from_slice(&65535u32.to_le_bytes()); h.extend_from_slice(&link.to_le_bytes());
    h
}

fn read_type(iface: &str) -> Option<u32> {
    std::fs::read_to_string(format!("/sys/class/net/{}/type", iface)).ok()?.trim().parse().ok()
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mut my_mac = None; let mut wpath = None; let mut pos = vec![]; let mut rpath = None;
    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "-m" => { i += 1; my_mac = parse_mac(&args[i]); }
            "-w" => { i += 1; wpath = Some(args[i].clone()); }
            "--read" => { i += 1; rpath = Some(args[i].clone()); }
            a => pos.push(a.to_string()),
        }
        i += 1;
    }
    let t0 = Instant::now();
    let mut st = Stats::default();
    if let Some(p) = rpath {
        let mut d = vec![]; std::fs::File::open(&p).unwrap().read_to_end(&mut d).unwrap();
        let link = u32::from_le_bytes([d[20], d[21], d[22], d[23]]);
        let mut o = 24;
        while o + 16 <= d.len() {
            let il = u32::from_le_bytes([d[o + 8], d[o + 9], d[o + 10], d[o + 11]]) as usize;
            o += 16;
            if o + il > d.len() { break; }
            handle(&mut st, &d[o..o + il], link == 127, my_mac, t0);
            o += il;
        }
        print(&st, my_mac, "offline");
        return;
    }
    if pos.len() < 2 { eprintln!("usage: awdlsniff <iface> <seconds> [-w out.pcap] [-m mac] | --read f.pcap"); std::process::exit(2); }
    let iface = &pos[0]; let secs: u64 = pos[1].parse().unwrap();
    let ty = read_type(iface).unwrap_or(803);
    let radiotap = ty == 803;
    eprintln!("iface={} arphrd_type={} ({})", iface, ty, if radiotap { "radiotap" } else { "raw 802.11 / other" });
    let mut name = iface.clone().into_bytes(); name.push(0);
    let idx = unsafe { if_nametoindex(name.as_ptr()) };
    if idx == 0 { eprintln!("no such iface {}", iface); std::process::exit(1); }
    let fd = unsafe { socket(AF_PACKET, SOCK_RAW, (ETH_P_ALL.to_be()) as c_int) };
    if fd < 0 { eprintln!("socket() failed (need root)"); std::process::exit(1); }
    // sockaddr_ll
    let mut sa = [0u8; 20];
    sa[0..2].copy_from_slice(&(AF_PACKET as u16).to_ne_bytes());
    sa[2..4].copy_from_slice(&ETH_P_ALL.to_be().to_ne_bytes());
    sa[4..8].copy_from_slice(&(idx as i32).to_ne_bytes());
    if unsafe { bind(fd, sa.as_ptr() as *const c_void, 20) } < 0 { eprintln!("bind() failed"); std::process::exit(1); }
    let tv = [1i64, 0i64]; // 1 s recv timeout
    unsafe { setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.as_ptr() as *const c_void, 16); }
    let mut pcap = wpath.map(|p| { let mut f = std::fs::File::create(p).unwrap(); f.write_all(&pcap_hdr(if radiotap { 127 } else { 105 })).unwrap(); f });
    let mut buf = vec![0u8; 65536];
    let end = t0 + Duration::from_secs(secs);
    let mut next = t0 + Duration::from_secs(5);
    while Instant::now() < end {
        let n = unsafe { recv(fd, buf.as_mut_ptr() as *mut c_void, buf.len(), 0) };
        if n > 0 {
            let p = &buf[..n as usize];
            handle(&mut st, p, radiotap, my_mac, t0);
            if let Some(f) = pcap.as_mut() {
                let el = t0.elapsed();
                let mut h = vec![];
                h.extend_from_slice(&(el.as_secs() as u32).to_le_bytes());
                h.extend_from_slice(&(el.subsec_micros()).to_le_bytes());
                h.extend_from_slice(&(n as u32).to_le_bytes()); h.extend_from_slice(&(n as u32).to_le_bytes());
                let _ = f.write_all(&h); let _ = f.write_all(p);
            }
        }
        if Instant::now() >= next {
            print(&st, my_mac, &format!("t={}s", t0.elapsed().as_secs()));
            next += Duration::from_secs(5);
        }
    }
    print(&st, my_mac, &format!("FINAL {}s", secs));
}
