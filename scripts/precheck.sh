#!/bin/bash
# Proxcell — oturum öncesi ortam kontrolü. **SALT OKUNUR: hiçbir ayarı değiştirmez.**
#
# NEDEN: Aşama 2'de kaybedilen zamanın tamamı ortam kaynaklıydı, kod kaynaklı değil
# (ölü hücresel veri, kapalı Wi-Fi radyosu, uygulamanın arka plana düşmesi). Hepsi
# saniyeler içinde teşhis edilebiliyordu. Bu betik o listeyi otomatikleştiriyor.
#
# Mutasyon yok — düzeltmesi gereken bir şey varsa **komutu basar, kendisi uygulamaz**.
# Ekran zaman aşımı, Wi-Fi'ı açmak, uygulamayı öne almak: kararı kullanıcı verir.
#
# Kullanım: scripts/precheck.sh
set -u

PKG="${PKG:-com.nibbl4.proxcell}"
PORT="${PORT:-1080}"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
PORT_HEX=$(printf '%04X' "$PORT")
WARN=0

ok()   { printf '  OK      %s\n' "$1"; }
warn() { printf '  UYARI   %s\n' "$1"; WARN=$((WARN + 1)); [ -n "${2:-}" ] && printf '          → %s\n' "$2"; }
info() { printf '  bilgi   %s\n' "$1"; }

echo "== Proxcell ortam kontrolü ($(date +%H:%M:%S)) — salt okunur"

# 1. adb
if [ ! -x "$ADB" ]; then
  warn "adb bulunamadı: $ADB" "Android SDK platform-tools yolunu ADB= ile ver"
  exit 1
fi
DEV=$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1}' | head -1)
if [ -z "$DEV" ]; then
  warn "telefon adb'de görünmüyor" "kabloyu çıkar-tak, telefondaki USB hata ayıklama iznini onayla"
  exit 1
fi
ok "adb cihaz: $DEV"

DUMP_CONN=$("$ADB" shell dumpsys connectivity 2>/dev/null)
DUMP_P2P=$("$ADB" shell dumpsys wifip2p 2>/dev/null)

# 2. Hücresel veri gerçekten çalışıyor mu. Ölü hücreselle ölçüme girmek iki oturum yedi;
# belirti yanıltıcı (proxy her hedefte REP 0x03/0x04 veriyor, suçsuz olduğu halde).
CELL=$(printf '%s\n' "$DUMP_CONN" | grep 'NetworkAgentInfo' | grep 'MOBILE' | head -1)
if [ -z "$CELL" ]; then
  warn "hücresel ağ hiç yok" "mobil veriyi aç; ölüyse telefonu yeniden başlat (uçak modu turu durumu kötüleştiriyor)"
elif printf '%s' "$CELL" | grep -q 'IS_VALIDATED'; then
  ok "hücresel: $(printf '%s' "$CELL" | sed -n 's/.*ni{\([^}]*\)}.*/\1/p') VALIDATED"
else
  warn "hücresel var ama VALIDATED değil" "ölçüme girme; telefonu yeniden başlatmak en hızlı çözüm"
fi
RMNET=$("$ADB" shell ip -4 addr show 2>/dev/null | awk '/^[0-9]+: rmnet/{gsub(":","",$2); i=$2} /inet /{if(i){print i" "$2; i=""}}' | head -1)
[ -n "$RMNET" ] && info "hücresel arayüz: $RMNET"

# 3. Wi-Fi radyosu. Kapalıysa P2P grubu BUSY ile kurulamıyor ve belirti yanıltıcı:
# ekranda "Grup kurulamadı: BUSY", logcat'te sessiz AUTO fallback.
if "$ADB" shell cmd wifi status 2>/dev/null | grep -q 'Wifi is enabled'; then
  ok "Wi-Fi radyosu açık"
else
  warn "Wi-Fi radyosu kapalı — P2P grubu kurulamaz" "adb shell svc wifi enable   (kararı sen ver)"
fi

# 4. P2P grubu + grup adresi
P2P_STATE=$(printf '%s\n' "$DUMP_P2P" | awk -F= '/curState=/{print $2; exit}')
GROUP_IP=$("$ADB" shell ip -4 addr show 2>/dev/null | awk '/inet 192\.168\.49\./{print $2; exit}')
if [ -n "$GROUP_IP" ]; then
  ok "P2P grubu ayakta, grup adresi $GROUP_IP (${P2P_STATE:-?})"
else
  info "P2P grubu yok (${P2P_STATE:-?}) — uygulamada Başlat'a basılmadıysa normal"
fi

# 5. Dinleyici. `adb shell ss` bu cihazda netlink soketini açamıyor; /proc okunabiliyor.
# Port $PORT = hex $PORT_HEX, st 0A = LISTEN, 01 = ESTABLISHED.
LISTEN=$("$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
  awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="0A") n++} END {print n+0}')
EST=$("$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
  awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="01") n++} END {print n+0}')
if [ "$LISTEN" -ge 1 ]; then
  ok "proxy dinliyor :$PORT (açık tünel: $EST)"
else
  info "proxy :$PORT dinlemiyor — uygulamada Başlat'a basılmadıysa normal"
fi

# 6. Ön planda ne var. "Ping geçiyor + dinleyici açık + logcat sessiz" üçlüsünün sebebi
# bu: uygulama arka plana düşünce sistem donduruyor ve accept() duruyor. Ön plan servisi
# Aşama 4'ün konusu; o gelene kadar ölçüm uygulama öndeyken yapılmalı.
TOP=$("$ADB" shell dumpsys activity activities 2>/dev/null |
  sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ ]*\).*/\1/p' | head -1)
case "$TOP" in
  "$PKG"/*) ok "ön planda Proxcell ($TOP)" ;;
  *incallui*) warn "ön planda arama ekranı ($TOP)" "aramayı bitir — incallui aralıklarla öne geçip uygulamayı arka plana atıyor" ;;
  "") info "ön plan okunamadı" ;;
  *) warn "ön planda başka uygulama var: $TOP" "ölçüm öncesi: adb shell am start -n $PKG/.MainActivity   (force-stop DEĞİL, sayaçları kaybedersin)" ;;
esac

# 7. Ekran zaman aşımı — yalnızca bilgi. Değiştirmek kullanıcının kararı.
SOT=$("$ADB" shell settings get system screen_off_timeout 2>/dev/null | tr -d '\r')
if [ -n "$SOT" ] && [ "$SOT" -lt 600000 ] 2>/dev/null; then
  info "ekran zaman aşımı ${SOT}ms — uzun ölçümde ekran kapanır (öneri: 1800000, kararı sen ver)"
else
  info "ekran zaman aşımı ${SOT:-?}ms"
fi

# 8. Hücresel ağ isteği sızıntısı: canlı istek sayısı. Yalnız 'Network Requests' bölümü
# okunuyor — grep olay günlüğünü de sayıp yanıltıyor.
REQ=$(printf '%s\n' "$DUMP_CONN" | sed -n '/^Network Requests:/,/^Network Offers:/p' |
  grep -c "RequestorPkg: $PKG")
if [ "$REQ" -le 1 ]; then
  info "Proxcell'in canlı ağ isteği: $REQ (start/stop dengeli)"
else
  warn "Proxcell'in canlı ağ isteği: $REQ — start/stop dengesiz, UID başına 100 sınırı var" \
    "uygulamayı kapat-aç; kalıcıysa CellularBinder.start/stop eşleşmesine bak"
fi

# 9. Güç politikası — **salt okunur.** Aşama 4 / Adım 3 ile ölçümün ortasında tünelin
# kendiliğinden kapanması mümkün hale geldi; hangi eşiklerin yürürlükte olduğunu bilmeden
# ölçüme girmek "proxy öldü" diye yanlış teşhise götürür. Prefs yalnız debuggable
# derlemede `run-as` ile okunabiliyor.
PREFS=$("$ADB" shell run-as "$PKG" cat shared_prefs/proxcell.xml 2>/dev/null)
if [ -z "$PREFS" ]; then
  info "güç ayarları okunamadı (release APK?) — ekrandan doğrula"
else
  pref_int() { printf '%s' "$PREFS" | sed -n "s/.*name=\"$1\" value=\"\([0-9]*\)\".*/\1/p"; }
  IDLE=$(pref_int idleShutdownMinutes); IDLE="${IDLE:-15}"
  BWARN=$(pref_int batteryWarnPercent); BWARN="${BWARN:-20}"
  BSTOP=$(pref_int batteryStopPercent); BSTOP="${BSTOP:-10}"
  if [ "$IDLE" = "0" ]; then
    info "boşta kapanma: kapalı — uzun ölçüm kesilmez"
  else
    info "boşta kapanma: $IDLE dk — trafik üretmeyen ölçüm bu sürede kesilir (scripts/soaktest.sh doğruluyor)"
  fi
  # Pil eşiği ölçümün ortasında ateşlerse tünel kapanıyor ve sebebi logcat'te `[power]`.
  LVL=$("$ADB" shell dumpsys battery 2>/dev/null | awk '/^  level:/{print $2}')
  if [ -n "$LVL" ] && [ "$BSTOP" != "0" ] && [ "$LVL" -le $((BSTOP + 10)) ] 2>/dev/null; then
    warn "pil %$LVL, kapanma eşiği %$BSTOP — ölçüm ortasında tünel kapanabilir" \
      "şarja tak (şarjda ve pil düşmüyorsa kural askıya alınıyor) ya da eşiği düşür"
  else
    info "pil %${LVL:-?} · uyarı %$BWARN · kapanma %$BSTOP"
  fi
fi

echo
if [ "$WARN" -eq 0 ]; then
  echo "== hazır: $WARN uyarı"
else
  echo "== $WARN uyarı var — ölçüme girmeden önce yukarıdaki önerilere bak"
fi
exit 0
