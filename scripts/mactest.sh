#!/bin/bash
# Proxcell — MacBook tarafı test koşucusu.
#
# Mac Proxcell grubuna katıldığı anda internetini kaybediyor (grupta upstream yok),
# yani test sırasında bu makineden çıkan HER ŞEY kesiliyor. Bu yüzden testler
# interaktif yapılamaz: katıl → ölç → eski ağa dön, hepsi tek betikte.
#
# Kullanım:
#   scripts/mactest.sh <parola>                  # varsayılan duman testi
#   scripts/mactest.sh <parola> 'komut; komut'   # kendi komutların
#
# Parola her `start()`'ta yeniden üretiliyor ve `dumpsys wifip2p` vermiyor (`<empty>`) —
# telefon ekranından okunacak:
#   adb exec-out screencap -p > /tmp/s.png
#
# Betik içinde kullanılabilen değişkenler: $P (socks5h URL), $PROXY (host:port), $IP.
set -u

SSID="DIRECT-px-Proxcell"
PASS="${1:?parola gerekli — telefon ekranından oku}"
CMD="${2:-}"
PROXY="192.168.49.1:1080"
P="socks5h://$PROXY"

ORIG=$(ipconfig getsummary en0 | awk -F' SSID : ' '/ SSID : /{print $2; exit}')

restore() {
  # Sistem SOCKS'ı testte açılmış olabilir; açık bırakmak makineyi internetsiz bırakır.
  networksetup -setsocksfirewallproxystate Wi-Fi off >/dev/null 2>&1
  # networksetup -setairportnetwork SSID'yi tercih edilen ağların BAŞINA ekliyor:
  # silinmezse telefon grubu her açıldığında Mac kendiliğinden ona katılır.
  networksetup -removepreferredwirelessnetwork en0 "$SSID" >/dev/null 2>&1
  [ -n "$ORIG" ] && networksetup -setairportnetwork en0 "$ORIG" >/dev/null 2>&1
  for i in $(seq 1 20); do route -n get default >/dev/null 2>&1 && break; sleep 1; done
}
trap restore EXIT

# Tarama bayatsa "Could not find network" gelir; birkaç deneme yetiyor.
for try in 1 2 3 4 5; do
  OUT=$(networksetup -setairportnetwork en0 "$SSID" "$PASS" 2>&1)
  case "$OUT" in *"Could not find"*) sleep 4; continue;; esac
  break
done

for i in $(seq 1 25); do
  IP=$(ifconfig en0 | awk '/inet 192\.168\.49\./{print $2}')
  [ -n "${IP:-}" ] && break
  sleep 1
done
echo "mac ip: ${IP:-ALINAMADI}"
[ -z "${IP:-}" ] && exit 1

if [ -n "$CMD" ]; then
  eval "$CMD"
else
  echo; echo "### düz HTTP"
  curl -s -x "$P" http://example.com --max-time 30 -o /dev/null \
    -w 'http=%{http_code} boyut=%{size_download}\n'
  echo "### HTTPS (kör röle)"
  curl -s -x "$P" https://example.com --max-time 30 -o /dev/null \
    -w 'http=%{http_code} tls=%{ssl_verify_result}\n'
  echo "### çıkış IP'si (telefonun hücresel IP'si olmalı)"
  curl -s -x "$P" https://api.ipify.org --max-time 30; echo
fi
echo "### bitti"
