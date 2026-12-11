#!/bin/bash
# Proxcell — smoke test of the **real Wi-Fi path**. Short, a single call.
#
# Most functional tests no longer come here: scripts/usbtest.sh measures the same code path
# over `adb forward` and the Mac stays on its own network. This script measures only
# what usbtest cannot: **the Wi-Fi Direct L2/L3 path + the peer filter.**
#
# The moment the Mac joins the group, everything leaving this machine is cut off (the group
# has no upstream), so the window is deliberately short (~60-90 s) and everything is in one
# script: join → measure → return. Do not run interactive tests.
#
# The restore lives in scripts/lib/macnet.sh and has two safeguards:
#   - trap EXIT  → on normal/failed exit
#   - mac_guard  → even if the script is SIGKILLed, scripts/netfix.sh runs when the time is up
# If the network is still left down: scripts/netfix.sh
#
# Usage:
#   scripts/mactest.sh <password>                  # smoke test
#   scripts/mactest.sh <password> 'cmd; cmd'       # your own commands ($P, $PROXY, $IP)
#
# The password is regenerated on every start() and dumpsys does not give it (<empty>) — read it off the screen:
#   adb exec-out screencap -p > /tmp/s.png
set -u

PASS="${1:?password required — read it from the phone screen}"
CMD="${2:-}"
. "$(dirname "$0")/lib/macnet.sh"

PROXY="192.168.49.1:${PORT:-1080}"
P="socks5h://$PROXY"

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
AWAKE_PID=""
finish() {
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  mac_restore
}
trap finish EXIT
mac_guard 150          # last safeguard: the network comes back even if the script dies

# If the phone screen turns off the system freezes the app and accept() stops — the measurement
# window is wasted (symptom: ping passes, listener is open, logcat is silent). Since adb
# works over USB it is reachable even while the Mac is in the group and offline. No system
# setting is changed; KEYCODE_WAKEUP counts as user activity and resets the timeout.
if [ -x "$ADB" ]; then
  "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
  ( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
  AWAKE_PID=$!
fi

mac_join_group "$PASS" || exit 1
IP=$(mac_group_ip)

if [ -n "$CMD" ]; then
  eval "$CMD"
else
  echo; echo "### plain HTTP"
  curl -s -x "$P" http://example.com --max-time 20 -o /dev/null \
    -w 'http=%{http_code} size=%{size_download}\n'
  echo "### HTTPS (blind relay)"
  curl -s -x "$P" https://example.com --max-time 20 -o /dev/null \
    -w 'http=%{http_code} tls=%{ssl_verify_result}\n'
  echo "### exit IP (should be the phone's cellular IP)"
  curl -s -x "$P" https://api.ipify.org --max-time 20; echo
fi

echo "### measurement done, the network is returning"
[ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
mac_restore
mac_guard_off
trap - EXIT
echo "### done"
