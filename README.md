<p align="center">
  <img src="docs/images/banner.png" alt="Proxcell — turn an Android phone into a Wi-Fi access point whose traffic leaves through a proxy on the phone." width="100%">
</p>

<p align="center">
  <a href="#build"><img src="https://img.shields.io/badge/platform-Android%2013%2B-3ddc84?logo=android&logoColor=white" alt="Platform"></a>
  <a href="docs/ARCHITECTURE.md"><img src="https://img.shields.io/badge/engine-Kotlin%20·%20java.nio-7f52ff?logo=kotlin&logoColor=white" alt="Engine"></a>
  <a href="#architecture"><img src="https://img.shields.io/badge/UI-Flutter-02569b?logo=flutter&logoColor=white" alt="UI"></a>
  <a href="https://github.com/nibbl4/proxcell/actions/workflows/ci.yml"><img src="https://github.com/nibbl4/proxcell/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="License"></a>
</p>

**Turn an Android phone into a Wi-Fi access point whose traffic leaves through a proxy
running on the phone itself.** Laptops connect to the phone over Wi-Fi Direct and reach the
internet through a SOCKS5 / HTTP proxy that opens its own sockets on the cellular network —
no router-style forwarding, no closed-source tethering app.

<!-- Screenshot: add docs/images/screen.png and reference it here. -->

## Why a proxy and not a router

Ordinary tethering makes the phone a router: a packet from the laptop arrives, the phone
rewrites the header and forwards it, and the TTL drops by one on the way — so the network
can tell that another device sits behind the phone.

In Proxcell the laptop's packet **terminates on the phone**. The phone reads the request and
opens a brand-new socket to the destination. What leaves is a packet the kernel has just
created: TTL 64, never forwarded, the phone's own traffic.

<p align="center">
  <img src="docs/images/flow.svg" alt="The laptop's TCP connection ends at the proxy on the phone; the proxy opens a new socket on the cellular network towards the destination." width="100%">
</p>

**The proxy is a blind relay.** TLS is negotiated between the laptop and the destination;
the proxy only carries bytes. There is no TLS library, certificate handling or decryption
anywhere in the codebase — doing otherwise would require a root certificate on every laptop.

## Features

- **Autonomous Wi-Fi Direct group** with a persistent, user-editable network name and
  password — nothing to pair, no existing Wi-Fi network needed. **Band choice** (Auto, 5 GHz,
  2.4 GHz), with the channel really in use shown on screen.
- **QR code** to join the Wi-Fi network from a phone camera.
- **SOCKS5 and HTTP proxy** (`CONNECT` and plain `http://`) from a **single-threaded
  `java.nio` selector loop**: 5 threads at 60 concurrent tunnels, a 128-tunnel ceiling with
  clean refusals beyond it, per-connection counters.
- **Cellular pinning.** Every outbound socket is explicitly bound to the cellular network,
  so traffic never leaks onto the phone's own Wi-Fi.
- **Zero-install clients.** The phone serves a PAC file and a setup page at
  `http://<phone>:8080`; enter one address in the OS proxy settings and you are done.
- **Live speed**, in total and per device.
- **Devices tab** — per-device traffic, names, and blocking for the session; devices that joined
  the network without setting the proxy are listed too, in a different colour. **Usage tab** —
  daily and monthly history.
- **Foreground service** that survives backgrounding, screen-off Doze and swiping the app
  away; a notification that cannot be dismissed without the Stop action.
- **Death detection** — if the process is killed and comes back, the app says so instead of
  leaving a laptop silently offline.
- **Power policy** — idle shutdown by bytes (with a warning first), battery warning and
  shutdown thresholds, a persistent data counter, and a one-tap path to the battery
  exemption.
- **Light/dark UI**, error messages written as plain sentences, each with a fix button
  (turn Wi-Fi on, open settings, …).

## Architecture

All networking lives in Kotlin; Flutter is only the UI. A headless Flutter engine would cost
30–50 MB of RAM and make the process the first one Android kills.

<p align="center">
  <img src="docs/images/architecture.svg" alt="Architecture: a laptop reaches the phone over Wi-Fi Direct; on the phone a Flutter UI talks to a Kotlin foreground service over a MethodChannel and an EventChannel; the service runs the Wi-Fi Direct group, the SOCKS5/HTTP proxy and the cellular binder and reaches the internet over cellular." width="100%">
</p>

Deeper reading:

- [Architecture](docs/ARCHITECTURE.md) — flow, components, survival and battery model,
  project layout, roadmap.
- [Design decisions](docs/DESIGN-DECISIONS.md) — the choices that were made (and reversed)
  because of measurements on a real device.
- [Testing and measurements](docs/TESTING.md) — scripts, results, diagnostic shortcuts.
- [Client setup](docs/CLIENT-SETUP.md) — macOS, Windows, Linux, Firefox, terminal tools.

## Build

Requirements: Flutter 3.44+ (Dart 3.12), Android SDK 36, and an Android 13+ (API 33) phone
with Wi-Fi Direct and a cellular data connection. Wi-Fi Direct does not work in the
emulator, so a real device is required.

```bash
flutter pub get
flutter analyze
flutter run                 # debug build on the connected phone
flutter build apk --release
```

A release build is signed with your own key if `android/key.properties` exists
(`scripts/make-release-key.sh` creates both the key and that file); otherwise it falls back to
the debug key.

On first start the app asks for the *Nearby devices* permission (used only for Wi-Fi Direct;
it is declared `neverForLocation`, and no location permission is requested). After the
first successful start it offers the battery-optimization exemption, which keeps the tunnel
alive with the screen off.

## Using it

1. Press **Start** on the phone. The app shows the network name, password and proxy address.
2. Join that Wi-Fi network from the laptop (or scan **Show QR code** with a camera). If a
   device cannot see the network, pick 2.4 GHz in the network settings.
3. Follow the "Set up your laptop" card, or see [CLIENT-SETUP.md](docs/CLIENT-SETUP.md).

## Known limits

| Environment | Status |
| --- | --- |
| macOS system proxy | Works; SOCKS5 or PAC |
| Windows system proxy | Weak SOCKS support — use the PAC (built, not yet verified on Windows) |
| Firefox | Ignores the system SOCKS setting; works with the system HTTP proxy, the PAC or its own manual setting |
| Chrome | Disable QUIC (`chrome://flags/#enable-quic`) or pages may not load |
| Terminal tools | Need `HTTPS_PROXY` — they ignore the system setting and the PAC |
| UDP (games, calls, QUIC) | Not carried |
| VPN clients, some .NET / Java / Electron apps | Do not honour the proxy |
| Devices with no proxy setting (many printers, TVs, consoles) | Can join the Wi-Fi but have no internet; the Devices tab marks them "No proxy" if they answer pings |

The remaining battery figures in the architecture notes are estimates until the two-hour
screen-off measurement has been run (see [TESTING.md](docs/TESTING.md#not-measured-yet)).

## Out of scope

- **Evading carrier detection.** A blind relay cannot see or alter the traffic, and altering
  it would require terminating TLS on the phone. This is also a deliberate choice not to
  write code whose only purpose is to defeat a third party's detection.
- **UDP carrying.** No client uses SOCKS5 `UDP ASSOCIATE`; the real answer is a
  `VpnService` with its own TCP/IP stack — a different project.
- **Phones and tablets as a target.** macOS and Windows laptops are what Proxcell is built
  for; the app shows iOS and Android setup steps, but they are not verified.

## Disclaimer

Using a phone's data plan this way may violate your carrier's terms of service. Throttling or
extra charges are possible. That is a commercial risk, not a technical one, and it is yours.
This software is provided as is, without warranty; see [LICENSE](LICENSE).

## License

[MIT](LICENSE) © nibbl4
