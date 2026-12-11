#!/bin/bash
# Proxcell — proxy smoke test, **without the Mac dropping off the network.**
#
# WHY: the moment the Mac joins the Wi-Fi group, everything leaving this machine is cut off
# (the group has no upstream) — including any interactive session on it. But functional
# tests do not need to join the group: with `adb forward`, the Mac's 127.0.0.1:1080 connects
# to the phone's listener over USB. The Mac stays on its own network and `networksetup` is never touched.
#
# THE ONE THING IT DOES NOT MEASURE: the Wi-Fi Direct L2/L3 path. For that there is
# scripts/mactest.sh (short, a single call). SOCKS handshake, cellular binding, relay,
# ceiling, timeouts — all of it is the same code path.
#
# Prerequisite: the app is open on the phone + Start has been pressed, and the APK must be `debuggable`:
# the peer filter lets loopback through only in a debuggable build.
#
# Usage:
#   scripts/usbtest.sh                   # smoke test + parallel round
#   scripts/usbtest.sh 'cmd; cmd'        # your own commands ($P, $PROXY available)
set -u

PORT="${PORT:-1080}"
PROXY="127.0.0.1:$PORT"
P="socks5h://$PROXY"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
CMD="${1:-}"

[ -x "$ADB" ] || { echo "adb not found: $ADB" >&2; exit 1; }
"$ADB" get-state >/dev/null 2>&1 || { echo "phone is not on adb: '$ADB devices'" >&2; exit 1; }

# Is the listener up — port 1080 = hex 0438, st 0A = LISTEN. `adb shell ss` cannot open the
# netlink socket on this device, /proc/net/tcp6 is readable.
PORT_HEX=$(printf '%04X' "$PORT")
listening() {
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="0A") n++} END {print n+0}'
}
if [ "$(listening)" -lt 1 ]; then
  echo "nothing is listening on :$PORT on the phone — was Start pressed in the app?" >&2
  echo "(If the Wi-Fi radio is off the P2P group is never formed; scripts/precheck.sh reports the state)" >&2
  exit 1
fi

AWAKE_PID=""
cleanup() {
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  "$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1
}
trap cleanup EXIT

# There used to be a loop here that pressed KEYCODE_WAKEUP every 15 seconds: when the screen
# turned off the system froze the app and accept() stopped. **No longer needed since
# Stage 4 / Step 0** — the foreground service removed the freezing entirely (measured:
# after 140 s in DOZE the proxy still returned 200). Worse, the loop became harmful:
# it made screen-off measurement impossible.
#
# To turn it back on: KEEP_AWAKE=1 scripts/usbtest.sh
if [ "${KEEP_AWAKE:-0}" = "1" ]; then
  "$ADB" shell input keyevent KEYCODE_WAKEUP
  ( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
  AWAKE_PID=$!
fi
"$ADB" forward "tcp:$PORT" "tcp:$PORT" >/dev/null || { echo "adb forward could not be set up" >&2; exit 1; }
echo "usbtest: adb forward $PROXY → phone:$PORT (the Mac stayed on its own network)"

if [ -n "$CMD" ]; then
  eval "$CMD"
  echo "### done"
  exit 0
fi

echo; echo "### plain HTTP"
curl -s -x "$P" http://example.com --max-time 30 -o /dev/null \
  -w 'http=%{http_code} size=%{size_download}\n'

echo "### HTTPS (blind relay)"
curl -s -x "$P" https://example.com --max-time 30 -o /dev/null \
  -w 'http=%{http_code} tls=%{ssl_verify_result}\n'

echo "### exit IP (should be the phone's cellular IP)"
curl -s -x "$P" https://api.ipify.org --max-time 30; echo

# Parallel round: races invisible on a single connection (counter, register/drop) show up here.
echo "### 12 parallel connections"
PAR=/tmp/proxcell-usb-par.txt
: > "$PAR"
# Bare `wait` is NOT used: the keep-awake loop is also a background job and never finishes,
# so `wait` would hang the script forever (measured — it cost two minutes).
# Only the curl pids are waited on.
PIDS=""
for i in $(seq 1 12); do
  curl -s -x "$P" https://example.com --max-time 30 -o /dev/null -w '%{http_code}\n' >> "$PAR" &
  PIDS="$PIDS $!"
done
for pid in $PIDS; do wait "$pid"; done
OK=$(grep -c '^200$' "$PAR" || true)
FAIL=$(grep -vc '^200$' "$PAR" || true)
echo "200=$OK other=$FAIL"

echo "### phone-side final state"
"$ADB" logcat -d -s Proxcell:V 2>/dev/null | grep '\[stats\]' | tail -2
echo "### done"
