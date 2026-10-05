#!/bin/bash
# Proxcell — Mac tarafı ağ yardımcıları. Betiklerden `source` edilir, tek başına koşmaz.
#
# NEDEN VAR: Mac Proxcell grubuna katıldığı anda internetini kaybediyor (grupta upstream
# yok) ve test bitince eski ağa dönmek zorunda. Aşama 2'de bu geri dönüş **sessizce
# başarısız oluyordu** ve kullanıcı Wi-Fi'ı elle bağlamak zorunda kalıyordu. İki sebep:
#
#   1. Eski ağın SSID'si `ipconfig getsummary en0`'dan okunuyordu; macOS 15 (Darwin 24)
#      SSID'yi gizliyor, yani değişkene **`<redacted>` dizesinin kendisi** yazılıyordu ve
#      geri dönüş `networksetup -setairportnetwork en0 "<redacted>"` çağırıyordu.
#      `networksetup -getairportnetwork` da çalışmıyor ("You are not associated with an
#      AirPort network"). Çözüm: SSID okunmuyor, `scripts/macnet.conf`'tan geliyor.
#   2. Her geri dönüş komutunun çıktısı `>/dev/null 2>&1` ile yutuluyordu, yani hata hiç
#      görünmüyordu. Burada hiçbir hata yutulmuyor.
#
# Bu dosyayı kullanan betikler: netfix.sh, mactest.sh, browsetest.sh.

MACNET_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# P2P grubunun SSID'si — P2pGroupManager'ın ürettiği ad.
GROUP_SSID="${GROUP_SSID:-DIRECT-px-Proxcell}"
GROUP_SUBNET='192\.168\.49\.'

# Wi-Fi arayüzü ve `networksetup`'ın servis adı ayrı şeyler: ilki `en0`, ikincisi "Wi-Fi".
# Proxy komutları servis adını, airport komutları cihazı istiyor.
WIFI_DEV="${WIFI_DEV:-$(networksetup -listallhardwareports |
  awk '/^Hardware Port: Wi-Fi$/{getline; print $2; exit}')}"
WIFI_DEV="${WIFI_DEV:-en0}"
WIFI_SERVICE="${WIFI_SERVICE:-Wi-Fi}"

# Ev ağının SSID'si. Okunamadığı için yazılı olmak zorunda.
if [ -z "${HOME_SSID:-}" ]; then
  if [ -f "$MACNET_DIR/macnet.conf" ]; then
    # shellcheck disable=SC1090,SC1091
    . "$MACNET_DIR/macnet.conf"
  fi
fi
if [ -z "${HOME_SSID:-}" ]; then
  echo "macnet: HOME_SSID yok. scripts/macnet.conf oluştur (örnek: macnet.conf.example)" >&2
  echo "        SSID terminalden okunamıyor (macOS 15 gizliyor), bu yüzden yazılı olmak zorunda." >&2
  return 1 2>/dev/null || exit 1
fi

mac_gateway() { route -n get default 2>/dev/null | awk '/gateway:/{print $2; exit}'; }
mac_group_ip() { ifconfig "$WIFI_DEV" | awk "/inet $GROUP_SUBNET/{print \$2; exit}"; }

# Gerçekten EVE dönene kadar bekle. Dönüş: 0 = ev ağındayız.
#
# "Varsayılan rota var mı" YETMİYOR — ölçüldü (01.10): P2P grubu da bir varsayılan rota
# veriyor (gw 192.168.49.1), upstream'i olmadığı halde. Yalnız rotaya bakan bir kontrol
# Mac grupta otururken "AG GERI DONDU" diyordu, yani tam da bu betiğin önlemek için var
# olduğu arızayı doğrulanmış sayıyordu. Koşul çift: grup IP'si gitmiş OLACAK ve rota
# gelmiş olacak.
mac_at_home() { [ -z "$(mac_group_ip)" ] && [ -n "$(mac_gateway)" ]; }

mac_wait_home() {
  local limit="${1:-20}" i
  for ((i = 0; i < limit; i++)); do
    mac_at_home && return 0
    sleep 1
  done
  mac_at_home
}

# Gruba katıl. Parola her start()'ta değişiyor, telefon ekranından okunuyor.
# Tarama bayatsa "Could not find network" gelir; birkaç deneme yetiyor.
mac_join_group() {
  local pass="${1:?parola gerekli}" try out ip i
  for try in 1 2 3 4 5; do
    out=$(networksetup -setairportnetwork "$WIFI_DEV" "$GROUP_SSID" "$pass" 2>&1)
    case "$out" in
      *"Could not find"*) echo "macnet: tarama bayat ($try/5), tekrar"; sleep 4; continue ;;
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
    echo "macnet: gruba katılamadı (IP alınamadı) — parola doğru mu, grup ayakta mı?" >&2
    return 1
  fi
  echo "macnet: grupta, mac ip=$ip"
}

# Eski hale dön. **İdempotent**: ağ zaten normalken çağrılması zararsız.
# Hiçbir hata yutulmaz; her adım sonucunu basar.
# Açık kalan bir sistem proxy'si makineyi proxy yokken internetsiz bırakıyor ve belirti
# yanıltıcı: Wi-Fi bağlı, rota var, hiçbir sayfa açılmıyor. Üç alanın hepsi temizlenmek
# zorunda — browsetest.sh SOCKS'ın yanına HTTP/HTTPS alanlarını da yazıyor (Firefox sistem
# SOCKS'ını devralmıyor, sistem HTTP'sini devralıyor; 05.10'da ölçüldü).
mac_proxy_off() {
  local get="$1" set="$2" label="$3"
  if [ "$(networksetup "$get" "$WIFI_SERVICE" | awk '/^Enabled:/{print $2}')" = "Yes" ]; then
    networksetup "$set" "$WIFI_SERVICE" off
    echo "macnet: sistem $label kapatıldı"
  fi
}

mac_restore() {
  local rc gw

  # 1) Sistem proxy alanları: SOCKS + HTTP + HTTPS.
  mac_proxy_off -getsocksfirewallproxy -setsocksfirewallproxystate "SOCKS'ı"
  mac_proxy_off -getwebproxy           -setwebproxystate           "HTTP proxy'si"
  mac_proxy_off -getsecurewebproxy     -setsecurewebproxystate     "HTTPS proxy'si"

  # 2) Grup SSID'sini tercih edilen ağlardan sil. `-setairportnetwork` SSID'yi listenin
  # BAŞINA ekliyor: silinmezse telefon grubu her açıldığında Mac kendiliğinden katılır.
  if networksetup -listpreferredwirelessnetworks "$WIFI_DEV" |
       grep -qE "^[[:space:]]*${GROUP_SSID}[[:space:]]*$"; then
    networksetup -removepreferredwirelessnetwork "$WIFI_DEV" "$GROUP_SSID"
    rc=$?
    [ "$rc" -ne 0 ] && echo "macnet: UYARI tercih listesinden silinemedi (rc=$rc) — yönetici izni gerekebilir" >&2
  fi

  # 3) Zaten ev ağındaysak (grup IP'si yok + rota var) dokunma: idempotans.
  if mac_at_home; then
    echo "AG GERI DONDU (gw=$(mac_gateway), zaten ev ağındaydı)"
    return 0
  fi

  # 4) Kendiliğinden katılmayı bekle. **Ölçüldü (01.10): asıl çalışan yol bu.** Grup SSID'si
  # tercih listesinden silinir silinmez macOS bilinen en iyi ağa kendi katılıyor; aşağıdaki
  # açık katılma komutu ise bu makinede `Error: -3900` ile başarısız oluyor (parolasız
  # çağrı keychain'den alamıyor). Eski sürümde iki hata da yutulduğu için bu görünmüyordu.
  if mac_wait_home 12; then
    echo "AG GERI DONDU (gw=$(mac_gateway), kendiliğinden)"
    return 0
  fi

  # 5) Olmadıysa açık katılma — bu makinede genelde başarısız ama başka ortamda çalışır.
  networksetup -setairportnetwork "$WIFI_DEV" "$HOME_SSID" || \
    echo "macnet: '$HOME_SSID'e açık katılma başarısız (beklenen), radyo döngüsüne geçiliyor" >&2
  if mac_wait_home 15; then
    echo "AG GERI DONDU (gw=$(mac_gateway))"
    return 0
  fi

  # 6) Son çare: radyoyu kapat/aç. macOS bilinen en iyi ağa kendi katılır — SSID bilgisi
  # gerekmez, yani 1. sebebin (okunamayan SSID) hiç etkilemediği yol bu.
  echo "macnet: rota gelmedi, Wi-Fi radyosu kapatılıp açılıyor"
  networksetup -setairportpower "$WIFI_DEV" off
  sleep 3
  networksetup -setairportpower "$WIFI_DEV" on
  if mac_wait_home 25; then
    echo "AG GERI DONDU (gw=$(mac_gateway), radyo döngüsüyle)"
    return 0
  fi

  echo "AG GERI DONEMEDI — scripts/netfix.sh ile tekrar dene" >&2
  return 1
}

# Betik ölse bile ağı geri getiren kopmuş bekçi.
#
# `trap restore EXIT` SIGKILL'de ve kabuk kopmalarında çalışmıyor; Mac grupta olduğu sürece
# bu makineden hiçbir şey çıkmadığı için tam o anda kopma riski en yüksek. Bekçi ayrı bir
# süreç: parent ölse bile süresi dolunca netfix.sh koşuyor.
mac_guard() {
  local deadline="${1:?saniye gerekli}"
  nohup bash -c "sleep $deadline; exec '$MACNET_DIR/netfix.sh'" \
    >>"${MACNET_GUARD_LOG:-/tmp/proxcell-guard.log}" 2>&1 &
  MAC_GUARD_PID=$!
  echo "macnet: bekçi kuruldu (${deadline}s, pid $MAC_GUARD_PID)"
}

mac_guard_off() {
  [ -n "${MAC_GUARD_PID:-}" ] && kill "$MAC_GUARD_PID" 2>/dev/null
  MAC_GUARD_PID=""
}
