#!/bin/bash
# Proxcell — Stage 4 / Step 4: screen-off endurance and battery measurement.
#
# WHY: §9's Stage 4 success criterion is a single sentence — *"screen off, 2 hours uninterrupted"*.
# The longest screen-off window measured so far is **140 seconds** (Step 0). Samsung's
# "put app to sleep" and "adaptive battery" layers work under the skin within minutes
# and kill within hours; so short rounds do not test this criterion at all. Second job: the battery
# percentages in §7 (15-25% per hour) are **not measured**, they are estimated from typical values.
#
# TWO ROUNDS, NEITHER REPLACES THE OTHER:
#
#   watch  — plugged in, over USB. Measures survival and the new code, **does not measure the battery**
#            (the phone is charging). Sampling is live, diagnostics are rich.
#   arm/collect — unplugged. Really measures the battery, but there is NO adb during the run
#            (the phone's Wi-Fi carries the P2P group; the `adb tcpip` path was not tried).
#            Diagnostics are read afterwards from the logcat buffer.
#
# USAGE
#   scripts/soaktest.sh watch <seconds> [probe|quiet] [--allow-settings]
#   scripts/soaktest.sh arm [--baseline] [--allow-settings]
#   scripts/soaktest.sh collect
#
# Prerequisite: the app is open + Start has been pressed, the APK is `debuggable` (the peer filter lets
# loopback through only in a debuggable build; prefs are also readable with `run-as` only there).
set -u

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
PKG=com.nibbl4.proxcell
SOCKS_PORT="${SOCKS_PORT:-1080}"
HTTP_PORT="${HTTP_PORT:-8080}"
P="socks5h://127.0.0.1:$SOCKS_PORT"
BASE_FILE=/tmp/proxcell-soak.base
LOG_FILE=/tmp/proxcell-soak.log
STATE_FILE=/tmp/proxcell-soak.restore

[ -x "$ADB" ] || { echo "adb not found: $ADB" >&2; exit 1; }
"$ADB" get-state >/dev/null 2>&1 || { echo "phone is not on adb: '$ADB devices'" >&2; exit 1; }

MODE="${1:-}"
shift || true

ALLOW_SETTINGS=0
BASELINE=0
# Positional arguments are collected separately from flags: dropping them into a single variable wrote the duration and
# the mode over each other ("watch 7200 probe" → duration="probe").
POS=()
for arg in "$@"; do
  case "$arg" in
    --allow-settings) ALLOW_SETTINGS=1 ;;
    --baseline) BASELINE=1 ;;
    *) POS+=("$arg") ;;
  esac
done
SECS="${POS[0]:-7200}"
SUB="${POS[1]:-probe}"

# ---------------------------------------------------------------- helpers

# Listener/tunnel count — inherited from usbtest.sh. `adb shell ss` cannot open the netlink
# socket on this device; /proc/net/tcp6 is readable. 1080 = 0438, 8080 = 1F90.
sock_count() { # $1 = st (0A listener, 01 established)
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v s="$1" -v a="$(printf '%04X' "$SOCKS_PORT")" -v b="$(printf '%04X' "$HTTP_PORT")" \
      '{split($2,x,":"); if ((x[2]==a || x[2]==b) && $4==s) n++} END {print n+0}'
}

batt_level() { "$ADB" shell dumpsys battery 2>/dev/null | awk '/^  level:/{print $2}'; }
batt_status() { "$ADB" shell dumpsys battery 2>/dev/null | awk '/^  powered:|^  AC powered:/{print $NF}' | head -1; }

# Setting mutations: not done without `--allow-settings`, the commands are printed and the script exits.
# precheck.sh's contract: read, print the command, leave the decision to the user.
require_settings() {
  [ "$ALLOW_SETTINGS" = "1" ] && return 0
  cat >&2 <<EOF
This round has to touch device settings (turning the screen off, the logcat buffer, screen-on-while-charging).
Add --allow-settings to confirm. If you would rather do it by hand:

  $ADB logcat -G 16M
  $ADB shell settings put global stay_on_while_plugged_in 0
  $ADB shell settings put system screen_off_timeout 30000
  $ADB shell dumpsys batterystats --reset
  $ADB shell input keyevent KEYCODE_SLEEP

To be restored at the end of the session (see the Stage 4 / Step 0 notes):
  $ADB shell settings put global stay_on_while_plugged_in 15
  $ADB shell settings put system screen_off_timeout <original>
EOF
  exit 1
}

# The original values are written to a file: so they can be recovered by hand even if the script gets SIGKILL.
save_originals() {
  {
    echo "stay_on=$("$ADB" shell settings get global stay_on_while_plugged_in | tr -d '\r')"
    echo "screen_off=$("$ADB" shell settings get system screen_off_timeout | tr -d '\r')"
    echo "logcat_g=$("$ADB" logcat -g 2>/dev/null | head -1)"
  } > "$STATE_FILE"
  echo "soaktest: original settings written to $STATE_FILE"
}

restore_originals() {
  [ -f "$STATE_FILE" ] || return 0
  local stay screen
  stay=$(awk -F= '/^stay_on=/{print $2}' "$STATE_FILE")
  screen=$(awk -F= '/^screen_off=/{print $2}' "$STATE_FILE")
  # Stage 4 / Step 0: this was 15 so the screen would not turn off while the device is charging over USB.
  [ -n "$stay" ] && [ "$stay" != "null" ] && "$ADB" shell settings put global stay_on_while_plugged_in "$stay" >/dev/null 2>&1
  [ -n "$screen" ] && [ "$screen" != "null" ] && "$ADB" shell settings put system screen_off_timeout "$screen" >/dev/null 2>&1
  echo "soaktest: settings restored (stay_on=$stay screen_off=$screen)"
}

# Does the idle shutdown setting match the round — **it is not changed, it is verified.**
#
# Writing to prefs from outside is fragile: the running process's in-memory copy overwrites it
# afterwards. So the script reads, refuses, and says what to do.
check_idle_setting() { # $1 = probe|quiet
  local raw idle
  raw=$("$ADB" shell run-as "$PKG" cat shared_prefs/proxcell.xml 2>/dev/null)
  if [ -z "$raw" ]; then
    echo "warning: could not read prefs (release APK?) — verify the idle shutdown setting on the screen" >&2
    return 0
  fi
  idle=$(printf '%s' "$raw" | sed -n 's/.*name="idleShutdownMinutes" value="\([0-9]*\)".*/\1/p')
  idle="${idle:-15}"
  echo "soaktest: idle shutdown setting = ${idle} min"
  if [ "$1" = "quiet" ] && [ "$idle" = "0" ]; then
    echo "ERROR: the quiet round measures the idle shutdown firing, but the setting is off." >&2
    echo "In the app pick Settings → Battery and idle shutdown → 10 min." >&2
    exit 1
  fi
  if [ "$1" = "probe" ] && [ "$idle" != "0" ] && [ "$idle" -lt 10 ]; then
    echo "ERROR: the probe round produces traffic every 5 minutes; a $idle min threshold would fire in between." >&2
    exit 1
  fi
}

# ---------------------------------------------------------------- watch (plugged in)

do_watch() {
  local secs="$1"
  local probe="$2"
  case "$secs" in ''|*[!0-9]*) echo "duration must be a number of seconds: '$secs'" >&2; exit 1 ;; esac
  case "$probe" in probe|quiet) ;; *) echo "mode must be probe or quiet: '$probe'" >&2; exit 1 ;; esac

  [ "$(sock_count 0A)" -ge 1 ] || {
    echo "no listener on the phone — was Start pressed in the app?" >&2
    echo "(scripts/precheck.sh reports the state)" >&2
    exit 1
  }
  check_idle_setting "$probe"
  require_settings
  save_originals

  trap 'restore_originals; "$ADB" forward --remove "tcp:$SOCKS_PORT" >/dev/null 2>&1' EXIT

  "$ADB" logcat -G 16M >/dev/null 2>&1
  "$ADB" logcat -c >/dev/null 2>&1
  "$ADB" shell dumpsys batterystats --reset >/dev/null 2>&1
  "$ADB" forward "tcp:$SOCKS_PORT" "tcp:$SOCKS_PORT" >/dev/null ||
    { echo "adb forward could not be set up" >&2; exit 1; }

  # There is NO KEEP_AWAKE loop and there must not be: what is being measured is exactly the screen-off state.
  "$ADB" shell settings put global stay_on_while_plugged_in 0 >/dev/null 2>&1
  "$ADB" shell settings put system screen_off_timeout 30000 >/dev/null 2>&1
  "$ADB" shell input keyevent KEYCODE_SLEEP >/dev/null 2>&1
  sleep 3
  local wake
  wake=$("$ADB" shell dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -1)
  echo "soaktest: $wake (the measurement is invalid unless Asleep/Dozing)"

  echo "soaktest: $probe round, ${secs}s, sample interval 60s (aligned with the service tick)"
  echo "t=seconds pid fg listener tunnel thread pss_kb doze screen batt probe"
  local start now elapsed i=0
  start=$(date +%s)
  while :; do
    now=$(date +%s); elapsed=$((now - start))
    [ "$elapsed" -ge "$secs" ] && break

    local pid fg listen est thr pss doze screen lvl probe_out="-"
    pid=$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
    fg=$("$ADB" shell dumpsys activity services "$PKG" 2>/dev/null | grep -c 'isForeground=true')
    listen=$(sock_count 0A); est=$(sock_count 01)
    thr=$("$ADB" shell ps -T -p "${pid:-0}" 2>/dev/null | grep -c 'proxcell-')
    pss=$("$ADB" shell dumpsys meminfo "$PKG" 2>/dev/null | awk '/TOTAL PSS:/{print $3; exit}')
    doze=$("$ADB" shell dumpsys deviceidle get deep 2>/dev/null | tr -d '\r')
    screen=$("$ADB" shell dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -1 | cut -d= -f2)
    lvl=$(batt_level)

    # Probe: resets the idle counter, so the probe round does not fire the shutdown — deliberate.
    # It is never called in the quiet round, the firing itself is what is measured.
    if [ "$probe" = "probe" ] && [ $((i % 5)) -eq 0 ]; then
      probe_out=$(curl -s -x "$P" https://api.ipify.org --max-time 25 -o /dev/null -w '%{http_code}')
    fi

    printf '%6d %7s %6s %9s %5s %6s %7s %5s %7s %4s %5s\n' \
      "$elapsed" "${pid:-NONE}" "$fg" "$listen" "$est" "$thr" "${pss:-?}" \
      "${doze:-?}" "${screen:-?}" "${lvl:-?}" "$probe_out"

    [ -z "$pid" ] && { echo "!!! PROCESS DIED (t=${elapsed}s) — a failure of the criterion, the run continues"; }
    i=$((i + 1))
    sleep 60
  done

  echo; echo "### phone side — decision lines"
  "$ADB" logcat -d -s Proxcell:V 2>/dev/null | tee "$LOG_FILE" |
    grep -E '\[idle\]|\[power\]|\[death\]|repair:|foreground service|group removed' | tail -20
  echo; echo "### real interval between [health] lines (postDelayed drift — the primary output)"
  grep '\[health\]' "$LOG_FILE" | awk '{print $2}' | awk -F: '
    {t=$1*3600+$2*60+$3; if (prev) printf "%.0fs\n", t-prev; prev=t}' | sort -n | uniq -c | tail -10
  echo; echo "### last [stats]"
  grep '\[stats\]' "$LOG_FILE" | tail -2
  echo "full logcat: $LOG_FILE"
}

# ---------------------------------------------------------------- arm / collect (unplugged)

do_arm() {
  # arm has no positional argument; the idle setting is verified only so that it "does not fire".
  check_idle_setting probe
  require_settings
  save_originals
  "$ADB" logcat -G 16M >/dev/null 2>&1
  "$ADB" logcat -c >/dev/null 2>&1
  "$ADB" shell dumpsys batterystats --reset >/dev/null 2>&1
  "$ADB" shell settings put global stay_on_while_plugged_in 0 >/dev/null 2>&1
  {
    echo "start_wall=$(date +%s)"
    echo "start_level=$(batt_level)"
    echo "baseline=$BASELINE"
  } > "$BASE_FILE"
  echo "soaktest: baseline taken → $BASE_FILE"
  cat "$BASE_FILE"
  "$ADB" logcat -g 2>/dev/null | head -1
  echo
  if [ "$BASELINE" = "1" ]; then
    echo "COMPARISON ROUND (the group must be OFF — Proxcell's real cost is the difference between the two curves)."
    echo "Now: press Stop in the app, unplug, turn the screen off, wait 1 hour."
  else
    echo "MEASUREMENT ROUND. Now, in order:"
    echo "  1. Press Start in the app (so the group forms)"
    echo "  2. Join the MacBook to the group — scripts/mactest.sh or by hand"
    echo "  3. Unplug, turn the screen off, do not touch it for 2 hours"
    echo "  Note: the Mac has no internet while it is in the group. So that the idle shutdown does not fire,"
    echo "  the Mac side needs traffic every 5 minutes; otherwise set the setting to 30 min."
  fi
  echo; echo "When done, plug in and run: scripts/soaktest.sh collect"
}

do_collect() {
  [ -f "$BASE_FILE" ] || { echo "no baseline — run 'soaktest.sh arm' first" >&2; exit 1; }
  local sw sl now lvl hours drop
  sw=$(awk -F= '/^start_wall=/{print $2}' "$BASE_FILE")
  sl=$(awk -F= '/^start_level=/{print $2}' "$BASE_FILE")
  now=$(date +%s); lvl=$(batt_level)

  echo "### battery"
  echo "baseline: $sl%   last: $lvl%   duration: $(( (now - sw) / 60 )) min"
  hours=$(awk -v a="$sw" -v b="$now" 'BEGIN{printf "%.4f", (b-a)/3600}')
  drop=$((sl - lvl))
  if [ "$(awk -v h="$hours" 'BEGIN{print (h>0.1)?1:0}')" = "1" ]; then
    awk -v d="$drop" -v h="$hours" 'BEGIN{printf "DROP: %d points / %.2f hours = %.1f%%/hour\n", d, h, d/h}'
  else
    echo "duration too short, rate not computed"
  fi
  echo "(This is the headline number §7 will be updated with. WARNING: the AP mode's consumption also lands on the system uid —"
  echo " the app's mAh is NOT the whole consumption.)"

  echo; echo "### breakdown"
  "$ADB" shell dumpsys batterystats 2>/dev/null |
    sed -n '/Estimated power use/,/^$/p' | head -20
  "$ADB" shell dumpsys batterystats 2>/dev/null |
    grep -E 'Wifi Running|Mobile radio active' | head -5

  echo; echo "### survival — read from the 16 MB buffer"
  "$ADB" logcat -d -s Proxcell:V 2>/dev/null > "$LOG_FILE"
  echo "lines: $(wc -l < "$LOG_FILE")"
  grep -E '\[idle\]|\[power\]|\[death\]|repair:|foreground service|group removed' "$LOG_FILE" | tail -20
  echo; echo "### [health] intervals (Doze drift)"
  grep '\[health\]' "$LOG_FILE" | awk '{print $2}' | awk -F: '
    {t=$1*3600+$2*60+$3; if (prev) printf "%.0fs\n", t-prev; prev=t}' | sort -n | uniq -c | tail -10
  echo; echo "### last [stats]"
  grep '\[stats\]' "$LOG_FILE" | tail -2
  restore_originals
  echo "full logcat: $LOG_FILE"
}

case "$MODE" in
  watch) do_watch "$SECS" "$SUB" ;;
  arm) do_arm ;;
  collect) do_collect ;;
  *)
    sed -n '/^# USAGE/,/^set -u/p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
