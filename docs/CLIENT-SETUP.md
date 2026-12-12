# Client setup

Nothing is installed on the laptop. After the phone's access point is up, the laptop joins
the Wi-Fi network shown in the app and is pointed at the proxy in one of three ways.

A phone or tablet can join by scanning **Show QR code** in the app (the proxy still has to be
set afterwards). If a device does not see the network at all, choose **2.4 GHz** in the app's
network settings.

The phone's address is normally `192.168.49.1` (the Wi-Fi Direct group owner); the app shows
the exact value, and it is never hard-coded in the engine.

| Port | Protocol |
| --- | --- |
| `1080` | SOCKS5 |
| `8080` | HTTP proxy (`CONNECT` and plain `http://`) **and** the PAC / setup page |

## 1. Automatic (recommended): PAC

Anything that reads the operating system's proxy settings picks the PAC up. Enter the setup
address **once**; on your home network the PAC is unreachable and the system falls back to a
direct connection, so there is nothing to switch off afterwards.

Setup address: `http://192.168.49.1:8080` — the app displays it and the same steps.
(Opening that address in a browser shows a page with the steps and copy buttons.)

**macOS**

1. System Settings › Wi-Fi › **Details…** next to the Proxcell network
2. **Proxies** › turn on **Automatic proxy configuration**, paste the address

**Windows**

1. Settings › Network & Internet › **Proxy**
2. **Use setup script** › Set up, paste the address, Save

**Linux (GNOME)**

1. Settings › Network › **Network Proxy** › **Automatic**
2. Paste the address into the Configuration URL

## 2. Manual

For apps that ignore the system setting.

- **HTTP proxy:** `192.168.49.1:8080`
- **SOCKS5 proxy:** `192.168.49.1:1080` (use remote DNS — `socks5h://` for curl — so hostnames
  are resolved by the phone; the Wi-Fi Direct group has no DNS of its own)

```bash
curl -x socks5h://192.168.49.1:1080 https://example.com
curl -x http://192.168.49.1:8080  https://example.com
```

## 3. Command-line tools

Terminal tools generally read neither the system proxy setting nor the PAC. Use environment
variables for the current shell:

```bash
export HTTPS_PROXY=http://192.168.49.1:8080 HTTP_PROXY=http://192.168.49.1:8080
```

```powershell
$env:HTTPS_PROXY="http://192.168.49.1:8080"; $env:HTTP_PROXY="http://192.168.49.1:8080"
```

## Browser notes

- **Chrome** tries QUIC (UDP) first, which the proxy cannot carry. If pages do not load,
  disable it: `chrome://flags/#enable-quic` → *Disabled*.
- **Firefox** does not inherit the system **SOCKS** field. It works with the system
  **HTTP/HTTPS** proxy fields pointed at `192.168.49.1:8080`, with the PAC, or with its own
  manual proxy form (HTTP and SSL proxy `192.168.49.1`, port `8080`).
- **Safari** follows the macOS settings above.

## Things that will not work

UDP (games, video calls, QUIC), VPN clients, and some .NET/Java/Electron applications that
do not honour system proxy settings. Devices with no proxy setting at all (many printers, TVs
and consoles) can join the network but get no internet. See
[ARCHITECTURE.md §6](ARCHITECTURE.md#6-known-limits).
