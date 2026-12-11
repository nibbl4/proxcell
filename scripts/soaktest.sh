#!/bin/bash
# Proxcell — Aşama 4 / Adım 4: ekran kapalı dayanıklılık ve pil ölçümü.
#
# NEDEN: §9'un Aşama 4 başarı ölçütü tek cümle — *"ekran kapalı, 2 saat kesintisiz"*.
# Şimdiye kadar ölçülen en uzun ekran-kapalı penceresi **140 saniye** (Adım 0). Samsung'un
# "uygulamayı uyut" ve "adaptif pil" katmanları dakikalarda deri altında işliyor,
# saatlerde öldürüyor; o yüzden kısa turlar bu ölçütü hiç sınamıyor. İkinci iş: §7'deki
# pil yüzdeleri (saatte %15-25) **ölçülmüş değil**, tipik değerlerden tahmin.
#
# İKİ TUR, BİRBİRİNİN YERİNE GEÇMİYOR:
#
#   watch  — fişte, USB'den. Hayatta kalmayı ve yeni kodu ölçer, **pili ölçmez**
#            (telefon şarjda). Örnekleme canlı, teşhis zengin.
#   arm/collect — fişsiz. Pili gerçekten ölçer, ama koşu boyunca adb YOK
#            (telefonun Wi-Fi'ı P2P grubunu taşıyor; `adb tcpip` yolu denenmedi).
#            Teşhis sonradan logcat tamponundan okunuyor.
#
# KULLANIM
#   scripts/soaktest.sh watch <saniye> [probe|quiet] [--allow-settings]
#   scripts/soaktest.sh arm [--baseline] [--allow-settings]
#   scripts/soaktest.sh collect
#
# Ön koşul: uygulama açık + Başlat'a basılmış, APK `debuggable` (eş filtresi loopback'e
# yalnız debuggable derlemede geçit veriyor; prefs de yalnız orada `run-as` ile okunuyor).
set -u

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
PKG=com.nibbl4.proxcell
SOCKS_PORT="${SOCKS_PORT:-1080}"
HTTP_PORT="${HTTP_PORT:-8080}"
P="socks5h://127.0.0.1:$SOCKS_PORT"
BASE_FILE=/tmp/proxcell-soak.base
LOG_FILE=/tmp/proxcell-soak.log
STATE_FILE=/tmp/proxcell-soak.restore

[ -x "$ADB" ] || { echo "adb bulunamadı: $ADB" >&2; exit 1; }
"$ADB" get-state >/dev/null 2>&1 || { echo "telefon adb'de değil: '$ADB devices'" >&2; exit 1; }

MODE="${1:-}"
shift || true

ALLOW_SETTINGS=0
BASELINE=0
# Konumlu argümanlar bayraklardan ayrı toplanıyor: tek değişkene düşürmek süreyi ve
# modu birbirine yazıyordu ("watch 7200 probe" → süre="probe").
POS=()
for arg in "$@"; do
  case "$arg" in
    --allow-settings) ALLOW_SETTINGS=1 ;;
    --baseline) BASELINE=1 ;;
    *) POS+=("$arg") ;;
  esac
done
SECS="${POS[0]:-7200}"
SUB="${POS[1]:-probe}"

# ---------------------------------------------------------------- yardımcılar

# Dinleyici/tünel sayımı — usbtest.sh'den devralındı. `adb shell ss` bu cihazda netlink
# soketini açamıyor; /proc/net/tcp6 okunabiliyor. 1080 = 0438, 8080 = 1F90.
sock_count() { # $1 = st (0A dinleyici, 01 kurulu)
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v s="$1" -v a="$(printf '%04X' "$SOCKS_PORT")" -v b="$(printf '%04X' "$HTTP_PORT")" \
      '{split($2,x,":"); if ((x[2]==a || x[2]==b) && $4==s) n++} END {print n+0}'
}

batt_level() { "$ADB" shell dumpsys battery 2>/dev/null | awk '/^  level:/{print $2}'; }
batt_status() { "$ADB" shell dumpsys battery 2>/dev/null | awk '/^  powered:|^  AC powered:/{print $NF}' | head -1; }

# Ayar mutasyonları: `--allow-settings` olmadan yapılmıyor, komutlar basılıp çıkılıyor.
# precheck.sh'in sözleşmesi: oku, komutu bas, kararı kullanıcıya bırak.
require_settings() {
  [ "$ALLOW_SETTINGS" = "1" ] && return 0
  cat >&2 <<EOF
Bu tur cihaz ayarlarına dokunmak zorunda (ekranı kapatmak, logcat tamponu, şarjda ekran).
Onaylamak için --allow-settings ekle. Elle yapmak istersen:

  $ADB logcat -G 16M
  $ADB shell settings put global stay_on_while_plugged_in 0
  $ADB shell settings put system screen_off_timeout 30000
  $ADB shell dumpsys batterystats --reset
  $ADB shell input keyevent KEYCODE_SLEEP

Oturum sonunda geri alınacaklar (PROGRESS Adım 0 notu):
  $ADB shell settings put global stay_on_while_plugged_in 15
  $ADB shell settings put system screen_off_timeout <özgün>
EOF
  exit 1
}

# Özgün değerler dosyaya yazılıyor: betik SIGKILL alsa bile elle kurtarılabilsin.
save_originals() {
  {
    echo "stay_on=$("$ADB" shell settings get global stay_on_while_plugged_in | tr -d '\r')"
    echo "screen_off=$("$ADB" shell settings get system screen_off_timeout | tr -d '\r')"
    echo "logcat_g=$("$ADB" logcat -g 2>/dev/null | head -1)"
  } > "$STATE_FILE"
  echo "soaktest: özgün ayarlar $STATE_FILE'a yazıldı"
}

restore_originals() {
  [ -f "$STATE_FILE" ] || return 0
  local stay screen
  stay=$(awk -F= '/^stay_on=/{print $2}' "$STATE_FILE")
  screen=$(awk -F= '/^screen_off=/{print $2}' "$STATE_FILE")
  # PROGRESS Adım 0: cihaz USB'de şarjdayken ekranın kapanmaması için bu 15'ti.
  [ -n "$stay" ] && [ "$stay" != "null" ] && "$ADB" shell settings put global stay_on_while_plugged_in "$stay" >/dev/null 2>&1
  [ -n "$screen" ] && [ "$screen" != "null" ] && "$ADB" shell settings put system screen_off_timeout "$screen" >/dev/null 2>&1
  echo "soaktest: ayarlar geri alındı (stay_on=$stay screen_off=$screen)"
}

# Boşta kapanma ayarı turla uyuşuyor mu — **değiştirilmiyor, doğrulanıyor.**
#
# Prefs'e dışarıdan yazmak kırılgan: çalışan sürecin bellekteki kopyası sonradan üstüne
# yazıyor. O yüzden betik okuyup reddediyor ve ne yapılacağını söylüyor.
check_idle_setting() { # $1 = probe|quiet
  local raw idle
  raw=$("$ADB" shell run-as "$PKG" cat shared_prefs/proxcell.xml 2>/dev/null)
  if [ -z "$raw" ]; then
    echo "uyarı: prefs okunamadı (release APK?) — boşta kapanma ayarını ekrandan doğrula" >&2
    return 0
  fi
  idle=$(printf '%s' "$raw" | sed -n 's/.*name="idleShutdownMinutes" value="\([0-9]*\)".*/\1/p')
  idle="${idle:-15}"
  echo "soaktest: boşta kapanma ayarı = ${idle} dk"
  if [ "$1" = "quiet" ] && [ "$idle" = "0" ]; then
    echo "HATA: quiet turu boşta kapanmanın ateşlemesini ölçüyor, ayar kapalı." >&2
    echo "Uygulamada Ayarlar → Pil ve boşta kapanma → 10 dk seç." >&2
    exit 1
  fi
  if [ "$1" = "probe" ] && [ "$idle" != "0" ] && [ "$idle" -lt 10 ]; then
    echo "HATA: probe turu 5 dakikada bir trafik üretiyor; $idle dk'lık eşik arada ateşler." >&2
    exit 1
  fi
}

# ---------------------------------------------------------------- watch (fişte)

do_watch() {
  local secs="$1"
  local probe="$2"
  case "$secs" in ''|*[!0-9]*) echo "süre saniye cinsinden bir sayı olmalı: '$secs'" >&2; exit 1 ;; esac
  case "$probe" in probe|quiet) ;; *) echo "mod probe ya da quiet olmalı: '$probe'" >&2; exit 1 ;; esac

  [ "$(sock_count 0A)" -ge 1 ] || {
    echo "telefonda dinleyici yok — uygulamada Başlat'a basıldı mı?" >&2
    echo "(durumu scripts/precheck.sh söyler)" >&2
    exit 1
  }
  check_idle_setting "$probe"
  require_settings
  save_originals

  trap 'restore_originals; "$ADB" forward --remove "tcp:$SOCKS_PORT" >/dev/null 2>&1' EXIT

  "$ADB" logcat -G 16M >/dev/null 2>&1
  "$ADB" logcat -c >/dev/null 2>&1
  "$ADB" shell dumpsys batterystats --reset >/dev/null 2>&1
  "$ADB" forward "tcp:$SOCKS_PORT" "tcp:$SOCKS_PORT" >/dev/null ||
    { echo "adb forward kurulamadı" >&2; exit 1; }

  # KEEP_AWAKE döngüsü YOK ve olmamalı: ölçülen şey tam olarak ekran kapalı hal.
  "$ADB" shell settings put global stay_on_while_plugged_in 0 >/dev/null 2>&1
  "$ADB" shell settings put system screen_off_timeout 30000 >/dev/null 2>&1
  "$ADB" shell input keyevent KEYCODE_SLEEP >/dev/null 2>&1
  sleep 3
  local wake
  wake=$("$ADB" shell dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -1)
  echo "soaktest: $wake (Asleep/Dozing değilse ölçüm geçersiz)"

  echo "soaktest: $probe turu, ${secs}s, örnek aralığı 60s (servis tick'iyle hizalı)"
  echo "t=saniye pid onplan dinleyici tunel thread pss_kb doze ekran pil prob"
  local start now elapsed i=0
  start=$(date +%s)
  while :; do
    now=$(date +%s); elapsed=$((now - start))
    [ "$elapsed" -ge "$secs" ] && break

    local pid fg listen est thr pss doze screen lvl probe_out="-"
    pid=$("$ADB" shell pidof "$PKG" 2>/dev/null | tr -d '\r')
    fg=$("$ADB" shell dumpsys activity services "$PKG" 2>/dev/null | grep -c 'isForeground=true')
    listen=$(sock_count 0A); est=$(sock_count 01)
    thr=$("$ADB" shell ps -T -p "${pid:-0}" 2>/dev/null | grep -c 'proxcell-')
    pss=$("$ADB" shell dumpsys meminfo "$PKG" 2>/dev/null | awk '/TOTAL PSS:/{print $3; exit}')
    doze=$("$ADB" shell dumpsys deviceidle get deep 2>/dev/null | tr -d '\r')
    screen=$("$ADB" shell dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -1 | cut -d= -f2)
    lvl=$(batt_level)

    # Prob: boşta sayacını sıfırlıyor, yani probe turunda kapanma ateşlemiyor — kasıtlı.
    # quiet turunda hiç çağrılmıyor, ateşlemenin kendisi ölçülüyor.
    if [ "$probe" = "probe" ] && [ $((i % 5)) -eq 0 ]; then
      probe_out=$(curl -s -x "$P" https://api.ipify.org --max-time 25 -o /dev/null -w '%{http_code}')
    fi

    printf '%6d %7s %6s %9s %5s %6s %7s %5s %7s %4s %5s\n' \
      "$elapsed" "${pid:-YOK}" "$fg" "$listen" "$est" "$thr" "${pss:-?}" \
      "${doze:-?}" "${screen:-?}" "${lvl:-?}" "$probe_out"

    [ -z "$pid" ] && { echo "!!! SÜREÇ ÖLDÜ (t=${elapsed}s) — ölçütün başarısızlığı, koşu sürüyor"; }
    i=$((i + 1))
    sleep 60
  done

  echo; echo "### telefon tarafı — karar satırları"
  "$ADB" logcat -d -s Proxcell:V 2>/dev/null | tee "$LOG_FILE" |
    grep -E '\[idle\]|\[power\]|\[death\]|onarım:|ön plan servisi|grup kaldırıldı' | tail -20
  echo; echo "### [health] satırları arası gerçek aralık (postDelayed kayması — birincil çıktı)"
  grep '\[health\]' "$LOG_FILE" | awk '{print $2}' | awk -F: '
    {t=$1*3600+$2*60+$3; if (prev) printf "%.0fs\n", t-prev; prev=t}' | sort -n | uniq -c | tail -10
  echo; echo "### son [stats]"
  grep '\[stats\]' "$LOG_FILE" | tail -2
  echo "tam logcat: $LOG_FILE"
}

# ---------------------------------------------------------------- arm / collect (fişsiz)

do_arm() {
  # arm'ın konumlu argümanı yok; boşta ayarı yalnız "ateşlemesin" diye doğrulanıyor.
  check_idle_setting probe
  require_settings
  save_originals
  "$ADB" logcat -G 16M >/dev/null 2>&1
  "$ADB" logcat -c >/dev/null 2>&1
  "$ADB" shell dumpsys batterystats --reset >/dev/null 2>&1
  "$ADB" shell settings put global stay_on_while_plugged_in 0 >/dev/null 2>&1
  {
    echo "start_wall=$(date +%s)"
    echo "start_level=$(batt_level)"
    echo "baseline=$BASELINE"
  } > "$BASE_FILE"
  echo "soaktest: taban alındı → $BASE_FILE"
  cat "$BASE_FILE"
  "$ADB" logcat -g 2>/dev/null | head -1
  echo
  if [ "$BASELINE" = "1" ]; then
    echo "KARŞILAŞTIRMA TURU (grup KAPALI olmalı — Proxcell'in gerçek maliyeti iki eğrinin farkı)."
    echo "Şimdi: uygulamada Durdur'a bas, fişi çek, ekranı kapat, 1 saat bekle."
  else
    echo "ÖLÇÜM TURU. Şimdi sırayla:"
    echo "  1. Uygulamada Başlat'a bas (grup kurulsun)"
    echo "  2. MacBook'u gruba al — scripts/mactest.sh ya da elle"
    echo "  3. Fişi çek, ekranı kapat, 2 saat dokunma"
    echo "  Not: Mac grupta olduğu sürece internetsiz. Boşta kapanmanın ateşlememesi için"
    echo "  Mac tarafında 5 dakikada bir trafik gerekiyor; yoksa ayarı 30 dk yap."
  fi
  echo; echo "Bitince fişi tak ve: scripts/soaktest.sh collect"
}

do_collect() {
  [ -f "$BASE_FILE" ] || { echo "taban yok — önce 'soaktest.sh arm'" >&2; exit 1; }
  local sw sl now lvl hours drop
  sw=$(awk -F= '/^start_wall=/{print $2}' "$BASE_FILE")
  sl=$(awk -F= '/^start_level=/{print $2}' "$BASE_FILE")
  now=$(date +%s); lvl=$(batt_level)

  echo "### pil"
  echo "taban: %$sl   son: %$lvl   süre: $(( (now - sw) / 60 )) dk"
  hours=$(awk -v a="$sw" -v b="$now" 'BEGIN{printf "%.4f", (b-a)/3600}')
  drop=$((sl - lvl))
  if [ "$(awk -v h="$hours" 'BEGIN{print (h>0.1)?1:0}')" = "1" ]; then
    awk -v d="$drop" -v h="$hours" 'BEGIN{printf "DÜŞÜŞ: %d puan / %.2f saat = %%%.1f/saat\n", d, h, d/h}'
  else
    echo "süre çok kısa, oran hesaplanmadı"
  fi
  echo "(§7'nin güncelleyeceği manşet sayı bu. UYARI: AP modunun tüketimi sistem uid'ine"
  echo " de düşüyor — uygulamanın mAh'ı tüketimin tamamı DEĞİL.)"

  echo; echo "### dağılım"
  "$ADB" shell dumpsys batterystats 2>/dev/null |
    sed -n '/Estimated power use/,/^$/p' | head -20
  "$ADB" shell dumpsys batterystats 2>/dev/null |
    grep -E 'Wifi Running|Mobile radio active' | head -5

  echo; echo "### hayatta kalma — 16 MB tampondan geçmiş"
  "$ADB" logcat -d -s Proxcell:V 2>/dev/null > "$LOG_FILE"
  echo "satır: $(wc -l < "$LOG_FILE")"
  grep -E '\[idle\]|\[power\]|\[death\]|onarım:|ön plan servisi|grup kaldırıldı' "$LOG_FILE" | tail -20
  echo; echo "### [health] aralıkları (Doze kayması)"
  grep '\[health\]' "$LOG_FILE" | awk '{print $2}' | awk -F: '
    {t=$1*3600+$2*60+$3; if (prev) printf "%.0fs\n", t-prev; prev=t}' | sort -n | uniq -c | tail -10
  echo; echo "### son [stats]"
  grep '\[stats\]' "$LOG_FILE" | tail -2
  restore_originals
  echo "tam logcat: $LOG_FILE"
}

case "$MODE" in
  watch) do_watch "$SECS" "$SUB" ;;
  arm) do_arm ;;
  collect) do_collect ;;
  *)
    sed -n '/^# KULLANIM/,/^set -u/p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
