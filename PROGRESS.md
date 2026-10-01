# Proxcell — İlerleme

> Bu dosya "neredeyiz" sorusunun tek cevabı. Mimari ve kararlar için `ARCHITECTURE.md`.
> Her adım tamamlandığında güncellenir. Kural (ARCHITECTURE.md §11): her oturumda tek aşama.

**Şu an:** Aşama 2 — en basit proxy. Adım 0–3 tamamlandı. **Adım 4'ün ölçümü alındı:**
Safari'de ve Chrome'da sayfa açılıyor, tepe eşzamanlı bağlantı **51**, tavan ölçümden
**128** olarak sabitlendi. Kalan tek iş: tavanın ret yolunun (`REP 0x01`) doğrulanması.

---

## Sıradaki oturum — buradan devam

Adım 4'ün kodu yazıldı, ölçümü alındı, tavanı 128'e çekildi ve **derlendi ama cihaza
kurulamadı**: telefon oturumun sonunda adb'den düştü (`adb devices` boş). Kalan iş
bir doğrulama, kod yazmak değil.

1. **Telefonu adb'ye geri bağla.** `adb devices` cihazı göstermeli; göstermezse kabloyu
   çıkar-tak ve telefondaki USB hata ayıklama iznini onayla.
2. **Tavan 128'lik derlemeyi kur:**
   `adb install -r build/app/outputs/flutter-apk/app-debug.apk`
   (depodaki kod zaten `MAX_CONNECTIONS = 128`; gerekirse `flutter build apk --debug`)
3. **Uygulamayı aç, Başlat'a bas, parolayı ekrandan oku.**
   `adb exec-out screencap -p > /tmp/s.png`. Logcat `SOCKS5 dinliyor: … (tavan 128)`
   demeli. **Uygulama ön planda kalmalı** — arka plana düşerse `accept()` donuyor
   (aşağıdaki "uygulama arka plana düşünce" bulgusu).
4. **Regresyon:** `scripts/mactest.sh <parola>` → üç satır da geçmeli, çıkış IP'si
   telefonun hücresel IP'si.
5. **Ret yolunu tetikle** — tavan ateş etmeden yazılmış kod doğrulanmış sayılmaz.
   Harici servise bağımlı olmayan yol, operatörün PEP'inden yararlanıyor (her SYN
   cevaplanıyor, bağlantı ~7 sn asılı kalıyor — "operatör her TCP SYN'i cevaplıyor"):

   ```
   scripts/mactest.sh <parola> 'for i in $(seq 1 170); do
       curl -s -o /dev/null -m 20 -x "$P" http://192.0.2.1/ -w "%{exitcode} " &
     done; wait; echo'
   ```

   Beklenen: logcat'te `[cN] … tavan dolu (128) — REP 0x01` satırları ve `[stats]`
   içinde `redCap` sıfırdan büyük, `peakLive` 128'de sabit. curl tarafında fazladan
   açılanlar SOCKS hatası (`exitcode 97`) dönmeli.
6. **Sızıntı kontrolü:** fan-out bittikten sonra `scripts/mactest.sh <parola>` tekrar
   geçmeli (tavan sayacı sızdırmıyor, `live` 0'a dönmüş olmalı).
7. **Kapat:** PROGRESS.md'de Adım 4 kutusunu `[x]` yap, `docs/asama-2-plan.md`'nin
   Adım 4 bölümüne ret yolu ölçümünü ekle, commit.
8. **Ekran zaman aşımını geri al** — test için 1800000 ms yapıldı:
   `adb shell settings put system screen_off_timeout 30000`

Sonra **Adım 5** (hata yolları). Not: planın dört testinden ikisi bu operatörde
geçersiz (PEP her SYN'i cevaplıyor) ve ikisi Adım 1–3'te bedavaya geçti — Adım 5
yeniden tasarlanmalı, ayrıntı aşağıdaki PEP bölümünde.

Açık kalan, Adım 4'ün kapsamı dışındaki iki soru:

- **Firefox hiçbir sayfa açmıyor.** Şüpheli `network.proxy.socks_remote_dns` + DoH.
  Doğrulanmadı; §6'nın istemci tablosuna aday.
- **Hız 645 KB/s → 108–119 KB/s.** Sinyal de 5G'den `rsrp=-108` LTE'ye düşmüş.
  Radyo açıklaması güçlü ama kontrollü karşılaştırma yapılamadı (cihazda `curl` yok).

---

## Aşama 1 — P2P grubu  [6/6] ✅ TAMAMLANDI

Hedef: Butona bas, Wi-Fi Direct grubu kurulsun, SSID + parola ekranda görünsün,
MacBook o ağa bağlansın. **İnternet gelmeyecek — gelmemeli.**

- [x] **Adım 0** — İskelet + PROGRESS.md + git
- [x] **Adım 1** — Manifest izinleri + minSdk 33 · `flutter build apk --debug` ✓,
      birleştirilmiş manifest doğrulandı: minSdk 33 / targetSdk 36 /
      `neverForLocation` yerinde / `ACCESS_FINE_LOCATION` yok (§4.5)
- [x] **Adım 2** — Köprü iskeleti (MethodChannel + EventChannel, P2P yok)
      · **doğrulandı: test device (test device model, Android 16) / 29.09**
      · Komut yönü: logcat `stop()` → `start()` → 1.5s → `sahte grup ayakta`
      · Durum yönü: ekran IDLE → STARTING → ACTIVE, ara durumda buton devre dışı
- [x] **Adım 3** — Gerçek P2P grubu (`P2pGroupManager`)
      · **doğrulandı: test device / 29.09**
      · Grup kuruldu, `dumpsys wifip2p` teyit etti, SSID + owner arayüze ulaştı
      · Durdurma: `grup kaldırıldı` → `groupFormed: false`
      · Eski grup temizliği: grup ayaktayken 2. kez Başlat → önceki kaldırıldı,
        yenisi BUSY almadan kuruldu
- [x] **Adım 4** — İzin akışı + kontrol ekranı
      · **doğrulandı: test device / 29.09, temiz kurulumdan**
      · İzin ekranı → sistem diyaloğu → onay → kontrol ekranı, otomatik geçiş
      · İlk açılışta doğru şekilde "izin ver" gösterdi, "ayarlara git" değil
      · Başlat → SSID, parola, telefon adresi, band ekranda
- [x] **Yeniden adlandırma** (netshare → proxcell) · **doğrulandı: test device / 29.09**
      · Eski paket kaldırıldı, `com.nibbl4.proxcell` kuruldu
      · Grup `DIRECT-px-Proxcell` adıyla 5 GHz'de kuruldu (5220 MHz), log etiketi `Proxcell`
- [x] **Adım 5** — Gerçek cihaz doğrulaması · **29.09, test device ↔ MacBook**
      · MacBook ağa bağlandı, telefonun DHCP'si `192.168.49.94` verdi
      · Varsayılan rota `192.168.49.1`, ping 4/4 kayıpsız (ort. 19 ms)
      · **İnternet gelmedi (http 000) — Aşama 1'in doğru sonucu**
      · Telefon tarafı: `numConnectedClients` 0→1, komşu tablosunda
        `192.168.49.94` REACHABLE görünüyor

### Ölçümler (Adım 5'te doldurulacak)

| Ne | Değer |
| --- | --- |
| Grup hangi band ile kuruldu | **5 GHz** — AUTO'ya düşmedi, fallback hiç devreye girmedi |
| Kanal frekansı | 5785 / 5805 MHz (iki ayrı oturum) |
| `groupOwnerAddress` | **192.168.49.1** — ölçüldü, varsayılmadı |
| P2P arayüzü | `p2p-wlan0-0` — Aşama 2'de proxy'nin bind hedefi |
| Grup kurulma süresi | ~345 ms (`durationTakenToConnectMillis`) |
| MacBook'a verilen IP | **192.168.49.94** (/24, gateway 192.168.49.1) |
| Telefona ping | 4/4, kayıpsız, ort. **19 ms** (min 7.3 / maks 42.6) |
| İnternet (Aşama 1'de olmamalı) | Gelmedi — `curl` http 000 ✅ |
| Ekran kapanınca grup ne kadar yaşıyor | — (Aşama 4'ün konusu) |

### Engeller

_(yok)_

### Açık iş

_(yok)_

### MacBook test notları (Aşama 2'de öğrenildi)

> **Test koşucusu depoda: [scripts/mactest.sh](scripts/mactest.sh).**
> `scripts/mactest.sh <parola>` duman testini koşar (HTTP + HTTPS + çıkış IP'si),
> `scripts/mactest.sh <parola> 'komutlar'` kendi komutlarını koşar — ikisi de
> katıl → ölç → eski ağa dön kalıbında, `$P` değişkeni `socks5h://192.168.49.1:1080`.
> Parola her `start()`'ta değişiyor, telefon ekranından okunacak.

- **`networksetup -setairportnetwork` SSID'yi tercih edilen ağlar listesinin başına
  ekliyor.** Sonuç: telefonun grubu açıkken Mac kendiliğinden ona katılıp internetini
  kaybediyor — Spotify dahil her şey kopuyor. Test bitince
  `networksetup -removepreferredwirelessnetwork en0 "DIRECT-px-Proxcell"` ile temizlenmeli.
- **Mac gruba bağlıyken bu makineden çıkan her şey internetsiz kalıyor** (the coding assistant
  oturumu dahil). Laptop testleri tek betikte yapılıyor: katıl → ölç → `home-wifi`'e dön.
  Betik `porttest.sh` kalıbında, parolayı parametre alıyor.
- **Grup her `start()`'ta yeni parola üretiyor**, `dumpsys wifip2p` parolayı vermiyor
  (`<empty>`) — ekran görüntüsünden okunuyor.
- **NetShare'den kalan `com.nibbl4.netshare-proxy` LaunchAgent'ı devre dışı bırakıldı**
  (01.10). 30 sn'de bir koşup macOS'un PAC dosyasını yeniden yazıyordu ve SSID kalıbı
  (`DIRECT-NS-*`) büyük/küçük harfe duyarlı olduğu için Aşama 1'in `DIRECT-ns-NetShare`
  SSID'sini yakalayamıyordu: hotspot'tayken PAC'i `DIRECT` yazıyor, yani internet yokken
  proxy'siz bırakıyordu. macOS proxy ayarları da temizlendi (`ProxyAutoConfigEnable: 0`).
  Plist silinmedi: `~/.config/netshare/disabled-backup/`.

### Cihaz notları

- Ekran kapalıyken `adb exec-out screencap` siyah gelir; önce
  `adb shell input keyevent KEYCODE_WAKEUP`, ardından kaydırarak kilit açılıyor (PIN yok).
- Buton koordinatları (1080x2340): **Başlat ve Durdur aynı yerde — `540 2174`.**
  (Eski not `539 2048` / `539 2204` diyordu; 01.10'da ölçüldü, tek koordinat yetiyor.)
- Ekran zaman aşımı test için 30000 → 600000 ms yapıldı. **Test bitince geri alınacak:**
  `adb shell settings put system screen_off_timeout 30000`
- **`adb shell ss` soket sayımı için kullanılamıyor:** "Cannot open netlink socket:
  Permission denied" veriyor ve AF_INET6 wildcard dinleyicimiz listelemeden düşüyor.
  Yerine `/proc/net/tcp6` okunuyor (shell'e açık): port 1080 = hex `0438`, `st` alanı
  `0A` = LISTEN, `01` = ESTABLISHED. `scripts/browsetest.sh` bunu kullanıyor.
- **Wi-Fi radyosu kapalıyken grup `BUSY` ile kurulamıyor** ve belirti yanıltıcı: ekranda
  "Grup kurulamadı: BUSY", logcat'te `5 GHz olmadı (BUSY), AUTO deneniyor` ve AUTO da
  sessizce düşüyor. Teşhis `adb shell cmd wifi status` → `Wifi is disabled`,
  çözüm `adb shell svc wifi enable`.
- `ps -T | grep -c proxcell` **süreç satırını da sayıyor** (`nibbl4.proxcell`); thread
  sayımı için `grep -c 'proxcell-'` gerekiyor.
- Gözlem: uygulama arka plana düşünce (Ayarlar öne geldi) grup ayakta kaldı.
  Aşama 4'ün asıl sınavı ekran kapalı + uzun süre; bu henüz o test değil.

---

## Aşama 2 — En basit proxy  [5/7]

> **Tasarım ayrıntısı `docs/asama-2-plan.md`'de:** SOCKS5 bayt düzeni (RFC 1928), REP kod
> eşlemesi, röle ve yarı kapanma kuralları, istemci davranışları, tuzaklar. Bu dosya
> nerede olduğumuzu, o dosya ne yapacağımızı anlatır.

Tek bağlantı, tek hedef, tünel. Başarı: laptop'ta bir sayfa açılıyor.
**En riskli aşama** — ARCHITECTURE.md §4.4'teki yanlış arayüz problemi burada çıkacak.

Aşama 1'den devralınan zemin:

- Proxy'nin dinleyeceği adres: `192.168.49.1` (`EngineState.ownerAddress`'ten gelir,
  hardcode edilmeyecek — grup her kurulduğunda yeniden okunuyor)
- P2P arayüzü: `p2p-wlan0-0`
- İstemciden telefona TCP yolu açık (ping doğrulandı)

### Kararlar (bu aşamada verildi)

| Soru | Karar |
| --- | --- |
| SOCKS5 portu | **1080** — IANA SOCKS portu. HTTP CONNECT Aşama 3'te ikinci porta gider |
| §10 soru 1: NetShare ne kullanıyor | **Cevaplandı** (MacBook'un ayarlarından okundu): **HTTP proxy, `192.168.49.1:8282`**, üstüne bir PAC dosyası. SOCKS yok. Uyumluluk gerekmiyor — istemci ayarını biz giriyoruz — ama §10 soru 2'yi (PAC gerekli mi) destekliyor: NetShare de PAC yoluna gitmiş |
| Aşama 2'de arayüz | Sadece proxy kartı (adres + port + hücresel hazır mı). Canlı sayaç yok — bayt sayaçları `getState` ile çekilir (§7 "seyrek arayüz güncellemesi") |
| İlk adım | İzole hücresel prob — §4.4 proxy kodundan **önce** ve ondan bağımsız ölçüldü |

- [x] **Adım 0** — `INTERNET` izni + port kararı · **doğrulandı: 01.10**
      · İzin `src/debug/` ve `src/profile/`'dan `src/main/`'e taşındı
      · `aapt2 dump permissions app-release.apk` → `INTERNET` var,
        `ACCESS_FINE_LOCATION` **yok**, `neverForLocation` yerinde (§4.5 bozulmadı)
      · Bu düzeltilmeseydi ilk release build `EACCES` ile patlayıp **tam olarak bir
        §4.4 hatası gibi görünecekti**
- [x] **Adım 1** — `CellularBinder` + geçici §4.4 probu
      · **doğrulandı: test device / 01.10** — ölçümler aşağıda
      · `net/CellularBinder.kt`, `net/DebugCellularProbe.kt` (geçici),
        `engine/ProxcellEngine.kt`, `bridge/DebugProbe.kt` (geçici)
      · `P2pGroupManager` artık `GroupController` değil: `(P2pState) -> Unit` sink
        alıyor, köprüyü tanımıyor. Birleştirme motorda, tek yerde
- [x] **Adım 2a** — Sadece dinle · **doğrulandı: test device ↔ MacBook / 01.10**
      · `net/BlockingSocksServer.kt` + `net/ProxyState.kt`
      · Grup kuruldu → dinliyor: **605 ms**. `BindException` retry'ına hiç gerek olmadı
      · MacBook'tan iki bağlantı kabul edildi (`[c1]`, `[c2]` — `192.168.49.201`)
      · Eş filtresi ret dalı da doğrulandı: `[c3] 127.0.0.1 grup dışından — reddedildi`
      · **Bu adımda bir tasarım kararı ölçümle değişti — aşağıya bak**
- [x] **Adım 2b** — SOCKS5 el sıkışması, her zaman hata cevabı
      · **doğrulandı: test device ↔ MacBook / 01.10** — ölçümler aşağıda
      · `net/Socks5Handshake.kt` (yeni), `BlockingSocksServer.handle()` yeniden yazıldı
      · 54 bağlantı, 51 el sıkışma tamamlandı, 3 hata dalının **her biri tam bir kez**
      · Tek sürpriz yok: ilk derlemede ilk çalıştırmada geçti
- [x] **Adım 3** — Tam tünel · **doğrulandı: test device ↔ MacBook / 01.10**
      · `net/ConnectionRelay.kt` (+ `TrafficCounters`) yeni; `BlockingSocksServer`
        bağlantı başına thread'e geçti, `connectUpstream()` REP eşlemesini yapıyor
      · **`curl -x socks5h://192.168.49.1:1080 https://api.ipify.org` → `203.0.113.62`**
        — Adım 1'de mühürlü soketin ölçülen hücresel public IP'sinin aynısı. Proje tek satırda
      · Sürpriz: operatör her TCP SYN'i cevaplıyor — aşağıdaki PEP bulgusu
- [~] **Adım 4** — Bağlantı tavanı, tarayıcıda sayfa · **ölçüldü, ret yolu doğrulanmadı**
      · Accept döngüsü ve bağlantı başına thread **Adım 3'te geldi**; kalan iş tavan +
        sayaçların kullanılması + tarayıcı doğrulaması
      · **Açık soru:** plan tavanı 64 koyuyor ("bir sayfa ~50 soket"). Adım 2b ölçümü
        bu tahmini aşıyor: macOS sistem SOCKS'ı açıkken **12 saniyede 54 bağlantı**
        geldi ve bunların çoğu Safari değil arka plan uygulamalarıydı (iCloud, Spotify,
        OCSP). Tavan tarayıcıyla birlikte arka planı da karşılamalı — 64 ölçülmeden
        kabul edilmemeli
      · Adım iki tura bölündü: **4a** enstrümantasyon + ateş etmeyen yüksek tavan (256) ile
        gerçek tepeyi ölçer, **4b** tavanı o ölçümden türetip ret yolunu doğrular
      · Kararlar: tavan dolduğunda **`REP 0x01` + kapat** (sessiz kapatma reddedildi —
        tavanın ateş ettiği an teşhise en çok ihtiyaç duyulan andır); keep-alive birikmesi
        görülürse **boşta zaman aşımı Aşama 3'e** yazılır, Adım 4 ölçüm adımı olarak kalır
- [ ] **Adım 5** — Hata yolları (uçak modu, yeniden başlatma, blackhole)
- [ ] **Adım 6** — Durumu arayüze taşı, probu sil, ölçümleri yaz

### Adım 4 ölçümü — tarayıcı penceresi (01.10, test device ↔ MacBook)

`scripts/browsetest.sh` ile: Mac gruba katıldı, sistem SOCKS'ı açıldı, 180 saniye insan
gezinmesi (Safari → Chrome, YouTube dahil), ardından 60 saniye boşta bekleme.

| Ölçüm | Değer |
| --- | --- |
| **Tepe eşzamanlı bağlantı (`peakLive`)** | **51** — tavanın kaynağı |
| Yalnız arka plan gürültüsü (gezinmesiz ilk koşu) | **46** — tarayıcı hiç açılmadan |
| Toplam bağlantı / bu penceredeki tünel | 189 / 105 açıldı, **105 kapandı** |
| Hata, ret, REP kodu | **sıfır** — `redCap=0 redForeign=0`, tek hata satırı yok |
| Taşınan veri | ↓ 15.0 MB / ↑ 1.17 MB |
| Tepe thread sayısı | 91 (tünel başına 2 + accept + stats) |
| OS tarafı soket sayımı (`/proc/net/tcp6`) | tepe 43 ↔ uygulamanın `peak=46`'sı; fark 5 sn'lik örnekleme aralığı |
| Boşta 60 sn sonra `live` | **20** — sıfıra dönmüyor |
| Eşzamanlılık eğrisi | 20 → 46 tırmanış, boşta 20–22'ye oturuyor |

**Tavan kararı: 128.** 51 × 2 = 102, ikinin kuvvetine yuvarlandı. Planın 64'ü **ölçümle
çürüdü**: tarayıcı hiç açılmadan, yalnız arka plan uygulamaları 46 eşzamanlı bağlantı
tutuyor — 64 bir sayfaya pay bırakmazdı. §10 soru "64 ölçülmeden kabul edilmemeli"
**kapandı**.

**Keep-alive birikmesi doğrulandı.** Trafik bittikten 60 saniye sonra 20 tünel hâlâ açık;
tarayıcı bağlantıyı dakikalarca tutuyor ve rölede `soTimeout = 0`. Yani tavanın bir kısmı
oturum boyunca sürekli dolu. **Boşta zaman aşımı Aşama 3'e yazıldı** (§9 zaman aşımı
yönetimini zaten oraya koyuyor); Adım 4'ün cevabı tavanı birikmeyi karşılayacak kadar
yüksek tutmak.

#### İstemci tarafı gözlemleri

| İstemci | Sonuç |
| --- | --- |
| Safari | Sayfa açılıyor — **§9'un başarı ölçütü karşılandı** |
| Chrome | Açılıyor; QUIC'i kapatmak **gerekmedi** |
| **Firefox** | **Hiçbir sayfa açılmadı.** Şüpheli `network.proxy.socks_remote_dns` ve Firefox'un kendi DoH'u: grupta DNS yok, yerel çözümleme yapan istemci tek SOCKS baytı gitmeden ölüyor. §6 tablosuna aday; doğrulanmadı |

#### Hız: radyoya bağlı, proxy'ye değil

Gezinme "çok yavaş" hissettirdi. Kısa tünellerde ölçülen hız **108–119 KB/s**, oysa Adım 3
sabah aynı kod yoluyla **645 KB/s** ölçmüştü. Aradaki fark telefonun radyosunda:

| | Adım 3 (sabah) | Adım 4 (akşam) |
| --- | --- | --- |
| Radyo | 5G | LTE |
| Sinyal | — | `rsrp=-108 rsrq=-13 rssnr=2` — LTE'nin kenarı |
| Ölçülen hız | 645 KB/s | 108–119 KB/s |

Proxy kod yolu değişmedi ve bu pencerede tek bir hata üretmedi. **Doğrulanmadı:** aynı anda
telefonun kendi hücresel hızı ölçülmedi (cihazda `curl` yok), yani radyo açıklaması güçlü
ama kontrollü bir karşılaştırmaya dayanmıyor.

### Bulgu: uygulama arka plana düşünce `accept()` donuyor

Bu oturumda yarım saat yiyen hata. Belirtiler yanıltıcıydı:

- Mac gruba katılıyor, IP alıyor, **ping 3/3 geçiyor** — L3 sağlam
- `nc 192.168.49.1 1080` **TCP seviyesinde zaman aşımına uğruyor**
- Telefonda dinleyici `/proc/net/tcp6`'da `st=0A` ile duruyor, uygulama süreci canlı,
  `proxcell-accept` thread'i `ps -T`'de görünüyor, çökme yok
- Logcat'te **tek satır yok** — bağlantı `accept()`'e hiç ulaşmıyor
- Daha önce kurulmuş bir bağlantı `st=08` (CLOSE_WAIT) ile kuyrukta donup kalıyor

Sebep: `dumpsys activity activities` → ön plandaki uygulama **launcher**. Proxcell arka
plana düşmüş, sistem dondurmuş, accept döngüsü durmuş. Kuyruk dolunca sonraki SYN'ler
sessizce düşürülüyor — bu yüzden *yeni* bağlantılar hiç soket durumu bile üretmiyor.

Uygulama öne getirilir getirilmez accept canlandı: kuyrukta 16 dakikadır bekleyen bağlantı
`[c1]` olarak işlendi, yenisi normal servis aldı.

**Aşama 2 hatası değil, Aşama 2'nin sınırı** — ön plan servisi Aşama 4'ün konusu
(ARCHITECTURE.md §7). Ama imzası not edilmeye değer: *ping geçiyor + dinleyici açık + logcat
sessiz* üçlüsünü bir daha görürsek önce `topResumedActivity`'ye bakılacak, ağ hata
ayıklamasına girilmeyecek.

### Adım 4a — yazılan kod ve cihazda doğrulanan kısmı (01.10)

Değişen: `net/ConnectionRelay.kt` (`TrafficCounters` genişledi), `net/BlockingSocksServer.kt`,
`engine/ProxcellEngine.kt` (tek satır). Yeni: `scripts/browsetest.sh`. `bridge/` ve `lib/`
**hiç açılmadı** — arayüze taşıma Adım 6'nın kalemi.

Sayaçlar: `live` (kabulden kapanışa — **tavanın saydığı şey**), `peakLive` (tepe),
`relaying` (eski `active`), `rejectedCap`, `rejectedForeign`. `live` ile `relaying` ayrı
tutuluyor: farkları el sıkışmada bekleyen bağlantıyı veriyor.

| Doğrulanan | Sonuç |
| --- | --- |
| Dinleyici + tavan logu | `SOCKS5 dinliyor: 192.168.49.1:1080 (tavan 256)` |
| `live` / `peakLive` gauge'ı | 5 sessiz bağlantı → `live=5 peak=5`; el sıkışma zaman aşımından sonra `live=0 peak=5` |
| **Gauge'ın bağımsız kontrolü** | Aynı anda `/proc/net/tcp6`'da **est=5** — OS'un gördüğü sayı uygulamanınkiyle birebir |
| `live` vs `relaying` ayrımı | El sıkışmada bekleyen 5 bağlantıda `relaying=0`. **Eski `active` sayacı bunları hiç görmezdi**, yani tavan onlardan sızardı |
| `[stats]` thread'i | Değer değişmediyse susuyor; `stop()`'ta `[stats] bitti: peak=5 total=0 live=0 redCap=0` |
| Eş filtresi + el sıkışma + REP yolu | Mac'ten gelen bağlantılar servis edildi ve REP yazıldı (aşağıdaki arıza yüzünden `0x04`) |
| Temiz kapanış | `dinleyici kapandı` → `proxy durumu: Stopped`; thread'ler `proxcell-accept` + `proxcell-stats`'e geri çekildi, sızıntı yok |
| `flutter build apk --debug` | Geçiyor |

**Ölçülmeyen (bu oturumda koşulamadı):** tarayıcıda sayfa, gerçek `peakLive`, tavan sayısı,
ret yolunun (`REP 0x01`) tetiklenmesi, keep-alive birikmesi. Hepsi 4a/4b'nin asıl işi.

#### Engel: telefonun hücresel verisi öldü, sonra 2G'ye düştü

Ölçüm tünel gerektiriyor, tünel çalışan hücresel veri gerektiriyor.

| Gözlem | Değer |
| --- | --- |
| Hücresel PDN | `rmnet0` ayakta, `INTERNET` yeteneği ve DNS sunucuları yerinde — ama **`validated: false`** |
| Hücresel gateway'e ping | %100 kayıp: PDN idari olarak ayakta, trafik taşımıyor |
| §4.4 probu | **Mühürlü de mühürsüz de** aynı `UnknownHostException` → telefonun kendisinin interneti yok, proxy suçsuz |
| Proxy'nin raporu | `[c13..c15] reddedildi (REP 0x04): çözümlenemedi` — hata dürüstçe raporlandı |
| Mobil veriyi kapat/aç | PDN yenilendi (netId 131 → 134), veri yine ölü |
| Uçak modu turu | **Durumu kötüleştirdi:** modem `EDGE`'de takıldı (`mLte=Invalid, mNr=Invalid`), sinyal güçlü (`rssi=-73, level 4`), ping 0.7–4 s ya da hiç |
| Şebeke modu / SIM | `preferred_network_mode=26` (doğru), SIM `LOADED` — ayar sorunu değil |

Sonraki oturumun ilk işi: telefonu yeniden başlatıp LTE/NR kaydını geri almak,
`scripts/mactest.sh` ile Adım 3 regresyonunu teyit etmek, sonra `scripts/browsetest.sh`.

**Bedava doğrulama:** veri kapat/aç turu `CellularBinder`'ın iyileşme yolunu bir kez daha
gösterdi — `onLost(131)` → açık soketler kapatıldı → `onAvailable(134)`, uygulama yeniden
başlatılmadan. Plan kuralı 7 (`onLost`'ta unregister **etmeme**) ikinci kez doğrulandı.

### §4.4 ölçümü — hücresel mühürleme (Adım 1)

Prob aynı bağlantıyı iki kez kuruyor: biri **mühürsüz** (varsayılan ağ), biri
`CellularBinder` ile **mühürlü**. Hedef düz-HTTP bir IP yankı servisi, ham soket üzerinden.

| | P2P grubu | STA bir AP'ye bağlı | Aktif ağ | Mühürsüz public IP | Mühürlü public IP |
| --- | --- | --- | --- | --- | --- |
| **A** | kapalı | evet (`home-wifi`) | `wlan0` | `198.51.100.22` | **`203.0.113.62`** |
| **B** | açık | hayır | — | — | — |
| **C** | **açık** | evet (`home-wifi`) | `wlan0` | `198.51.100.22` | **`203.0.113.62`** |
| **D** | ölü | Wi-Fi radyosu kapalı | `rmnet0` | `203.0.113.62` | `203.0.113.62` |

**Sonuç: mühürleme çalışıyor.** A ve C'de iki farklı public IP — mühürsüz soket Wi-Fi'den,
mühürlü soket hücreselden çıkıyor. D'de ikisi aynı: hücresel zaten varsayılanken mühürleme
güvenli bir no-op, yani bileşen hiçbir durumda zarar vermiyor.

**Beklenmedik ve iyi haber:** Senaryo C'de P2P grubu ayaktayken bile aktif varsayılan ağ
`wlan0` olarak kaldı — **grup varsayılan ağı ele geçirmedi.** §4.4'ün korktuğu "sistem P2P
grubunu varsayılan ağ sanıyor" hali bu cihazda görülmedi. Mühürleme yine de doğru karar:
onsuz trafik hücreselden değil Wi-Fi'den çıkardı, ki projenin amacı tam tersi.

_Satır B (üretim hali) eksik. Gereken: Wi-Fi radyosu **açık**, hiçbir AP'ye bağlı değil,
grup ayakta. Radyoyu kapatmak işe yaramıyor (bkz. aşağıdaki bulgu), `cmd wifi`'de
`disconnect` komutu yok — tek adb yolu `forget-network`, o da kayıtlı ağı siliyor. Telefonun
Wi-Fi ayarlarından `home-wifi` → "Bağlantıyı kes" ile alınacak. C zaten daha zor vaka olduğu
için engelleyici değil; Adım 5'te (hata yolları) doğal olarak tekrar karşımıza çıkacak._

### Adım 2a'nın bulgusu — dinleyici neden wildcard'a bind ediliyor

Plan, dinleyiciyi `192.168.49.1`'e **açıkça** bind etmeyi "stil değil güvenlik kararı"
diye yazıyordu: `0.0.0.0` hücresel arayüzde de dinlemek demek. **Cihazda çalışmadı.**

Belirti: MacBook gruba bağlı, ping 4/4 geçiyor (ort. 18 ms) ama `192.168.49.1:1080`'e
gelen TCP SYN'i `accept()`'i hiç tetiklemiyor — istemci zaman aşımına uğruyor, telefonda
tek satır log yok. Yani L3 sağlam, TCP el sıkışması tamamlanmıyor.

Ayrıştırma — hepsi aynı anda, aynı arayüzde ölçüldü:

| Dinleyici | UID | Soket | Sonuç |
| --- | --- | --- | --- |
| `192.168.49.1:53` (sistem DNS) | system | AF_INET, belirli adres | ✅ |
| `192.168.49.1:9999` (toybox nc) | shell | AF_INET, belirli adres | ✅ |
| `*:9997` (toybox nc) | shell | AF_INET6, wildcard | ✅ |
| `[::ffff:192.168.49.1]:1080` (Proxcell) | **app** | AF_INET6, belirli adres | ❌ zaman aşımı |
| `*:1080` (Proxcell) | **app** | AF_INET6, wildcard | ✅ |

İki hipotez elendi: IP ailesi değil (çift yığınlı `*:9997` çalışıyor), arayüz filtresi
değil (sistem/shell dinleyicileri aynı arayüzde cevap veriyor). Geriye kalan tek fark
**uygulama UID'si + belirli adrese bind**: app soketleri Android'in ağ başına `fwmark`'ıyla
işaretleniyor, belirli adrese bind edilmiş bir app soketinin cevabı P2P arayüzü yerine
uygulamanın varsayılan ağına çıkıyor. **§4.4'ün aynadaki görüntüsü** — orada giden soketi
mühürlemek gerekiyordu, burada dinleyen soketin ağı.

**Karar: wildcard bind + accept anında eş filtresi.** Grup alt ağından (`boundAddress`'in
/24'ü) gelmeyen bağlantı hizmet almadan kapatılıyor.

**Kalan risk ve ölçümü:** wildcard hücresel arayüzde de dinliyor.

| Yol | Sonuç |
| --- | --- |
| Hücresel IPv4 dışarıdan (`203.0.113.62:1080`) | **Erişilemiyor** — CGNAT, zaman aşımı |
| Hücresel IPv6 (`2a00:1880:a157:...:1080`) | **Sonuçsuz** — test ortamında global IPv6 yoktu |

Eş filtresi sayesinde dışarıdan gelen bir bağlantı açık proxy bulmuyor, el sıkışıp
kapanan bir port buluyor. **Açık iş (Aşama 3):** `Os.socket` + P2P ağına
`Network.bindSocket(FileDescriptor)` ile belirli adrese dönülebilir; `ServerSocket`'in
dosya tanıtıcısına public API olmadığı için Aşama 2'de yapılmadı.

### Adım 2b ölçümü — el sıkışma ve uzak DNS

Mac gruba katılınca internetini kaybettiği için testler tek betikte: katıl → ölç →
eski ağa dön (betik scratchpad'de, depoya girmedi).

| # | Ne denendi | İstemci tarafı | Logcat |
| --- | --- | --- | --- |
| 1 | `curl -x socks5h://…  http://example.com` | `Can't complete SOCKS5 connection … (1)` — **(1) bizim yazdığımız REP 0x01** | `[c1] ATYP=0x03 example.com:80` |
| 2 | `curl -x socks5h://… http://93.184.215.14/` | aynı, `(1)` | `[c2] ATYP=0x01 93.184.215.14:80` |
| 3 | `curl -x http://…` (HTTP istemci SOCKS portuna) | `Empty reply from server` | `[c3] cevapsız kapatıldı: HTTP istemci … ('G')` |
| 4 | Bağlan, hiçbir şey gönderme | — | `[c4] el sıkışma zaman aşımı (10000 ms)` — 11:33:12.589 → 11:33:22.596, **tam 10 007 ms** |
| 5 | `curl -x socks5://…` (h yok) | `Could not resolve host` | `[c5] istemci el sıkışma ortasında kapattı` (EOF dalı bedavaya doğrulandı) |

**Ana çıktı — uzak DNS çalışıyor.** `[c1]`'in `ATYP=0x03 example.com:80` satırı, hostname'in
çözülmeden proxy'ye geldiğinin kanıtı. Bu kanıt röle yazılmadan alındı: Adım 3'te bir şey
patlarsa parser'ın temiz olduğu biliniyor.

**5 numaralı test planda "yerel DNS ölü" kanıtıydı, ikisini birden verdi.** curl proxy'ye
bağlanıp *sonra* yerel çözümlemede patlıyor, yani soketi el sıkışma ortasında kapatıyor —
`EOFException` dalı planlanmadan doğrulandı.

#### macOS sistem SOCKS ölçümü (plan testi 5)

`networksetup -setsocksfirewallproxy Wi-Fi 192.168.49.1 1080` + Safari.

| Ölçüm | Sonuç |
| --- | --- |
| CFNetwork hostname mi gönderiyor | **Evet — 50/51 el sıkışmanın hepsi `ATYP=0x03`.** Varsayılmadı, görüldü |
| Tek `ATYP=0x01` | Bizim IP literal testimiz (`[c2]`), sistemden değil |
| 12 saniyede kaç bağlantı | **54** — 20 benzersiz host |
| Sistem proxy'nin kapsamı | Safari'yle sınırlı değil: `ocsp2.apple.com`, `p157-quota.icloud.com`, `*.spotify.com`, `example.org` — **makinedeki her TCP uygulaması** aynı sokete geldi |

Son satır Aşama 3 için uyarı: sistem SOCKS'ı açmak laptop'ın *tüm* TCP trafiğini proxy'ye
yıkıyor. Bir sayfa için ~50 bağlantı tahmini (plan Adım 4) doğru çıktı ama alt sınır —
Adım 4'ün 64 bağlantı tavanı arka plan uygulamalarıyla birlikte ölçülmeli.

#### Bilinen ve kabul edilen: el sıkışma accept döngüsünü bloklar

4 numaralı testteki 10 saniyede dinleyici başka bağlantı kabul edemez. Bağlantı başına
thread Adım 3/4'ün kalemi (§9: "havuzları boşver"); Adım 2b'de bu bir **özellik** — zaman
aşımını gözle görülür kılıyor. 54 bağlantılık sistem SOCKS testinde bile sıkışma olmadı,
çünkü her el sıkışma ~10 ms sürüyor.

### Adım 3 ölçümü — tünel

| Test | Sonuç |
| --- | --- |
| `http://example.com` | HTML gövde tam geldi (`up=74 down=1041 ms=217`) |
| `https://example.com` | `http=200`, `ssl_verify_result=0` — **kör röle + TLS geçişi**, §2'nin çekirdek iddiası |
| `https://api.ipify.org` | **`203.0.113.62`** — Adım 1'in mühürlü soket ölçümüyle birebir aynı |
| 5 MB indirme | 7.75 s, **645 KB/s ≈ 5.2 Mbit/s** (`down=5012484`) |
| 8 eşzamanlı bağlantı | 8/8 `http=200`, hepsi ~1.9 s |
| Yarı kapanma (HTTP/1.0 `Connection: close`) | `http=200 boyut=713` — gövde sonu FIN ile geldi, asılma yok |
| Thread sızıntısı | Yok. Her şey bittikten sonra `ps -T` sadece `proxcell-accept` gösteriyor |
| Olmayan host (`*.invalid` ve `*.com`) | `REP 0x04` — curl mesajındaki `(4)` bizim yazdığımız kod. Operatör resolver'ı DNS hijack **yapmıyor** |

#### Beklenmedik: operatör her TCP SYN'i cevaplıyor (PEP)

Planın Adım 5 testlerinden ikisi bu cihazda/operatörde **yazıldığı gibi çalışmıyor**.

| Hedef | Normal ağdan (kontrol) | Proxy üzerinden (hücresel) |
| --- | --- | --- |
| `192.0.2.1:80` (TEST-NET, blackhole) | 8 sn zaman aşımı, TCP yok (`curl=28`) | **~50 ms'de bağlandı**, `up=72 down=0`, 7.2 s sonra karşı taraf kapattı |
| `example.com:81` (kapalı port) | 8 sn zaman aşımı (`curl=28`) | **~100 ms'de bağlandı**, `up=77 down=0`, 7.2 s sonra kapandı |

Operatör ağında bir TCP hızlandırıcı (PEP) var: `connect()` hedefe değil, araya giren
kutuya tamamlanıyor. Sonuçları:

- **`REP 0x05` (connection refused) ve connect zaman aşımı kaynaklı `REP 0x04` bu
  operatörde üretilemiyor.** Kod yolları yazıldı ve doğru; tetiklenemiyorlar.
  `REP 0x04`'ün DNS dalı doğrulandı (yukarıdaki tablo), `REP 0x03` Adım 5'te uçak moduyla
  ölçülecek.
- **Adım 5'in "blackhole" testi yeniden tasarlanmalı** — plan `192.0.2.1`'i öneriyor,
  o hedef burada bağlanıyor. Yerine: gerçekten var olan ama cevap vermeyen bir servis,
  ya da connect zaman aşımını hiç test etmeyip yalnızca `onLost` yolunu ölçmek.
- Röle açısından sorun yok: her iki vakada da `down=0` ile temiz kapanış, asılma yok.
- §2'yi değiştirmiyor. PEP telefonun *yukarısında*; TTL argümanı telefonun kendi paketini
  üretmesiyle ilgili ve o hâlâ geçerli. Ama "bağlantı kuruldu" artık "hedef ulaşılabilir"
  demek değil — teşhis yaparken akılda tutulacak.

### Adım 1'in yan bulguları

| Bulgu | Önemi |
| --- | --- |
| Mevcut hücresel ağ (netId 118, `rmnet2`) **IMS-only** — `Capabilities` içinde `INTERNET` **yok** | `registerNetworkCallback` bize bu işe yaramaz handle'ı verirdi. `requestNetwork` seçimi (plan kuralı 1) cihazda doğrulandı: sistem **yeni** bir internet PDN'i (`rmnet0`, netId 120/121) ayağa kaldırdı |
| `requestNetwork` → `onAvailable` gecikmesi | 127–200 ms. Grup kurulumuyla **paralel** tetiklendiği için kullanıcıya hiç yansımıyor |
| İlk ölçümde `validated=false`, ~1 dk sonra `true` | İsteğe `NET_CAPABILITY_VALIDATED` **eklenmemesi** kararı doğrulandı — eklenseydi `onAvailable` doğrulama bitene kadar hiç gelmezdi |
| Hücresel DNS | `203.0.113.6/8` + IPv6 `2a00:1880:201:c::1/3` — `Network.getAllByName` bunları kullanacak |
| `cmd netpolicy get restrict-background` | `disabled`. Aşama 4'te tekrar bakılacak: Data Saver açıkken ön planda olmayan uygulamanın **mühürlü soketi bile** engellenir |
| `ConnectivityManager.TooManyRequestsException` public SDK'da **yok** (`@hide`) | Tipiyle yakalanamıyor; sınıf adını loglayan `RuntimeException` dalına çevrildi |
| **Wi-Fi radyosunu kapatmak P2P grubunu öldürüyor** | Planın uyarısı cihazda doğrulandı. Senaryo B bu yolla ölçülemez. Uygulama durumu doğru yakaladı: ekran `Hata — Wi-Fi Direct kapalı` gösterdi (Aşama 1'in hata yolu çalışıyor) |
| **macOS sessizce bilinen ağa kaçıyor** | Planın uyarısı doğrulandı: MacBook gruba katılıp IP aldıktan sonra, "internet yok" tespit edilince `home-wifi`'e geri döndü ve test ortasında gruptan çıktı. İlk `nc` zaman aşımı bundandı. Laptop testleri artık tek betikte yapılıyor: katıl → ölç → `home-wifi`'e dön |
| **Grup her `start()`'ta yeni parola üretiyor** | Doğru davranış ama test döngüsünü yavaşlatıyor: uygulama yeniden başlayınca betikteki parola geçersiz kalıyor, `dumpsys wifip2p` parolayı vermiyor (`<empty>`), ekran görüntüsünden okunuyor |
| **`requestNetwork` start/stop dengesi doğrulandı** | `dumpsys connectivity` olay günlüğünde temiz REGISTER/RELEASE çifti (aynı `id=10356`, Durdur'a basınca bırakıldı). Bırakıldıktan sonra `rmnet0` bir süre ayakta kalıyor — modemin PDN'i oyalaması, sızıntı değil. §7 açısından önemli: boşta hücresel isteği tutulmuyor. Ayrıca istek yetenekleri `INTERNET&NOT_RESTRICTED&TRUSTED&NOT_VPN` olarak görünüyor, yani `Builder()`'ın varsayılanları plandaki gibi |
| **Hücresel ağ flap'inden kendi kendine iyileşme** | Wi-Fi kapanırken hücresel de düştü: `onLost(netId=121)` → açık soketler kapatıldı → **0.9 s sonra** `onAvailable(netId=123)`, uygulama yeniden başlatılmadan. `onLost`'ta callback'i unregister **etmeme** kararı (plan kuralı 7) doğrulandı. Bu, Adım 5'in 2 numaralı testinin erken ve bedava geçmesi demek |

## Aşama 3 — Proxy'yi ciddileştir  [0/?]
## Aşama 4 — Servise taşı  [0/?]
## Aşama 5 — Arayüz  [0/?]

---

## Kararlar (ARCHITECTURE.md'den sapmalar)

| Sapma | Gerekçe |
| --- | --- |
| `freezed` + `json_serializable` + `build_runner` yok | Tek model var. Aşama 5'te
  model sayısı artınca eklenecek. |
| `riverpod` yok | Tek ekran, tek stream; `StreamBuilder` yeterli. Aşama 5'te. |
| **`NioProxyServer.kt` adı Aşama 2'de kullanılmadı** | §8 o dosyayı listeliyor ama §9
  selector döngüsünü Aşama 3'e koyuyor. Aşama 2'nin bloklayan sunucusuna o adı vermek
  içeriğiyle çelişen bir dosya adı bırakırdı → `net/BlockingSocksServer.kt`. Aşama 3
  `NioProxyServer.kt`'yi getirip bunu silecek. |
| **`engine/` paketi §8'in ağacında yok** | §8 bu koordinatör rolünü Aşama 4'ün
  `ProxyForegroundService`'ine veriyor; servis yokken birinin yapması gerekiyor.
  `ProxcellEngine`'in gövdesi Aşama 4'te servise taşınacak. Kural: `engine/` ve `net/`
  `io.flutter`'dan hiçbir şey import etmez, `bridge/`'den yalnızca Flutter'dan bağımsız
  port'ları kullanır — bu sayede Aşama 4 bir dosya taşıma işi. |
| **`permission_handler` yok** | Paket `compileSdk 37` dayatıyor, AGP 9.0.1 azami 36
  öneriyor ve android-37 platformu kurulu değil. İzin native tarafa alındı
  (`permission/NearbyWifiPermission.kt` + köprüde 3 metot), UI Flutter'da kaldı.
  **Sonuç: Flutter tarafı sıfır bağımlılık.** |

## Ortam

| | Durum |
| --- | --- |
| Flutter | 3.44.0 stable · Dart 3.12.0 |
| Android SDK | 36.1.0 · compileSdk/targetSdk 36 · minSdk 33 |
| Paket | `com.nibbl4.proxcell` |
| Ağ adı (SSID) | `DIRECT-px-Proxcell` |
| Test cihazı | test device · **Android 16 (API 36)** |
| adb | PATH'te değil: `~/Library/Android/sdk/platform-tools/adb` |

Emülatörde Wi-Fi Direct çalışmıyor (§11) — Adım 3'ten itibaren doğrulama test device üzerinde.
