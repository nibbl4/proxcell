#!/bin/bash
# Proxcell — boşta zaman aşımının ölçüm enstrümanı (Aşama 3 / Adım 0).
#
# NE ÖLÇÜYOR: sessiz bir tünel kaç saniyede toplanıyor. Ölçülen borç şuydu — trafik
# bittikten 60 sn sonra 20 tünel hâlâ açıktı (tarayıcı keep-alive'ı, rölede soTimeout=0),
# yani bağlantı tavanının bir kısmı oturum boyunca doluydu.
#
# NEDEN USB ÜZERİNDEN: `adb forward` ile Mac kendi ağında kalıyor, yani pencere dakikalarca
# sürebilir ve bu oturum kopmaz. Tarayıcıyla ölçmek Mac'i grupta tutmayı gerektirirdi.
#
# NASIL: python3 SOCKS5 el sıkışması yapıp tünelleri açıyor, her birinde gerçek bir TLS +
# GET turu koşuyor (tarayıcı keep-alive'ının taklidi), sonra susuyor; her tünelin kapanma
# anını saniyesiyle basıyor. Isıtma şart: ölçüldü ki hiç bayt taşımamış tünel bu operatörde
# hedef ne olursa olsun ~15 sn'de kopuyor, yani süpürücüyü hiç test etmiyor. Telefon tarafı logcat'ten doğrulanıyor: kapatma bizim süpürücümüzden mi geldi
# (`boşta kapatıldı` + closedIdle sayacı) yoksa karşı uçtan mı.
#
# Kullanım: scripts/idletest.sh <bekleme_saniye> [tünel=5] [hedef=example.com:443]
set -u

WAIT="${1:?bekleme saniyesi gerekli}"
TUNNELS="${2:-5}"
TARGET="${3:-example.com:443}"
PORT="${PORT:-1080}"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
LOG=/tmp/proxcell-idle.log
SAMPLES=/tmp/proxcell-idle.samples

[ -x "$ADB" ] || { echo "adb bulunamadı: $ADB" >&2; exit 1; }
PORT_HEX=$(printf '%04X' "$PORT")
est_count() {
  "$ADB" shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null |
    awk -v p="$PORT_HEX" '{split($2,a,":"); if (a[2]==p && $4=="01") n++} END {print n+0}'
}

LOGCAT_PID=""; SAMPLER_PID=""; AWAKE_PID=""
cleanup() {
  [ -n "$SAMPLER_PID" ] && kill "$SAMPLER_PID" 2>/dev/null
  [ -n "$AWAKE_PID" ] && kill "$AWAKE_PID" 2>/dev/null
  [ -n "$LOGCAT_PID" ] && kill "$LOGCAT_PID" 2>/dev/null
  "$ADB" forward --remove "tcp:$PORT" >/dev/null 2>&1
}
trap cleanup EXIT

# Ekran kapanırsa sistem uygulamayı donduruyor: accept() duruyor, süpürücünün 5 sn'lik tiki
# duruyor, ölçüm çöpe gidiyor (belirti: logcat tamamen sessiz, hiçbir bağlantı ulaşmıyor).
# Ön plan servisi Aşama 4'ün konusu; o gelene kadar pencere boyunca cihaz ayık tutuluyor.
# KEYCODE_WAKEUP kullanıcı etkinliği sayılıyor, yani zaman aşımı sayacı sıfırlanıyor —
# **hiçbir sistem ayarı değiştirilmiyor**, ne screen_off_timeout ne 'stay awake'.
"$ADB" shell input keyevent KEYCODE_WAKEUP
( while :; do sleep 15; "$ADB" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1; done ) &
AWAKE_PID=$!

"$ADB" forward "tcp:$PORT" "tcp:$PORT" >/dev/null || { echo "adb forward kurulamadı" >&2; exit 1; }
TOP=$("$ADB" shell dumpsys activity activities 2>/dev/null |
  sed -n 's/.*topResumedActivity=ActivityRecord{[^ ]* [^ ]* \([^ ]*\).*/\1/p' | head -1)
case "$TOP" in
  com.nibbl4.proxcell/*) : ;;
  *) echo "UYARI ön planda Proxcell yok ($TOP) — ölçüm geçersiz olur, accept() donuyor" >&2 ;;
esac
"$ADB" logcat -c
"$ADB" logcat -s Proxcell:V > "$LOG" 2>&1 &
LOGCAT_PID=$!
: > "$SAMPLES"
( while :; do echo "$(date +%H:%M:%S) est=$(est_count)" >> "$SAMPLES"; sleep 5; done ) &
SAMPLER_PID=$!

echo "idletest: $TUNNELS sessiz tünel → $TARGET, ${WAIT}s bekleme (Mac çevrimiçi kalıyor)"
python3 - "$TUNNELS" "$TARGET" "$WAIT" "$PORT" <<'PYSRC'
import select, socket, ssl, struct, sys, time

count, target, wait, port = int(sys.argv[1]), sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
host, dport = target.rsplit(":", 1)
dport = int(dport)
ctx = ssl.create_default_context()

def open_tunnel():
    """SOCKS5 el sikis -> TLS -> bir GET -> govdeyi bosalt. Donuste tunel BOSTA."""
    s = socket.create_connection(("127.0.0.1", port), timeout=20)
    s.sendall(b"\x05\x01\x00")                       # VER | NMETHODS | no-auth
    if s.recv(2) != b"\x05\x00":
        raise RuntimeError("no-auth reddedildi")
    name = host.encode()
    s.sendall(b"\x05\x01\x00\x03" + bytes([len(name)]) + name + struct.pack("!H", dport))
    reply = s.recv(10)
    if len(reply) < 2 or reply[1] != 0:
        raise RuntimeError("REP 0x%02X" % (reply[1] if len(reply) > 1 else 255))

    # NEDEN TLS + GET: olculdu (01.10) ki bu operatorde **hic bayt tasimamis** tunel hedef
    # ne olursa olsun ~15 sn'de kopuyor (example.com 15.7s, Cloudflare 15.0s, tcpbin 15.3s),
    # yani ham bir tunel bizim supurucumuzu hic test etmiyor. Toplanmasi gereken gercek borc
    # zaten veri tasimis tarayici keep-alive baglantisi; bu yuzden tunel gercek bir istekle
    # isitiliyor, sonra susuyor.
    if dport == 443:
        s = ctx.wrap_socket(s, server_hostname=host)
    s.sendall(
        b"GET / HTTP/1.1\r\nHost: " + name + b"\r\nConnection: keep-alive\r\n"
        b"User-Agent: proxcell-idletest\r\nAccept: */*\r\n\r\n"
    )
    # Govdeyi bosalt: okunmamis bayt birakmak bosta olcumunu bozar (select hemen uyanir).
    s.settimeout(3.0)
    got = 0
    try:
        while True:
            chunk = s.recv(65536)
            if not chunk:
                raise RuntimeError("cevap ortasinda kapandi")
            got += len(chunk)
    except (socket.timeout, TimeoutError):
        pass
    s.settimeout(None)
    if got == 0:
        raise RuntimeError("cevap gelmedi")
    return s, got

live = {}
for i in range(count):
    try:
        s, got = open_tunnel()
        live[s] = i
        print("  acildi #%d (cevap %d bayt, simdi bosta)" % (i, got), flush=True)
    except Exception as e:
        print("  ACILAMADI #%d: %s" % (i, e), flush=True)

# Bosta saati tuneller isindiktan SONRA basliyor: telefondaki lastActivity de son baytta
# duruyor, yani iki saat ayni ani gosteriyor.
started = time.time()
deadline = started + wait + 45
closed = []
while live and time.time() < deadline:
    ready, _, _ = select.select(list(live), [], [], 2.0)
    for s in ready:
        try:
            data = s.recv(4096)
        except OSError:
            data = b""
        if not data:
            elapsed = time.time() - started
            closed.append((live[s], elapsed))
            print("  KAPANDI #%d t=%.1fs" % (live[s], elapsed), flush=True)
            del live[s]
            s.close()
        else:
            print("  veri geldi #%d (%d bayt) - bosta saati sifirlandi" % (live[s], len(data)), flush=True)

print()
if closed:
    times = [t for _, t in closed]
    print("kapanan: %d/%d   ilk=%.1fs  son=%.1fs" % (len(closed), count, min(times), max(times)))
else:
    print("kapanan: 0/%d - hicbir tunel toplanmadi" % count)
if live:
    print("hala acik: %d (bekleme penceresi %ds + 45s pay doldu)" % (len(live), wait))
for s in live:
    s.close()
PYSRC

sleep 2
echo
echo "### telefon tarafı doğrulaması"
echo "-- boşta kapatma satırları (bizim süpürücümüz):"
grep 'boşta' "$LOG" | tail -10
echo "-- bizim süpürücümüz DIŞINDAKİ kapanışlar (karşı uç / operatör kapattıysa burada):"
grep 'kapandı' "$LOG" | grep -v '(boşta' | tail -10
echo "-- son [stats]:"
grep '\[stats\]' "$LOG" | tail -2
echo "-- OS tarafı soket sayımı (ilk ve son örnek):"
head -1 "$SAMPLES"; tail -1 "$SAMPLES"
echo
echo "logcat: $LOG   örnekler: $SAMPLES"
echo "### bitti"
