#!/bin/bash
# Proxcell — tarayıcı ölçüm penceresi (Aşama 2 / Adım 4; Aşama 3 / Adım 2'de genişletildi).
#
# Adım 2 (tampon havuzu) iki şey ekledi: soket sayımı artık İKİ portu birden görüyor
# (1080 SOCKS5 + 8080 HTTP — eskiden yalnız 1080, yani HTTP trafiği ölçümde hiç
# görünmüyordu) ve pencere boyunca bellek + GC örnekleniyor. Havuzun kazancı bellekte,
# hızda değil; Mac pencere boyunca ağdan düştüğü için ölçüm pencerenin İÇİNDE alınmak
# zorunda.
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
# Geri dönüş scripts/lib/macnet.sh'de (trap EXIT + mac_guard bekçisi). Eski sürüm eski
# SSID'yi `ipconfig getsummary`'den okuyordu; macOS 15 SSID'yi gizlediği için değişkene
# `<redacted>` yazılıyordu ve geri dönüş sessizce başarısız oluyordu — Mac grupta kalıyor,
# bu makine internetsiz kalıyordu. Ağ yine de kopuk kalırsa: scripts/netfix.sh
#
# Çıktılar: /tmp/proxcell-browse.log (logcat), /tmp/proxcell-browse.samples (örnekler)
set -u
PASS="${1:?parola gerekli — telefon ekranından oku}"
WINDOW="${2:-240}"
. "$(dirname "$0")/lib/macnet.sh"
PROXY="192.168.49.1:1080"
P="socks5h://$PROXY"
PHONE="192.168.49.1"
HTTP_PORT="8080"
PKG="com.nibbl4.proxcell"
ADB="$HOME/Library/Android/sdk/platform-tools/adb"   # PATH'te değil
OUT="${OUT:-/tmp/proxcell-browse}"
LOG="$OUT.log"
SAMPLES="$OUT.samples"
GCLOG="$OUT.gc"

[ -x "$ADB" ] || { echo "adb bulunamadı: $ADB"; exit 1; }

# Soket sayımı `ss` ile YAPILMIYOR: adb shell'in `ss`'i netlink soketini açamıyor
# ("Cannot open netlink socket: Permission denied", ölçüldü 01.10) ve bizim dinleyicimiz
# AF_INET6 wildcard olduğu için listelemeden düşüyor. /proc/net/tcp6 shell'e okunabiliyor.
# st alanı 0A = LISTEN, 01 = ESTABLISHED. Portlar hex: 1080 = 0438, 8080 = 1F90.
PORT_SOCKS="0438"
PORT_HTTP="1F90"

sock_count() {  # $1: st alanı; $2: port (hex) — boş verilirse iki port birden
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v st="$1" -v p="${2:-}" -v a="$PORT_SOCKS" -v b="$PORT_HTTP" \
      '$4 != st { next }
       { split($2, x, ":"); port = x[2]
         if (p != "") { if (port == p) n++ }
         else if (port == a || port == b) n++ }
       END { print n+0 }'
}

# Bellek örneği: havuzun kazancının görüneceği tek yer. Doğrudan (off-heap) röle
# tamponları Java heap'te DEĞİL native/other'da duruyor, o yüzden toplam PSS okunuyor —
# yalnız Java heap'e bakmak havuzu olduğundan iyi gösterirdi.
# `TOTAL SWAP PSS:` satırında "PSS:" tokeni ikinci kez geçiyor; ilk eşleşme kilitlenmezse
# pss değeri swap'a kayıyor (ölçüldü: 232234 yerine 26). Java ve Native ayrı okunuyor:
# **doğrudan röle tamponları Native Heap'te duruyor**, Java Heap'te değil — havuzun
# kazancının en keskin göründüğü sayı `native=`. Toplam PSS Flutter + GL yüzünden
# baskın, o yüzden tek başına yanıltıcı.
mem_sample() {
  "$ADB" shell dumpsys meminfo "$PKG" 2>/dev/null |
    awk '/TOTAL PSS:/ { for (i = 1; i <= NF; i++) {
                          if ($i == "PSS:" && pss == "") pss = $(i+1)
                          if ($i == "RSS:" && rss == "") rss = $(i+1) } }
         /^ *Java Heap:/   { java = $3 }
         /^ *Native Heap:/ { nat  = $3 }
         END { printf "pss=%s rss=%s java=%s native=%s",
                 (pss == "" ? "?" : pss), (rss == "" ? "?" : rss),
                 (java == "" ? "?" : java), (nat == "" ? "?" : nat) }'
}

# Ön kontrol: dinleyici ayakta mı. Olmadan pencere açmak 5 dakikayı boşa harcar.
if [ "$(sock_count 0A "$PORT_SOCKS")" -lt 1 ]; then
  echo "telefonda :1080 dinlenmiyor — uygulamada Başlat'a basıldı mı?"
  echo "(Wi-Fi radyosu kapalıysa P2P grubu hiç kurulmuyor: svc wifi enable)"
  exit 1
fi
# 8080 ölümcül DEĞİL: NioProxyServer HTTP portu açılamazsa SOCKS5 ile devam ediyor
# (tasarım kararı, NioProxyServer.kt). Betik de ölümcül saymıyor — ama Firefox turu ve
# düz http:// o portu istiyor, yani sessizce geçilmemeli.
if [ "$(sock_count 0A "$PORT_HTTP")" -lt 1 ]; then
  echo "UYARI: telefonda :$HTTP_PORT dinlenmiyor — HTTP portu açılamamış olabilir."
  echo "       Ölçüm sürüyor, ama Firefox turu ve düz http:// bu turda ölçülemez."
fi

LOGCAT_PID=""
SAMPLER_PID=""
GCCAT_PID=""

# Ölçüm süreçlerini durdur, ağı tek geri dönüş yoluna (lib/macnet.sh) bırak.
restore() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null
  mac_restore
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
  [ -n "$GCCAT_PID" ] && kill "$GCCAT_PID" 2>/dev/null
}
trap restore EXIT
# Son sigorta: betik SIGKILL'lense bile süre dolunca scripts/netfix.sh koşuyor.
mac_guard $((WINDOW + 150))

: > "$SAMPLES"
"$ADB" logcat -c
"$ADB" logcat -s Proxcell:V > "$LOG" 2>&1 &
LOGCAT_PID=$!

# GC akışı ayrı dosyada: ana logcat `-s Proxcell:V` ile filtreli, ART satırları ona
# düşmüyor. PID filtresi şart — cihazın geri kalanının GC'si bizim sayımızı bozar.
APP_PID=$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
if [ -n "$APP_PID" ]; then
  "$ADB" logcat --pid="$APP_PID" > "$GCLOG" 2>&1 &
  GCCAT_PID=$!
else
  echo "UYARI: uygulama pid'i okunamadı — GC sayımı yapılamayacak"
fi

# Boşta bellek tabanı: gruba katılmadan, trafik yokken. Tepe değerle farkı havuzun
# kazancının okunduğu yer.
MEM_IDLE=$(mem_sample)
echo "# boşta (trafik yok): $MEM_IDLE" >> "$SAMPLES"
echo "### boşta bellek: $MEM_IDLE"

mac_join_group "$PASS" || exit 1
IP=$(mac_group_ip)

echo "### duman testi (tarayıcı açmadan önce SOCKS yolu ayakta mı)"
curl -s -x "$P" https://api.ipify.org --max-time 30 -w ' <- hücresel IP\n'

# Sistem SOCKS: makinedeki HER TCP uygulamasını proxy'ye yıkıyor (Adım 2b ölçümü),
# tarayıcı ölçümünün kasıtlı parçası — tavan arka planı da karşılamak zorunda.
networksetup -setsocksfirewallproxy Wi-Fi "$PHONE" 1080
networksetup -setsocksfirewallproxystate Wi-Fi on

# HTTP + HTTPS alanları da açılıyor (Adım 2'de eklendi). Gerekçe ölçülmüş: Firefox
# sistem SOCKS'ını devralmıyor, sistem HTTP'sini devralıyor — kullanıcı 05.10'da hem bu
# kurulumla hem Firefox'un kendi elle ayarıyla gezindi. Böylece pencere iki portu birden
# yüklüyor, yani §9'un Aşama 3 ölçütü iki protokolle birden ölçülüyor.
# Geri dönüş lib/macnet.sh'de: üç alanın hepsi kapatılıyor.
networksetup -setwebproxy Wi-Fi "$PHONE" "$HTTP_PORT"
networksetup -setwebproxystate Wi-Fi on
networksetup -setsecurewebproxy Wi-Fi "$PHONE" "$HTTP_PORT"
networksetup -setsecurewebproxystate Wi-Fi on

# Telefon tarafı örnekleme: bizim `live` sayacımızın BAĞIMSIZ kontrolü. OS'un gördüğü
# soket sayısı logcat'teki live= ile tutmak zorunda; tutmuyorsa sayaç sızdırıyor.
while :; do
  TH=$("$ADB" shell 'ps -T -p $(pidof '"$PKG"')' 2>/dev/null | grep -c 'proxcell-')
  SS=$(sock_count 01 "$PORT_SOCKS")
  SH=$(sock_count 01 "$PORT_HTTP")
  echo "$(date +%H:%M:%S) thread=$TH socket=$((SS + SH)) socks=$SS http=$SH $(mem_sample)" \
    >> "$SAMPLES"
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
echo "    3) Firefox: birkaç sayfa (sistem HTTP proxy'sini devralıyor — 05.10'da ölçüldü)"
echo "    Pencere kapanınca ağ eski haline dönecek, dokunmaya gerek yok."
# Tarayıcı değiştirme uyarıları. Eşikler 15'in katına yuvarlanıyor, yoksa döngü
# (15 sn'lik adımlar) üstünden atlar ve uyarı hiç çalmaz.
CUE_CHROME=$(( (WINDOW * 2 / 3 / 15) * 15 ))
CUE_FIREFOX=$(( (WINDOW / 3 / 15) * 15 ))
LEFT="$WINDOW"
while [ "$LEFT" -gt 0 ]; do
  echo "    kalan ${LEFT}s"
  if [ "$LEFT" -eq "$CUE_CHROME" ]; then
    cue "Chrome'a geç."
  elif [ "$LEFT" -eq "$CUE_FIREFOX" ]; then
    cue "Firefox'a geç."
  elif [ "$LEFT" -eq 60 ]; then
    cue "Son bir dakika."
  fi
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
mac_guard_off
trap - EXIT

echo
echo "### özet"
echo "logcat:   $LOG"
echo "örnekler: $SAMPLES"
[ -n "$GCCAT_PID" ] && echo "GC:       $GCLOG"
echo
grep -h '\[stats\]' "$LOG" | tail -4
echo
PEAK=$(grep -ho 'peak=[0-9]*' "$LOG" | cut -d= -f2 | sort -n | tail -1)
echo "TEPE live (logcat peak=):  ${PEAK:-okunamadı}   <- tavan sayısının kaynağı"
awk '{for(i=1;i<=NF;i++){split($i,a,"=");
      if(a[1]=="thread"&&a[2]+0>t)t=a[2];
      if(a[1]=="socket"&&a[2]+0>s)s=a[2];
      if(a[1]=="socks"&&a[2]+0>k)k=a[2];
      if(a[1]=="http"&&a[2]+0>h)h=a[2];
      if(a[1]=="pss"&&a[2]+0>p)p=a[2];
      if(a[1]=="native"&&a[2]+0>nv)nv=a[2]}}
     END{print "TEPE thread (ps -T):       "t"   <- Adım 1 tabanı: 5"
         print "TEPE soket (OS tarafı):    "s"   <- live= ile tutmalı (socks "k" + http "h")"
         print "TEPE PSS (dumpsys):        "p" kB"
         print "TEPE Native Heap:          "nv" kB   <- havuzun kazancı burada (doğrudan tamponlar)"}' "$SAMPLES"
echo "boşta PSS tabanı:          $MEM_IDLE"
if [ -n "$GCCAT_PID" ] && [ -s "$GCLOG" ]; then
  echo "GC sayısı (pencere boyu):  $(grep -c 'GC freed' "$GCLOG")   <- havuzun azaltması gereken sayı"
fi
echo
echo "son durum (boşta beklemeden sonra):"
tail -1 "$SAMPLES"
echo "### bitti"
