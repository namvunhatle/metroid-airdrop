#!/system/bin/sh
# airdrop-mode on|off|status  -- chạy trên máy (root). Không ghi partition.
# on : tắt Wi-Fi STA, nạp .ko AWDL (RAM) nếu chưa nạp, awdl_enable=1, awdlmon0 up
# off: awdlmon0 down, awdl_enable=0, nạp lại driver gốc, bật Wi-Fi và đợi nối lại
D=/data/local/tmp
KO=${AWDL_KO:-$D/qca_cld3_wcn7750-wlan-awdl-v3.ko}
STOCK=/vendor_dlkm/lib/modules/qca_cld3_wcn7750.ko
P=/sys/module/qca_cld3_wcn7750/parameters
LOG=$D/airdrop-mode.log
say() { echo "$(date +%H:%M:%S) $*" | tee -a $LOG; }
awdl_loaded() { [ -e $P/awdl_enable ]; }
reload() { # $1 = ko
  rmmod qca_cld3_wcn7750 2>>$LOG || { sleep 2; rmmod qca_cld3_wcn7750 2>>$LOG; }
  insmod "$1" 2>>$LOG
  rc=$?; say "insmod $1 rc=$rc"; return $rc
}
status() {
  if awdl_loaded; then echo "driver=awdl"; cat $P/awdl_status 2>/dev/null; else echo "driver=stock"; fi
  echo "wifi: $(cmd wifi status 2>/dev/null | sed -n 1p)"
  ip -br link 2>/dev/null | grep -E '^(wlan0|awdl)'
}
case "$1" in
on)
  if awdl_loaded && [ "$(cat $P/awdl_enable)" = 1 ] && ip link show awdlmon0 2>/dev/null | grep -q 'UP'; then say "already on"; status; exit 0; fi
  [ -f "$KO" ] || { say "missing $KO"; exit 2; }
  say "wifi disable"; svc wifi disable; sleep 4
  if ! awdl_loaded; then reload "$KO" || { say "insmod FAILED"; exit 3; }; sleep 3; fi
  echo 1 > $P/awdl_enable; rc=$?
  say "awdl_enable=1 rc=$rc"
  [ "$(cat $P/awdl_enable)" = 1 ] || { say "enable FAILED"; status; exit 4; }
  ip link set awdlmon0 up; say "awdlmon0 up rc=$?"
  sleep 1; status ;;
off)
  ip link set awdlmon0 down 2>/dev/null
  awdl_loaded && echo 0 > $P/awdl_enable
  say "awdl disabled"
  if awdl_loaded; then reload $STOCK || { say "stock insmod FAILED"; exit 3; }; fi
  say "wifi enable"; svc wifi enable
  i=0; while [ $i -lt 40 ]; do cmd wifi status 2>/dev/null | grep -q 'connected to' && break; i=$((i+1)); sleep 1; done
  say "wifi wait ${i}s"; status ;;
status) status ;;
*) echo "usage: $0 on|off|status"; exit 1 ;;
esac
