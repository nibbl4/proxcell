#!/bin/bash
# Proxcell — tarayıcı ölçüm penceresi (Aşama 2 / Adım 4).
#
# mactest.sh otomatik bir duman testi koşuyor; bu betik ondan farklı olarak **insanın
# gezinmesi için bir pencere açıyor** ve o pencere boyunca telefon tarafını örnekliyor.
# Sebep: bağlantı tavanının sayısı ölçülmeden seçilemez. Plan 64 öneriyordu ama o sayı
# 12 saniyeye yayılmış bir toplamdan türetilmişti; tavanın umursadığı şey EŞZAMANLI sayı.
#
# Mac gruba katıldığı anda internetini kaybediyor (grupta upstream yok), yani pencere
# boyunca bu makineden hiçbir şey çıkmıyor. Bu yüzden ölçüm tek betikte koşuyor ve
# artefaktları dosyaya bırakıyor; analiz pencere kapandıktan sonra yapılır.
#
# Kullanım:
#   scripts/browsetest.sh <parola> [saniye=240]
#
# Ön koşul: telefonda uygulama açık ve Başlat'a basılmış olmalı. Parola her start()'ta
# yeniden üretiliyor ve dumpsys vermiyor — ekrandan okunacak:
#   adb exec-out screencap -p > /tmp/s.png
#
# Çıktılar: /tmp/proxcell-browse.log (logcat), /tmp/proxcell-browse.samples (örnekler)
set -u

SSID="DIRECT-px-Proxcell"
PASS="${1:?parola gerekli — telefon ekranından oku}"
WINDOW="${2:-240}"
PROXY="192.168.49.1:1080"
P="socks5h://$PROXY"
PKG="com.nibbl4.proxcell"
ADB="$HOME/Library/Android/sdk/platform-tools/adb"   # PATH'te değil
OUT="${OUT:-/tmp/proxcell-browse}"
LOG="$OUT.log"
SAMPLES="$OUT.samples"

[ -x "$ADB" ] || { echo "adb bulunamadı: $ADB"; exit 1; }

# Soket sayımı `ss` ile YAPILMIYOR: adb shell'in `ss`'i netlink soketini açamıyor
# ("Cannot open netlink socket: Permission denied", ölçüldü 01.10) ve bizim dinleyicimiz
# AF_INET6 wildcard olduğu için listelemeden düşüyor. /proc/net/tcp6 shell'e okunabiliyor.
# Port 1080 = 0x0438; st alanı 0A = LISTEN, 01 = ESTABLISHED.
PORT_HEX="0438"

sock_count() {  # $1: st alanı (0A dinleyici, 01 kurulu bağlantı)
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v st="$1" -v p="$PORT_HEX" \
      '{split($2,a,":"); if (a[2]==p && $4==st) n++} END {print n+0}'
}

# Ön kontrol: dinleyici ayakta mı. Olmadan pencere açmak 5 dakikayı boşa harcar.
if [ "$(sock_count 0A)" -lt 1 ]; then
  echo "telefonda :1080 dinlenmiyor — uygulamada Başlat'a basıldı mı?"
  echo "(Wi-Fi radyosu kapalıysa P2P grubu hiç kurulmuyor: svc wifi enable)"
  exit 1
fi

ORIG=$(ipconfig getsummary en0 | awk -F' SSID : ' '/ SSID : /{print $2; exit}')
LOGCAT_PID=""
SAMPLER_PID=""

restore() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null
  # Sistem SOCKS'ı açık bırakmak makineyi internetsiz bırakır.
  networksetup -setsocksfirewallproxystate Wi-Fi off >/dev/null 2>&1
  # networksetup -setairportnetwork SSID'yi tercih edilen ağların BAŞINA ekliyor:
  # silinmezse telefon grubu her açıldığında Mac kendiliğinden ona katılır.
  networksetup -removepreferredwirelessnetwork en0 "$SSID" >/dev/null 2>&1
  [ -n "$ORIG" ] && networksetup -setairportnetwork en0 "$ORIG" >/dev/null 2>&1
  for i in $(seq 1 20); do route -n get default >/dev/null 2>&1 && break; sleep 1; done
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
}
trap restore EXIT

: > "$SAMPLES"
"$ADB" logcat -c
"$ADB" logcat -s Proxcell:V > "$LOG" 2>&1 &
LOGCAT_PID=$!

# Tarama bayatsa "Could not find network" gelir; birkaç deneme yetiyor.
for try in 1 2 3 4 5; do
  OUT_NS=$(networksetup -setairportnetwork en0 "$SSID" "$PASS" 2>&1)
  case "$OUT_NS" in *"Could not find"*) sleep 4; continue;; esac
  break
done

for i in $(seq 1 25); do
  IP=$(ifconfig en0 | awk '/inet 192\.168\.49\./{print $2}')
  [ -n "${IP:-}" ] && break
  sleep 1
done
echo "mac ip: ${IP:-ALINAMADI}"
[ -z "${IP:-}" ] && exit 1

echo "### duman testi (tarayıcı açmadan önce SOCKS yolu ayakta mı)"
curl -s -x "$P" https://api.ipify.org --max-time 30 -w ' <- hücresel IP\n'

# Sistem SOCKS: makinedeki HER TCP uygulamasını proxy'ye yıkıyor (Adım 2b ölçümü),
# tarayıcı ölçümünün kasıtlı parçası — tavan arka planı da karşılamak zorunda.
networksetup -setsocksfirewallproxy Wi-Fi 192.168.49.1 1080
networksetup -setsocksfirewallproxystate Wi-Fi on

# Telefon tarafı örnekleme: bizim `live` sayacımızın BAĞIMSIZ kontrolü. OS'un gördüğü
# soket sayısı logcat'teki live= ile tutmak zorunda; tutmuyorsa sayaç sızdırıyor.
while :; do
  TH=$("$ADB" shell 'ps -T -p $(pidof '"$PKG"')' 2>/dev/null | grep -c 'proxcell-')
  SO=$(sock_count 01)
  echo "$(date +%H:%M:%S) thread=$TH socket=$SO" >> "$SAMPLES"
  sleep 5
done &
SAMPLER_PID=$!

# Betiğin stdout'u sıklıkla boruya gidiyor ve pencere sessizce açılıyor. Sesli uyarı
# tek güvenilir sinyal: kullanıcının ekrana bakıyor olması gerekmiyor.
cue() { command -v say >/dev/null 2>&1 && say -r 200 "$1" >/dev/null 2>&1 & }

cue "Pencere açıldı. Şimdi gezinmeye başla."
printf '\a'
echo
echo "### PENCERE AÇIK — $WINDOW saniye"
echo "    1) Safari: birkaç sekme, ağır bir site, bir video"
echo "    2) Chrome: aynısı. Sayfa gelmezse chrome://flags/#enable-quic → Disabled"
echo "    Pencere kapanınca ağ eski haline dönecek, dokunmaya gerek yok."
LEFT="$WINDOW"
while [ "$LEFT" -gt 0 ]; do
  echo "    kalan ${LEFT}s"
  case "$LEFT" in
    "$((WINDOW / 2))") cue "Yarısı bitti. Chrome'a geç." ;;
    60) cue "Son bir dakika." ;;
  esac
  STEP=$(( LEFT > 15 ? 15 : LEFT ))
  sleep "$STEP"
  LEFT=$(( LEFT - STEP ))
done
cue "Gezinme bitti. Ellerini çek, ağ geri dönüyor."

# Trafik bittikten sonra bir tur daha: keep-alive tünelleri kapanıyor mu, live sıfıra
# dönüyor mu? Dönmüyorsa boşta tünel birikiyor — Aşama 3'ün boşta zaman aşımı maddesi.
echo "### boşta bekleme (keep-alive tünelleri kapanıyor mu) — 60s"
sleep 60

restore
trap - EXIT

echo
echo "### özet"
echo "logcat:   $LOG"
echo "örnekler: $SAMPLES"
echo
grep -h '\[stats\]' "$LOG" | tail -4
echo
PEAK=$(grep -ho 'peak=[0-9]*' "$LOG" | cut -d= -f2 | sort -n | tail -1)
echo "TEPE live (logcat peak=):  ${PEAK:-okunamadı}   <- tavan sayısının kaynağı"
awk '{for(i=1;i<=NF;i++){split($i,a,"=");
      if(a[1]=="thread"&&a[2]+0>t)t=a[2];
      if(a[1]=="socket"&&a[2]+0>s)s=a[2]}}
     END{print "TEPE thread (ps -T):       "t"\nTEPE soket (OS tarafı ss): "s"   <- live= ile tutmalı"}' "$SAMPLES"
echo
echo "son durum (boşta beklemeden sonra):"
tail -1 "$SAMPLES"
echo "### bitti"
