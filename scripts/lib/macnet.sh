#!/bin/bash
# Proxcell — Mac-side network helpers. `source`d from scripts, does not run on its own.
#
# WHY IT EXISTS: the moment the Mac joins the Proxcell group it loses its internet (the group
# has no upstream) and has to go back to the old network when the test ends. In an earlier
# stage this restore **failed silently** and the user had to reconnect Wi-Fi by hand. Two causes:
#
#   1. The old network's SSID was read from `ipconfig getsummary en0`; macOS 15 (Darwin 24)
#      hides the SSID, so the variable held **the string `<redacted>` itself** and the
#      restore called `networksetup -setairportnetwork en0 "<redacted>"`.
#      `networksetup -getairportnetwork` does not work either ("You are not associated with an
#      AirPort network"). Fix: the SSID is not read, it comes from `scripts/macnet.conf`.
#   2. The output of every restore command was swallowed with `>/dev/null 2>&1`, so errors were
#      never visible. Here no error is swallowed.
#
# Scripts that use this file: netfix.sh, mactest.sh, browsetest.sh.

MACNET_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# SSID of the P2P group — the name P2pGroupManager generates.
GROUP_SSID="${GROUP_SSID:-DIRECT-px-Proxcell}"
GROUP_SUBNET='192\.168\.49\.'

# The Wi-Fi interface and `networksetup`'s service name are different things: the first is `en0`, the second "Wi-Fi".
# Proxy commands want the service name, airport commands want the device.
WIFI_DEV="${WIFI_DEV:-$(networksetup -listallhardwareports |
  awk '/^Hardware Port: Wi-Fi$/{getline; print $2; exit}')}"
WIFI_DEV="${WIFI_DEV:-en0}"
WIFI_SERVICE="${WIFI_SERVICE:-Wi-Fi}"

# The home network's SSID. It has to be written down because it cannot be read.
if [ -z "${HOME_SSID:-}" ]; then
  if [ -f "$MACNET_DIR/macnet.conf" ]; then
    # shellcheck disable=SC1090,SC1091
    . "$MACNET_DIR/macnet.conf"
  fi
fi
if [ -z "${HOME_SSID:-}" ]; then
  echo "macnet: HOME_SSID missing. Create scripts/macnet.conf (example: macnet.conf.example)" >&2
  echo "        The SSID cannot be read from the terminal (macOS 15 hides it), so it has to be written down." >&2
  return 1 2>/dev/null || exit 1
fi

mac_gateway() { route -n get default 2>/dev/null | awk '/gateway:/{print $2; exit}'; }
mac_group_ip() { ifconfig "$WIFI_DEV" | awk "/inet $GROUP_SUBNET/{print \$2; exit}"; }

# Wait until we have really returned HOME. Returns: 0 = we are on the home network.
#
# "Is there a default route" is NOT ENOUGH — measured: the P2P group also provides a default
# route (gw 192.168.49.1) even though it has no upstream. A check that looks only at the
# route said "NETWORK RESTORED" while the Mac was still sitting in the group, i.e. it
# counted as verified the very failure this script exists to prevent. The condition is
# double: the group IP must be gone AND the route must be back.
mac_at_home() { [ -z "$(mac_group_ip)" ] && [ -n "$(mac_gateway)" ]; }

mac_wait_home() {
  local limit="${1:-20}" i
  for ((i = 0; i < limit; i++)); do
    mac_at_home && return 0
    sleep 1
  done
  mac_at_home
}

# Join the group. The password changes on every start(), read from the phone screen.
# If the scan is stale "Could not find network" comes back; a few tries are enough.
mac_join_group() {
  local pass="${1:?parola gerekli}" try out ip i
  for try in 1 2 3 4 5; do
    out=$(networksetup -setairportnetwork "$WIFI_DEV" "$GROUP_SSID" "$pass" 2>&1)
    case "$out" in
      *"Could not find"*) echo "macnet: scan is stale ($try/5), retrying"; sleep 4; continue ;;
    esac
    [ -n "$out" ] && echo "macnet: $out"
    break
  done
  for ((i = 0; i < 25; i++)); do
    ip=$(mac_group_ip)
    [ -n "$ip" ] && break
    sleep 1
  done
  if [ -z "${ip:-}" ]; then
    echo "macnet: could not join the group (no IP obtained) — is the password right, is the group up?" >&2
    return 1
  fi
  echo "macnet: in the group, mac ip=$ip"
}

# Return to the previous state. **Idempotent**: harmless to call when the network is already normal.
# No error is swallowed; every step prints its result.
# A system proxy left on leaves the machine without internet when there is no proxy, and the
# symptom is misleading: Wi-Fi is connected, there is a route, no page opens. All three
# fields must be cleared — browsetest.sh writes the HTTP/HTTPS fields next to SOCKS (Firefox
# does not inherit the system SOCKS, it inherits the system HTTP; measured).
mac_proxy_off() {
  local get="$1" set="$2" label="$3"
  if [ "$(networksetup "$get" "$WIFI_SERVICE" | awk '/^Enabled:/{print $2}')" = "Yes" ]; then
    networksetup "$set" "$WIFI_SERVICE" off
    echo "macnet: system $label turned off"
  fi
}

mac_restore() {
  local rc gw

  # 1) System proxy fields: SOCKS + HTTP + HTTPS.
  mac_proxy_off -getsocksfirewallproxy -setsocksfirewallproxystate "SOCKS"
  mac_proxy_off -getwebproxy           -setwebproxystate           "HTTP proxy"
  mac_proxy_off -getsecurewebproxy     -setsecurewebproxystate     "HTTPS proxy"

  # 2) Remove the group SSID from the preferred networks. `-setairportnetwork` adds the SSID to the
  # TOP of the list: if it is not removed, the Mac joins the group by itself every time the phone turns it on.
  if networksetup -listpreferredwirelessnetworks "$WIFI_DEV" |
       grep -qE "^[[:space:]]*${GROUP_SSID}[[:space:]]*$"; then
    networksetup -removepreferredwirelessnetwork "$WIFI_DEV" "$GROUP_SSID"
    rc=$?
    [ "$rc" -ne 0 ] && echo "macnet: WARNING could not remove from the preferred list (rc=$rc) — admin rights may be needed" >&2
  fi

  # 3) If we are already on the home network (no group IP + route present), do not touch anything: idempotency.
  if mac_at_home; then
    echo "NETWORK RESTORED (gw=$(mac_gateway), was already on the home network)"
    return 0
  fi

  # 4) Wait for it to join by itself. **Measured: this is the path that actually works.** As soon as the
  # group SSID is removed from the preferred list macOS joins the best known network on its own; the
  # explicit join command below fails on this machine with `Error: -3900` (a call without
  # the password cannot get it from the keychain). In the old version both errors were swallowed so this was not visible.
  if mac_wait_home 12; then
    echo "NETWORK RESTORED (gw=$(mac_gateway), by itself)"
    return 0
  fi

  # 5) If that did not work, explicit join — usually fails on this machine but works in other environments.
  networksetup -setairportnetwork "$WIFI_DEV" "$HOME_SSID" || \
    echo "macnet: explicit join to '$HOME_SSID' failed (expected), moving on to the radio cycle" >&2
  if mac_wait_home 15; then
    echo "NETWORK RESTORED (gw=$(mac_gateway))"
    return 0
  fi

  # 6) Last resort: turn the radio off and on. macOS joins the best known network by itself — no SSID
  # information is needed, so this is the path that cause 1 (the unreadable SSID) never affected.
  echo "macnet: the route did not come back, cycling the Wi-Fi radio"
  networksetup -setairportpower "$WIFI_DEV" off
  sleep 3
  networksetup -setairportpower "$WIFI_DEV" on
  if mac_wait_home 25; then
    echo "NETWORK RESTORED (gw=$(mac_gateway), via the radio cycle)"
    return 0
  fi

  echo "NETWORK RESTORE FAILED — try again with scripts/netfix.sh" >&2
  return 1
}

# A detached watchdog that brings the network back even if the script dies.
#
# `trap restore EXIT` does not run on SIGKILL or shell disconnects; while the Mac is in the group
# nothing leaves this machine, so that is exactly when a disconnect is most likely. The watchdog is a separate
# process: even if the parent dies, netfix.sh runs when the time is up.
mac_guard() {
  local deadline="${1:?seconds required}"
  nohup bash -c "sleep $deadline; exec '$MACNET_DIR/netfix.sh'" \
    >>"${MACNET_GUARD_LOG:-/tmp/proxcell-guard.log}" 2>&1 &
  MAC_GUARD_PID=$!
  echo "macnet: watchdog set (${deadline}s, pid $MAC_GUARD_PID)"
}

mac_guard_off() {
  [ -n "${MAC_GUARD_PID:-}" ] && kill "$MAC_GUARD_PID" 2>/dev/null
  MAC_GUARD_PID=""
}
