#!/bin/bash
# Proxcell — the "the Mac lost its internet" command. Idempotent, can be run at any time.
#
# When the Mac joins the Proxcell group it loses its internet. The test scripts restore
# it on exit, but if a script is killed (or cut short because the session on this machine
# dropped) the Mac stays in the group. This script is the one-command answer to that — and
# `mac_guard`'s watchdog process calls it too.
#
# Usage: scripts/netfix.sh
set -u
. "$(dirname "$0")/lib/macnet.sh"
echo "netfix: $(date +%H:%M:%S) — returning to the home network ($HOME_SSID)"
mac_restore
