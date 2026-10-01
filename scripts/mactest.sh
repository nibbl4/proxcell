#!/bin/bash
# Proxcell — **gerçek Wi-Fi yolu** duman testi. Kısa ve tek çağrı.
#
# Fonksiyonel testlerin çoğu artık buraya gelmiyor: scripts/usbtest.sh aynı kod yolunu
# `adb forward` üzerinden ölçüyor ve Mac kendi ağında kalıyor. Bu betik yalnızca
# usbtest'in ölçemediği şeyi ölçüyor: **Wi-Fi Direct L2/L3 yolu + eş filtresi.**
#
# Mac gruba katıldığı an bu makineden çıkan her şey kesiliyor (grupta upstream yok), bu
# yüzden pencere bilerek kısa (~60-90 sn) ve her şey tek betikte: katıl → ölç → dön.
# İnteraktif test yapma.
#
# Geri dönüş scripts/lib/macnet.sh'de ve iki sigortası var:
#   - trap EXIT  → normal/hatalı çıkışta
#   - mac_guard  → betik SIGKILL'lense bile süre dolunca scripts/netfix.sh koşuyor
# Ağ yine de kopuk kalırsa: scripts/netfix.sh
#
# Kullanım:
#   scripts/mactest.sh <parola>                  # duman testi
#   scripts/mactest.sh <parola> 'komut; komut'   # kendi komutların ($P, $PROXY, $IP)
#
# Parola her start()'ta yeniden üretiliyor ve dumpsys vermiyor (<empty>) — ekrandan oku:
#   adb exec-out screencap -p > /tmp/s.png
set -u

PASS="${1:?parola gerekli — telefon ekranından oku}"
CMD="${2:-}"
. "$(dirname "$0")/lib/macnet.sh"

PROXY="192.168.49.1:${PORT:-1080}"
P="socks5h://$PROXY"

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
AWAKE_PID=""
finish() {
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  mac_restore
}
trap finish EXIT
mac_guard 150          # son sigorta: betik ölse bile ağ geri gelir

# Telefon ekranı kapanırsa sistem uygulamayı donduruyor ve accept() duruyor — ölçüm
# penceresi boşa gider (belirti: ping geçiyor, dinleyici açık, logcat sessiz). adb USB'den
# çalıştığı için Mac grupta ve internetsizken de erişilebiliyor. Hiçbir sistem ayarı
# değiştirilmiyor; KEYCODE_WAKEUP kullanıcı etkinliği sayılıp zaman aşımını sıfırlıyor.
if [ -x "$ADB" ]; then
  "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
  ( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
  AWAKE_PID=$!
fi

mac_join_group "$PASS" || exit 1
IP=$(mac_group_ip)

if [ -n "$CMD" ]; then
  eval "$CMD"
else
  echo; echo "### düz HTTP"
  curl -s -x "$P" http://example.com --max-time 20 -o /dev/null \
    -w 'http=%{http_code} boyut=%{size_download}\n'
  echo "### HTTPS (kör röle)"
  curl -s -x "$P" https://example.com --max-time 20 -o /dev/null \
    -w 'http=%{http_code} tls=%{ssl_verify_result}\n'
  echo "### çıkış IP'si (telefonun hücresel IP'si olmalı)"
  curl -s -x "$P" https://api.ipify.org --max-time 20; echo
fi

echo "### ölçüm bitti, ağ geri dönüyor"
[ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
mac_restore
mac_guard_off
trap - EXIT
echo "### bitti"
