#!/bin/bash
# Proxcell — pre-session environment check. **READ-ONLY: it changes no setting.**
#
# WHY: all the time lost in Stage 2 was environment-caused, not code-caused (dead cellular
# data, Wi-Fi radio off, the app dropping to the background). All of it could be diagnosed
# within seconds. This script automates that list.
#
# No mutation — if something needs fixing it **prints the command, it does not apply it**.
# Screen timeout, turning Wi-Fi on, bringing the app to the front: the decision is the user's.
#
# Usage: scripts/precheck.sh
set -u

PKG="${PKG:-com.nibbl4.proxcell}"
PORT="${PORT:-1080}"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
PORT_HEX=$(printf '%04X' "$PORT")
WARN=0

ok()   { printf '  OK      %s\n' "$1"; }
warn() { printf '  WARN    %s\n' "$1"; WARN=$((WARN + 1)); [ -n "${2:-}" ] && printf '          → %s\n' "$2"; }
info() { printf '  info    %s\n' "$1"; }

echo "== Proxcell environment check ($(date +%H:%M:%S)) — read-only"

# 1. adb
if [ ! -x "$ADB" ]; then
  warn "adb not found: $ADB" "Pass the Android SDK platform-tools path with ADB="
  exit 1
fi
DEV=$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}' | head -1)
if [ -z "$DEV" ]; then
  warn "phone is not visible on adb" "unplug and replug the cable, accept the USB debugging prompt on the phone"
  exit 1
fi
ok "adb device: $DEV"

DUMP_CONN=$("$ADB" shell dumpsys connectivity 2>/dev/null)
DUMP_P2P=$("$ADB" shell dumpsys wifip2p 2>/dev/null)

# 2. Is cellular data really working. Starting a measurement with dead cellular cost two sessions;
# the symptom is misleading (the proxy returns REP 0x03/0x04 for every target, though it is innocent).
CELL=$(printf '%s\n' "$DUMP_CONN" | grep 'NetworkAgentInfo' | grep 'MOBILE' | head -1)
if [ -z "$CELL" ]; then
  warn "no cellular network at all" "turn mobile data on; if it is dead, restart the phone (an airplane-mode cycle makes it worse)"
elif printf '%s' "$CELL" | grep -q 'IS_VALIDATED'; then
  ok "cellular: $(printf '%s' "$CELL" | sed -n 's/.*ni{\([^}]*\)}.*/\1/p') VALIDATED"
else
  warn "cellular is present but not VALIDATED" "do not start measuring; restarting the phone is the fastest fix"
fi
RMNET=$("$ADB" shell ip -4 addr show 2>/dev/null | awk '/^[0-9]+: rmnet/{gsub(":","",$2); i=$2} /inet /{if(i){print i" "$2; i=""}}' | head -1)
[ -n "$RMNET" ] && info "cellular interface: $RMNET"

# 3. Wi-Fi radio. If it is off the P2P group cannot be formed (BUSY) and the symptom is misleading:
# the screen says "Group could not be formed: BUSY" while logcat shows a silent AUTO fallback.
if "$ADB" shell cmd wifi status 2>/dev/null | grep -q 'Wifi is enabled'; then
  ok "Wi-Fi radio is on"
else
  warn "Wi-Fi radio is off — the P2P group cannot be formed" "adb shell svc wifi enable   (your decision)"
fi

# 4. P2P group + group address
P2P_STATE=$(printf '%s\n' "$DUMP_P2P" | awk -F= '/curState=/{print $2; exit}')
GROUP_IP=$("$ADB" shell ip -4 addr show 2>/dev/null | awk '/inet 192\.168\.49\./{print $2; exit}')
if [ -n "$GROUP_IP" ]; then
  ok "P2P group is up, group address $GROUP_IP (${P2P_STATE:-?})"
else
  info "no P2P group (${P2P_STATE:-?}) — normal if Start was not pressed in the app"
fi

# 5. Listener. `adb shell ss` cannot open the netlink socket on this device; /proc is readable.
# Port $PORT = hex $PORT_HEX, st 0A = LISTEN, 01 = ESTABLISHED.
LISTEN=$("$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
  awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="0A") n++} END {print n+0}')
EST=$("$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
  awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="01") n++} END {print n+0}')
if [ "$LISTEN" -ge 1 ]; then
  ok "proxy is listening on :$PORT (open tunnels: $EST)"
else
  info "proxy is not listening on :$PORT — normal if Start was not pressed in the app"
fi

# 6. What is in the foreground. This is the cause of the "ping passes + listener open + logcat silent"
# triple: when the app drops to the background the system freezes it and accept() stops. With the
# foreground service (Stage 4) this no longer applies, but measuring with the app in front is still the safest.
TOP=$("$ADB" shell dumpsys activity activities 2>/dev/null |
  sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ ]*\).*/\1/p' | head -1)
case "$TOP" in
  "$PKG"/*) ok "Proxcell is in the foreground ($TOP)" ;;
  *incallui*) warn "the call screen is in the foreground ($TOP)" "end the call — incallui keeps coming to the front and pushing the app to the background" ;;
  "") info "foreground could not be read" ;;
  *) warn "another app is in the foreground: $TOP" "before measuring: adb shell am start -n $PKG/.MainActivity   (NOT force-stop, you would lose the counters)" ;;
esac

# 7. Screen timeout — information only. Changing it is the user's decision.
SOT=$("$ADB" shell settings get system screen_off_timeout 2>/dev/null | tr -d '\r')
if [ -n "$SOT" ] && [ "$SOT" -lt 600000 ] 2>/dev/null; then
  info "screen timeout ${SOT}ms — the screen will turn off during a long measurement (suggestion: 1800000, your decision)"
else
  info "screen timeout ${SOT:-?}ms"
fi

# 8. Cellular network request leak: the number of live requests. Only the 'Network Requests' section is
# read — grepping would also count the event log and mislead.
REQ=$(printf '%s\n' "$DUMP_CONN" | sed -n '/^Network Requests:/,/^Network Offers:/p' |
  grep -c "RequestorPkg: $PKG")
if [ "$REQ" -le 1 ]; then
  info "Proxcell live network requests: $REQ (start/stop balanced)"
else
  warn "Proxcell live network requests: $REQ — start/stop unbalanced, there is a limit of 100 per UID" \
    "close and reopen the app; if it persists, check the CellularBinder.start/stop pairing"
fi

# 9. Power policy — **read-only.** With Stage 4 / Step 3 it became possible for the tunnel to
# close by itself in the middle of a measurement; going into a measurement without knowing which
# thresholds are in force leads to the wrong diagnosis "the proxy died". The prefs can be read
# with `run-as` only in a debuggable build.
PREFS=$("$ADB" shell run-as "$PKG" cat shared_prefs/proxcell.xml 2>/dev/null)
if [ -z "$PREFS" ]; then
  info "power settings could not be read (release APK?) — verify on the screen"
else
  pref_int() { printf '%s' "$PREFS" | sed -n "s/.*name=\"$1\" value=\"\([0-9]*\)\".*/\1/p"; }
  IDLE=$(pref_int idleShutdownMinutes); IDLE="${IDLE:-15}"
  BWARN=$(pref_int batteryWarnPercent); BWARN="${BWARN:-20}"
  BSTOP=$(pref_int batteryStopPercent); BSTOP="${BSTOP:-10}"
  if [ "$IDLE" = "0" ]; then
    info "idle shutdown: off — a long measurement will not be cut"
  else
    info "idle shutdown: $IDLE min — a measurement that produces no traffic is cut in that time (scripts/soaktest.sh verifies)"
  fi
  # If the battery threshold fires mid-measurement the tunnel closes and the reason is `[power]` in logcat.
  LVL=$("$ADB" shell dumpsys battery 2>/dev/null | awk '/^  level:/{print $2}')
  if [ -n "$LVL" ] && [ "$BSTOP" != "0" ] && [ "$LVL" -le $((BSTOP + 10)) ] 2>/dev/null; then
    warn "battery $LVL%, shutdown threshold $BSTOP% — the tunnel may close mid-measurement" \
      "plug in the charger (the rule is suspended while charging and the battery is not dropping) or lower the threshold"
  else
    info "battery ${LVL:-?}% · warning $BWARN% · shutdown $BSTOP%"
  fi
fi

echo
if [ "$WARN" -eq 0 ]; then
  echo "== ready: $WARN warnings"
else
  echo "== $WARN warning(s) — look at the suggestions above before measuring"
fi
exit 0
