#!/bin/bash
# Proxcell — creates the release signing key, once.
#
# The key is written OUTSIDE the repository and `android/key.properties` (gitignored) points at
# it. Losing the key or its password means no update can be installed over a published APK:
# back both up.
#
# Usage: scripts/make-release-key.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KEY="${KEY:-$HOME/proxcell-release.jks}"
PROPS="$ROOT/android/key.properties"

command -v keytool >/dev/null || { echo "keytool not found (install a JDK)" >&2; exit 1; }
[ -e "$KEY" ] && { echo "$KEY already exists - not overwriting it" >&2; exit 1; }
[ -e "$PROPS" ] && { echo "$PROPS already exists - not overwriting it" >&2; exit 1; }

read -r -s -p "New key password (at least 6 characters): " PASS; echo
read -r -s -p "Type it again: " AGAIN; echo
[ "$PASS" = "$AGAIN" ] || { echo "the passwords differ" >&2; exit 1; }
[ "${#PASS}" -ge 6 ] || { echo "too short" >&2; exit 1; }
# A backslash or a leading space would be read back differently from a .properties file.
case "$PASS" in *\\*|" "*) echo "no backslash or leading space" >&2; exit 1 ;; esac

export PASS
keytool -genkeypair -keystore "$KEY" -alias proxcell -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=Proxcell" -storepass:env PASS -keypass:env PASS

umask 077
printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=proxcell\nkeyPassword=%s\n' \
  "$KEY" "$PASS" "$PASS" > "$PROPS"

echo "Key:      $KEY"
echo "Settings: $PROPS"
echo "Back up the key file and remember the password."
