#!/usr/bin/env bash
# Wondertap forced-failure harness (issue #44, part 1) - runs on the Mac.
#
# Pushes wt-session.sh to the phone, copies the known-good AWDL module to a
# RAM-only test path, then drives forced-failure cases and measures how long
# the watchdog takes to return the phone to the stock driver with Wi-Fi on.
#
#   tools/wondertap/wt-forcefail.sh [--fresh] [--log FILE] [case] [count]
#
#   case   kill-session | unload-mid | fake-assert | timeout | all (default)
#   count  repetitions of the chosen case (default 5)
#   --fresh  truncate the log before starting; otherwise the log is appended
#   --log    result log path (default: $WT_LOG or $TMPDIR/t44-forcefail.log)
#
# Log lines are exactly `PASS <case> <seconds>` or `FAIL <case> <reason>`.
# One FAIL stops the batch, restores the phone, and exits non-zero.

set -uo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
SESS_LOCAL=$HERE/wt-session.sh

REMOTE=/data/local/tmp/wondertap
SESS=$REMOTE/wt-session.sh
RUNDIR=$REMOTE/run
TESTSRC=/data/local/tmp/metroid-airdrop/metroid-airdrop.ko
TESTKO=$REMOTE/test.ko
MOD=qca_cld3_wcn7750
MODE_SH=/data/local/tmp/metroid-airdrop/mode.sh

say() { printf '%s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 2; }

LOG=${WT_LOG:-"${TMPDIR:-/tmp}/t44-forcefail.log"}

FRESH=0
while [ $# -gt 0 ]; do
  case "$1" in
    --fresh) FRESH=1; shift ;;
    --log) LOG=${2:-}; shift 2 ;;
    --*) die "unknown option $1" ;;
    *) break ;;
  esac
done
[ -n "$LOG" ] || die "--log needs a path"
CASE=${1:-all}
COUNT=${2:-5}

remote_start() { adb shell "su -c 'sh $SESS start $TESTKO $1'" >/dev/null 2>&1; }
remote_stop() { adb shell "su -c 'sh $SESS stop'" >/dev/null 2>&1; }
remote_status() { adb shell "su -c 'sh $SESS status'" 2>/dev/null | tr -d '\r'; }

field() { # name
  printf '%s\n' "$1" | grep "^$2=" | head -1 | cut -d= -f2
}

# Wait for driver=<want>; for stock also require wifi_on=1.
wait_driver() { # want timeout_s
  i=0
  while [ "$i" -lt "$2" ]; do
    st=$(remote_status)
    d=$(field "$st" driver)
    w=$(field "$st" wifi_on)
    if [ "$d" = "$1" ] && { [ "$1" != stock ] || [ "$w" = 1 ]; }; then
      return 0
    fi
    sleep 1
    i=$((i + 1))
  done
  return 1
}

preflight() {
  adb get-state >/dev/null 2>&1 || die "no adb device connected"
  src=$(adb shell "test -f $TESTSRC && echo yes" 2>/dev/null | tr -d '\r')
  [ "$src" = yes ] || \
    die "missing test module source $TESTSRC (not building or downloading)"

  adb shell "mkdir -p $RUNDIR" >/dev/null 2>&1
  adb push "$SESS_LOCAL" "$SESS" >/dev/null 2>&1 || die "adb push wt-session.sh failed"
  adb shell "chmod 755 $SESS" >/dev/null 2>&1
  adb shell "cp $TESTSRC $TESTKO" >/dev/null 2>&1 || die "cp $TESTSRC -> $TESTKO failed"

  # Metroid app AirDrop mode must be off before we start.
  owly=$(adb shell 'pgrep -l owly' 2>/dev/null | tr -d '\r')
  awdl=$(adb shell "su -c 'test -e /sys/module/qca_cld3_wcn7750/parameters/awdl_enable && echo yes'" 2>/dev/null | tr -d '\r')
  if [ -n "$owly" ] || [ "$awdl" = yes ]; then
    say "AirDrop mode detected, running mode.sh off"
    adb shell "su -c 'sh $MODE_SH off'" >/dev/null 2>&1
    sleep 3
  fi

  st=$(remote_status)
  d=$(field "$st" driver)
  if [ "$d" != stock ]; then
    say "preflight: driver=$d, running wt-session.sh stop"
    remote_stop
    sleep 2
    st=$(remote_status)
    d=$(field "$st" driver)
  fi
  [ "$d" = stock ] || die "preflight: driver=$d, expected driver=stock"
  [ "$(field "$st" session)" = 0 ] || { remote_stop; sleep 2; }
  say "preflight: $(printf '%s' "$st" | tr '\n' ' ')"
}

# --- forced-failure actions -------------------------------------------------

HOLD_BG=

start_hold() {
  adb shell "su -c 'sh $SESS hold'" >/dev/null 2>&1 &
  HOLD_BG=$!
  sleep 3
}

stop_hold() {
  [ -n "$HOLD_BG" ] || return 0
  kill "$HOLD_BG" 2>/dev/null
  wait "$HOLD_BG" 2>/dev/null
  HOLD_BG=
}

act_kill_session() {
  start_hold
  # Kill the local `adb shell` client: the remote shell and its heartbeat die.
  kill "$HOLD_BG" 2>/dev/null
  wait "$HOLD_BG" 2>/dev/null
  HOLD_BG=
  sleep 1
  # If the remote hold survived (orphan), make sure the heartbeat really stops.
  b1=$(adb shell "su -c 'stat -c %Y $RUNDIR/heartbeat'" 2>/dev/null | tr -d '\r')
  sleep 2
  b2=$(adb shell "su -c 'stat -c %Y $RUNDIR/heartbeat'" 2>/dev/null | tr -d '\r')
  if [ "$b1" = "$b2" ]; then
    return 0
  fi
  pid=$(adb shell "su -c 'cat $RUNDIR/hold.pid'" 2>/dev/null | tr -d '\r')
  [ -n "$pid" ] && adb shell "su -c 'kill -9 $pid'" >/dev/null 2>&1
  return 0
}

act_unload_mid() {
  adb shell "su -c 'rmmod $MOD'" >/dev/null 2>&1
}

act_fake_assert() {
  adb shell "su -c 'touch $RUNDIR/fake_assert'" >/dev/null 2>&1
}

act_timeout() {
  # A live heartbeat must not matter: only the deadline may fire.
  start_hold
}

# The `timeout` case needs a short deadline; the others need enough headroom
# that the deadline cannot be what restores the phone.
case_timeout() {
  case "$1" in
    timeout) printf '20' ;;
    *) printf '120' ;;
  esac
}

run_action() { # case
  case "$1" in
    kill-session) act_kill_session ;;
    unload-mid) act_unload_mid ;;
    fake-assert) act_fake_assert ;;
    timeout) act_timeout ;;
    *) die "unknown case $1" ;;
  esac
}

run_case() { # case index
  name=$1
  idx=$2
  to=$(case_timeout "$name")

  say "=== $name #$idx (timeout ${to}s) ==="
  if ! remote_start "$to"; then
    stop_hold
    echo "FAIL $name start-failed" | tee -a "$LOG"
    return 1
  fi

  if ! wait_driver test 30; then
    st=$(remote_status)
    stop_hold
    echo "FAIL $name driver-not-test ($(printf '%s' "$st" | tr '\n' ' '))" | tee -a "$LOG"
    return 1
  fi

  t0=$(date +%s)
  run_action "$name"

  if wait_driver stock 90; then
    t1=$(date +%s)
    echo "PASS $name $((t1 - t0))" | tee -a "$LOG"
    stop_hold
    sleep 10
    return 0
  fi

  st=$(remote_status)
  stop_hold
  echo "FAIL $name not-restored driver=$(field "$st" driver) wifi_on=$(field "$st" wifi_on)" | tee -a "$LOG"
  return 1
}

final_check() {
  say "--- final check ---"
  st=$(remote_status)
  printf '%s\n' "$st"
  awdl=$(adb shell "su -c 'ls /sys/module/qca_cld3_wcn7750/parameters 2>/dev/null | grep -c awdl'" 2>/dev/null | tr -d '\r')
  say "awdl params: ${awdl:-?} (want 0)"
  owly=$(adb shell 'pgrep -l owly' 2>/dev/null | tr -d '\r')
  say "owly: '${owly}' (want empty)"
  stay=$(adb shell 'settings get global stay_on_while_plugged_in' 2>/dev/null | tr -d '\r')
  say "stay_on_while_plugged_in: ${stay:-?} (want 0)"
}

main() {
  mkdir -p "$(dirname "$LOG")"
  if [ "$FRESH" = 1 ] || [ ! -f "$LOG" ]; then
    : > "$LOG"
  fi
  preflight

  if [ "$CASE" = all ]; then
    for c in kill-session unload-mid fake-assert timeout; do
      for i in $(seq 1 "$COUNT"); do
        run_case "$c" "$i" || { remote_stop; final_check; exit 4; }
      done
    done
  else
    for i in $(seq 1 "$COUNT"); do
      run_case "$CASE" "$i" || { remote_stop; final_check; exit 4; }
    done
  fi

  remote_stop
  final_check
  say "done"
}

main
