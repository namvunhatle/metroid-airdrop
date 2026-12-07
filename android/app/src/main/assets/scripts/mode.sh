#!/system/bin/sh
# Metroid AirDrop - root helper. Run as root by the app (su).
# Derived from tools/airdrop-mode.sh of the research project; adds owly lifecycle,
# receiver control, state snapshot and a crash watchdog.
#
#   mode.sh on                 Wi-Fi off, load AWDL module, awdl_enable=1, start owly standalone, start watchdog
#   mode.sh off                always tries to restore: stop owly, stock driver, Wi-Fi back (as before)
#   mode.sh watchdog-ensure    start the watchdog if the mode is on but the watchdog is missing
#   mode.sh poll               machine readable snapshot (key=value + sections)
#   mode.sh rx-start ask|auto  start `owly receive`
#   mode.sh rx-stop
#   mode.sh rx-answer y|n
#   mode.sh owly <args...>     run owly with the right HOME
#
# Env: MA_NAME (display name), MA_RECV (receive dir), MA_PKG (app package, for the watchdog)
B=/data/local/tmp/metroid-airdrop
RUN=$B/run
KO=$B/metroid-airdrop.ko
OWLY=$B/owly
STOCK=/vendor_dlkm/lib/modules/qca_cld3_wcn7750.ko
P=/sys/module/qca_cld3_wcn7750/parameters
LOG=$RUN/mode.log
NAME=${MA_NAME:-Nothing Phone 3}
RECV=${MA_RECV:-/sdcard/Download/AirDrop}
PKG=${MA_PKG:-com.namvunhatle.metroidairdrop}
# Preferred AWDL channel: 149 (5 GHz, UNII-3; allowed indoors in Vietnam, not DFS). If the 5 GHz start fails, `on`
# tears everything down and retries on channel 6 (2.4 GHz). MA_CHANNEL=6|44|149 overrides the preferred channel.
PREF=${MA_CHANNEL:-149}
CHANNEL=$PREF
MAC=02:17:f2:60:00:02
export HOME=$B/home XDG_STATE_HOME=$B/state

mkdir -p $RUN $HOME $XDG_STATE_HOME
say() { echo "$(date +%H:%M:%S) $*" >> $LOG; echo "$*"; }
awdl_loaded() { [ -e $P/awdl_enable ]; }
mod_loaded() { [ -d /sys/module/qca_cld3_wcn7750 ]; }
alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
pidf() { cat "$RUN/$1.pid" 2>/dev/null | tr -cd '0-9'; }
killpid() { # name
  p=$(pidf "$1")
  if alive "$p"; then kill "$p" 2>/dev/null; i=0; while alive "$p" && [ $i -lt 10 ]; do sleep 0.3; i=$((i+1)); done; alive "$p" && kill -9 "$p" 2>/dev/null; fi
  rm -f "$RUN/$1.pid"
}

reload() { # $1 = ko path
  i=0
  while mod_loaded && ! rmmod qca_cld3_wcn7750 2>>$LOG; do
    i=$((i+1)); [ $i -ge 5 ] && { say "rmmod failed"; return 1; }; sleep 2
  done
  insmod "$1" 2>>$LOG; rc=$?; say "insmod $1 rc=$rc"; return $rc
}

wifi_state_saved() { [ -f $RUN/wifi_was_on ]; }

stop_owly() {
  killpid rx-hold; killpid rx; killpid standalone
  rm -f $RUN/rx.in $RUN/rx.mode
}

# Compatibility gate. The module is only loaded if everything it was ABI-verified against matches:
#   1. uname -r is one of "kernels" in supported.json
#   2. sha256 of the stock /vendor_dlkm qca_cld3_wcn7750.ko and cfg80211.ko equal supported.json
#   3. our .ko vermagic == vermagic of the stock wlan module (full string)
# (GKI vendor modules never match uname -r, so uname is NOT compared with vermagic.)
SUP=$B/supported.json
VM_RE='vermagic=[^[:cntrl:]]*'
want_sha() { grep -o "\"$1\" *: *\"[0-9a-f]*\"" "$SUP" | head -1 | sed 's/.*: *"\([0-9a-f]*\)"/\1/'; }
sha_of() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
# prints "OK" or "FAIL <check>: <detail>"; check is one of kernel|wlan|cfg80211|vermagic|config
compat_check() {
  [ -f "$SUP" ] || { echo "FAIL config: supported.json missing"; return 1; }
  rel=$(uname -r)
  grep -q "\"$rel\"" "$SUP" || { echo "FAIL kernel: phone runs $rel, which is not in the supported list"; return 1; }
  w=$(want_sha qca_cld3_wcn7750.ko); h=$(sha_of $STOCK)
  [ -n "$w" ] && [ "$h" = "$w" ] || { echo "FAIL wlan: stock wlan module (qca_cld3_wcn7750.ko) differs from the one this build was verified against"; return 1; }
  w=$(want_sha cfg80211.ko); h=$(sha_of /vendor_dlkm/lib/modules/cfg80211.ko)
  [ -n "$w" ] && [ "$h" = "$w" ] || { echo "FAIL cfg80211: stock cfg80211.ko differs from the one this build was verified against"; return 1; }
  a=$(grep -a -o "$VM_RE" "$KO" | head -1); b=$(grep -a -o "$VM_RE" $STOCK | head -1)
  [ -n "$a" ] && [ "$a" = "$b" ] || { echo "FAIL vermagic: AWDL module ($a) != stock wlan module ($b)"; return 1; }
  echo OK
}
cmd_check() { compat_check; }

# start_awdl CH: set awdl_freq BEFORE enable / awdlmon0 up (changing it while awdlmon0 is up jams TX), start owly,
# then verify carrier + TX moving + owly alive. Returns 3 insmod, 4 enable/mon, 6 owly, 7 no carrier/TX.
start_awdl() {
  CHANNEL=$1; rm -f $RUN/channel_fallback; echo $CHANNEL > $RUN/channel
  if ! awdl_loaded; then reload "$KO" || return 3; sleep 3; fi
  echo $CHANNEL > $P/awdl_freq 2>/dev/null; say "awdl_freq=$(cat $P/awdl_freq 2>/dev/null) (channel $CHANNEL)"
  case $CHANNEL in 6) want=2437;; 44) want=5220;; 149) want=5745;; *) want=$CHANNEL;; esac
  [ "$(cat $P/awdl_freq 2>/dev/null)" = "$want" ] || { say "awdl_freq not accepted"; return 4; }
  # Optional driver tuning for measurements: /data/local/tmp/awdl-tune.conf holds "awdl_name=value" lines
  # (for example awdl_amsdu=2). Absent file = driver defaults. Only awdl_* writable parameters are touched.
  if [ -f /data/local/tmp/awdl-tune.conf ]; then
    while IFS='=' read -r k v; do
      case $k in awdl_enable|awdl_freq|awdl_status|awdl_ra_dbg|awdl_lat_stats|awdl_[a-z0-9_]*)
        case $k in awdl_enable|awdl_freq) continue;; esac
        [ -w $P/$k ] && echo "$v" > $P/$k 2>/dev/null && say "tune $k=$(cat $P/$k 2>/dev/null)";; esac
    done < /data/local/tmp/awdl-tune.conf
  fi
  echo 1 > $P/awdl_enable
  [ "$(cat $P/awdl_enable 2>/dev/null)" = 1 ] || { say "awdl_enable failed"; return 4; }
  ip link set awdlmon0 up || { say "awdlmon0 up failed"; return 4; }
  say "awdl up"
  if ! alive "$(pidf standalone)"; then
    : > $RUN/standalone.log
    nohup "$OWLY" standalone --monitor awdlmon0 --tap awdl0 --channel $CHANNEL --mac $MAC \
      --name "$NAME" --peers-file $RUN/peers.txt >> $RUN/standalone.log 2>&1 < /dev/null &
    echo $! > $RUN/standalone.pid
    i=0; while [ ! -d /sys/class/net/awdl0 ] && [ $i -lt 25 ]; do sleep 0.2; i=$((i+1)); done
    [ -d /sys/class/net/awdl0 ] || { say "owly did not create awdl0"; return 6; }
  fi
  # health: carrier up, owly alive, tx_acc advancing within a few seconds
  t0=$(tx_acc); sleep 4; t1=$(tx_acc)
  [ "$(cat /sys/class/net/awdlmon0/carrier 2>/dev/null)" = 1 ] || { say "awdlmon0 no carrier"; return 7; }
  alive "$(pidf standalone)" || { say "owly exited"; return 6; }
  [ "${t1:-0}" -gt "${t0:-0}" ] || { say "tx_acc not moving ($t0 -> $t1)"; return 7; }
  say "channel $CHANNEL healthy (tx_acc $t0 -> $t1)"; return 0
}
tx_acc() { sed -n 's/.* tx_acc=\([0-9]*\).*/\1/p' $P/awdl_status 2>/dev/null; }
teardown_awdl() {
  killpid standalone; ip link set awdlmon0 down 2>/dev/null
  awdl_loaded && echo 0 > $P/awdl_enable 2>/dev/null
}

# The watchdog has to outlive the app's su session: without setsid it stays in the
# caller's session and dies when the app process is killed, leaving AWDL loaded and
# Wi-Fi off. setsid gives it its own session; the pid file is written by the watchdog
# itself so it records the real process (setsid may fork).
start_watchdog() {
  alive "$(pidf watchdog)" && return 0
  wifi_state_saved || return 0            # mode is off, nothing to guard
  rm -f $RUN/watchdog.pid
  if command -v setsid >/dev/null 2>&1; then
    nohup setsid sh $B/mode.sh watchdog >> $LOG 2>&1 < /dev/null &
  else
    nohup sh $B/mode.sh watchdog >> $LOG 2>&1 < /dev/null &
  fi
  i=0
  while [ ! -s $RUN/watchdog.pid ] && [ $i -lt 30 ]; do sleep 0.1; i=$((i+1)); done
  alive "$(pidf watchdog)"
}

cmd_on() {
  [ -f "$KO" ] && [ -x "$OWLY" ] || { say "ERR payload missing"; exit 2; }
  c=$(compat_check) || { say "ERR compat $c"; exit 5; }
  # remember whether Wi-Fi was on, so `off` can restore exactly that
  if ! wifi_state_saved; then
    if [ "$(settings get global wifi_on 2>/dev/null)" = "0" ]; then echo 0 > $RUN/wifi_was_on; else echo 1 > $RUN/wifi_was_on; fi
  fi
  say "wifi disable"; svc wifi disable; sleep 4
  start_awdl $PREF; rc=$?
  if [ $rc -ne 0 ] && [ "$PREF" != 6 ]; then
    say "channel $PREF start failed (rc=$rc), falling back to channel 6"
    teardown_awdl; reload "$KO" || { say "ERR insmod failed"; cmd_off quiet; exit 3; }; sleep 3
    start_awdl 6; rc=$?
    [ $rc -eq 0 ] && echo 1 > $RUN/channel_fallback
  fi
  [ $rc -eq 0 ] || { say "ERR awdl start failed (rc=$rc)"; cmd_off quiet; exit $rc; }
  # watchdog: restores the stock driver and Wi-Fi if the app process disappears
  start_watchdog || say "ERR watchdog did not start"
  say "on ok"
}

cmd_off() {
  say "off"
  stop_owly
  ip link set awdlmon0 down 2>/dev/null
  awdl_loaded && echo 0 > $P/awdl_enable 2>/dev/null
  if awdl_loaded; then
    reload $STOCK || { sleep 3; reload $STOCK; } || say "ERR stock insmod failed"
  elif ! mod_loaded && [ -f $STOCK ]; then
    insmod $STOCK 2>>$LOG; say "stock insmod rc=$?"   # driver was missing entirely (crashed halfway)
  fi
  was=1; [ -f $RUN/wifi_was_on ] && was=$(cat $RUN/wifi_was_on)
  rm -f $RUN/wifi_was_on $RUN/peers.txt $RUN/channel $RUN/channel_fallback
  if [ "$was" = 1 ]; then say "wifi enable"; svc wifi enable; fi
  # only the watchdog's own pid file is removed here; the loop exits by itself
  rm -f $RUN/watchdog.pid
  [ "$1" = quiet ] || say "off done"
}

cmd_watchdog() {
  echo $$ > $RUN/watchdog.pid
  gone=0
  while true; do
    sleep 5
    [ -f $RUN/wifi_was_on ] || { [ "$(pidf watchdog)" = "$$" ] && rm -f $RUN/watchdog.pid; exit 0; }  # mode already off
    if [ -n "$(pidof $PKG 2>/dev/null)" ]; then gone=0; else gone=$((gone+5)); fi
    if [ $gone -ge 30 ]; then say "watchdog: app gone, restoring"; sh $B/mode.sh off; exit 0; fi
  done
}

cmd_watchdog_ensure() {
  wifi_state_saved || { echo "mode-off"; exit 0; }
  if start_watchdog; then say "watchdog ok (pid $(pidf watchdog))"; else say "ERR watchdog did not start"; exit 1; fi
}

cmd_rx_start() {
  m=${1:-ask}
  killpid rx-hold; killpid rx; rm -f $RUN/rx.in
  mkdir -p "$RECV"; : > $RUN/receive.log
  echo $m > $RUN/rx.mode
  if [ "$m" = auto ]; then
    nohup "$OWLY" receive --iface awdl0 --name "$NAME" --dir "$RECV" --accept >> $RUN/receive.log 2>&1 < /dev/null &
    echo $! > $RUN/rx.pid
  else
    mkfifo $RUN/rx.in; chmod 600 $RUN/rx.in
    # keep the write end open so `owly receive` blocks waiting for answers
    ( while true; do sleep 3600; done ) > $RUN/rx.in 2>/dev/null < /dev/null &
    echo $! > $RUN/rx-hold.pid
    nohup "$OWLY" receive --iface awdl0 --name "$NAME" --dir "$RECV" < $RUN/rx.in >> $RUN/receive.log 2>&1 &
    echo $! > $RUN/rx.pid
  fi
  say "receiver $m started"
}
cmd_rx_stop() { killpid rx-hold; killpid rx; rm -f $RUN/rx.in $RUN/rx.mode; say "receiver stopped"; }
cmd_rx_answer() { [ -p $RUN/rx.in ] && alive "$(pidf rx)" && printf '%s\n' "$1" > $RUN/rx.in && echo ok || { echo "no-receiver"; exit 1; }; }

cmd_poll() {
  rel=$(uname -r)
  echo "kernel=$rel"
  if awdl_loaded; then echo "driver=awdl"; elif mod_loaded; then echo "driver=stock"; else echo "driver=none"; fi
  echo "awdl_enable=$(cat $P/awdl_enable 2>/dev/null)"
  echo "channel=$(cat $RUN/channel 2>/dev/null)"
  [ -f $RUN/channel_fallback ] && echo channel_fallback=1 || echo channel_fallback=0
  if ip link show awdlmon0 2>/dev/null | grep -q 'UP'; then echo mon=up; elif [ -d /sys/class/net/awdlmon0 ]; then echo mon=down; else echo mon=absent; fi
  [ -d /sys/class/net/awdl0 ] && echo tap=up || echo tap=absent
  alive "$(pidf standalone)" && echo owly=1 || echo owly=0
  alive "$(pidf rx)" && echo rx=$(cat $RUN/rx.mode 2>/dev/null) || echo rx=off
  echo "wifi_was_on=$(cat $RUN/wifi_was_on 2>/dev/null)"
  echo "awdl_status=$(cat $P/awdl_status 2>/dev/null)"
  echo "--peers"
  tail -n 300 $RUN/standalone.log 2>/dev/null | grep '^peers:' | tail -n 1
  echo "--staging"
  for f in "$RECV"/.owly-staging-*; do [ -f "$f" ] && wc -c < "$f"; done
  echo "--receive"
  tail -c 3000 $RUN/receive.log 2>/dev/null
  echo
  echo "--end"
}

cmd_list() {
  mkdir -p "$RECV"
  for f in "$RECV"/*; do [ -f "$f" ] && stat -c '%s|%Y|%n' "$f"; done
}

case "$1" in
  list) cmd_list ;;
  check) cmd_check ;;
  on) cmd_on ;;
  off) cmd_off ;;
  watchdog) cmd_watchdog ;;
  watchdog-ensure) cmd_watchdog_ensure ;;
  poll) cmd_poll ;;
  rx-start) cmd_rx_start "$2" ;;
  rx-stop) cmd_rx_stop ;;
  rx-answer) cmd_rx_answer "$2" ;;
  owly) shift; exec "$OWLY" "$@" ;;
  *) echo "usage: $0 on|off|watchdog-ensure|poll|rx-start|rx-stop|rx-answer|owly"; exit 1 ;;
esac
