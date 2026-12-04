// Rust port of qualcomm-airdrop scripts/gate0/nl80211_safe_probe.py (no python on device).
// Never calls NL80211_CMD_NEW_INTERFACE. Modes: list | action | data.
use std::os::raw::{c_int, c_void};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

extern "C" {
    fn socket(domain: c_int, ty: c_int, proto: c_int) -> c_int;
    fn bind(fd: c_int, addr: *const c_void, len: u32) -> c_int;
    fn send(fd: c_int, buf: *const c_void, len: usize, flags: c_int) -> isize;
    fn recv(fd: c_int, buf: *mut c_void, len: usize, flags: c_int) -> isize;
    fn setsockopt(fd: c_int, level: c_int, name: c_int, val: *const c_void, len: u32) -> c_int;
}

const AF_NETLINK: c_int = 16;
const SOCK_RAW: c_int = 3;
const NETLINK_GENERIC: c_int = 16;
const NLM_F_REQUEST: u16 = 0x01;
const NLM_F_ACK: u16 = 0x04;
const NLM_F_DUMP: u16 = 0x300;
const NLMSG_ERROR: u16 = 2;
const NLMSG_DONE: u16 = 3;
const GENL_ID_CTRL: u16 = 0x10;
const CTRL_CMD_GETFAMILY: u8 = 3;
const CTRL_ATTR_FAMILY_ID: u16 = 1;
const CTRL_ATTR_FAMILY_NAME: u16 = 2;
const CMD_GET_INTERFACE: u8 = 5;
const CMD_FRAME: u8 = 59;
const A_WIPHY: u16 = 1;
const A_IFINDEX: u16 = 3;
const A_IFNAME: u16 = 4;
const A_IFTYPE: u16 = 5;
const A_MAC: u16 = 6;
const A_FREQ: u16 = 38;
const A_FRAME: u16 = 51;
const A_DURATION: u16 = 87;
const A_OFFCHAN_OK: u16 = 108;
const A_NO_ACK: u16 = 142;
const A_WDEV: u16 = 153;

static mut BSSID: [u8; 6] = [0x00, 0x25, 0x00, 0xFF, 0x94, 0x73];
#[allow(dead_code)]
const AWDL_BSSID: [u8; 6] = [0x00, 0x25, 0x00, 0xFF, 0x94, 0x73];
const BCAST: [u8; 6] = [0xFF; 6];

fn align(n: usize) -> usize { (n + 3) & !3 }

fn nla(t: u16, p: &[u8]) -> Vec<u8> {
    let len = 4 + p.len();
    let mut v = Vec::with_capacity(align(len));
    v.extend_from_slice(&(len as u16).to_le_bytes());
    v.extend_from_slice(&t.to_le_bytes());
    v.extend_from_slice(p);
    v.resize(align(len), 0);
    v
}
fn nla_u32(t: u16, x: u32) -> Vec<u8> { nla(t, &x.to_le_bytes()) }
fn nla_u64(t: u16, x: u64) -> Vec<u8> { nla(t, &x.to_le_bytes()) }

fn parse_attrs(d: &[u8]) -> Vec<(u16, Vec<u8>)> {
    let mut out = vec![];
    let mut off = 0;
    while off + 4 <= d.len() {
        let l = u16::from_le_bytes([d[off], d[off + 1]]) as usize;
        let t = u16::from_le_bytes([d[off + 2], d[off + 3]]) & 0x3FFF;
        if l < 4 || off + l > d.len() { break; }
        out.push((t, d[off + 4..off + l].to_vec()));
        off += align(l);
    }
    out
}
fn get<'a>(a: &'a [(u16, Vec<u8>)], t: u16) -> Option<&'a [u8]> {
    a.iter().find(|(k, _)| *k == t).map(|(_, v)| v.as_slice())
}
fn u32_of(b: &[u8]) -> u32 { u32::from_le_bytes(b[..4].try_into().unwrap()) }
fn u64_of(b: &[u8]) -> u64 { u64::from_le_bytes(b[..8].try_into().unwrap()) }

struct Nl { fd: c_int, seq: u32, fam: u16, mlme: u32 }

impl Nl {
    fn new() -> Nl {
        unsafe {
            let fd = socket(AF_NETLINK, SOCK_RAW, NETLINK_GENERIC);
            assert!(fd >= 0, "socket failed");
            let sa = [16u16.to_le_bytes(), [0, 0], [0, 0], [0, 0], [0, 0], [0, 0]].concat();
            assert!(bind(fd, sa.as_ptr() as _, 12) == 0, "bind failed");
            let tv: [i64; 2] = [3, 0];
            setsockopt(fd, 1, 20, tv.as_ptr() as _, 16); // SOL_SOCKET, SO_RCVTIMEO
            let mut nl = Nl { fd, seq: 1, fam: 0, mlme: 0 };
            let mut name = b"nl80211".to_vec();
            name.push(0);
            let (e, r) = nl.req(GENL_ID_CTRL, CTRL_CMD_GETFAMILY, &nla(CTRL_ATTR_FAMILY_NAME, &name), false);
            let id = r.first().and_then(|(_, a)| get(a, CTRL_ATTR_FAMILY_ID).map(|b| u16::from_le_bytes([b[0], b[1]])));
            nl.fam = id.unwrap_or_else(|| panic!("resolve nl80211 failed err={}", e));
            if let Some(g) = r.first().and_then(|(_, a)| get(a, 7)) {
                for (_, grp) in parse_attrs(g) {
                    let ga = parse_attrs(&grp);
                    if get(&ga, 1).map(|n| n.starts_with(b"mlme")).unwrap_or(false) { nl.mlme = get(&ga, 2).map(u32_of).unwrap_or(0); }
                }
            }
            nl
        }
    }

    fn req(&mut self, fam: u16, cmd: u8, attrs: &[u8], dump: bool) -> (i32, Vec<(u8, Vec<(u16, Vec<u8>)>)>) {
        let seq = self.seq;
        self.seq += 1;
        let mut payload = vec![cmd, 1, 0, 0];
        payload.extend_from_slice(attrs);
        let flags = NLM_F_REQUEST | if dump { NLM_F_DUMP } else { NLM_F_ACK };
        let mut msg = Vec::new();
        msg.extend_from_slice(&((16 + payload.len()) as u32).to_le_bytes());
        msg.extend_from_slice(&fam.to_le_bytes());
        msg.extend_from_slice(&flags.to_le_bytes());
        msg.extend_from_slice(&seq.to_le_bytes());
        msg.extend_from_slice(&0u32.to_le_bytes());
        msg.extend_from_slice(&payload);
        unsafe { send(self.fd, msg.as_ptr() as _, msg.len(), 0) };
        let mut replies = vec![];
        let mut buf = vec![0u8; 65536];
        loop {
            let n = unsafe { recv(self.fd, buf.as_mut_ptr() as _, buf.len(), 0) };
            if n <= 0 { return (110, replies); } // ETIMEDOUT
            let b = &buf[..n as usize];
            let mut off = 0;
            while off + 16 <= b.len() {
                let mlen = u32_of(&b[off..]) as usize;
                let mtype = u16::from_le_bytes([b[off + 4], b[off + 5]]);
                if mlen < 16 || off + mlen > b.len() { break; }
                let body = &b[off + 16..off + mlen];
                off += align(mlen);
                if mtype == NLMSG_ERROR {
                    let err = i32::from_le_bytes(body[..4].try_into().unwrap());
                    return (if err < 0 { -err } else { 0 }, replies);
                }
                if mtype == NLMSG_DONE { return (0, replies); }
                if body.len() >= 4 { replies.push((body[0], parse_attrs(&body[4..]))); }
            }
        }
    }
}

fn event_sock(grp: u32) -> c_int {
    unsafe {
        let fd = socket(AF_NETLINK, SOCK_RAW, NETLINK_GENERIC);
        let sa = [16u16.to_le_bytes(), [0, 0], [0, 0], [0, 0], [0, 0], [0, 0]].concat();
        bind(fd, sa.as_ptr() as _, 12);
        setsockopt(fd, 270, 1, &grp as *const u32 as _, 4); // SOL_NETLINK, NETLINK_ADD_MEMBERSHIP
        let tv: [i64; 2] = [0, 300_000];
        setsockopt(fd, 1, 20, tv.as_ptr() as _, 16);
        fd
    }
}
fn drain(fd: c_int) -> Vec<(u8, Vec<(u16, Vec<u8>)>)> {
    let mut out = vec![];
    let mut buf = vec![0u8; 65536];
    loop {
        let n = unsafe { recv(fd, buf.as_mut_ptr() as _, buf.len(), 0) };
        if n <= 0 { return out; }
        let b = &buf[..n as usize];
        let mut off = 0;
        while off + 16 <= b.len() {
            let mlen = u32_of(&b[off..]) as usize;
            if mlen < 20 || off + mlen > b.len() { break; }
            out.push((b[off + 16], parse_attrs(&b[off + 20..off + mlen])));
            off += align(mlen);
        }
    }
}

fn tlv(t: u8, body: &[u8]) -> Vec<u8> {
    let mut v = vec![t];
    v.extend_from_slice(&(body.len() as u16).to_le_bytes());
    v.extend_from_slice(body);
    v
}
fn hex(s: &str) -> Vec<u8> { (0..s.len()).step_by(2).map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap()).collect() }
fn le16(x: u16) -> [u8; 2] { x.to_le_bytes() }
fn le32(x: u32) -> [u8; 4] { x.to_le_bytes() }

fn mgmt_hdr(fc: u16, a1: &[u8], a2: &[u8], seq: u16) -> Vec<u8> {
    [&le16(fc)[..], &le16(0), a1, a2, unsafe { &*std::ptr::addr_of!(BSSID) }, &le16((seq & 0x0FFF) << 4)].concat()
}

fn build_psf(src: &[u8], dst: &[u8], seq: u16) -> Vec<u8> {
    let ts = if std::env::var("TS0").is_ok() { 0 } else { (SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_micros() as u64 & 0xFFFF_FFFF) as u32 };
    let chflag = |c: u8| match c { 6 => 0x2B, 44 | 149 => 0x1D, _ => 0x00 };
    let slots = [44u8, 44, 149, 0, 0, 0, 0, 44, 6, 44, 149, 44, 0, 0, 0, 44];
    let mut chanseq = vec![15, 1, 0, 3, 0xFF, 0xFF];
    for c in slots { chanseq.push(chflag(c)); chanseq.push(c); }
    let sync = [
        &[6u8][..], &le16(0), &[6, 0], &le16(16), &le16(110), &le16(0x1000),
        &le16(16), &le16(16), &le16(0), &[3, 3, 3, 3], src, &[4, 0], &le16(0), &le16(0), &chanseq, &[0, 0],
    ].concat();
    let ev1 = [&[0u8][..], &le16(0), &[0, 0], src, &le32(510), &le32(510), &[0, 0]].concat();
    let service = hex("0000008800b02008000120020441");
    let mut ev2 = [src, src].concat();
    for x in [10u32, 0, 510, 510, 0, 0, 10] { ev2.extend_from_slice(&le32(x)); }
    let dp = [hex("239f43410007000000000000000000"), src.to_vec(), hex("0400000000007d190000320e00000000000048720000f6240000")].concat();
    let body = [
        vec![8u8, 0x10, 0, 0], le32(ts).to_vec(), le32(ts).to_vec(),
        tlv(4, &sync), tlv(18, &[&chanseq[..], &[0, 0, 0]].concat()), tlv(5, &ev1), tlv(6, &service),
        tlv(24, &ev2), tlv(12, &dp), tlv(7, &hex("00006f881bffff00000000000000009600010000")),
        tlv(17, &hex("bf0c76f0b113faff0000faff0020")), tlv(21, &[0x10, 0x08]),
        tlv(33, &hex("0100000005860100000000000000")),
    ].concat();
    [mgmt_hdr(0x00D0, dst, src, seq), vec![127, 0x00, 0x17, 0xF2], body].concat()
}

fn build_qos(src: &[u8], dst: &[u8], seq: u16) -> Vec<u8> {
    let payload = b"RAZR60-GATE0-DATA";
    let mut src_ip = [0u8; 16]; src_ip[0] = 0xFE; src_ip[1] = 0x80; src_ip[15] = 1;
    let mut dst_ip = [0u8; 16]; dst_ip[0] = 0xFF; dst_ip[1] = 0x02; dst_ip[15] = 1;
    [
        mgmt_hdr(0x0088, dst, src, seq), le16(0).to_vec(),
        vec![0xAA, 0xAA, 0x03, 0x00, 0x17, 0xF2, 0x08, 0x00],
        vec![0x03, 0x04], le16(seq).to_vec(), le16(0).to_vec(), vec![0x86, 0xDD],
        0x6000_0000u32.to_be_bytes().to_vec(), (payload.len() as u16).to_be_bytes().to_vec(), vec![59, 64],
        src_ip.to_vec(), dst_ip.to_vec(), payload.to_vec(),
    ].concat()
}

fn errname(e: i32) -> String {
    let n = match e { 0 => "OK", 1 => "EPERM", 16 => "EBUSY", 19 => "ENODEV", 22 => "EINVAL", 95 => "EOPNOTSUPP", 110 => "ETIMEDOUT", 114 => "EALREADY", 12 => "ENOMEM", 61 => "ENODATA", 34 => "ERANGE", _ => "?" };
    format!("{} ({})", e, n)
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let opt = |k: &str, d: &str| -> String {
        args.iter().position(|a| a == k).and_then(|i| args.get(i + 1)).cloned().unwrap_or(d.to_string())
    };
    let iface = opt("--iface", "wlan0");
    let mode = opt("--mode", "list");
    let freqs: Vec<u32> = opt("--freqs", "5220,5745,2437").split(',').filter_map(|s| s.trim().parse().ok()).collect();
    let count: u32 = opt("--count", "20").parse().unwrap();
    let wait_ms: u32 = opt("--wait-ms", "0").parse().unwrap();
    if let Some(i) = args.iter().position(|a| a == "--bssid") {
        let b: Vec<u8> = args[i + 1].split(':').map(|x| u8::from_str_radix(x, 16).unwrap()).collect();
        unsafe { BSSID.copy_from_slice(&b) };
    }
    let use_wdev = args.iter().any(|a| a == "--use-wdev");
    let ack = args.iter().any(|a| a == "--want-ack");
    let dst: Vec<u8> = opt("--dst", "ff:ff:ff:ff:ff:ff").split(':').map(|x| u8::from_str_radix(x, 16).unwrap()).collect();

    if mode == "dump" {
        let m = [2u8, 0x11, 0x22, 0x33, 0x44, 0x55];
        println!("{}", build_psf(&m, &BCAST, 100).iter().map(|b| format!("{:02x}", b)).collect::<String>());
        println!("{}", build_qos(&m, &dst, 200).iter().map(|b| format!("{:02x}", b)).collect::<String>());
        return;
    }
    let mut nl = Nl::new();
    let (e, ifs) = nl.req(nl.fam, CMD_GET_INTERFACE, &[], true);
    if e != 0 { eprintln!("GET_INTERFACE failed: {}", errname(e)); std::process::exit(1); }
    println!("=== Current nl80211 interfaces ===");
    let mut target = None;
    for (_, a) in &ifs {
        let name = get(a, A_IFNAME).map(|b| String::from_utf8_lossy(b).trim_end_matches('\0').to_string()).unwrap_or_default();
        let mac = get(a, A_MAC).map(|m| m.iter().map(|b| format!("{:02x}", b)).collect::<Vec<_>>().join(":")).unwrap_or("none".into());
        println!("  wiphy={:?} ifindex={:?} wdev={:?} name={:?} type={:?} mac={} freq={:?}",
            get(a, A_WIPHY).map(u32_of), get(a, A_IFINDEX).map(u32_of), get(a, A_WDEV).map(u64_of),
            name, get(a, A_IFTYPE).map(u32_of), mac, get(a, A_FREQ).map(u32_of));
        if name == iface { target = Some(a.clone()); }
    }
    if mode == "list" { return; }
    let t = target.unwrap_or_else(|| { eprintln!("ERROR: interface {:?} not found", iface); std::process::exit(1) });
    let src = get(&t, A_MAC).unwrap().to_vec();
    let ifindex = get(&t, A_IFINDEX).map(u32_of);
    let wdev = get(&t, A_WDEV).map(u64_of);
    println!("\n=== Mode={} on {} (ifindex={:?} use_wdev={} want_ack={}) ===", mode, iface, ifindex, use_wdev, ack);
    let efd = if ack { event_sock(nl.mlme) } else { -1 };
    if ack { println!("  mlme mcast group = {}", nl.mlme); }
    for f in freqs {
        let (mut ok, mut last, mut acked, mut st) = (0, 0, 0, 0);
        for n in 0..count {
            let frame = if mode == "action" { build_psf(&src, &dst, 100 + n as u16) } else { build_qos(&src, &dst, 200 + n as u16) };
            let mut at = Vec::new();
            if use_wdev { at.extend(nla_u64(A_WDEV, wdev.unwrap())); } else { at.extend(nla_u32(A_IFINDEX, ifindex.unwrap())); }
            at.extend(nla_u32(A_FREQ, f));
            at.extend(nla(A_FRAME, &frame));
            if wait_ms > 0 { at.extend(nla_u32(A_DURATION, wait_ms)); }
            at.extend(nla(A_OFFCHAN_OK, &[]));
            if !ack { at.extend(nla(A_NO_ACK, &[])); }
            let (e, _) = nl.req(nl.fam, CMD_FRAME, &at, false);
            last = e;
            if e == 0 { ok += 1; }
            if ack {
                for (c, a) in drain(efd) {
                    if c == 60 { st += 1; if get(&a, 92).is_some() { acked += 1; } }
                }
            }
            std::thread::sleep(Duration::from_millis(40));
        }
        println!("  freq={} MHz | {}: {}/{} (last={}){}", f, mode, ok, count, errname(last),
            if ack { format!(" | tx_status events={} ACKed={}", st, acked) } else { String::new() });
    }
}
