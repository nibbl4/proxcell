# Design decisions

The decisions that shaped Proxcell, each in short ADR form: what the problem was, what was
chosen, and — where there is one — what the measurement said. The formal list is
[ARCHITECTURE.md §4](ARCHITECTURE.md#4-critical-technical-decisions); this document adds
the decisions that were made *because of* measurements on a real device, including the ones
where the measurement killed an idea.

---

## 1. The engine is Kotlin; Flutter is only the UI

**Context.** The app needs a long-lived network service that Android is reluctant to kill.

**Decision.** All sockets, the Wi-Fi Direct group and the service lifecycle are native
Kotlin. Flutter renders the UI and talks to the engine over a `MethodChannel` (commands) and
an `EventChannel` (state). `engine/` and `net/` import nothing from `io.flutter`.

**Why.** A headless Flutter engine costs 30–50 MB of RAM. A Kotlin-only service sits at
~10–15 MB. When memory is tight Android kills the big processes first, and for a proxy a
dead process is a *silent* failure — the laptop just loses its internet. Dart's socket API
also gives no buffer-level control, so GC pressure would make latency wobble under 100+
sockets.

**Consequence.** The only third-party Flutter dependency draws a QR code (`qr_flutter`). If
socket code ever appears in `lib/`, the architecture has been violated.

---

## 2. A blind relay, not a TLS-terminating proxy

**Decision.** The proxy carries bytes. It never parses or terminates TLS.

**Why.** Terminating TLS would require installing a root certificate on every laptop and
would let the phone read all of the laptop's HTTPS traffic — the opposite of the point of
the project. A blind relay also keeps the code small: no crypto, no certificate handling.

---

## 3. Outbound sockets are pinned to the cellular network

**Context.** The Wi-Fi Direct group and the cellular interface are up at the same time, and
Android picks the route for a new socket by itself.

**Decision.** `CellularBinder` requests a cellular `Network` from the system and every
outbound socket the proxy opens is bound to it explicitly (`Network.bindSocket`).

**Measurement.** With the group up and the phone also joined to a Wi-Fi network, an unbound
socket left through `wlan0` while a bound socket left through the cellular interface — two
different public IPs. Without pinning, traffic would have used Wi-Fi, which is the opposite
of the goal. (On this device the P2P group did *not* hijack the default network, the failure
mode the design originally feared; pinning is still the right call because it makes the
behaviour independent of that.) The same pinning was verified to work for NIO
`SocketChannel`s via `bindSocket(channel.socket())`, which mattered for the selector rewrite.

---

## 4. The listener binds to the wildcard address and filters peers on accept

**Context.** The plan was to bind the listener explicitly to the group-owner address
(`192.168.49.1`) so it could never be reached from the cellular side.

**What happened.** On the device it did not work: ping from the laptop succeeded, but TCP
SYNs to `192.168.49.1:1080` never triggered `accept()`. A table of five listeners (system
process, shell process, app process; specific address vs. wildcard; IPv4 vs. IPv6) isolated
the cause: an **app-UID socket bound to a specific address** answers out of the app's
default network instead of the P2P interface. System and shell listeners on the same
interface were fine, and so was an app listener bound to the wildcard.

**Decision.** Bind to the wildcard, and at `accept()` time close any connection whose
source is not in the group's /24.

**Residual risk, measured.** The wildcard also listens on the cellular interface. IPv4 from
the outside timed out (carrier-grade NAT) and the peer filter would turn away anything that
did arrive. There is no public API to bind a `ServerSocket` to a specific `Network`, so this
is a documented, measured trade-off rather than an open item.

---

## 5. One selector thread, zero threads per tunnel

**Context.** The first working proxy used blocking sockets: two threads per tunnel.

**Decision.** `NioProxyServer` is a single-threaded `java.nio` selector loop. DNS (the only
blocking call) runs on a small pool that collects itself after 30 s idle.

**Measurement.**

| | Blocking (Stage 2) | Selector (Stage 3) |
| --- | --- | --- |
| Idle threads | 2 | 5 (1 selector + 4 DNS, shrinking to 1 after 30 s) |
| 60 concurrent tunnels | ~122 threads | **5 (peak unchanged)** |

Behaviour under a 170-way parallel burst was identical to the blocking version: 128 served,
42 rejected with the same SOCKS reply code, and `live=0` afterwards.

---

## 6. A connection ceiling of 128

**Decision.** At most 128 concurrent tunnels; the rest are refused with a proper SOCKS
failure reply instead of being left hanging.

**Why.** The number was chosen from a *concurrent* measurement. An early plan suggested 64,
but that figure had been derived from a total spread over ~12 seconds; what a ceiling cares
about is how many are open **at once**.

---

## 7. A buffer pool was built, measured, and removed

**Hypothesis.** Pooling relay buffers (direct `ByteBuffer`s) would cut GC pressure and keep
memory down.

**Measurement.** Three builds, identical workload (720 connection churn + 170-way fan-out),
heap measured with `dumpsys meminfo`'s `Heap Alloc` column — the first attempt with total
PSS showed nothing at all, because ART's already-dirty 27 MB heap swallowed a 4 MB change.

- Not a single allocation-triggered GC: all six GCs in each run were `Explicit` (Flutter's
  periodic `System.gc()`). The baseline allocated ~24 MB over 720 connections and ART
  absorbed it effortlessly. There was no pressure for a pool to relieve.
- `allocateDirect` does **not** take memory off the Java heap on Android (libcore backs
  direct buffers with non-movable arrays) — the second design justification was wrong too.
- The pool held ~1.5 MB at rest, against the "small RAM footprint" goal.

The reason is the shape of the workload: buffer churn follows the *connection-open rate*,
not the data rate, and a browser opens roughly one connection per second.

**Decision.** The pool was deleted. What survived is the one measured win: handshake buffers
are released as soon as a tunnel enters the relay phase (8940 kB → 7848 kB at 120 concurrent
CONNECT tunnels — exactly 120 × 9 KiB).

---

## 8. Idle tunnels are swept by bytes, not by connection count

**Problem.** Sixty seconds after traffic ended, 20 tunnels were still open (browser
keep-alive, a relay with no read timeout). That occupies part of the ceiling for the whole
session.

**Decision.** A sweeper on the existing 5-second tick closes tunnels with no byte movement
for 300 s. Measured: 4/4 collected at a 30 s test threshold (at 30–33 s), 3/3 at the 300 s
production threshold (at 300–303 s), no early closes, no other close reasons.

**A measurement trap worth recording.** A tunnel that has *never carried a byte* is cut by
the carrier at ~15 s regardless of destination (15.0–15.7 s for three unrelated hosts), so a
naïve idle test measures the carrier, not the sweeper. The test instrument
(`scripts/idletest.sh`) therefore warms each tunnel with a real TLS handshake and `GET`
before going quiet — a faithful imitation of a browser keep-alive connection.

---

## 9. The phone serves its own PAC and setup page

**Problem.** Asking users to type a SOCKS host and port into every client is error-prone,
Windows' SOCKS support is weak, and installing a TUN tool on the laptop was tried and
rejected as unsuitable for an end user.

**Decision.** The HTTP port (8080) answers a request to its root with a PAC file for
anything that reads the system proxy setting, and with a small setup page for a browser.
When the phone is not reachable (the laptop is back on its home network) the PAC cannot be
fetched and the system falls back to a direct connection, so the setting can be entered
once and forgotten. The setup steps themselves live in the app, so the
only thing a user has to type is `http://<phone-ip>:8080`.

---

## 10. A hypothesis that measurement refuted: Firefox and remote DNS

**Symptom.** Safari worked through the proxy; Firefox opened nothing.

**Initial hypothesis.** `network.proxy.socks_remote_dns` plus DoH: with no DNS in the group,
Firefox resolves locally and dies without sending a byte.

**Measurement.** A throw-away Firefox profile pointed at the proxy over `adb forward` (the
user's profile, system settings and network untouched): 60 connections, 0 handshake
rejections, and **zero IP-literal destinations** — every target arrived as a hostname, i.e.
remote DNS worked. The hypothesis was wrong.

**Real cause.** With the default `network.proxy.type=5` Firefox follows the system proxy
settings but **does not inherit the system SOCKS field**; it does inherit the system HTTP and
HTTPS fields. Pointing those at port 8080, or giving Firefox its own manual HTTP proxy, made
it work in both setups. The finding is recorded in the client table in
[ARCHITECTURE.md §6](ARCHITECTURE.md#6-known-limits) and was the practical argument for
serving an HTTP proxy at all.

---

## 11. Survival: a foreground service, an exemption flow, and honest limits

**Observation.** Before the service existed, backgrounding the app made the proxy go quiet —
ping fine, listener open, logcat silent (the system froze the process and `accept()` stopped).
The cause was the environment, not the code, and it consumed two debugging sessions.

**Decision.** The engine's lifetime moved to a `connectedDevice` foreground service
(outside Android 15's foreground-service timeouts). The persistent notification is the only
diagnostic surface while the app is closed, so it is re-posted if swiped away and can only
be removed with its Stop action.

**Measurement.** Proxy returned HTTP 200 (plus a cellular exit IP) with the app in the
foreground, in the background, with the screen off in DOZE for 140 s, and after the task was
removed from recents (process ID unchanged, 12/12 parallel requests succeeded). The
persistent byte counter kept advancing while the app was backgrounded, matching the live
stats byte for byte.

**Accepted limit.** Death detection is not instantaneous: when a process dies nothing
remains on the phone to say so. A persistent "I was running" flag is checked when the
process next comes up — app open, charger plugged in, reboot. The two ways to close the gap
(a periodic alarm; auto-resurrection with no group) were rejected as, respectively, a
battery cost and a silent failure of its own.

---

## 12. Power policy: bytes, a warning before shutdown, and "charging" is a measurement

- **Idle shutdown** is user-configurable (off / 10 / 15 / 30 min, default 15), keyed on
  bytes, with a notification 2 minutes before it fires — an unannounced shutdown looks
  exactly like the tunnel dying.
- **Battery thresholds** (warn / shut down) are configurable on the same sheet.
- **"Suspend the rule while charging"** is not a setting. While the phone feeds a laptop,
  `isCharging` is true yet the battery can still fall, so the rule is suspended only if the
  phone is charging **and** has not dropped in the last 10 minutes.
- **The decision code is pure** (`IdleShutdownWatcher`, `BatteryPolicy` have no Android
  API), so the rules are testable without a device.

---

## 13. Devices are counted and blocked by IP, per session

- **The source is the proxy** (§4.3): the P2P layer gives MAC addresses, not IPs. `PeerTable`
  counts bytes and open connections per client IP; "connected" means an open connection or
  traffic in the last 5 minutes, so the number does not flicker while a page is being read.
- **The table belongs to the engine**, not to the proxy object, which is rebuilt on address
  changes and health-check repairs — a block must survive that.
- **Blocks last until the session ends.** DHCP does not promise the same address next time, so
  a remembered IP could block the wrong device. The P2P API cannot kick one client; removing a
  device for good means changing the network password, and the Devices tab offers exactly that.
- **Names come from the device itself.** Android gives an app no client names: the P2P list
  has an empty name for an ordinary Wi-Fi client and the DHCP leases are closed. Like a home
  router's device page, the phone asks the device: a unicast mDNS reverse (PTR) query to its
  port 5353 (macOS, iOS, Linux - measured: the Mac answered `Taner-MacBook-Air`), then a
  NetBIOS node-status query (Windows). A name the user types still wins.
- **Removing a device that left is manual.** There is no timed removal: the list already starts
  empty with every session, and a device that left keeps its row until the user removes it.
- **No TTL setting.** The outgoing packet is the phone's own (§2), so there is nothing to adjust;
  see §5 for why evasion code is out of scope anyway.

## 14. Things deliberately not built

- **TLS interception / carrier-detection evasion** — see
  [ARCHITECTURE.md §5](ARCHITECTURE.md#5-out-of-scope--each-for-its-own-reason).
- **UDP** — no client uses SOCKS5 `UDP ASSOCIATE`; the real fix is a `VpnService` with a
  user-space TCP/IP stack, which is a different project.
- **A Flutter-side background service** — see decision 1.
- **State-management / codegen packages** — one screen and one model do not justify them.
