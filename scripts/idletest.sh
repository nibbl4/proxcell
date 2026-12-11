#!/bin/bash
# Proxcell — the measurement instrument for the idle timeout (Stage 3 / Step 0).
#
# WHAT IT MEASURES: how many seconds it takes for a silent tunnel to be collected. The measured
# debt was this — 60 s after traffic ended, 20 tunnels were still open (browser keep-alive,
# soTimeout=0 in the relay), i.e. part of the connection ceiling was occupied for the whole session.
#
# WHY OVER USB: with `adb forward` the Mac stays on its own network, so the window can last
# minutes and this session does not drop. Measuring with a browser would require keeping the Mac in the group.
#
# HOW: python3 does a SOCKS5 handshake and opens the tunnels, runs a real TLS + GET round on
# each (imitating browser keep-alive), then goes quiet; it prints the moment each tunnel closes,
# to the second. Warm-up is required: it was measured that a tunnel that never carried a byte is cut
# at ~15 s on this carrier whatever the target is, so it does not test the sweeper at all.
# The phone side is verified from logcat: did the close come from our sweeper
# (`(idle` + the closedIdle counter) or from the far end.
#
# Usage: scripts/idletest.sh <wait_seconds> [tunnels=5] [target=example.com:443]
set -u

WAIT="${1:?wait seconds required}"
TUNNELS="${2:-5}"
TARGET="${3:-example.com:443}"
PORT="${PORT:-1080}"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
LOG=/tmp/proxcell-idle.log
SAMPLES=/tmp/proxcell-idle.samples

[ -x "$ADB" ] || { echo "adb not found: $ADB" >&2; exit 1; }
PORT_HEX=$(printf '%04X' "$PORT")
est_count() {
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="01") n++} END {print n+0}'
}

LOGCAT_PID=""; SAMPLER_PID=""; AWAKE_PID=""
cleanup() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
  "$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1
}
trap cleanup EXIT

# If the screen turns off the system freezes the app: accept() stops, the sweeper's 5 s tick
# stops, and the measurement is wasted (symptom: logcat completely silent, no connection arrives).
# The foreground service of Stage 4 removed this; the device is kept awake for the window anyway.
# KEYCODE_WAKEUP counts as user activity, so the timeout counter is reset —
# **no system setting is changed**, neither screen_off_timeout nor 'stay awake'.
"$ADB" shell input keyevent KEYCODE_WAKEUP
( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
AWAKE_PID=$!

"$ADB" forward "tcp:$PORT" "tcp:$PORT" >/dev/null || { echo "adb forward could not be set up" >&2; exit 1; }
TOP=$("$ADB" shell dumpsys activity activities 2>/dev/null |
  sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ ]*\).*/\1/p' | head -1)
case "$TOP" in
  com.nibbl4.proxcell/*) : ;;
  *) echo "WARNING Proxcell is not in the foreground ($TOP) — the measurement will be invalid, accept() freezes" >&2 ;;
esac
"$ADB" logcat -c
"$ADB" logcat -s Proxcell:V > "$LOG" 2>&1 &
LOGCAT_PID=$!
: > "$SAMPLES"
( while :; do echo "$(date +%H:%M:%S) est=$(est_count)" >> "$SAMPLES"; sleep 5; done ) &
SAMPLER_PID=$!

echo "idletest: $TUNNELS silent tunnels → $TARGET, ${WAIT}s wait (the Mac stays online)"
python3 - "$TUNNELS" "$TARGET" "$WAIT" "$PORT" <<'PYSRC'
import select, socket, ssl, struct, sys, time

count, target, wait, port = int(sys.argv[1]), sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
host, dport = target.rsplit(":", 1)
dport = int(dport)
ctx = ssl.create_default_context()

def open_tunnel():
    """SOCKS5 handshake -> TLS -> one GET -> drain the body. On return the tunnel is IDLE."""
    s = socket.create_connection(("127.0.0.1", port), timeout=20)
    s.sendall(b"\x05\x01\x00")                       # VER | NMETHODS | no-auth
    if s.recv(2) != b"\x05\x00":
        raise RuntimeError("no-auth was rejected")
    name = host.encode()
    s.sendall(b"\x05\x01\x00\x03" + bytes([len(name)]) + name + struct.pack("!H", dport))
    reply = s.recv(10)
    if len(reply) < 2 or reply[1] != 0:
        raise RuntimeError("REP 0x%02X" % (reply[1] if len(reply) > 1 else 255))

    # WHY TLS + GET: it was measured that on this carrier a tunnel that **never carried a byte** is cut at
    # ~15 s whatever the target is (example.com 15.7s, Cloudflare 15.0s, tcpbin 15.3s),
    # so a raw tunnel does not test our sweeper at all. The real debt to be collected is
    # a browser keep-alive connection that has already carried data; that is why the tunnel
    # is warmed up with a real request and then goes quiet.
    if dport == 443:
        s = ctx.wrap_socket(s, server_hostname=host)
    s.sendall(
        b"GET / HTTP/1.1\r\nHost: " + name + b"\r\nConnection: keep-alive\r\n"
        b"User-Agent: proxcell-idletest\r\nAccept: */*\r\n\r\n"
    )
    # Drain the body: leaving unread bytes would spoil the idle measurement (select wakes immediately).
    s.settimeout(3.0)
    got = 0
    try:
        while True:
            chunk = s.recv(65536)
            if not chunk:
                raise RuntimeError("closed mid-response")
            got += len(chunk)
    except (socket.timeout, TimeoutError):
        pass
    s.settimeout(None)
    if got == 0:
        raise RuntimeError("no response")
    return s, got

live = {}
for i in range(count):
    try:
        s, got = open_tunnel()
        live[s] = i
        print("  opened #%d (response %d bytes, now idle)" % (i, got), flush=True)
    except Exception as e:
        print("  COULD NOT OPEN #%d: %s" % (i, e), flush=True)

# The idle clock starts AFTER the tunnels have warmed up: lastActivity on the phone also
# stops at the last byte, so the two clocks show the same moment.
started = time.time()
deadline = started + wait + 45
closed = []
while live and time.time() < deadline:
    ready, _, _ = select.select(list(live), [], [], 2.0)
    for s in ready:
        try:
            data = s.recv(4096)
        except OSError:
            data = b""
        if not data:
            elapsed = time.time() - started
            closed.append((live[s], elapsed))
            print("  CLOSED #%d t=%.1fs" % (live[s], elapsed), flush=True)
            del live[s]
            s.close()
        else:
            print("  data arrived #%d (%d bytes) - idle clock reset" % (live[s], len(data)), flush=True)

print()
if closed:
    times = [t for _, t in closed]
    print("closed: %d/%d   first=%.1fs  last=%.1fs" % (len(closed), count, min(times), max(times)))
else:
    print("closed: 0/%d - no tunnel was collected" % count)
if live:
    print("still open: %d (wait window %ds + 45s margin elapsed)" % (len(live), wait))
for s in live:
    s.close()
PYSRC

sleep 2
echo
echo "### phone-side verification"
echo "-- idle-close lines (our sweeper):"
grep '(idle' "$LOG" | tail -10
echo "-- closes OTHER than our sweeper (if the far end / carrier closed, it shows here):"
grep ' closed ' "$LOG" | grep -v '(idle' | tail -10
echo "-- son [stats]:"
grep '\[stats\]' "$LOG" | tail -2
echo "-- OS-side socket count (first and last sample):"
head -1 "$SAMPLES"; tail -1 "$SAMPLES"
echo
echo "logcat: $LOG   samples: $SAMPLES"
echo "### done"
