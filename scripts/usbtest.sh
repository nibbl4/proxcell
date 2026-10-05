#!/bin/bash
# Proxcell — proxy duman testi, **Mac ağdan düşmeden.**
#
# NEDEN: Mac Wi-Fi grubuna katıldığı anda bu makineden çıkan her şey kesiliyor (grupta
# upstream yok) — the coding assistant oturumu dahil. Oysa fonksiyonel testlerin gruba katılmaya
# ihtiyacı yok: `adb forward` ile Mac'in 127.0.0.1:1080'i USB üzerinden telefonun
# dinleyicisine bağlanıyor. Mac kendi ağında kalıyor, `networksetup`'a hiç dokunulmuyor.
#
# ÖLÇMEDİĞİ TEK ŞEY: Wi-Fi Direct L2/L3 yolu. Onun için scripts/mactest.sh var (kısa,
# tek çağrı). SOCKS el sıkışması, hücresel mühürleme, röle, tavan, zaman aşımı — hepsi
# aynı kod yolu.
#
# Ön koşul: telefonda uygulama açık + Başlat'a basılmış, ve APK `debuggable` olmalı:
# eş filtresi loopback'e yalnızca debuggable derlemede geçit veriyor.
#
# Kullanım:
#   scripts/usbtest.sh                   # duman testi + paralel tur
#   scripts/usbtest.sh 'komut; komut'    # kendi komutların ($P, $PROXY kullanılabilir)
set -u

PORT="${PORT:-1080}"
PROXY="127.0.0.1:$PORT"
P="socks5h://$PROXY"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
CMD="${1:-}"

[ -x "$ADB" ] || { echo "adb bulunamadı: $ADB" >&2; exit 1; }
"$ADB" get-state >/dev/null 2>&1 || { echo "telefon adb'de değil: '$ADB devices'" >&2; exit 1; }

# Dinleyici ayakta mı — port 1080 = hex 0438, st 0A = LISTEN. `adb shell ss` bu cihazda
# netlink soketini açamıyor, /proc/net/tcp6 okunabiliyor.
PORT_HEX=$(printf '%04X' "$PORT")
listening() {
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="0A") n++} END {print n+0}'
}
if [ "$(listening)" -lt 1 ]; then
  echo "telefonda :$PORT dinlenmiyor — uygulamada Başlat'a basıldı mı?" >&2
  echo "(Wi-Fi radyosu kapalıysa P2P grubu hiç kurulmuyor; durumu scripts/precheck.sh söyler)" >&2
  exit 1
fi

AWAKE_PID=""
cleanup() {
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  "$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1
}
trap cleanup EXIT

# Eskiden burada 15 saniyede bir KEYCODE_WAKEUP basan bir döngü vardı: ekran kapanınca
# sistem uygulamayı donduruyor ve accept() duruyordu. **Aşama 4 / Adım 0 ile gerek kalmadı** —
# ön plan servisi dondurmayı tamamen kaldırdı (05.10'da ölçüldü: DOZE'da 140 sn sonra proxy
# hâlâ 200 veriyor). Dahası döngü artık zararlıydı: ekran kapalı ölçümünü imkânsız kılıyordu.
#
# Geri açmak için: KEEP_AWAKE=1 scripts/usbtest.sh
if [ "${KEEP_AWAKE:-0}" = "1" ]; then
  "$ADB" shell input keyevent KEYCODE_WAKEUP
  ( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
  AWAKE_PID=$!
fi
"$ADB" forward "tcp:$PORT" "tcp:$PORT" >/dev/null || { echo "adb forward kurulamadı" >&2; exit 1; }
echo "usbtest: adb forward $PROXY → telefon:$PORT (Mac kendi ağında kaldı)"

if [ -n "$CMD" ]; then
  eval "$CMD"
  echo "### bitti"
  exit 0
fi

echo; echo "### düz HTTP"
curl -s -x "$P" http://example.com --max-time 30 -o /dev/null \
  -w 'http=%{http_code} boyut=%{size_download}\n'

echo "### HTTPS (kör röle)"
curl -s -x "$P" https://example.com --max-time 30 -o /dev/null \
  -w 'http=%{http_code} tls=%{ssl_verify_result}\n'

echo "### çıkış IP'si (telefonun hücresel IP'si olmalı)"
curl -s -x "$P" https://api.ipify.org --max-time 30; echo

# Paralel tur: tek bağlantıda görünmeyen yarışlar (sayaç, kayıt/düşürme) burada çıkar.
echo "### 12 paralel bağlantı"
PAR=/tmp/proxcell-usb-par.txt
: > "$PAR"
# Çıplak `wait` KULLANILMIYOR: ayık tutma döngüsü de bir arka plan işi ve hiç bitmiyor,
# yani `wait` betiği sonsuza kadar kilitliyor (ölçüldü — 01.10, iki dakika yedi).
# Yalnızca curl'lerin pid'leri bekleniyor.
PIDS=""
for i in $(seq 1 12); do
  curl -s -x "$P" https://example.com --max-time 30 -o /dev/null -w '%{http_code}\n' >> "$PAR" &
  PIDS="$PIDS $!"
done
for pid in $PIDS; do wait "$pid"; done
OK=$(grep -c '^200$' "$PAR" || true)
FAIL=$(grep -vc '^200$' "$PAR" || true)
echo "200=$OK diğer=$FAIL"

echo "### telefon tarafı son durum"
"$ADB" logcat -d -s Proxcell:V 2>/dev/null | grep '\[stats\]' | tail -2
echo "### bitti"
