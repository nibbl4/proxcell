# Proxcell — Architecture

> The reference document for the project. Section numbers (`§4.4`, `§7`, …) are cited from
> code comments throughout the repository. The decisions in §4 were argued out and
> justified; read the reasoning before proposing to reverse one. A shorter, narrative
> version of the same decisions lives in [DESIGN-DECISIONS.md](DESIGN-DECISIONS.md).

---

## 1. Purpose

An open-source Android app that turns a phone into a local Wi-Fi access point and carries
the TCP traffic of connected laptops over the cellular network through a proxy server
running on the phone itself. It replaces a closed-source tethering app.

There are two goals, and both are real:

1. **Use:** use an unlimited cellular plan from a MacBook and a Windows laptop without
   trusting a closed-source app to do it.
2. **Engineering:** produce demonstrable work in low-level socket programming, the Android
   native service lifecycle, and platform bridging.

The second goal shapes the architecture — writing the proxy engine in Kotlin is both
technically correct and the choice that carries engineering weight.

### Target devices

| Role | Device | Note |
| --- | --- | --- |
| Server | Android phone, Android 16 (API 36) | Wi-Fi Direct and a cellular data plan required |
| Client | MacBook | The system proxy settings support SOCKS5 |
| Client | Windows laptop | Weak SOCKS support in the system settings; PAC is more reliable |

---

## 2. How the system works

The basic distinction: this is a **proxy**, not a **router**.

### Why ordinary hotspot tethering is visible

With standard tethering the phone behaves like a router. The IP packet a laptop produces
arrives at the phone, the phone rewrites the header and forwards it to the carrier. Because
the packet passed through a device, its TTL field is decremented by one. When the carrier
sees the lowered TTL it knows there is another device behind the phone.

### What happens in this architecture

The laptop's packet **terminates** on the phone. The phone reads the request and opens its
own socket to the destination. The outgoing packet is one the kernel has just produced: TTL
64, having passed through nothing, the phone's own traffic.

Flow:

1. The laptop connects to the proxy on the phone (`192.168.49.1`, a chosen port).
2. The laptop tells the proxy the destination: "connect to this address, this port."
3. The proxy **opens a new socket** to the destination over the phone's cellular interface.
4. Bytes are carried between the two sockets.
5. From the carrier's point of view: one device, one IP, a normal TTL.

### TLS — nothing to do

Encryption is established between the laptop and the destination site. The proxy does not
know the key; what it holds is opaque bytes.

**The proxy does not terminate TLS; it works as a blind relay.** There is no TLS library,
certificate management or cryptography code in the proxy. Byte-carrying code is enough.

### Two proxy protocols

| | SOCKS5 | HTTP CONNECT |
| --- | --- | --- |
| What it knows | Nothing; only address + port | The HTTP protocol |
| What it carries | Anything that uses TCP | Proxy-aware applications |
| Handshake | 4 short binary messages, fixed format | Text-based, needs parsing |
| Difficulty to write | Low | Medium |

SOCKS5 is both easier and more capable. Order: SOCKS5 first, then HTTP CONNECT.

Both can also be served on a single port: if the first incoming byte is `0x05` it is
SOCKS5, if it is a letter (`C`, `G`, `P`) it is HTTP. Elegant but not required — the
implementation uses two ports (1080 for SOCKS5, 8080 for HTTP).

---

## 3. Architecture

```
┌──────────────────────────────────────────────────────┐
│  Flutter — UI only                                   │
│  Control screen, permission flow, settings sheets    │
└───────────┬──────────────────────────▲───────────────┘
            │ MethodChannel            │ EventChannel
            │ (start, stop)            │ (state stream)
┌───────────▼──────────────────────────┴───────────────┐
│  ProxyForegroundService — the Kotlin engine          │
│                                                      │
│  ┌────────────────────────────────────────────────┐  │
│  │ P2pGroupManager                                │  │
│  │ Autonomous Wi-Fi Direct group, SSID + password │  │
│  └────────────────────────────────────────────────┘  │
│  ┌────────────────────────────────────────────────┐  │
│  │ NioProxyServer                        ◄── Laptop
│  │ SOCKS5 + HTTP CONNECT, one selector thread     │  │
│  │ Client addresses and counters come from here   │  │
│  └───────────────────┬────────────────────────────┘  │
│  ┌───────────────────▼────────────────────────────┐  │
│  │ CellularBinder                                 │──┼──► Cellular network
│  │ Pins outbound sockets to the cellular network  │  │
│  └────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────┘
```

The bridge is two-way but asymmetric: commands go down over the `MethodChannel` and wait
for a reply; state flows up over the `EventChannel` and arrives without Flutter asking.

**If socket code ever shows up on the Flutter side, we are on the wrong track.**

---

## 4. Critical technical decisions

Five decisions; each corrects a mistake in the first draft.

### 4.1 The network engine is in Kotlin, Flutter is UI only

**Rejected:** the proxy in a Dart isolate, under a foreground service.

**Problem:** keeping Flutter alive in the background requires a headless Flutter engine —
30–50 MB of extra RAM. When memory gets tight Android kills the big processes first; this
is not just waste, it is **being first in line to be killed**. Also, Dart's socket API does
not give buffer-level control; with 100+ concurrent sockets, GC pressure makes latency
fluctuate.

**Decision:** the entire engine is Kotlin. A Kotlin-only service stays at ~10–15 MB; the
version with Flutter grows to 50–60 MB — on the same phone one survives while the other dies.

### 4.2 SOCKS5 first, HTTP CONNECT second

**Rejected:** "an HTTP/HTTPS proxy engine."

**Problem:** an HTTP proxy is both harder (header parsing, chunked encoding, pipelining)
and narrower.

**Decision:** SOCKS5 first — a short, fixed-format handshake followed by pure byte carrying.
SSH, git, databases and mail all pass. HTTP CONNECT is added in the second step; the
byte-carrying code is already written by then. Plain-HTTP parsing was expected to be
unnecessary (it was later added in minimal form so the phone can serve its own PAC and
setup page).

### 4.3 Client IPs come from the proxy layer

**Rejected:** a client IP list from `WifiP2pManager`.

**Problem:** the API gives only MAC addresses. MAC→IP needs `/proc/net/arp`, which has been
closed to apps since Android 10. The DHCP lease file is not readable without root either.

**Decision:** the proxy is the real source of the information.

| Layer | Information it provides |
| --- | --- |
| P2P manager | Number of connected devices, MAC addresses |
| Proxy engine | Active IPs, connection count, bytes carried |

MACs and IPs do not match up, but the "who is burning how much data" information the user
wants to see is available on the proxy side.

### 4.4 Explicit binding to the cellular network

**It was not in the first plan. It is the problem that costs the most time.**

**Problem:** the P2P group and the cellular interface are active at the same time. When the
proxy opens a new socket Android decides on its own which one to use. On some devices the
system takes the P2P group for the default network the moment it comes up — the proxy's
outbound connections go nowhere and silently time out.

**Decision:** obtain a cellular network reference from the system and pin **every** outbound
socket the proxy opens to that reference explicitly. It is a separate component
(`CellularBinder`), not something to patch in later. In airplane mode or on signal loss the
reference becomes invalid; the component must listen to network changes too.

### 4.5 A single permission path (Android 13+)

**Decision:** only `NEARBY_WIFI_DEVICES`, with the `neverForLocation` flag. The legacy
`ACCESS_FINE_LOCATION` branch is never written.

**Gain:** no unnecessary location permission is requested, and the permission-flow code
shrinks by half.

---

## 5. Out of scope — each for its own reason

### Architecturally impossible: carrier-detection evasion

TLS fingerprint imitation, User-Agent rewriting, packet-profile hiding.

A blind relay does not see the traffic — the TLS handshake is between the laptop and the
destination. To change it the proxy would have to terminate TLS, which means installing a
root certificate on the laptop. At that point the phone sees all of the laptop's HTTPS
traffic in the clear — the opposite of why the project exists.

It is also unnecessary in practice, and even if it were done a browser update would age the
fingerprint, and "a signature that resembles no real client" draws more attention than the
real one.

Note: this layer is not written — it is a decision independent of the technical reasoning
above, because code whose only function is to defeat one party's detection is not something
this project wants to contain.

### No client support: UDP carrying

Games, video calls, QUIC.

SOCKS5's `UDP ASSOCIATE` mode exists in the standard but nobody uses it on the client side:
the macOS and Windows system settings do not do UDP, browsers do not use a SOCKS UDP relay,
and WebRTC uses its own NAT traversal. Even if the server side were written there would be
no client to connect.

**Practical trap:** Chrome tries QUIC by default. Disabling QUIC in Chrome must be one of
the setup steps, or the proxy gets blamed for being broken.

### A different project: the VpnService approach

The real solution for UDP. Open a virtual network interface, capture raw IP packets, and
terminate TCP and UDP in your own user-space stack. No client-side configuration at all.

The cost: writing your own TCP stack, noticeably more battery, a permanent VPN key icon.
While the proxy approach works there is no reason to go there.

### Not a target: iOS client

Only macOS and Windows laptops are targeted.

---

## 6. Known limits

### What does not work on the client side

| Environment | Status |
| --- | --- |
| macOS system proxy | SOCKS5 is a separate row, solid |
| **Firefox** | Does not inherit the system **SOCKS** setting — with the default `network.proxy.type=5` no page opens. It inherits the system **HTTP/HTTPS** fields (`:8080`) or its own manual setting; both work (verified on device) |
| Windows system proxy | Weak SOCKS support; PAC is more reliable |
| **PAC** (served by the phone: `http://192.168.49.1:8080` — the root gives a browser the page and the system the PAC; `/proxy.pac` is also valid) | Anything that reads the system setting. The setting is entered once; when the PAC is unreachable on the home network the system falls back to a direct connection. Nothing is installed on the laptop |
| Node tools, terminal tools | Do not read the system setting or the PAC — an `HTTPS_PROXY` line (on the setup page; the steps themselves are in the app). Installing a TUN tool (sing-box) on the client was tried and rejected as unsuitable for an end user |
| .NET / Java applications | Often do not read the system setting |
| VPN clients | Do not work through the proxy |
| Some Electron apps | May ignore the proxy setting |

### Platform limit: the notification can be swiped away

Since Android 13 a foreground-service notification can be dismissed by the user, and
`setOngoing(true)` does not prevent it. That notification is the **only diagnostic
surface** while the app is closed (§7): once it is gone the open tunnel is forgotten and
battery and data flow silently.

Forbidding dismissal is not possible. The app listens to the notification's `deleteIntent`
and re-posts it the moment it is swiped; the only way to remove it is the **Stop** action
on the notification.

### Contract risk

This use most likely violates the subscription contract. If detected, throttling or extra
charges may follow. A commercial risk, not a technical one.

### Devices without a proxy setting

A device that cannot be told to use a proxy (many printers, TVs, consoles) joins the group but
has no internet: the phone does not forward packets. The Devices tab still lists it, found by
pinging the group's /24 while the tab is on screen (`net/LanScanner`): the P2P API gives no
addresses for ordinary Wi-Fi clients and apps may not read the ARP table. A device that drops
pings stays unseen.

### Device limit

The number of simultaneous clients is untested. The first release targets a single laptop.

---

## 7. Survival and battery

In this architecture the app dying is more damaging than any other bug. When the proxy dies
the laptop loses its internet but the user does not notice immediately. Silent failure.

Two separate problems, different solutions:

- **A — Being killed:** the system shuts the service down, traffic is cut.
- **B — Consumption:** the service stays alive but the phone drains fast.

### A. Samsung's four layers

| Layer | What it does | How to get past it |
| --- | --- | --- |
| Doze | Throttles the network when the screen is off and the device is still | A foreground service is exempt |
| Put app to sleep | Puts unused apps to sleep | The user must mark the app "Unrestricted" |
| Adaptive battery | Treats a new app as "rarely used" | Loosens in a few days; temporary |
| Memory pressure | Kills foreground services when RAM runs short | Small RAM footprint (see 4.1) |

### Defense layers

1. **The right service type.** `connectedDevice` — outside the foreground-service timeouts
   of Android 15.
2. **The exemption flow.** The battery-optimization exemption and Samsung's app-sleep
   setting. It must be presented as a setup step, not an optional setting.

   **Presentation:** the exemption is requested with a one-button bottom sheet **after the
   first successful start**, and a row on the main screen keeps reminding until it is
   granted. An earlier full-screen setup page at launch was judged too heavy compared with
   modern VPN apps and was replaced; the layer stayed, only the presentation changed. The
   Samsung sleep step is a secondary link on that sheet — since its state cannot be read
   (no public API) no checkbox is kept.
3. **Death detection.** When the service is killed and restarted, the P2P group and sockets
   are gone. The "I was reborn but my state is lost" condition must be noticed and a
   notification posted.

   **Accepted limit: detection is not instant.** When the process dies nothing is left on
   the phone — the foreground notification is removed by the system, no alarm is set, and
   because of `START_NOT_STICKY` no service comes back. A persistent "I was running" flag
   (`RunLedger`) sits on disk and the warning is given only when the process comes back up
   for some reason: when the user opens the app, when the phone is **plugged in to charge**,
   or when it is rebooted (`DeathWatchReceiver`). In between, the laptop has no internet and
   nothing on the phone says so.

   There were two ways to close the gap and both were rejected: a periodic alarm (battery
   cost, against §7's own discipline) and automatic resurrection (no group but a live
   service — silent failure itself). The reason the charge broadcast was chosen is this
   section's last sentence: this is an app to be used while charging, so plugging in is the
   one free way to cut the delay from hours to minutes.
4. **Self-monitoring.** A periodic health check: is the P2P group up, is the cellular
   reference valid, is the listener socket open.

### B. Consumption breakdown

| Source | Share |
| --- | --- |
| Cellular modem (5G) | 35–50% |
| Wi-Fi transmitter (AP mode) | 25–35% |
| CPU (proxy work) | 10–15% |
| Other | 5–10% |

**The proxy code is a small part of consumption.** The real gain is in the radios.

### Optimization levers

| Move | Gain | Who |
| --- | --- | --- |
| Dropping to LTE (turning 5G off) | 15–25% | The user — the app points the way |
| Automatic idle shutdown | Very high | The app |
| 5 GHz band selection | 5–10% | The app (default; the user can pick Auto or 2.4 GHz) |
| Idle-socket cleanup | 5–10% | The app |
| Sparse UI updates | included | The app |
| Not taking a wakelock | 5–10% | Not making the mistake |
| Code optimization | 3–5% | The app |

Three notes:

- **5 GHz works against intuition.** Its instantaneous consumption is higher but per byte it
  is lower — the work finishes quickly and the radio drops back. It should be the default.
- **The wakelock trap.** The foreground service already protects; if a wakelock is taken on
  top, the CPU can never sleep.
- **Automatic shutdown is the most effective item.** Closing the group after 10–15 minutes
  without traffic saves more than all the other optimizations combined.

  **Implemented and made user-configurable:** off / 10 / 15 / 30 minutes, default 15. The
  measure is **bytes**, not connections — 20 tunnels were measured still open 60 seconds
  after traffic ended, so a threshold looking at the connection count would never fire. A
  notification is given 2 minutes before shutdown; an unannounced shutdown is
  indistinguishable from the tunnel dying on its own, from the user's point of view.

  The battery thresholds are on the same sheet and configurable for the same reason. One
  subtlety: "suspend while charging" is **not a setting**, it is a measurement — while the
  phone is feeding a laptop `isCharging` is true yet the battery can still fall, so the rule
  is suspended only if the phone is "charging **and** has not dropped in the last 10 minutes".

### Realistic expectation

From 15–25% per hour down to 11–17% per hour. 6–8 hours instead of 4–6.

**Design consequence:** an app to be used while charging. A remaining-time estimate in the
UI, a warning at 20%, automatic shutdown at 10%.

---

## 8. Project structure

> **The tree below is the actual state**, not the plan from the first draft. Three things
> deviate from that plan: `BufferPool.kt` does not exist because measurement refuted it,
> `HttpConnectHandshake` became `HttpProxyHandshake` because it also carries plain HTTP, and
> the `engine/` and `permission/` packages were born along the way.

```
proxcell/
├── android/app/src/main/
│   ├── AndroidManifest.xml
│   └── kotlin/com/nibbl4/proxcell/
│       ├── MainActivity.kt                (wiring only)
│       ├── bridge/                        (the Flutter boundary — io.flutter does not go past here)
│       │   ├── Channels.kt                (channel names, state keys, error/close codes)
│       │   ├── ControlChannelHandler.kt   (MethodChannel — commands)
│       │   ├── GroupController.kt         (the interface the bridge expects of the engine)
│       │   ├── StateEventStreamer.kt      (EventChannel — state stream)
│       │   ├── PermissionGateway.kt       (port: permission)
│       │   ├── SetupGateway.kt            (port: exemption status)
│       │   └── SystemScreenGateway.kt     (port: screens the fix buttons open)
│       ├── engine/                        (where engine lifetime and state meet)
│       │   ├── ProxcellEngine.kt          (single owner; start/stop/tick/healthCheck)
│       │   ├── EngineHolder.kt            (address of the process's single engine)
│       │   ├── StateRelay.kt              (one sink, many listeners; keeps the latest state)
│       │   ├── UsageStore.kt              (persistent byte counter + per-day history)
│       │   ├── UsageBuckets.kt            (per-day buckets — pure, unit tested)
│       │   ├── ClientNames.kt             (names the user gave client devices, by IP)
│       │   └── RunLedger.kt               (death-detection flag + heartbeat — §7 layer 3)
│       ├── p2p/
│       │   ├── P2pGroupManager.kt
│       │   ├── P2pBroadcastReceiver.kt
│       │   ├── P2pState.kt                (+ ShutdownNotice: why the tunnel closed)
│       │   ├── GroupSettings.kt           (persistent network name/password/band)
│       │   └── WifiBand.kt                (band choice + channel label — pure)
│       ├── net/
│       │   ├── CellularBinder.kt          (pinning to the cellular network)
│       │   ├── Monotonic.kt               (the clock for timeouts and durations)
│       │   ├── LanScanner.kt              (pings the subnet for the Devices tab)
│       │   ├── NioProxyServer.kt          (selector loop, single thread)
│       │   ├── ProxyHandshake.kt          (shared interface of the two protocols)
│       │   ├── Socks5Handshake.kt
│       │   ├── HttpProxyHandshake.kt      (CONNECT + plain http://)
│       │   ├── SetupPages.kt              (the PAC + setup page that 8080 serves itself)
│       │   ├── ConnectionRelay.kt         (two-way byte carrying + TrafficCounters)
│       │   ├── PeerTable.kt               (per-device counters + session block list, §4.3)
│       │   ├── DeviceNameProbe.kt         (asks a client its name: mDNS PTR, NetBIOS)
│       │   └── ProxyState.kt
│       ├── permission/
│       │   ├── NearbyWifiPermission.kt    (§4.5's single permission path)
│       │   ├── BatteryExemption.kt        (reading the exemption + system screens)
│       │   ├── SystemScreen.kt            (the ban on bare startActivity)
│       │   └── SystemScreens.kt           (Wi-Fi / internet panels)
│       ├── service/
│       │   ├── ProxyForegroundService.kt  (owner of the lifetime; one-minute tick)
│       │   ├── ProxyServiceClient.kt      (commands to the service, queries to the engine)
│       │   ├── NotificationFactory.kt     (three channels: indicator / death warning / news)
│       │   ├── ProxyTileService.kt        (Quick Settings tile: start / stop)
│       │   ├── DeathWatch.kt              (did we die — the single decision point)
│       │   └── DeathWatchReceiver.kt      (BOOT_COMPLETED + POWER_CONNECTED, enabled=false)
│       └── power/
│           ├── BatteryPolicy.kt           (reads the battery, delegates to BatteryRule)
│           ├── BatteryRule.kt             (level + charge trend + hysteresis — pure)
│           ├── IdleShutdownWatcher.kt     (idle shutdown — a pure decision, no Android API)
│           └── PowerSettings.kt           (three persistent thresholds)
├── lib/
│   ├── main.dart
│   ├── core/
│   │   ├── bridge/native_bridge.dart
│   │   └── models/
│   │       ├── engine_state.dart
│   │       ├── group_settings.dart
│   │       ├── power_settings.dart
│   │       ├── setup_status.dart
│   │       ├── client_info.dart
│   │       ├── usage_history.dart
│   │       ├── rate_meter.dart            (live speed — pure)
│   │       └── wifi_qr.dart               (the `WIFI:` payload — pure)
│   ├── features/
│   │   ├── shell/     (bottom navigation: Hotspot · Devices · Usage)
│   │   ├── hotspot/   (the control screen — first tab + network settings and QR sheets)
│   │   ├── clients/   (Devices tab: per-device usage, rename, block)
│   │   ├── usage/     (Usage tab: today, this month, 30-day chart, monthly totals)
│   │   ├── power/     (the battery and idle-shutdown settings sheet)
│   │   └── setup/     (permission prompt + battery bottom sheet; no gate / setup page)
│   └── shared/        (byte formatting, theme)
└── pubspec.yaml
```

Tests live in `android/app/src/test/` (JVM: parsers, power rules, peer table, usage buckets)
and `test/` (Dart models); CI runs both (see [TESTING.md](TESTING.md)).

### Flutter dependencies

Deliberately minimal. **There is no background-service package** — the service is in Kotlin.

| Package | What for |
| --- | --- |
| `flutter_riverpod` | State management (planned; not needed with a single screen) |
| `freezed_annotation` + `freezed` | Immutable model classes (planned; one model so far) |
| `qr_flutter` | SSID/password sharing |

**What actually happened:** the Flutter side has **one dependency**, `qr_flutter`.
`permission_handler` imposes `compileSdk 37` while AGP 9.0.1 recommends at most 36, so the
permission was moved to the native side (`permission/NearbyWifiPermission.kt` + three
bridge methods) and only the permission *flow* stayed in Flutter. `freezed` and `riverpod`
were deferred because there is one model and one screen.

There are no extra dependencies on the Kotlin side: `java.nio` and `kotlinx-coroutines-android` are enough.

### Manifest permissions

| Permission | Rationale |
| --- | --- |
| `INTERNET` | The proxy's outbound connections |
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` | P2P group management |
| `ACCESS_NETWORK_STATE` / `CHANGE_NETWORK_STATE` | Cellular network reference |
| `NEARBY_WIFI_DEVICES` | Wi-Fi Direct — with the `neverForLocation` flag |
| `FOREGROUND_SERVICE` | Service basis |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Service type permission |
| `POST_NOTIFICATIONS` | The persistent notification |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | The exemption dialog of §7 defense layer 2 |
| `RECEIVE_BOOT_COMPLETED` | Death detection of §7 defense layer 3. Not a runtime permission and unrelated to location — §4.5 stays intact |

The service notification: `android:foregroundServiceType="connectedDevice"`.

---

## 9. Roadmap

Something must work at every stage. The previous one must work before moving to the next.

### Stage 1 — The P2P group

Press a button, a group forms, the SSID and password appear on screen, a laptop connects.

- **Success criterion:** macOS/Windows says "connected."
- **No internet will arrive**, and it should not.
- The permission flow is in this stage.

### Stage 2 — The simplest proxy

Forget permissions, pools, the service. Something that accepts a single connection, opens a
tunnel to a single destination, and stops when something works.

- **Success criterion:** a page opens on the laptop.
- **The riskiest stage.** The wrong-interface problem of 4.4 shows up here.

### Stage 3 — Make the proxy serious

Selector loop, buffer pool, multiple connections, timeout management, adding HTTP CONNECT.

- **Success criterion:** normal browsing is smooth, several tabs work without trouble.

### Stage 4 — Move into a service

Stay alive with the screen off. The fight with Samsung's four layers happens here.

- **Success criterion:** screen off, 2 hours uninterrupted.
- Battery measurement is done here; the estimates in section 7 are updated.

### Stage 5 — The UI

Client list, live speed, data counter, QR code, battery warnings.

**Done:** the Devices tab (per-device usage by IP, rename, session-scoped block), daily/monthly
data history, the simplified notification (status · devices · data used · Stop), a Quick
Settings tile, live speed (computed in Dart from the two-second heartbeat) and the Wi-Fi QR
code. The Quick Settings tile has not been tried on the device.

**Do not skip between Stage 2 and 3.** Optimizing before seeing something ugly that works
means not knowing what you are optimizing.

---

## 10. Open decisions

### Answered

1. **Android version: 16 (API 36).** The foreground-service timeout rules are strictest
   there; the `connectedDevice` type decision is critical for that reason, and Stage 4 is
   designed accordingly.
2. **minSdk 33.** The forced consequence of §4.5's single permission path.

### Still open

1. **Which ports and protocol does the closed-source app use?** We would pick our own
   defaults accordingly. Should be looked at before Stage 2.
2. **Is the proxy entered manually on the laptop, or by PAC?** Because Windows' SOCKS
   support is weak the PAC path will probably be needed.
   **Decision: PAC** — the phone serves it itself; the setup page is `http://192.168.49.1:8080`.
   Not yet verified on Windows.

### Deferred to a later stage

| Topic | For now | When |
| --- | --- | --- |
| Serving the PAC file | **Done** | To be verified on Windows |
| One port / two ports | Two ports | After SOCKS5 works |
| Multiple-client support | Single-laptop target; per-device counters and blocking exist | Verify with two laptops |
| Proxy authentication | None | The network password is enough |
| Plain-HTTP parsing | Minimal only (PAC/setup page, `http://` requests) | A concrete need |

### Unknowns

The battery percentages in section 7 are approximate — not measured, based on typical
values. They should be updated when a real measurement is made in Stage 4.
