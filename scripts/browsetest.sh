#!/bin/bash
# Proxcell — browser measurement window (Stage 2 / Step 4; extended in Stage 3 / Step 2).
#
# Step 2 (buffer pool) added two things: the socket count now sees BOTH ports (1080 SOCKS5
# + 8080 HTTP — it used to be only 1080, so HTTP traffic was never visible in the
# measurement) and memory + GC are sampled over the window. The pool's gain is in memory,
# not in speed; since the Mac drops off the network during the window, the measurement has
# to be taken INSIDE the window.
#
# mactest.sh runs an automatic smoke test; unlike it, this script **opens a window for a
# human to browse** and samples the phone side throughout that window.
# Reason: the connection ceiling cannot be chosen without measuring. The plan suggested 64, but
# that number was derived from a total spread over 12 seconds; what the ceiling cares about is the CONCURRENT count.
#
# The moment the Mac joins the group it loses its internet (the group has no upstream), so
# nothing leaves this machine for the whole window. That is why the measurement runs in a single
# script and leaves its artifacts in files; analysis is done after the window closes.
#
# Usage:
#   scripts/browsetest.sh <password> [seconds=240]
#
# Prerequisite: the app is open on the phone and Start has been pressed. The password is
# regenerated on every start() and dumpsys does not give it — read it off the screen:
#   adb exec-out screencap -p > /tmp/s.png
#
# The restore is in scripts/lib/macnet.sh (trap EXIT + the mac_guard watchdog). The old
# version read the old SSID from `ipconfig getsummary`; since macOS 15 hides the SSID the variable was set to
# `<redacted>` and the restore failed silently — the Mac stayed in the group
# and this machine was left without internet. If the network is still left down: scripts/netfix.sh
#
# Outputs: /tmp/proxcell-browse.log (logcat), /tmp/proxcell-browse.samples (samples)
set -u
PASS="${1:?password required — read it from the phone screen}"
WINDOW="${2:-240}"
. "$(dirname "$0")/lib/macnet.sh"
PROXY="192.168.49.1:1080"
P="socks5h://$PROXY"
PHONE="192.168.49.1"
HTTP_PORT="8080"
PKG="com.nibbl4.proxcell"
ADB="$HOME/Library/Android/sdk/platform-tools/adb"   # not on PATH
OUT="${OUT:-/tmp/proxcell-browse}"
LOG="$OUT.log"
SAMPLES="$OUT.samples"
GCLOG="$OUT.gc"

[ -x "$ADB" ] || { echo "adb not found: $ADB"; exit 1; }

# The socket count is NOT done with `ss`: adb shell's `ss` cannot open the netlink socket
# ("Cannot open netlink socket: Permission denied", measured) and our listener is an
# AF_INET6 wildcard so it drops out of the listing. /proc/net/tcp6 is readable by the shell.
# st field 0A = LISTEN, 01 = ESTABLISHED. Ports in hex: 1080 = 0438, 8080 = 1F90.
PORT_SOCKS="0438"
PORT_HTTP="1F90"

sock_count() {  # $1: st field; $2: port (hex) — if empty, both ports at once
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v st="$1" -v p="${2:-}" -v a="$PORT_SOCKS" -v b="$PORT_HTTP" \
      '$4 != st { next }
       { split($2, x, ":"); port = x[2]
         if (p != "") { if (port == p) n++ }
         else if (port == a || port == b) n++ }
       END { print n+0 }'
}

# Memory sample: the one place where the pool's gain shows. Direct (off-heap) relay
# buffers live in native/other, NOT on the Java heap, so total PSS is read —
# looking only at the Java heap would make the pool look better than it is.
# The `TOTAL SWAP PSS:` line has the "PSS:" token a second time; if the first match is not locked,
# the pss value slips to swap (measured: 26 instead of 232234). Java and Native are read separately:
# **direct relay buffers live in the Native Heap**, not the Java Heap — the number where
# the pool's gain is sharpest is `native=`. Total PSS is dominated by Flutter + GL,
# so on its own it is misleading.
mem_sample() {
  "$ADB" shell dumpsys meminfo "$PKG" 2>/dev/null |
    awk '/TOTAL PSS:/ { for (i = 1; i <= NF; i++) {
                          if ($i == "PSS:" && pss == "") pss = $(i+1)
                          if ($i == "RSS:" && rss == "") rss = $(i+1) } }
         /^ *Java Heap:/   { java = $3 }
         /^ *Native Heap:/ { nat  = $3 }
         END { printf "pss=%s rss=%s java=%s native=%s",
                 (pss == "" ? "?" : pss), (rss == "" ? "?" : rss),
                 (java == "" ? "?" : java), (nat == "" ? "?" : nat) }'
}

# Pre-check: is the listener up. Opening a window without it wastes 5 minutes.
if [ "$(sock_count 0A "$PORT_SOCKS")" -lt 1 ]; then
  echo "nothing is listening on :1080 on the phone — was Start pressed in the app?"
  echo "(If the Wi-Fi radio is off the P2P group is never formed: svc wifi enable)"
  exit 1
fi
# 8080 is NOT fatal: if NioProxyServer cannot open the HTTP port it continues with SOCKS5
# (a design decision, NioProxyServer.kt). The script does not treat it as fatal either — but the Firefox round and
# plain http:// want that port, so it must not be passed over silently.
if [ "$(sock_count 0A "$PORT_HTTP")" -lt 1 ]; then
  echo "WARNING: nothing is listening on :$HTTP_PORT on the phone — the HTTP port may have failed to open."
  echo "         The measurement continues, but the Firefox round and plain http:// cannot be measured in this run."
fi

LOGCAT_PID=""
SAMPLER_PID=""
GCCAT_PID=""

# Stop the measurement processes, leave the network to the single restore path (lib/macnet.sh).
restore() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null
  mac_restore
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
  [ -n "$GCCAT_PID" ] && kill "$GCCAT_PID" 2>/dev/null
}
trap restore EXIT
# Last safeguard: even if the script is SIGKILLed, scripts/netfix.sh runs when the time is up.
mac_guard $((WINDOW + 150))

: > "$SAMPLES"
"$ADB" logcat -c
"$ADB" logcat -s Proxcell:V > "$LOG" 2>&1 &
LOGCAT_PID=$!

# The GC stream goes in a separate file: the main logcat is filtered with `-s Proxcell:V`, so ART lines
# do not land in it. The PID filter is a must — the GC of the rest of the device would spoil our count.
APP_PID=$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
if [ -n "$APP_PID" ]; then
  "$ADB" logcat --pid="$APP_PID" > "$GCLOG" 2>&1 &
  GCCAT_PID=$!
else
  echo "WARNING: could not read the app pid — GC counting will not be possible"
fi

# Idle memory baseline: before joining the group, with no traffic. The difference from the peak
# is where the pool's gain is read.
MEM_IDLE=$(mem_sample)
echo "# idle (no traffic): $MEM_IDLE" >> "$SAMPLES"
echo "### idle memory: $MEM_IDLE"

mac_join_group "$PASS" || exit 1
IP=$(mac_group_ip)

echo "### smoke test (is the SOCKS path up before opening a browser)"
curl -s -x "$P" https://api.ipify.org --max-time 30 -w ' <- cellular IP\n'

# System SOCKS: dumps EVERY TCP app on the machine onto the proxy (Step 2b measurement),
# a deliberate part of the browser measurement — the ceiling has to cover the background too.
networksetup -setsocksfirewallproxy Wi-Fi "$PHONE" 1080
networksetup -setsocksfirewallproxystate Wi-Fi on

# The HTTP + HTTPS fields are turned on too (added in Step 2). The reason is measured: Firefox
# does not inherit the system SOCKS, it inherits the system HTTP — the tester browsed both with
# this setup and with Firefox's own manual setting. This way the window loads both ports at
# once, so §9's Stage 3 criterion is measured with both protocols together.
# The restore is in lib/macnet.sh: all three fields are turned off.
networksetup -setwebproxy Wi-Fi "$PHONE" "$HTTP_PORT"
networksetup -setwebproxystate Wi-Fi on
networksetup -setsecurewebproxy Wi-Fi "$PHONE" "$HTTP_PORT"
networksetup -setsecurewebproxystate Wi-Fi on

# Phone-side sampling: an INDEPENDENT check of our `live` counter. The socket count the OS sees
# must agree with live= in logcat; if it does not, the counter is leaking.
while :; do
  TH=$("$ADB" shell 'ps -T -p $(pidof '"$PKG"')' 2>/dev/null | grep -c 'proxcell-')
  SS=$(sock_count 01 "$PORT_SOCKS")
  SH=$(sock_count 01 "$PORT_HTTP")
  echo "$(date +%H:%M:%S) thread=$TH socket=$((SS + SH)) socks=$SS http=$SH $(mem_sample)" \
    >> "$SAMPLES"
  sleep 5
done &
SAMPLER_PID=$!

# The script's stdout often goes to a pipe and the window opens silently. A spoken cue is
# the only reliable signal: the user does not have to be looking at the screen.
cue() { command -v say >/dev/null 2>&1 && say -r 200 "$1" >/dev/null 2>&1 & }

cue "The window is open. Start browsing now."
printf '\a'
echo
echo "### WINDOW OPEN — $WINDOW seconds"
echo "    1) Safari: a few tabs, a heavy site, a video"
echo "    2) Chrome: the same. If pages do not load: chrome://flags/#enable-quic → Disabled"
echo "    3) Firefox: a few pages (it inherits the system HTTP proxy — measured)"
echo "    When the window closes the network returns to normal, no need to touch anything."
# Browser-switch cues. The thresholds are rounded to multiples of 15, otherwise the loop
# (steps of 15 s) skips over them and the cue never plays.
CUE_CHROME=$(( (WINDOW * 2 / 3 / 15) * 15 ))
CUE_FIREFOX=$(( (WINDOW / 3 / 15) * 15 ))
LEFT="$WINDOW"
while [ "$LEFT" -gt 0 ]; do
  echo "    ${LEFT}s left"
  if [ "$LEFT" -eq "$CUE_CHROME" ]; then
    cue "Switch to Chrome."
  elif [ "$LEFT" -eq "$CUE_FIREFOX" ]; then
    cue "Switch to Firefox."
  elif [ "$LEFT" -eq 60 ]; then
    cue "Last minute."
  fi
  STEP=$(( LEFT > 15 ? 15 : LEFT ))
  sleep "$STEP"
  LEFT=$(( LEFT - STEP ))
done
cue "Browsing is over. Hands off, the network is returning."

# One more round after the traffic ends: do the keep-alive tunnels close, does live drop to zero?
# If not, idle tunnels accumulate — the idle-timeout item of Stage 3.
echo "### idle wait (do the keep-alive tunnels close) — 60s"
sleep 60

restore
mac_guard_off
trap - EXIT

echo
echo "### summary"
echo "logcat:  $LOG"
echo "samples: $SAMPLES"
[ -n "$GCCAT_PID" ] && echo "GC:       $GCLOG"
echo
grep -h '\[stats\]' "$LOG" | tail -4
echo
PEAK=$(grep -ho 'peak=[0-9]*' "$LOG" | cut -d= -f2 | sort -n | tail -1)
echo "PEAK live (logcat peak=):  ${PEAK:-unreadable}   <- the source of the ceiling number"
awk '{for(i=1;i<=NF;i++){split($i,a,"=");
      if(a[1]=="thread"&&a[2]+0>t)t=a[2];
      if(a[1]=="socket"&&a[2]+0>s)s=a[2];
      if(a[1]=="socks"&&a[2]+0>k)k=a[2];
      if(a[1]=="http"&&a[2]+0>h)h=a[2];
      if(a[1]=="pss"&&a[2]+0>p)p=a[2];
      if(a[1]=="native"&&a[2]+0>nv)nv=a[2]}}
     END{print "PEAK thread (ps -T):       "t"   <- Step 1 baseline: 5"
         print "PEAK socket (OS side):     "s"   <- must agree with live= (socks "k" + http "h")"
         print "PEAK PSS (dumpsys):        "p" kB"
         print "PEAK Native Heap:          "nv" kB   <- where the pool pays off (direct buffers)"}' "$SAMPLES"
echo "idle PSS baseline:         $MEM_IDLE"
if [ -n "$GCCAT_PID" ] && [ -s "$GCLOG" ]; then
  echo "GC count (over the window): $(grep -c 'GC freed' "$GCLOG")   <- the number the pool should reduce"
fi
echo
echo "final state (after the idle wait):"
tail -1 "$SAMPLES"
echo "### done"
