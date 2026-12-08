#!/usr/bin/env bash
# Wondertap T1 probe runner (issue #45, part B) - runs on the Mac.
#
# Answers one question: does firmware WCN7750 (WLAN.ORN.1.0-01262) accept a vdev
# created with WMI type 0x9 (WIFI_PASSTHRU)? It loads the probe module inside
# the rollback harness (wt-session.sh), sets wt_ndi_type / awdl_freq / awdl_bw,
# flips awdl_enable once, watches for 60 s, then restores the stock driver and
# Wi-Fi. No owly, no packet TX, no MCS 8/9.
#
#   tools/wondertap/wt-t1-probe.sh <wmi_type> <bw_mhz> <round_name> [out_dir]
#
#   wmi_type  0 = normal NDI vdev (control), 9 = WIFI_PASSTHRU probe
#   bw_mhz    20 or 80 (awdl_bw)
#   round     output basename, e.g. ctl-ndi, p1
#   out_dir   where <round>.dmesg / <round>.key.txt / <round>.session.log land
#             (default: $WT_OUT, else reports/wondertap/t1)
#
# The caller must already have pushed the probe module to
# /data/local/tmp/wondertap/t1.ko; this script never downloads or builds.
# Every round is one invocation so a hung command can be killed from outside;
# the harness watchdog restores the phone if this script dies.

set -uo pipefail
# dmesg can carry bytes that are not valid UTF-8; BSD tr/awk need a C locale.
export LC_ALL=C

HERE=$(cd "$(dirname "$0")" && pwd)
SESS_LOCAL=$HERE/wt-session.sh

REMOTE=/data/local/tmp/wondertap
SESS=$REMOTE/wt-session.sh
RUN=$REMOTE/run
TESTKO=$REMOTE/t1.ko
MOD=qca_cld3_wcn7750
P=/sys/module/$MOD/parameters
MODE_SH=/data/local/tmp/metroid-airdrop/mode.sh

TYPE=${1-}
BW=${2-}
NAME=${3-}
OUT=${4:-${WT_OUT:-reports/wondertap/t1}}

die() { printf 'ERROR: %s\n' "$*" >&2; exit 2; }

[ -n "$TYPE" ] && [ -n "$BW" ] && [ -n "$NAME" ] || \
  die "usage: $0 <wmi_type> <bw_mhz> <round_name> [out_dir]"
case "$TYPE" in ''|*[!0-9]*) die "wmi_type must be a number" ;; esac
case "$BW" in 20|40|80) ;; *) die "bw_mhz must be 20, 40 or 80" ;; esac
case "$NAME" in ''|*[!A-Za-z0-9._-]*) die "round_name must match [A-Za-z0-9._-]" ;; esac

mkdir -p "$OUT" || die "cannot create output dir $OUT"
LOG=$OUT/$NAME.run.log
: > "$LOG"
say() { printf '[t1] %s\n' "$*" | tee -a "$LOG"; }

# --- remote helpers ---------------------------------------------------------

rstatus() { adb shell "su -c 'sh $SESS status'" 2>/dev/null | tr -d '\r'; }
rstart()  { adb shell "su -c 'sh $SESS start $TESTKO 180'" >/dev/null 2>&1; }
rstop()   { adb shell "su -c 'sh $SESS stop'" >/dev/null 2>&1; }
rparam()  { adb shell "su -c 'cat $P/$1'" 2>/dev/null | tr -d '\r'; }
field()   { printf '%s\n' "$1" | grep "^$2=" | head -1 | cut -d= -f2; }

# Write a module parameter; echoes the adb/shell exit code.
wparam() { # name value
  adb shell "su -c 'echo $2 > $P/$1'" >/dev/null 2>&1
  printf '%s\n' "$?"
}

param_ok() { # name
  adb shell "su -c 'test -e $P/$1 && echo yes'" 2>/dev/null | tr -d '\r' | grep -qx yes
}

# Wait for driver=<want>; for stock also require wifi_on=1.
wait_driver() { # want timeout_s
  _i=0
  while [ "$_i" -lt "$2" ]; do
    _st=$(rstatus)
    _d=$(field "$_st" driver)
    _w=$(field "$_st" wifi_on)
    if [ "$_d" = "$1" ] && { [ "$1" != stock ] || [ "$_w" = 1 ]; }; then
      return 0
    fi
    sleep 1
    _i=$((_i + 1))
  done
  return 1
}

HOLD_PID=
start_hold() {
  adb shell "su -c 'sh $SESS hold'" >/dev/null 2>&1 &
  HOLD_PID=$!
  sleep 2
}

stop_hold() {
  [ -n "$HOLD_PID" ] || return 0
  kill "$HOLD_PID" 2>/dev/null
  wait "$HOLD_PID" 2>/dev/null
  HOLD_PID=
}

cleanup() {
  stop_hold
  rstop
}
trap cleanup EXIT

preflight() {
  adb get-state >/dev/null 2>&1 || die "no adb device connected"
  [ -f "$SESS_LOCAL" ] || die "missing $SESS_LOCAL"

  adb shell "mkdir -p $RUN" >/dev/null 2>&1
  adb push "$SESS_LOCAL" "$SESS" >/dev/null 2>&1 || die "adb push wt-session.sh failed"
  adb shell "chmod 755 $SESS" >/dev/null 2>&1
  adb shell "test -f $TESTKO && echo yes" 2>/dev/null | tr -d '\r' | grep -qx yes || \
    die "missing $TESTKO; push the CI probe module there first"

  # The Metroid app must not already be in exclusive AirDrop mode.
  owly=$(adb shell 'pgrep -l owly' 2>/dev/null | tr -d '\r')
  if [ -n "$owly" ]; then
    say "AirDrop mode detected (owly: $owly); running mode.sh off"
    adb shell "su -c 'sh $MODE_SH off'" >/dev/null 2>&1
    sleep 3
  fi

  st=$(rstatus)
  d=$(field "$st" driver)
  if [ "$d" != stock ]; then
    say "preflight: driver=$d, running wt-session.sh stop"
    rstop
    sleep 2
    st=$(rstatus)
    d=$(field "$st" driver)
  fi
  [ "$d" = stock ] || die "preflight: driver=$d, expected stock"
  [ "$(field "$st" wifi_on)" = 1 ] || say "preflight warning: wifi_on=$(field "$st" wifi_on)"
  awdl=$(adb shell "su -c 'ls $P 2>/dev/null | grep -c awdl'" 2>/dev/null | tr -d '\r')
  say "preflight: $(printf '%s' "$st" | tr '\n' ' ') awdl_params=${awdl:-?}"
}

# --- one round --------------------------------------------------------------

preflight

ROUND_HM=$(adb shell 'date +%H:%M:%S' 2>/dev/null | tr -d '\r')
say "round $NAME type=$TYPE bw=$BW start=$ROUND_HM out=$OUT"

# start first: cmd_start kills any previous hold, so the hold must follow it.
rstart || { say "start failed"; exit 3; }
start_hold
if ! wait_driver test 30; then
  st=$(rstatus)
  say "driver not test after start: $(printf '%s' "$st" | tr '\n' ' ')"
  exit 3
fi
sleep 3

since=$(adb shell "su -c 'cat $RUN/dmesg_since'" 2>/dev/null | tr -d '\r')
[ -n "$since" ] || since=0
say "dmesg since $since"

missing=
for p in wt_ndi_type awdl_freq awdl_bw awdl_enable awdl_status; do
  param_ok "$p" || missing="$missing $p"
done
if [ -n "$missing" ]; then
  say "missing module parameters:$missing"
  exit 3
fi

rc=$(wparam wt_ndi_type "$TYPE")
say "write wt_ndi_type=$TYPE rc=$rc read=$(rparam wt_ndi_type)"
rc=$(wparam awdl_freq 5745)
say "write awdl_freq=5745 rc=$rc read=$(rparam awdl_freq)"
rc=$(wparam awdl_bw "$BW")
say "write awdl_bw=$BW rc=$rc read=$(rparam awdl_bw)"

t0=$(date +%s)
adb shell "su -c 'echo 1 > $P/awdl_enable'" >/dev/null 2>&1
ENABLE_RC=$?
ENABLE_SECS=$(( $(date +%s) - t0 ))
say "write awdl_enable=1 rc=$ENABLE_RC in ${ENABLE_SECS}s"
say "read awdl_enable=$(rparam awdl_enable) awdl_status=$(rparam awdl_status)"

SELF_RESTORED=0
i=0
while [ "$i" -lt 6 ]; do
  sleep 10
  i=$((i + 1))
  st=$(rstatus)
  d=$(field "$st" driver)
  s=$(field "$st" session)
  say "t+$((i * 10))s $(printf '%s' "$st" | tr '\n' ' ')"
  if [ "$d" != test ] || [ "$s" != 1 ]; then
    SELF_RESTORED=1
    say "harness self-restored before 60 s (driver=$d session=$s)"
    break
  fi
done

st=$(rstatus)
if [ "$(field "$st" driver)" = test ]; then
  rc=$(wparam awdl_enable 0)
  say "write awdl_enable=0 rc=$rc read awdl_enable=$(rparam awdl_enable) awdl_status=$(rparam awdl_status)"
else
  say "skip awdl_enable=0: driver=$(field "$st" driver) (already restored)"
fi

rstop
stop_hold
if wait_driver stock 90; then
  say "restored: $(printf '%s' "$(rstatus)" | tr '\n' ' ')"
else
  say "restore timeout; retrying stop"
  rstop
  stop_hold
  if wait_driver stock 60; then
    say "restored on retry: $(printf '%s' "$(rstatus)" | tr '\n' ' ')"
  else
    say "RESTORE FAILED: $(printf '%s' "$(rstatus)" | tr '\n' ' ')"
  fi
fi

# --- evidence ---------------------------------------------------------------

RAW=$OUT/$NAME.dmesg.raw
adb shell "su -c 'dmesg'" 2>/dev/null | tr -d '\r' > "$RAW"
awk -v s="$since" '
  {
    t = $1
    if (t == "[") t = $2
    gsub(/[\[\]]/, "", t)
    if (t ~ /^[0-9]+\.[0-9]+$/ && t + 0 >= s + 0) print
  }' "$RAW" > "$OUT/$NAME.dmesg"
rm -f "$RAW"

grep -iE 'wondertap-t1|AWDL|NDI|vdev_(create|start|stop|delete)|vdev.*resp|WMI_VDEV|assert|crash|SSR|recovery|PDR|wma_.*(fail|err)|timeout' \
  "$OUT/$NAME.dmesg" > "$OUT/$NAME.key.txt" 2>/dev/null || true

# session.log for this round: lines timestamped at/after the round start.
LOG_FULL=$OUT/$NAME.session.log.full
adb shell "su -c 'cat $RUN/session.log'" 2>/dev/null | tr -d '\r' > "$LOG_FULL"
if [ -n "$ROUND_HM" ]; then
  awk -v s="$ROUND_HM" \
  '$1 ~ /^[0-9][0-9]:[0-9][0-9]:[0-9][0-9]$/ && $1 >= s' \
  "$LOG_FULL" > "$OUT/$NAME.session.log"
else
  : > "$OUT/$NAME.session.log"
fi
[ -s "$OUT/$NAME.session.log" ] || cp "$LOG_FULL" "$OUT/$NAME.session.log"
rm -f "$LOG_FULL"

dmesg_lines=$(wc -l < "$OUT/$NAME.dmesg" | tr -d ' ')
key_lines=$(wc -l < "$OUT/$NAME.key.txt" | tr -d ' ')
say "RESULT $NAME type=$TYPE bw=$BW enable_rc=$ENABLE_RC enable_secs=$ENABLE_SECS self_restored=$SELF_RESTORED dmesg_lines=$dmesg_lines key_lines=$key_lines"
say "files: $OUT/$NAME.dmesg $OUT/$NAME.key.txt $OUT/$NAME.session.log"
