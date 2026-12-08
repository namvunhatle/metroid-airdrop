#!/system/bin/sh
# Wondertap test-session harness (issue #44, part 1).
#
# Runs on the phone as root (`su -c 'sh wt-session.sh ...'`). Loads a test
# module from /data/local/tmp only, and guarantees the phone returns to the
# stock driver and Wi-Fi in every failure path through a detached watchdog.
# This file is /system/bin/sh (mksh + toybox), not bash.
#
#   wt-session.sh start <test.ko> <timeout_s>
#       Save Wi-Fi state, turn Wi-Fi off, arm the watchdog, then load the test
#       module. Refuses any module outside /data/local/tmp (RAM-only).
#   wt-session.sh hold
#       Foreground heartbeat loop. Run it in `adb shell`; if adb or the shell
#       dies the heartbeat stops and the watchdog restores.
#   wt-session.sh stop
#       Restore the stock driver + Wi-Fi, then stop the watchdog.
#   wt-session.sh status
#       Print driver=stock|test|none, wifi_on=0|1, watchdog=0|1, session=0|1.
#   wt-session.sh watchdog   (internal; started detached by `start`)
#   wt-session.sh restore    (internal; idempotent rollback)

B=/data/local/tmp/wondertap
RUN=$B/run
LOG=$RUN/session.log
STOCK=/vendor_dlkm/lib/modules/qca_cld3_wcn7750.ko
MOD=qca_cld3_wcn7750
MODDIR=/sys/module/qca_cld3_wcn7750
P=$MODDIR/parameters
HEARTBEAT_STALE=15       # seconds
WATCHDOG_PERIOD=2        # seconds

SELF=$0
case "$SELF" in
  /*) ;;
  *) SELF="$(pwd)/$SELF" ;;
esac

mkdir -p "$RUN" 2>/dev/null

say() { echo "$(date +%H:%M:%S) $*" >> "$LOG" 2>/dev/null; echo "$*"; }

mod_loaded() { [ -d "$MODDIR" ]; }
awdl_loaded() { [ -e "$P/awdl_enable" ]; }
alive() { [ -n "${1:-}" ] && kill -0 "$1" 2>/dev/null; }
pidf() { cat "$RUN/$1.pid" 2>/dev/null | tr -cd '0-9'; }

killpid() { # name
  p=$(pidf "$1")
  alive "$p" || { rm -f "$RUN/$1.pid"; return 0; }
  kill "$p" 2>/dev/null
  i=0
  while alive "$p" && [ "$i" -lt 10 ]; do sleep 0.3; i=$((i + 1)); done
  alive "$p" && kill -9 "$p" 2>/dev/null
  rm -f "$RUN/$1.pid"
}

wifi_setting() { settings get global wifi_on 2>/dev/null; }

wait_wifi() { # 1|0 timeout_s
  i=0
  while [ "$i" -lt "$2" ]; do
    [ "$(wifi_setting)" = "$1" ] && return 0
    sleep 1
    i=$((i + 1))
  done
  return 1
}

reload() { # ko path
  i=0
  while mod_loaded && ! rmmod "$MOD" 2>>"$LOG"; do
    i=$((i + 1))
    [ "$i" -ge 5 ] && { say "rmmod failed"; return 1; }
    sleep 2
  done
  insmod "$1" 2>>"$LOG"
  rc=$?
  say "insmod $1 rc=$rc"
  return $rc
}

start_watchdog() {
  alive "$(pidf watchdog)" && return 0
  wifi_state_saved || return 0
  rm -f "$RUN/watchdog.pid"
  if command -v setsid >/dev/null 2>&1; then
    nohup setsid sh "$SELF" watchdog >> "$LOG" 2>&1 < /dev/null &
  else
    nohup sh "$SELF" watchdog >> "$LOG" 2>&1 < /dev/null &
  fi
  i=0
  while [ ! -s "$RUN/watchdog.pid" ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
  alive "$(pidf watchdog)"
}

wifi_state_saved() { [ -f "$RUN/wifi_was_on" ]; }

# Idempotent rollback: test module -> stock driver -> previous Wi-Fi state.
# Always runs to the end; every step is logged.
cmd_restore() {
  say "restore"
  if mod_loaded && awdl_loaded; then
    [ -w "$P/awdl_enable" ] && echo 0 > "$P/awdl_enable" 2>/dev/null
    i=0
    while mod_loaded && ! rmmod "$MOD" 2>>"$LOG"; do
      i=$((i + 1))
      [ "$i" -ge 5 ] && { say "rmmod failed during restore"; break; }
      sleep 2
    done
  fi
  if ! mod_loaded; then
    insmod "$STOCK" 2>>"$LOG"
    say "insmod stock rc=$?"
  fi
  was=1
  [ -f "$RUN/wifi_was_on" ] && was=$(cat "$RUN/wifi_was_on" 2>/dev/null)
  [ "$was" = 0 ] || was=1
  if [ "$was" = 1 ]; then
    say "wifi enable"
    svc wifi enable 2>>"$LOG"
    wait_wifi 1 20 || say "wifi did not report enabled"
  fi
  rm -f "$RUN/deadline" "$RUN/fake_assert" "$RUN/test_loaded" \
        "$RUN/session_open" "$RUN/wifi_was_on" "$RUN/dmesg_since"
  say "restore done"
}

cmd_start() {
  testko=${1:-}
  timeout=${2:-}
  case "$testko" in
    /data/local/tmp/*) ;;
    *) say "refuse: test module must be under /data/local/tmp (got '$testko')"; return 2 ;;
  esac
  [ -f "$testko" ] || { say "missing test module $testko"; return 2; }
  case "$timeout" in
    ''|*[!0-9]*) say "refuse: timeout must be a number of seconds"; return 2 ;;
  esac

  mkdir -p "$RUN"
  # A previous session must not leave a second watchdog or heartbeat behind.
  killpid watchdog
  killpid hold
  rm -f "$RUN/deadline" "$RUN/fake_assert" "$RUN/test_loaded" \
        "$RUN/session_open" "$RUN/watchdog.pid" "$RUN/hold.pid"

  # Remember whether Wi-Fi was on so restore can put it back exactly.
  if [ "$(settings get global wifi_on 2>/dev/null)" = "0" ]; then
    echo 0 > "$RUN/wifi_was_on"
  else
    echo 1 > "$RUN/wifi_was_on"
  fi

  say "wifi disable"
  svc wifi disable 2>>"$LOG"
  wait_wifi 0 15 || say "wifi did not report disabled"

  echo $(( $(date +%s) + timeout )) > "$RUN/deadline"
  touch "$RUN/heartbeat"
  # Record a time cutoff so the watchdog only looks at lines printed from now on
  # (immune to dmesg ring-buffer wrap). printk timestamps and /proc/uptime drift
  # apart across suspend (printk uses the monotonic clock), so anchor the cutoff
  # on the newest printk timestamp and keep the integer uptime as a fallback.
  uptime_s=$(cut -d' ' -f1 /proc/uptime | cut -d. -f1)
  last_ts=$(dmesg 2>/dev/null | awk '
      {
        t = $1
        if (t == "[") t = $2
        gsub(/[\[\]]/, "", t)
        if (t ~ /^[0-9]+\.[0-9]+$/) print t
      }' | tail -1)
  [ -n "$last_ts" ] || last_ts=$uptime_s
  echo "$last_ts" > "$RUN/dmesg_since"
  say "dmesg since $last_ts (uptime ${uptime_s}s)"
  echo 1 > "$RUN/session_open"

  # Watchdog first, so an insmod that hangs or crashes is still rolled back.
  start_watchdog || say "ERR watchdog did not start"

  if ! reload "$testko"; then
    say "ERR insmod test module failed"
    cmd_restore
    return 1
  fi
  echo 1 > "$RUN/test_loaded"
  say "start ok: $testko timeout=${timeout}s"
  return 0
}

cmd_hold() {
  echo $$ > "$RUN/hold.pid"
  say "hold start pid $$"
  while [ -f "$RUN/session_open" ]; do
    touch "$RUN/heartbeat"
    sleep 2
  done
  rm -f "$RUN/hold.pid"
  say "hold end pid $$"
}

cmd_stop() {
  cmd_restore
  killpid watchdog
  say "stop done"
}

cmd_status() {
  if mod_loaded; then
    if awdl_loaded; then echo "driver=test"; else echo "driver=stock"; fi
  else
    echo "driver=none"
  fi
  w=$(settings get global wifi_on 2>/dev/null)
  [ "$w" = 1 ] || w=0
  echo "wifi_on=$w"
  if alive "$(pidf watchdog)"; then echo "watchdog=1"; else echo "watchdog=0"; fi
  if [ -f "$RUN/session_open" ]; then echo "session=1"; else echo "session=0"; fi
}

cmd_watchdog() {
  echo $$ > "$RUN/watchdog.pid"
  say "watchdog start pid $$"
  while true; do
    sleep "$WATCHDOG_PERIOD"

    if [ ! -f "$RUN/session_open" ]; then
      [ "$(pidf watchdog)" = "$$" ] && rm -f "$RUN/watchdog.pid"
      say "watchdog: session closed"
      exit 0
    fi

    now=$(date +%s)
    dl=$(cat "$RUN/deadline" 2>/dev/null)
    if [ -n "$dl" ] && [ "$now" -ge "$dl" ]; then
      say "watchdog: deadline reached"
      cmd_restore
      exit 0
    fi

    if [ -f "$RUN/fake_assert" ]; then
      say "watchdog: fake assert"
      cmd_restore
      exit 0
    fi

    if [ -f "$RUN/heartbeat" ]; then
      hb=$(stat -c %Y "$RUN/heartbeat" 2>/dev/null)
      [ -n "$hb" ] || hb=$now
      if [ $((now - hb)) -gt "$HEARTBEAT_STALE" ]; then
        say "watchdog: heartbeat stale $((now - hb))s"
        cmd_restore
        exit 0
      fi
    fi

    # Only once the test module was actually loaded: missing module or a stock
    # module still present means someone unloaded / replaced it mid-session.
    if [ -f "$RUN/test_loaded" ]; then
      if ! mod_loaded; then
        say "watchdog: module unloaded"
        cmd_restore
        exit 0
      fi
      if ! awdl_loaded; then
        say "watchdog: module became stock"
        cmd_restore
        exit 0
      fi
    fi

    # Kernel log lines printed since `start` that look like a firmware assert/SSR.
    # Filter by the dmesg uptime timestamp, not by line count: a full ring buffer
    # keeps the line count constant while new lines replace the oldest ones.
    if [ -f "$RUN/dmesg_since" ]; then
      since=$(cat "$RUN/dmesg_since" 2>/dev/null)
      [ -n "$since" ] || since=0
      if dmesg 2>/dev/null | awk -v s="$since" '
          {
            t = $1
            if (t == "[") t = $2
            gsub(/[\[\]]/, "", t)
            if (t ~ /^[0-9]+\.[0-9]+$/ && t + 0 >= s + 0) print
          }' | \
        grep -qiE 'fw.*(assert|crash)|SSR|subsys.*(crash|restart)|wlan.*recovery|PDR'; then
        say "watchdog: assert/crash in new dmesg"
        cmd_restore
        exit 0
      fi
    fi
  done
}

case "${1:-}" in
  start) shift; cmd_start "$@" ;;
  hold) cmd_hold ;;
  stop) cmd_stop ;;
  status) cmd_status ;;
  watchdog) cmd_watchdog ;;
  restore) cmd_restore ;;
  *)
    echo "usage: wt-session.sh start <test.ko under /data/local/tmp> <timeout_s>"
    echo "       wt-session.sh hold | stop | status"
    exit 2
    ;;
esac
