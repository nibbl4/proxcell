# Testing and measurements

Proxcell is verified on a real phone, not on an emulator — Wi-Fi Direct does not work in
the Android emulator, and most of the bugs that mattered (routing, doze, carrier behaviour)
only exist on hardware. There is therefore no large automated test suite; instead the
repository ships measurement scripts, and the project records what each one showed.

Reference setup: one Android 16 (API 36) phone with a cellular plan, one MacBook as the
client, USB debugging enabled.

## Static checks

```bash
flutter analyze
flutter build apk --debug
flutter build apk --release
```

The release manifest is also checked for the permission invariant of
[ARCHITECTURE.md §4.5](ARCHITECTURE.md#45-a-single-permission-path-android-13):
`INTERNET` present, `NEARBY_WIFI_DEVICES` with `neverForLocation`, and **no**
`ACCESS_FINE_LOCATION`.

## Unit tests and CI

Pure code is tested without a device:

| Where | What |
| --- | --- |
| `android/app/src/test/` | `Socks5Handshake`, `HttpProxyHandshake`, `IdleShutdownWatcher`, `BatteryRule`, `PeerTable`, `UsageBuckets`, `WifiBand`, `DeviceNameProbe`, `LanScanner` |
| `test/` | `UsageHistory`, `ClientInfo` / `EngineState` parsing, `formatBytes`, `RateMeter`, Wi-Fi QR payload |

```bash
flutter test
cd android && ./gradlew :app:testDebugUnitTest
```

`.github/workflows/ci.yml` runs `flutter analyze`, `flutter test` and the Kotlin unit tests on
every push to `main` and every pull request. Gradle does not read `HTTPS_PROXY`; when the Mac is
inside the phone's group, pass `-Dhttps.proxyHost=192.168.49.1 -Dhttps.proxyPort=8080` so it
can download dependencies.

## The two ways to test

A laptop that joins the phone's Wi-Fi group loses its normal internet (the group has no
upstream), which is hostile to any workflow that needs that laptop online. Two paths solve
it:

1. **USB path (default).** `adb forward` maps the phone's proxy ports to `127.0.0.1` on the
   Mac, so the Mac stays on its own network. It exercises the whole code path — SOCKS5
   handshake, cellular pinning, relay, ceiling, timeouts — except the Wi-Fi Direct L2/L3
   layer and the peer filter.
2. **Wi-Fi path.** The laptop really joins the group. It cuts the machine off from the
   internet, so the window is deliberately short and fully scripted, with a restore that
   has three independent safeguards (an `EXIT` trap, a detached watchdog process, and the
   standalone `netfix.sh`).

## Scripts (`scripts/`)

All of them are macOS + `adb` oriented. Set `ADB=` if `adb` is not in the default SDK path.

| Script | What it does | Laptop leaves its network? |
| --- | --- | --- |
| `precheck.sh` | Read-only environment check before a session: adb, cellular validated, Wi-Fi radio, P2P group, listener, foreground app, screen timeout, leaked network requests, power policy. Prints fix commands, applies none. | no |
| `usbtest.sh [cmd]` | Smoke test over `adb forward`: plain HTTP, HTTPS (blind relay), exit IP (must be the phone's cellular IP), 12 parallel connections. Pass your own command to run with `$P` / `$PROXY` set. | **no** |
| `idletest.sh <sec> [tunnels] [target]` | Opens warmed, then silent tunnels and times when the idle sweeper closes each one, cross-checked against the phone's logcat. | **no** |
| `soaktest.sh watch <sec> [probe\|quiet]` | Screen-off endurance while plugged in: samples process, foreground state, listener, tunnels, threads, PSS, Doze and screen state every 60 s, and reports the real interval between health ticks (Doze drift). | **no** |
| `soaktest.sh arm` / `collect` | Unplugged battery run: take a baseline, wait (e.g. 2 h), collect and derive %/hour and a power breakdown. | no adb during run |
| `mactest.sh <password>` | Real Wi-Fi Direct smoke test: join → measure → restore, ~60–90 s. | yes, briefly |
| `browsetest.sh <password> [sec]` | Opens a window for a human to browse in Safari/Chrome/Firefox while the phone side is sampled (threads, sockets by port, memory, GC). | yes, for the window |
| `netfix.sh` | Idempotent "I have no internet" command; returns the Mac to its home network. | restores |
| `lib/macnet.sh` | Shared helpers (join, restore, watchdog). `source`d, not run. | — |

`scripts/macnet.conf` holds the home network's SSID and is **gitignored**; copy
`scripts/macnet.conf.example`. The SSID has to be written down because macOS 15 hides it
from the terminal.

## What was measured

| Area | Result |
| --- | --- |
| Cellular pinning | Unpinned socket exited via Wi-Fi, pinned socket via the cellular interface — two different public IPs, with the P2P group up. Pinning is a no-op (harmless) when cellular is already the default. |
| SOCKS5 handshake | Hostnames reach the proxy unresolved (remote DNS); a client that stalls is dropped after the handshake timeout (10 s measured: 10 007 ms); an HTTP client on the SOCKS port and an EOF mid-handshake are each logged and closed without a reply. |
| Threads | 5 total at 60 concurrent tunnels (one selector + DNS pool); the blocking implementation used ~122. |
| Connection ceiling | 170 parallel connections to a black-hole address: 128 served, 42 refused with the intended SOCKS failure, `live=0` afterwards — identical to the blocking implementation. |
| Throughput / churn | 60 rounds × 12 parallel HTTPS = 720 connections, 0 failures; 60/60 parallel `200`. |
| Idle sweeper | 30 s test threshold: 4/4 collected at 30–33 s. 300 s production threshold: 3/3 at 300–303 s. No early closes. |
| HTTP proxy | `CONNECT` tunnels (120 concurrent), plain `http://` absolute-form requests, and the PAC / setup page on the same port. |
| Foreground service | HTTP 200 + cellular exit IP with the app in the background, with the screen off in DOZE for 140 s, and after the task was swiped from recents (same PID, 12/12 parallel requests). Service type verified as `CONNECTED_DEVICE`. |
| Persistent byte counter | A 50 MB download while the app was backgrounded advanced the stored total by 50 213 149 bytes — identical to the live stats. |
| Memory | Buffer pool measured and rejected (see [DESIGN-DECISIONS.md](DESIGN-DECISIONS.md#7-a-buffer-pool-was-built-measured-and-removed)); early release of handshake buffers saves 9 KiB per HTTP tunnel (8940 kB → 7848 kB at 120 tunnels). |
| QR code | A screenshot of the sheet decodes to the expected `WIFI:` payload, and a camera scan works. |
| Idle shutdown | The screen shows the stopped state after a real idle shutdown. |
| Quick Settings tile | Starts and stops the hotspot from the panel. |
| Band choice | 5 GHz reported as channel 153 / 157 on screen; a 3D printer joined with 2.4 GHz selected. |
| Browsers | Safari, Chrome and Firefox browse through the proxy (Firefox via system HTTP fields or its own HTTP proxy form). |

## Not measured (yet)

- **Screen-off for 2 hours** and the **battery drain rate** — the Stage 4 success criterion.
  `soaktest.sh` exists for it; the percentages in
  [ARCHITECTURE.md §7](ARCHITECTURE.md#7-survival-and-battery) are estimates until it runs.
- **Windows** as a client (the PAC path is built, not verified on a Windows machine).
- Multiple simultaneous laptops.
- The per-day data history surviving a process kill.
- A device without a proxy showing up in the Devices tab (the ping scan itself got an answer
  from the MacBook on the device).
- The IPv6 exposure of the wildcard listener on the cellular interface (no global IPv6 was
  available in the test environment; the peer filter covers it either way).

## Diagnostic shortcuts

Almost all the time lost in development was environmental, not code. Before debugging
network behaviour, run `scripts/precheck.sh`. The patterns:

| Symptom | Real cause | First thing to check |
| --- | --- | --- |
| Ping works, listener is open in `/proc/net/tcp6`, **logcat completely silent** | App was backgrounded (pre-service) or an incoming call took the foreground; the system froze the process | `dumpsys activity activities \| grep topResumedActivity`. Bring it forward with `am start`, **not** `force-stop` (you would lose the counters) |
| Proxy returns `REP 0x03`/`0x04` for every destination | The phone itself has no working internet | `dumpsys connectivity` for `VALIDATED` on the cellular network |
| Every test suddenly returns `http=000` while the Mac is fine | `adb forward` rules were dropped (they vanish silently if the device blips) | `adb forward --list`, recreate |
| An idle test shows tunnels closing at ~15 s and `closedIdle=0` | The carrier drops never-used connections; it is not the sweeper | Warm the tunnel with a real request first (`idletest.sh` does) |
| `adb shell ss` prints nothing | netlink socket not permitted + IPv6 wildcard not listed | Read `/proc/net/tcp6`: port 1080 = `0438`, state `0A` = LISTEN, `01` = ESTABLISHED |
| Airplane-mode test mixes two failures | Airplane mode also kills Wi-Fi, so the group dies too | Use `svc data disable` to isolate cellular loss |
| Restore reports success but the Mac is still in the group | The P2P group also installs a default route | The restore requires both: group IP gone **and** default route present |
