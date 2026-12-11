# Proxcell — İlerleme

> Bu dosya "neredeyiz" sorusunun tek cevabı. Mimari ve kararlar için `ARCHITECTURE.md`.
> Her adım tamamlandığında güncellenir. Kural (ARCHITECTURE.md §11): her oturumda tek aşama.

**Şu an:** **Aşama 1-3 tamam. Aşama 4: [5/6]** — Adım 0-1c 09.10'da cihazda doğrulandı,
**Adım 2 (ölüm tespiti + kendini izleme) ve Adım 3 (boşta kapanma + pil politikası)
23.10'da yazıldı.** Kod derleniyor, `flutter analyze` temiz, release izinleri §4.5'i
bozmuyor — ama **hiçbiri cihazda doğrulanmadı**, telefon oturumu bekliyor (sıra aşağıdaki
"Adım 2-3 doğrulama turu"nda, 14 madde).

**Adım 4 kalan tek adım** ve kullanıcı kararıyla ikiye bölündü: ölçüm betiği
(`scripts/soaktest.sh`) yazıldı, **2 saatlik pencere ve pil eğrisi koşulmadı.** Aşama 4 o
iki ölçüm alınana kadar **tamam sayılmıyor**; §7'nin pil yüzdeleri hâlâ tahmin.

Diğer açık ölçüm kalemi hâlâ Aşama 3'ün §9 başarı ölçütü (insan gezinmesi penceresi).

Geçmiş özeti: Aşama 3 / Adım 1 proxy'yi tek selector thread'ine aldı (**60 eşzamanlı
tünelde tepe 5 thread**, eskiden 51 tünelde 91), `BlockingSocksServer` silindi,
`NioProxyServer` geldi. Adım 4 (belirli adrese bind) **ölçümle kapandı**. 02.10'da kullanıcı
isteğiyle ağ adı/parola düzenleme ve veri sayacı öne çekildi (aşağıda "Aşama 5'ten öne
çekilenler").

**05.10 — Aşama 4 / Adım 0 tamamlandı, cihazda ölçüldü ve kullanıcı gerçek kullanımda
doğruladı.** Motorun ömrü Activity'den `ProxyForegroundService`'e geçti. **Saha belirtisi 1
kapandı:** uygulama arka plandayken, ekran kapalıyken ve görev son kullanılanlardan
silindikten sonra bile tünel hizmet veriyor; kullanıcının Wi-Fi Direct turunda Safari
sorunsuz çalıştı. Ölçümler aşağıdaki "Aşama 4 / Adım 0 ölçümü" bölümünde.

**05.10 akşamı — Aşama 3 / Adım 3 tamamlandı: HTTP proxy ikinci portta (8080).** CONNECT ve
düz `http://` birlikte çalışıyor; Firefox, Windows'un kurulumu taklit edilerek açıldı.

**05.10 gecesi — Aşama 3 / Adım 2 kapandı, Aşama 3 artık [4/4].** Tampon havuzu yazıldı,
cihazda ölçüldü ve **ölçüm havuzu çürüttü**: tahsisten tetiklenen tek bir GC yok, tepe
tahsis değişmiyor, havuz dinlenmede ~1.5 MB tutuyordu. Havuz çıkarıldı; adımdan geriye
**el sıkışma tamponlarının erken bırakılması** kaldı — ölçülü kazanç (120 HTTP tünelinde
tepe 8940k → 7848k). Ayrıntı "Adım 2 ölçümü"nde.

**Saha belirtisi 2 (Firefox) kapandı** — kullanıcının gözlemi, aşağıdaki Firefox bölümü.

**Sıradaki:** **telefon oturumu.** Adım 2-3'ün kodu yazıldı ama cihazda hiç koşmadı;
doğrulama turu 14 maddeye bölündü ve Adım 1c'den kalan dört kalem de içine yerleştirildi
(aşağıdaki "Adım 2-3 doğrulama turu"). Ardından Adım 4'ün iki ölçümü. **Tek bağımsız açık
ölçüm:** §9'un Aşama 3 başarı ölçütü — insan gezinmesi penceresi; betik hazır ve iki portu
da görüyor, kullanıcının ~5 dakikası gerekiyor.

**03.10 — gerçek kullanım iki engel gösterdi, sıra bu yüzden değişti.** İkisi de kod hatası
değil: biri eksik aşama, biri eksik protokol. Gerekçe aşağıdaki "Sıradaki oturum" bölümünde.

| Saha belirtisi | Teşhis | Nerede çözülür | Durum |
| --- | --- | --- | --- |
| Uygulama ekranda açık değilse Safari internete çıkamıyor (açıkken çalışıyor) | Motor Activity'ye bağlı (`MainActivity.configureFlutterEngine`), manifestte **tek bir `FOREGROUND_SERVICE` izni yok**. Android 16 uygulamayı arka planda donduruyor → `accept()` duruyor. 01.10'da "Aşama 2'nin sınırı" diye not edilmişti | **Aşama 4 / Adım 0** — asgari ön plan servisi | ✅ **TAMAMEN KAPANDI (05.10).** Telefon tarafı USB yolundan ölçüldü, **gerçek Wi-Fi Direct turunu kullanıcı doğruladı: "uygulama kapalıyken falan Safari gayet iyi çalıştı"** |
| Aynı ayarlarla Firefox hiçbir sayfa açmıyor | ~~Grupta DNS yok, Firefox yerel çözümlemede ölüyor~~ (05.10 sabahı ölçümle çürüdü) → gerçek sebep: **Firefox sistem SOCKS'ını devralmıyor, sistem HTTP'sini devralıyor** | Aşama 3 / Adım 3'ün getirdiği HTTP portu (8080) | ✅ **KAPANDI (05.10).** Kullanıcı Firefox'u hem macOS'un sistem HTTP/HTTPS alanlarına `192.168.49.1:8080` yazarak hem Firefox'un kendi elle ayarıyla çalıştırdı |

---

## Sıradaki oturum — öncelik sırası (05.10 akşamı güncellendi)

> **Önce bu dosyanın "Oturum öncesi kontrol listesi"ni koş.** Aşama 2'de kaybedilen
> zamanın tamamı ortam kaynaklıydı, kod kaynaklı değil.

### 05.10'da ne yapıldı

Tek günde üç iş; üçü de cihazda ölçüldü ve commit'lendi.

| İş | Sonuç |
| --- | --- |
| **Aşama 4 / Adım 0 — ön plan servisi** (`8113444`) | Motorun ömrü Activity'den `ProxyForegroundService`'e geçti. Arka planda, ekran kapalı (DOZE 140 sn) ve görev silindikten sonra 12/12 paralel 200. **Kullanıcı gerçek Wi-Fi Direct turunda doğruladı: uygulama kapalıyken Safari sorunsuz.** Saha belirtisi 1 kapandı |
| **Firefox teşhisi** (`c35b83b`) | "Grupta DNS yok, Firefox yerel çözümlemede ölüyor" hipotezi **ölçümle çürüdü**: Firefox temiz profille proxy'den sorunsuz geziyor ve yalnız hostname gönderiyor |
| **Aşama 3 / Adım 3 — HTTP proxy, 8080** (`e74c114`, `05de19b`) | CONNECT **ve** düz `http://` çalışıyor. Firefox, Windows'un sistem HTTP proxy kurulumu birebir taklit edilerek açıldı. Tavan turu Adım 1'in sayılarıyla birebir |
| **Firefox saha doğrulaması** (kullanıcı) | Kullanıcı Firefox'u **iki kurulumla birden** çalıştırdı: macOS sistem HTTP/HTTPS alanları = `192.168.49.1:8080`, ve Firefox'un kendi elle ayar formunda aynı değerler. Hipotez kanıtlandı, saha belirtisi 2 kapandı |
| **Aşama 3 / Adım 2 — tampon havuzu** | Yazıldı, ölçüldü, **çıkarıldı.** Geriye erken bırakma kaldı. Aşama 3 **[4/4]** |

Ölçümlerin tamamı aşağıdaki "Adım 3 ölçümü" ve "Aşama 4 / Adım 0 ölçümü" bölümlerinde.
İki ciddi hata cihazda yakalandı ve düzeltildi: her durdurmada sahte `removeGroup
başarısız: BUSY` satırı (koruma motora taşındı) ve **16 baytlık kontrol tamponunun ilk düz
HTTP isteğinde bütün süreci öldürmesi** (boyut protokolden geliyor + §7 sertleştirmesi:
tek bağlantının beklenmedik hatası artık yalnız o bağlantıyı kapatıyor).

### Sıra

1. **Tarayıcı penceresi — `scripts/browsetest.sh <parola> 180`.** §9'un Aşama 3 başarı
   ölçütü (*normal gezinme akıcı, birden fazla sekme sorunsuz*) **hâlâ ölçülmedi**; insan
   gezinmesi gerektiriyor ve bu yüzden tek açık kalem. Betik Adım 2'de güncellendi:
   **iki portu birden sayıyor** (1080 + 8080), sistem SOCKS'ının yanında HTTP/HTTPS
   alanlarını da açıyor (Firefox'un yolu), pencere boyunca **bellek ve GC örnekliyor** ve
   geri dönüşte üç proxy alanını da kapatıyor. Pencere metni Safari → Chrome → Firefox.
   Karşılaştırma tabanı Adım 4'ün ölçümü: tepe `live` 51, 189 bağlantı, 15 MB, sıfır hata
   — beklenen: hata yine sıfır, tepe thread **91 yerine ~5**.
2. **Adım 1c'den kalan doğrulamalar** (aşağıdaki "Adım 1c" bölümünde): vazgeçme
   zamanlayıcısı (2 dk), hücresel uyarısı + internet paneli, pil alt sayfası (muafiyet
   zaten verili olduğu için tetiklenemedi) ve `usbtest.sh` regresyonu.
3. **Aşama 4'ün kalanı (Adım 2-4).** Ölüm tespiti, periyodik sağlık kontrolü,
   `IdleShutdownWatcher` + `BatteryPolicy`. **Başarı ölçütü ekran kapalı 2 saat**; §7'deki
   pil yüzdeleri burada ölçülüp güncellenecek (hâlâ tahmin). Adım 2'nin sağlık kontrolü
   `BatteryExemption.isExempt(context)`'i hazır bulacak — Activity istemiyor, bu yüzden
   `companion`'a kondu.
4. **Aşama 5.** İstemci listesi, canlı hız, QR, pil uyarıları; `riverpod` + `freezed` model
   sayısı artınca.
5. **Windows dizüstü — cihaz geldiğinde.** §10 soru 2 (elle ayar mı PAC mi) ancak orada
   kapanır. Elle ayar yolu artık **macOS'ta üç tarayıcıda da doğrulandı**: sistem
   HTTP/HTTPS alanlarına `192.168.49.1:8080`. PAC sunumu hâlâ kapsam dışı.

### Küçük borçlar (herhangi bir adıma iliştirilebilir)

- ~~**Hostname dalında `REP 0x03` tercihi.**~~ ✅ Adım 0'da yazıldı; cihazda tetiklenmedi
  (pencere 1-3 sn ve deterministik değil), kod yolu okunarak doğrulandı.
- ~~**Firefox hiçbir sayfa açmıyor.**~~ → proxy aklandı (05.10 ölçümü); kalan tek gözlem
  yukarıdaki **madde 1**.
- ~~**`getState`i çağıran yok.**~~ ✅ 02.10'da kapandı.
- ~~**Ölü proxy düzeltmesi ölçülmedi.**~~ ✅ Adım 1'de cihazda üretildi ve doğrulandı.
- ~~**`atypLabel` ölü alan.**~~ ✅ Adım 3a'da **silindi**: hiçbir yere yazılmıyordu ve
  teşhisteki işini tünel log satırı (`[cN] host:port açıldı`) zaten yapıyor.
- ~~**Ekran kapalıyken sayaç timer'ının durduğu ölçülmedi.**~~ ✅ Adım 0'da dolaylı olarak
  ölçüldü: uygulama arka plandayken indirilen 50 MB diske yalnız servisin tick'i üzerinden
  yazıldı, yani Dart timer'ı gerçekten durmuştu.
- ~~**`browsetest.sh` yalnız port 1080'i sayıyor.**~~ ✅ Adım 2'de kapandı: iki port
  sayılıyor (`0438` + `1F90`), örnek satırında `socks=`/`http=` kırılımı var, sistem
  HTTP/HTTPS proxy alanları açılıyor ve `lib/macnet.sh` üçünü de geri kapatıyor.
- **8080 bind edilemediğinde ne olduğu cihazda görülmedi.** Kod yolu yazıldı (SOCKS ayakta
  kalıyor, ekran "HTTP portu açılamadı" diyor), ama portu tutan bir uygulamayla
  tetiklenmedi.
- **Veri sayacı bağlantı başına ~10 bayt protokol yükü sayıyor.** SOCKS cevabı röleye
  prefix olarak veriliyor ve `downBytes`'a giriyor. 60 bağlantıda 600 bayt / 2.7 MB =
  %0.02 — düzeltmeye değmez, bilinsin.
- **Düz HTTP'de pipelining sınırı.** İstemci cevabı beklemeden aynı bağlantıda ikinci bir
  istek gönderirse o istek ilk host'a gider; `Connection: close` yeniden kullanımı
  caydırıyor ve tarayıcılar pipelining'i kapalı tutuyor. Önlemek cevap ayrıştırması ister
  (§10'un sınırı).
- **SSID'de ASCII dışı karakter reddi denenmedi** (02.10). Türkçe klavyeyle bir deneme.

### §10'un hâlâ cevaplanmamış sorusu

**Dizüstünde proxy ayarı elle mi, PAC mi?** Windows'un SOCKS desteği zayıf (§6) ve
NetShare de PAC yoluna gitmiş. HTTP CONNECT (madde 3) geldikten sonra Windows dizüstüyle
test edilmeli — bu, projenin iki hedef istemcisinden henüz hiç denenmemiş olanı.

---

## Yan iş — PAC ve kurulum sayfası (aşama dışı, 11.12)

Kullanıcı isteği: the coding assistant ve Spotify gibi uygulamalar da geçsin, dizüstüne program
kurulmasın. Önce istemci TUN'u (sing-box) denendi ve **reddedildi** (son kullanıcı program
kurmaz); kaldırıldı. Yerine §10'un "PAC dosyası sunumu" kalemi öne çekildi.

- HTTP portu (8080) origin-form `GET /` ve `GET /proxy.pac` isteklerini kendisi cevaplıyor
  (`net/SetupPages.kt`, `Step.Serve`). Upstream açılmıyor. Proxy'si elle ayarlı tarayıcının
  absolute-form isteği de aynı sayfaya düşüyor.
- PAC'te `dnsResolve`/`isInNet` yok (grupta DNS yok). Yerel adlar ve özel ağlar `DIRECT`.
- ~~Ana ekran: tek satır "Dizüstünde tarayıcıda aç".~~ **Değişti (11.12, kullanıcı):**
  "neden bir web sitesine yönlendiriyoruz" — adımlar artık uygulamada (`_LaptopSetupCard`:
  Mac / Windows / Linux sekmeleri). Yazılacak tek adres `http://192.168.49.1:8080`: kök,
  `Accept`'te `text/html` olan isteğe (tarayıcı) sayfayı, olmayana (sistemin PAC çekicisi)
  PAC'i veriyor. Dizüstü trafik geçirince kart tek satıra iniyor. Sayfa yalnız terminal
  satırı ve Firefox için kaldı.
- [x] **macOS kısa adresi kabul ediyor (11.12):** `networksetup -setautoproxyurl` ile
      `http://192.168.49.1:8080` girildi; CFNetwork `GET /` çekti, PAC aldı, Safari'nin
      `example.com`'u tünelden (rmnet0) geçti. Mac'in ayarı eski haline (`/proxy.pac`) döndü
- Kart ve sayfa genel kullanıma göre sadeleştirildi (11.12, kullanıcı): belirli uygulama
  adı (Firefox, the coding assistant) yok; "Kolay kurulum adresi" + "Elle kurulum" (HTTP ve SOCKS5
  satırları) uygulamada, sayfada da var. Ağ adı varsayılanı "Proxcell"; "Macbook" kullanıcının kendi ayarı.
- **Dikkat:** `adb install` uygulamayı kapatır ve tüneli düşürür. Mac'in interneti de bu
  tünelden geliyorsa oturumun bağlantısı kopar; yüklemeden önce kullanıcıya söyle.
- [x] Windows kısa adresi (kökten PAC) kabul ediyor — kullanıcı doğruladı (11.12)
- [x] Derleme, `flutter analyze` temiz; PAC derlenmiş sınıftan çıkarılıp node'da koşuldu
- [x] **Cihazda (11.12, test device ↔ MacBook):** sayfa ve PAC telefondan geliyor; Safari PAC ile
      çalışıyor; `example.org` tünelden geçti
- [ ] **Spotify masaüstü: çözülemez (telefon tarafından).** Arayüz (CEF) PAC'i kullanıyor,
      ama müzik motoru ne PAC'te, ne HTTP'de, ne de Spotify'ın kendi **SOCKS5** ayarında tek
      bir bağlantı açtı (logda sıfır `ap-*.spotify.com` / ses sunucusu). Grupta DNS
      `REFUSED` (`dig @192.168.49.1` ölçüldü). Açıklama: motor adı yerelde çözüyor. Port 53
      root'suz açılamıyor. "Önce çalıştı" gözlemi büyük ihtimalle önbellekteki şarkılar.
      Çözüm: tarayıcıda Spotify web oynatıcı — **kullanıcı doğruladı (11.12), sorunsuz**
- [x] **Masaüstü geliştirme aracı PAC ile çalışıyor** (bu oturum bir API sunucusuna
      telefondan bağlandı, 11.12). Terminaldeki Node araçları sistem ayarını okumuyor
- [x] Ev ağına dönüş (ayara dokunmadan) — kullanıcı doğruladı (11.12), sorun yok
- **Bağlantı tepesi 113 / 128** (`redCap=0`). Tavana yakın; yükseltmek gündemde
- [x] Windows — kullanıcı doğruladı (11.12), çalışıyor

---

## Oturum öncesi kontrol listesi

Ölçüme girmeden önce, bu sırayla. Aşama 2'de her maddeyi **en az bir kez** ihlal ettik.

0. **`scripts/precheck.sh`'i koş** — aşağıdaki 1-4. maddelerin hepsini okuyup rapor eder
   ve **hiçbir ayarı değiştirmez**; düzeltmesi gereken varsa komutu basar, kararı sana bırakır.
1. **`adb devices` cihazı gösteriyor mu?** Boşsa kabloyu çıkar-tak, telefondaki USB
   hata ayıklama iznini onayla. (İki oturum bu yüzden yarım kaldı.)
2. **Hücresel veri gerçekten çalışıyor mu?** `dumpsys connectivity | grep "Active default"`
   ve `rmnet0` satırında **`VALIDATED`**. Ölü ise ölçüme girme, **telefonu yeniden başlat** —
   Adım 4a bu yüzden ölçüm alamadı, uçak modu turu durumu kötüleştirdi.
3. **Wi-Fi radyosu açık mı?** `cmd wifi status`. Kapalıysa grup `BUSY` ile kurulamıyor.
   ~~Belirti yanıltıcı: ekranda "Grup kurulamadı: BUSY"~~ → **Adım 1b'de kapandı:** ekran
   artık "Wi-Fi kapalı. Açınca erişim noktası kendiliğinden kurulacak." diyor, yanında
   Wi-Fi panelini açan düğme var ve radyo açılınca başlatma kendiliğinden sürüyor
   (2 dakikalık pencere). Ölçüm için komut yolu yine `svc wifi enable`.
4. **Telefonda açık arama var mı?** Varsa testten önce bitir — Samsung'un `incallui`'si
   aralıklarla öne geçip uygulamayı arka plana atıyor (aşağıdaki tuzak 1).
5. **Ekran zaman aşımını uzat:** `settings put system screen_off_timeout 1800000`.
   **Oturum sonunda geri al:** `30000`.
6. **Parolayı ekrandan oku** — her `start()`'ta değişiyor, `dumpsys wifip2p` vermiyor
   (`<empty>`): `adb exec-out screencap -p > /tmp/s.png`.

## Zaman yiyen tuzaklar — teşhis kısayolları

Aşama 2'de kaybedilen zamanın **tamamı** bu listede. Hepsi ortam, hiçbiri kod.

| Belirti | Gerçek sebep | İlk bakılacak yer |
| --- | --- | --- |
| Ping geçiyor + dinleyici `/proc/net/tcp6`'da açık + **logcat tamamen sessiz** | Uygulama arka plana düştü, sistem dondurdu, `accept()` durdu. Sebep launcher ya da **gelen arama** (`incallui`) olabilir | `dumpsys activity activities \| grep topResumedActivity`. **Ağ hata ayıklamasına girme.** Çözüm: `am start -n com.nibbl4.proxcell/.MainActivity` (force-stop **değil** — sayaçları kaybedersin) |
| Proxy her hedefte `REP 0x04`/zaman aşımı veriyor | Telefonun **kendi** interneti yok | `dumpsys connectivity`'de `validated`. Proxy suçsuzsa mühürlü ve mühürsüz soket aynı hatayı verir |
| `svc data disable` sonrası hücresel hâlâ çalışıyor | Uygulama `requestNetwork` tuttuğu için sistem **1–3 sn'de yeni PDN kaldırıyor** | Kesinti penceresi saniyeler. Ölçümü `disable`'dan hemen sonra yap, yoksa taze PDN'i ölçersin |
| Mac'te her şey internetsiz (terminal araçları dahil) | Mac gruba katıldı, grupta upstream yok | **Önce `scripts/usbtest.sh` dene** — `adb forward` ile Mac hiç ağdan düşmüyor. Wi-Fi yolu gerekiyorsa tek betikte: `scripts/mactest.sh`. Ağ kopuk kaldıysa: **`scripts/netfix.sh`** |
| Test bitti ama Mac eski ağına dönmedi, elle bağlanmak gerekiyor | Betik eski SSID'yi `ipconfig getsummary`'den okuyordu; **macOS 15 SSID'yi gizliyor**, değişkene `<redacted>` yazılıyordu ve geri dönüş komutu onunla çağrılıyordu. Hatalar `>/dev/null 2>&1` ile yutulduğu için görünmüyordu | Düzeltildi: SSID `scripts/macnet.conf`'ta yazılı, geri dönüş `scripts/lib/macnet.sh`'de ve hiçbir hatayı yutmuyor. `networksetup -getairportnetwork` de çalışmıyor ("You are not associated") — SSID bu makinede **okunamaz** |
| Geri dönüş "AG GERI DONDU" diyor ama Mac hâlâ grupta | **P2P grubu da bir varsayılan rota veriyor** (gw `192.168.49.1`), upstream'i olmadığı halde. Yalnız `route -n get default`'a bakan kontrol kanıyor | `mac_at_home`: grup IP'si gitmiş **ve** rota gelmiş olacak. Çift koşul |
| Hiç bayt taşımamış tünel ~15 sn'de kopuyor | Operatör tarafı: hedef ne olursa olsun aynı (example.com 15.7s, Cloudflare 15.0s, tcpbin 15.3s). PEP'in sıfır bayt akışları toplaması | Boşta ölçümü yaparken tüneli **gerçek bir istekle ısıt** (`scripts/idletest.sh` TLS + GET yapıyor), yoksa kendi süpürücünü hiç test etmezsin |
| Bütün testler aniden `http=000` vermeye başlıyor, Mac'in kendi interneti sağlam | `adb forward` kuralları düşmüş (cihaz bir an koptuysa sessizce gidiyorlar) | `adb forward --list` — boşsa `adb forward tcp:1080 tcp:1080` ve `tcp:8080` yeniden kurulur |
| Shell betiği çıplak `wait` ile kilitleniyor | Ayık tutma döngüsü de bir arka plan işi ve hiç bitmiyor | Yalnız ilgili pid'leri bekle (`for pid in $PIDS; do wait "$pid"; done`) |
| `networksetup` sonrası telefon grubu açılınca Mac kendiliğinden katılıyor | SSID tercih edilen ağların **başına** eklendi | `mactest.sh`'in `trap restore`'u siliyor; betik dışında elle bağlanma |
| `ps -T \| grep -c proxcell` fazla sayıyor | Süreç satırını da sayıyor (`nibbl4.proxcell`) | `grep -c 'proxcell-'` |
| `adb shell ss` boş/hatalı | "Cannot open netlink socket: Permission denied" + AF_INET6 wildcard listelenmiyor | `/proc/net/tcp6`: port 1080 = hex `0438`, `st` `0A`=LISTEN, `01`=ESTABLISHED |
| `dumpsys connectivity`'de istek sayısı artıyor gibi | Grep canlı bölümle **olay günlüğünü** birlikte sayıyor | Yalnız `Network Requests:` bölümünü oku: `sed -n '/^Network Requests:/,/^Network Offers:/p'` |
| Shell betiğinde `UID=...` → "failed to change user ID" | `UID` zsh'de salt-okunur | Başka değişken adı kullan |
| Uçak modu testi hücresel kaybını izole etmiyor | Uçak modu **Wi-Fi'ı da** kapatıyor → grup ölüyor → iki arıza karışıyor | Hücresel kaybı için `svc data disable`; uçak modunu yalnız "tam radyo kaybı" gözlemi olarak kullan |

**Genel kural:** Aşama 2'nin iki büyük zaman kaybı da (arka plana düşme, ölü hücresel veri)
kodun değil ortamın arızasıydı ve ikisi de yukarıdaki tek komutla saniyeler içinde
teşhis edilebilirdi. Beklenmedik bir ağ davranışında **önce ortamı ele, sonra kodu**.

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

> Teşhis kısayolları ve oturum öncesi adımlar **dosyanın başındaki** "Oturum öncesi
> kontrol listesi" ve "Zaman yiyen tuzaklar" bölümlerinde. Burada yalnızca o listelere
> girmeyen cihaza özgü ayrıntılar var.

- Ekran kapalıyken `adb exec-out screencap` siyah gelir; önce
  `adb shell input keyevent KEYCODE_WAKEUP`, ardından kaydırarak kilit açılıyor (PIN yok).
- Buton koordinatları (1080x2340): **Başlat ve Durdur aynı yerde — `540 2174`.**
  (Eski not `539 2048` / `539 2204` diyordu; 01.10'da ölçüldü, tek koordinat yetiyor.)
- Grup her kurulduğunda 5 GHz'de kurululdu; ölçülen frekanslar 5785 / 5805 / 5220 MHz.
  AUTO fallback'ine bu cihazda hiç düşülmedi.
- `scripts/browsetest.sh` soket sayımını `/proc/net/tcp6`'dan yapıyor (port 1080 = hex
  `0438`); `adb shell ss` bu cihazda kullanılamıyor.
- Gözlem: uygulama arka plana düşünce **grup ayakta kalıyor**, ama `accept()` donuyor —
  yani "grup yaşıyor" ile "proxy hizmet veriyor" ayrı şeyler. Ekran kapalı + uzun süre
  sınavı Aşama 4'ün konusu.

---

## Aşama 2 — En basit proxy  [7/7] ✅ TAMAMLANDI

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
- [x] **Adım 4** — Bağlantı tavanı, tarayıcıda sayfa · **doğrulandı: test device ↔ MacBook / 01.10**
      · Ret yolu ateş etti: 170 paralel bağlantının **128'i servis edildi, 42'si
        `REP 0x01` ile reddedildi** (aşağıdaki Adım 4b ölçümü)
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
- [x] **Adım 5** — Hata yolları · **doğrulandı: test device ↔ MacBook / 01.10**
      · Yeniden tasarlandı (planın dört testinden ikisi bu operatörde üretilemiyor);
        T1–T4'ün dördü de geçti, `REP 0x03` iki dalıyla da görüldü
- [x] **Adım 6** — Durumu arayüze taşı, probu sil, ölçümleri yaz
      · **doğrulandı: test device / 01.10** — proxy kartı ekranda, hücresel düşünce kırmızıya
        dönüyor; geçici prob altı yerden silindi, `--debug` ve `--release` geçiyor

### Adım 4b ölçümü — tavanın ret yolu (01.10, test device ↔ MacBook)

170 paralel `curl` TEST-NET'e (`192.0.2.1`). Hedef bilerek blackhole: operatörün PEP'i
her SYN'i cevaplayıp bağlantıyı ~7 sn asılı tuttuğu için 170 soket aynı anda canlı kalıyor.
**Adım 3'te testi öldüren özellik, burada tavanı tetikleyen araç oldu.**

| Ölçüm | Değer |
| --- | --- |
| Servis edilen | **128** — curl `exitcode 52` (boş cevap: tünel açıldı, hedef veri vermedi) |
| Reddedilen | **42** — curl `exitcode 97` (SOCKS proxy hatası) |
| Toplam | 128 + 42 = **170**, kayıp yok |
| Telefon tarafı ret satırı | **42 adet** `[cN] … tavan dolu (128) — REP 0x01` — curl'ün sayısıyla birebir |
| Tepe `[stats]` | `live=128 peak=156 relaying=128 total=131 redCap=42 redForeign=0` |
| Fan-out sonrası | `live=0` — **sayaç sızdırmıyor** |
| Thread sızıntısı | Yok: geriye `proxcell-accept` + `proxcell-stats` kaldı |
| Sızıntı sonrası duman testi | HTTP 200 / HTTPS 200 / hücresel çıkış IP'si — proxy tam çalışıyor |

**`peakLive` tavanı aşıyor ve bu doğru.** `peak=156`, tavan 128. Sebep: `live` sayacı
tavan kontrolünden **önce** artıyor (el sıkışma penceresi de tavana dahil olsun diye) ve
reddedilen bağlantıda `rejectOverCap`'in `finally`'sinde düşüyor. Yani `peakLive` "tepe
servis edilen" değil "tepe kabul edilmiş ve henüz kapanmamış". Adım 4a'nın tavan türetmesi
etkilenmiyor: o ölçümde hiç ret yoktu (`redCap=0`).

### Adım 5 ölçümü — hata yolları (01.10, test device ↔ MacBook)

Dördü de geçti. Sıra bilerek: ucuz ve risksiz olan (T4) ilk, radyoya dokunanlar sonra.

| # | Test | Sonuç |
| --- | --- | --- |
| **T4** | Durdur → Başlat ×3 | **Geçti.** Tek bind hatası veya `bind denemesi` retry'ı yok (`reuseAddress`), thread sayısı 2'de sabit, `dumpsys connectivity`'de **1 canlı istek** ve olay günlüğünde üç kusursuz RELEASE/REGISTER çifti (1968→1998→2000→2002). Her turda yeni netId, grup 5 GHz'de yeniden kuruldu, durdur→dinliyor ~450 ms |
| **T1** | İndirme ortasında hücresel kesme | **Geçti.** 100 MB indirme 8.16 sn'de 19.5 MB taşımışken veri kapatıldı: `onLost` → `1 dış soket kapatılıyor` → röle **3 ms sonra** kapandı (`[c7] … kapandı ms=7927`). curl `exitcode 18` (kısmi dosya) ile **aynı saniyede** döndü — dakikalarca asılmadı. `closeAllUpstream()` bağlı |
| **T2** | Hücresel yokken yeni bağlantı | **Geçti, iki dalda birden.** `[c5] REP 0x03: hücresel ağ yok` (IP literal → `openSocket`) ve `[c6] REP 0x03: hücresel ağ yok (DNS)` (hostname → `resolve`). Bu, kodda yazılı olup **doğrulanmamış son REP koduydu** |
| **T3** | Hücresel geri gelince | **Geçti.** Yeni netId ile `onAvailable` → `hücresel hazır: true` → sonraki `curl` hücresel çıkış IP'sini döndürdü, **uygulama yeniden başlatılmadan**. Plan kuralı 7 (`onLost`'ta unregister etmeme) üçüncü kez doğrulandı |
| — | ~~blackhole → connect zaman aşımı `REP 0x04`~~ | **ölü** (PEP). Kod yolu duruyor; Adım 4b'de araç olarak kullanıldı |
| — | ~~kapalı port → `REP 0x05`~~ | **ölü** (PEP). Kod yolu duruyor |

#### Ekran ölçütü — Adım 6'nın Adım 5'ten önce yazılmasının sebebi

Hücresel düşünce proxy kartı kırmızıya dönüp **"Tünel hazır değil — Hücresel ağ yok,
dış bağlantılar açılamıyor"** yazdı; geri gelince kendiliğinden düzeldi. Planın T1 ölçütü
buydu ve ters sırada logcat'ten okunmak zorunda kalınırdı.

#### Beklenmedik: `svc data disable` hücreseli kapalı **tutmuyor**

Uygulama `requestNetwork(CELLULAR)` tuttuğu için sistem veriyi kapattıktan **1–3 saniye
sonra yeni bir PDN kaldırıyor** (ölçüldü: netId 123→124 arası 3.4 sn, 124→125 arası 1.2 sn).
İlk T2 denemesi bu yüzden `REP 0x04` verdi: taze PDN'de `network` dolu ama DNS henüz
çalışmıyordu, yani proxy dürüstçe "çözümlenemedi" dedi. Kontrollü tekrarda (veri kapatıldıktan
1 sn sonra, null penceresi içinde) **iki dal da `REP 0x03`** verdi.

Sonuç ikili: ölçüm yöntemi için uyarı (hücresel kesinti penceresi saniyeler, dakikalar değil),
kod için Aşama 3 adayı (hostname dalında `isReady` yeni döndüyse `0x03` tercih edilebilir).

#### Uçak modu — tam radyo kaybı

Ayrı bir gözlem olarak koşuldu (Wi-Fi'ı da kapattığı için hücresel kaybını izole etmez;
T1–T3 bu yüzden mobil veriyle ölçüldü). Motor doğru davrandı: `hücresel ağ kayboldu` →
grup öldü → `proxy durumu: Stopped` → `dinleyici kapandı` → `[stats] bitti: … live=0`.
Ekran **"Hata — Wi-Fi Direct kapalı"** gösterdi, buton "Başlat"a döndü, proxy kartı gizlendi.
Çökme ve sızıntı yok. Uçak modu kapatılınca modem **EDGE'e düşmedi** (`rsrp=-77`), geçen
oturumun arızası tekrarlamadı.

### Adım 6 — doğrulama (01.10, test device)

| Doğrulanan | Sonuç |
| --- | --- |
| Proxy kartı, tünel hazırken | "Tünel hazır" + kopyalanabilir `192.168.49.1:1080` + sistem SOCKS notu |
| Proxy kartı, hücresel yokken | Kırmızı: "Hücresel ağ yok — dış bağlantılar açılamıyor" |
| Kart grup yokken | Gizli (`state.isActive` false) — uçak modunda doğrulandı |
| `cellularReady` akışa basılıyor | Evet: `onCellularChanged` → `publishCurrent()` — kartın rengi P2P olayı olmadan değişiyor |
| Prob silindi | Altı yer + ölü kalan `running`/`main` alanları; depoda tek `probeCellular` izi yok |
| `flutter analyze` / `--debug` / `--release` | Üçü de temiz |
| Release izinleri (§4.5 değişmezi) | `INTERNET` var, `NEARBY_WIFI_DEVICES`+`neverForLocation` yerinde, `ACCESS_FINE_LOCATION` **yok** |
| Probsuz derlemeyle uçtan uca | HTTP 200 / HTTPS 200 / çıkış IP'si `203.0.113.23` (hücresel) |

**Ölçülmeyen:** `getState` yolu — Kotlin servis ediyor ama Dart'ta çağıran yok, cihazda
tetiklenmedi. Sayaç değerleri `[stats]` üzerinden doğrulandı (aynı `Atomic*` nesneleri).

### Bu oturumun ortam arızası — telefonda açık arama

Yarım saat yiyen ikinci olay, yine kod değil ortam. Telefonda oturum boyunca **aktif bir
arama** vardı (ekran görüntülerindeki yeşil sayaç) ve Samsung'un `incallui`'si aralıklarla
öne geçip Proxcell'i arka plana attı. Belirti bilinen üçlüydü: ping geçiyor, dinleyici
açık, **logcat sessiz** — ve bu kez teşhis doğrudan `topResumedActivity`'den geldi
(`com.samsung.android.incallui`), ağ hata ayıklamasına hiç girilmedi. PROGRESS'in önceki
oturumda yazdığı not **tam olarak işe yaradı.**

İki test turu (ilk sızıntı kontrolü ve ilk T1/T2/T3) bu yüzden geçersiz çıktı ve
uygulama öne alınıp tekrarlandı. Aşama 4'ün ön plan servisi bu sınıfı tamamen kaldıracak.

### Adım 6 — yazılan kod (01.10)

Durum artık proxy ve hücresel katmanı da taşıyor. Hepsi **eklemeli**: Aşama 1'in yedi
anahtarı ve ekranı bozulmadı. `flutter analyze` temiz, `flutter build apk --debug` ve
`--release` geçiyor.

**Tasarım kararı — push/pull ayrımı.** `snapshot()` hem akışa basılan hem `getState`in
çektiği harita olduğu için sayaçları oraya koymak olay başına yayın demekti: bir sayfa
yüklemede binlerce olay, §7'nin "seyrek arayüz güncellemesi" maddesinin doğrudan ihlali.
İkiye ayrıldı:

| | İçerik | Yön |
| --- | --- | --- |
| `snapshot(p2pState)` | p2p + `proxyState.toMap()` + `cellularReady` + `cellularInterface` | **basılır** (EventChannel) |
| `currentState()` | `snapshot(...)` + `activeConnections` / `bytesUp` / `bytesDown` | **çekilir** (`getState`) |

`activeConnections` olarak `live` seçildi, `relaying` değil: tavanın saydığı sayaç o ve
Adım 4a'da bağımsız doğrulandı (aynı anda `/proc/net/tcp6`'da est=5 ↔ `live=5`).

**İki hata yakalandı ve düzeltildi — ikisi de kod okunurken, cihazda değil:**

| Bulgu | Neden önemli |
| --- | --- |
| `publish()` yalnızca `onP2pState`'ten çağrılıyordu | Hücresel ağın düşmesi bir P2P olayı üretmiyor — yani `cellularReady` ekrana **hiç ulaşmayacaktı**. Adım 5'in 1. testinin dayandığı yol tam olarak bu. `onProxyState` ve `onCellularChanged` artık `publishCurrent()` çağırıyor |
| `stop()` sonunda `cellularReady = false` yazılıyor ama yayın yok | `binder.stop()` listener'ı null'ladığı için callback geri gelmiyor: son yayın `cellularReady: true` ile kalıyordu, yani **durdurulmuş motor ekranda hücresel hazır görünüyordu.** Belgelenmiş `proxy → p2p → binder` sırası bozulmadı, sonuna açık bir `publishCurrent()` eklendi |

Ayrıca `P2pGroupManager.state` `@Volatile` yapıldı: Adım 6 onu ilk kez başka thread'den
okutuyor (`onCellularChanged` ConnectivityService'in thread'inden geliyor). `publish()`
zaten `state`'i `onState`'ten **önce** yazıyor, yani callback içinden okunan değer bayat
değil — doğrulandı, varsayılmadı.

**Ekran:** `_NoInternetNote` silindi (Aşama 1 metniydi, artık yanlış bilgi veriyordu),
yerine `_ProxyCard` geldi. Kart `isTunnelReady`'ye bakıyor — grup ayakta + dinleyici açık
+ hücresel geçerli — ve hazır değilse **hangi koşulun düştüğünü** yazıyor. "Çalışmıyor"
demek teşhis değil; §7 uygulamanın işini "sessiz başarısızlığı önlemek" diye tanımlıyor.
Hazırken macOS'a girilecek satırı mevcut `_CopyRow` ile gösteriyor.

**Canlı sayaç render edilmiyor** — akış olayları sayaç taşımadığı için UI'da null'a
düşüp titrerdi. Alanlar modelde duruyor, `getState` servis ediyor; canlı gösterim timer +
coalescing tasarımı ister ve o Aşama 5'in işi.

Hepsi cihazda doğrulandı — yukarıdaki "Adım 6 — doğrulama" tablosu.

### Adım 5 — yeniden tasarımın gerekçesi

Planın dört testinden **ikisi bu operatörde geçersiz**: operatör ağındaki TCP hızlandırıcı
(PEP) her SYN'i cevaplıyor, yani `connect()` hedefe değil araya giren kutuya tamamlanıyor
(aşağıdaki Adım 3 bulgusu). Blackhole hedefi bağlanıyor, kapalı port da cevap veriyor —
`REP 0x04`'ün connect-zaman-aşımı dalı ve `REP 0x05` tetiklenemiyor.

Yerine konan: **uçak modu/veri kesintisi açıkken yeni bağlantı → `REP 0x03`.** Seçimin
sebebi sadece boşluk doldurmak değildi; `REP 0x03` kodda yazılı olup hiç görülmemiş **tek**
REP koduydu (`0x01` Adım 2b'de, `0x04`'ün DNS dalı Adım 3'te zaten görülmüştü).

İki ölü yol **koddan silinmedi**: doğru yazılmışlar, yalnızca bu operatörde tetiklenemiyorlar.
Başka bir operatörde ya da Wi-Fi upstream'de üretilebilirler. Silmek, çalışan kodu ölçüm
kolaylığı için atmak olurdu.

Sonuçlar yukarıdaki "Adım 5 ölçümü" bölümünde.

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

## Firefox teşhisi (05.10) — hipotez ölçümle çürüdü

**Soru:** Kullanıcı aynı proxy ayarlarıyla Safari'de geziyor ama Firefox hiçbir sayfa
açmıyor. Suç kimde?

**Yöntem — Mac ağdan düşmeden.** `adb forward` + **geçici bir Firefox profili**
(`-profile ... -no-remote -new-instance`), SOCKS5 `127.0.0.1:1080`. Kullanıcının kendi
profiline, sistem proxy ayarlarına ve ağına hiç dokunulmadı. `socks_remote_dns` bilerek
**yazılmadı**: amaç varsayılan davranışı ölçmek.

| Ölçüm | Sonuç |
| --- | --- |
| Toplam bağlantı / veri | **60 bağlantı, ↓2.74 MB ↑51 kB**, tepe eşzamanlı 26 |
| Sayfa açıldı mı | Evet — `example.com:80` gerçek bayt taşıdı (↑74 ↓946), ardından onlarca Mozilla servisi |
| El sıkışma reddi | **0** (`redCap=0 redForeign=0`, tek `REP` hatası yok) |
| Tek hata satırı | `[c33] services.addons.mozilla.org:443 IO hatası: Broken pipe` — istemci erken kapattı, el sıkışmayla ilgisi yok |
| **IP literal ile gelen bağlantı** | **0** — hedeflerin **hepsi** hostname olarak geldi |

**Çürüyen hipotez.** PROGRESS 01.10'dan beri "şüpheli `network.proxy.socks_remote_dns` +
DoH; grupta DNS yok, Firefox yerel çözümleme yapıp tek bayt göndermeden ölüyor" diyordu ve
03.10'un sıralaması kısmen buna dayanıyordu. **Yanlış:** Firefox uzak DNS'i varsayılan olarak
kullanıyor (sıfır IP literal), kullanıcının canlı profilinde de `socks_remote_dns=true`
yazılı. Yani grupta DNS olmaması Firefox'u açıklamıyor.

### Kullanıcının canlı profili (salt okunur: `exxekz7o.default-release-1`)

| Ayar | Değer | Etkisi |
| --- | --- | --- |
| `network.proxy.type` | **yok = varsayılan (5)** | "Sistem ayarlarını kullan" — yani Firefox macOS'un ayarına bakıyor |
| `socks_remote_dns` | `true` | Uzak DNS açık |
| `network.proxy.http` | `192.168.49.1:1080` + `share_proxy_settings=true` | NetShare'den kalma. type=5 iken **etkisiz**, ama elle moda geçilirse HTTP proxy'yi SOCKS portuna gösterir ve her sayfa reddedilir |
| `autoconfig_url` | `~/.config/netshare/netshare.pac` → `return "DIRECT"` | NetShare kalıntısı, type=5 iken etkisiz |
| Proxy eklentileri | FoxyProxy / Browsec / Windscribe **kurulu değil** | Yalnız araç çubuğu geçmişinde kalmışlar; aktif tek üçüncü parti eklenti uBlock Origin |

### ✅ Kapandı (05.10 gecesi) — hipotez kanıtlandı

Kalan hipotez şuydu: proxy Firefox'a hizmet verebildiğine göre arızanın yeri Firefox'un
proxy'yi **bulması**; `type=5` ile macOS'un sistem **SOCKS** ayarı devralınmıyor. Firefox
hiç proxy kullanmıyor, grupta da internet olmadığı için **hiçbir** sayfa açılmıyor —
belirtiyle birebir uyuyordu (yarım açılan sayfa yok).

**Kullanıcının gözlemi hipotezi doğruladı.** Aşama 3 / Adım 3'ün getirdiği HTTP portuyla
Firefox **iki ayrı kurulumda da** geziyor:

| Kurulum | Sonuç |
| --- | --- |
| macOS sistem ayarları: *Web Proxy (HTTP)* + *Secure Web Proxy (HTTPS)* = `192.168.49.1:8080` | **Çalışıyor** |
| Firefox'un kendi elle ayar formu (`type=1`), http/ssl = `192.168.49.1:8080` | **Çalışıyor** |

İkisinin birden çalışması belirleyici: arıza Firefox'un proxy **keşfinde** değil
**protokolünde**. Firefox sistem SOCKS alanını devralmıyor, sistem HTTP alanını
devralıyor. Logcat gözlemine gerek kalmadı — iki pozitif sonuç negatif gözlemin yerini
tuttu. ARCHITECTURE.md §6'nın istemci tablosuna satır yazıldı.

**Yan sonuç — §10 soru 2'ye veri:** elle ayar yolu macOS'ta üç tarayıcıda da (Safari,
Chrome, Firefox) çalışıyor, yani PAC macOS için gerekmiyor. Windows hâlâ denenmedi.

### Küçük borç: `atypLabel` ölü alan

`Socks5Handshake.atypLabel` hesaplanıyor ama **hiçbir yere yazılmıyor** — Aşama 2'de "uzak
DNS kanıtı bu değerde" diye konmuştu, selector yeniden yazımında (Adım 1) log satırı düştü.
Bu teşhiste yerini tünel log satırı tuttu (hedef `host ?: IP` olarak basılıyor), o yüzden
engelleyici değil. Ya loglanmalı ya silinmeli.

---

## Aşama 3 — Proxy'yi ciddileştir  [4/4] ✅ TAMAMLANDI

Selector döngüsü, tampon havuzu, çoklu bağlantı, zaman aşımı yönetimi, HTTP CONNECT.
Başarı ölçütü: *normal gezinme akıcı, birden fazla sekme sorunsuz.*

> **Kalemler bitti, başarı ölçütü henüz ölçülmedi.** Dördü de yazıldı ve cihazda
> doğrulandı; §9'un ölçütü insan gezinmesi gerektirdiği için ayrı bir oturumun işi
> (yukarıdaki "Sıra", madde 1). Betik hazır.

### Adım 2 ölçümü — tampon havuzu (05.10 gece, test device)

**Adımın sonucu negatif ve bu bir bulgu.** `BufferPool.kt` yazıldı, üç ayrı derleme
cihazda birebir aynı turla ölçüldü, havuz **ölçümle çürüdü ve çıkarıldı**. Geriye
ölçülü kazancı olan tek parça kaldı: el sıkışma tamponlarının röle fazına girerken
bırakılması.

#### Ölçüm aleti — `dumpsys` PSS'i değil, `Heap Alloc`

İlk tur PSS ile koşuldu ve **hiçbir şey göstermedi**: 127 eşzamanlı tünelde (aritmetikle
~4 MB tampon) `TOTAL PSS` hiç oynamadı. Sebep ART'ın zaten kirli tuttuğu 27 MB'lık
heap'i — 4 MB'lık hareket sayfa düzeyinde görünmüyor. Alet değiştirildi:
`dumpsys meminfo`'nun **`Heap Alloc` sütunu** (`$9`), yani tahsis edici düzeyindeki
sayı. Uygulamaya enstrümantasyon eklemek gerekmedi ve aynı alet **değiştirilmemiş eski
derlemede de** çalıştı — taban ölçümü bu yüzden mümkün oldu.

#### Üç derleme, aynı tur (720 bağlantılık churn + 170 paralel fan-out)

| Dalvik `Heap Alloc` | taban (havuzsuz) | havuzlu | **son (erken bırakma, havuzsuz)** |
| --- | --- | --- | --- |
| boşta | 2904k | 2800k | 2880k |
| SOCKS fan-out tepesi (128 tünel) | 8308k | 8209k | **8204k** |
| fan-out sonrası | 3036k | **4249k** | 3012k |
| **120 eşzamanlı HTTP (CONNECT) tüneli, tepe** | **8940k** | 8164k | **7848k** |
| GC satırı (pid filtreli) | 6 | 6 | 6 |
| `native` tahsis | hiç oynamadı | hiç oynamadı | hiç oynamadı |

#### Havuzu çürüten üç ölçüm

1. **Tahsisten tetiklenen tek bir GC yok.** Üç turun hepsinde 6 GC var ve **hepsi
   `Explicit`** — Flutter'ın 5-6 saniyede bir çağırdığı `System.gc()`. Taban turu 720
   bağlantıda ~24 MB tahsis ediyor ve ART'ın 24 MB boş heap'i bunu hiç zorlanmadan
   yutuyor. **Havuzun hafifleteceği bir baskı mevcut değil.**
2. **`allocateDirect` Android'de belleği Java heap'inden çıkarmıyor.** Havuzun tasarım
   gerekçelerinden biri buydu; ölçümde `native` tahsis üç derlemede de hiç oynamadı.
   libcore doğrudan tamponları non-movable `byte[]` ile destekliyor, yani off-heap'e
   taşıma JVM'de doğru, **Android'de yanlış**.
3. **Havuz dinlenmede ~1.5 MB tutuyordu** (fan-out sonrası 3036k → 4249k). §4.1 küçük
   RAM ayak izini hedef koyuyor; kalıcı tutma tam olarak azaltılmak istenen şey.

**Asıl sebep iş yükünün şeklinde:** tampon churn'ü **veri hızına değil bağlantı açılma
hızına** bağlı. Röle tamponu bağlantı başına bir kez ayrılıyor, 50 MB'lık indirme bir
daha tampon ayırmıyor. Tarayıcı gezinmesi 180 saniyede ~190 bağlantı açıyor — saniyede
bir. Havuzun çözdüğü problem bu iş yükünde yok.

#### Kalan: erken bırakma

`Conn.inBuf` ve `outBuf` kabulde ayrılıp `closeConn`'a kadar yaşıyordu, oysa röle fazında
ikisine de dokunulmuyor: artan baytlar rölenin tamponuna kopyalanmış, kontrol baytları
`control`a alınmış durumda. Yani röle fazındaki her HTTP bağlantısı 32 KiB rölenin
**üstüne** 9 KiB ölü yük taşıyordu. `connected()` artık ikisini de orada bırakıyor.

**Ölçüldü:** 120 eşzamanlı CONNECT tünelinde tepe **8940k → 7848k**. Aradaki **1092 kB**,
aritmetiğin söylediği sayının kendisi: 120 × 9 KiB = 1080 kB. SOCKS yolunda fark yok ve
olmamalı — oradaki el sıkışma tamponu 512 bayt.

Bırakma güvenli yapıldı: referanslar null'lanıyor ve bırakıldıktan sonra erişim sessizce
bozulmak yerine `error()` ile bağırıyor. İstisna `handle`'ın `RuntimeException` dalına
düşüyor, yani yığın izi basılıp **yalnız o bağlantı** kapanıyor (Adım 3a'nın §7
sertleştirmesi). Üç turda tek bir tetiklenme yok.

#### Regresyon

| Test | Sonuç |
| --- | --- |
| `usbtest.sh` duman | HTTP 200 / HTTPS 200 (`tls=0`) / çıkış IP `198.51.100.87` (hücresel) / 12 paralel 200 |
| 720 bağlantılık churn (60 tur × 12 paralel HTTPS) | **0 başarısız curl**, 16 sn |
| 170 paralel fan-out | `live=128 peak=170 redCap=42`, fan-out sonrası **`live=0`** — taban turuyla birebir |
| Beklenmedik hata / havuz uyarısı | **0** |
| `flutter analyze` / `--debug` / `--release` | Üçü de temiz |
| Release izinleri (§4.5) | `INTERNET` var, `NEARBY_WIFI_DEVICES`+`neverForLocation` yerinde, `ACCESS_FINE_LOCATION` **yok** |

#### Ölçülmeyen

- **İnsan gezinmesi penceresi** — §9'un Aşama 3 başarı ölçütü. Betik güncellendi ama
  koşulmadı (Mac'i ağdan düşürüyor ve insan eli gerekiyor). Sıranın 1. maddesi.
- **Radyo turlar arasında değişti** (taban LTE, son turlar 5G). Tahsis sayılarını
  etkilemiyor ama churn turunun süresi (16-17 sn) karşılaştırmalı bir hız ölçümü değil.

### Adım 3 ölçümü — HTTP proxy (05.10, test device)

Ölçümlerin tamamı USB yolundan; Mac kendi ağında kaldı.

| Test | Sonuç |
| --- | --- |
| İki dinleyici | `dinliyor: SOCKS5 192.168.49.1:1080 + HTTP 192.168.49.1:8080` |
| CONNECT (`https`) | `200`, çıkış IP'si `198.51.100.87` — SOCKS portuyla **aynı** hücresel IP |
| Düz `http` (3b) | `200`, gerçek gövde (example.com 577 B, info.cern.ch 646 B, httpbin 252 B) |
| POST gövdesi | httpbin isteği aynen aldı (`Content-Length: 18`, form verisi), `origin` hücresel IP |
| **Aynı çağrıda iki farklı host** | İkisi de **doğru içerikle** 200; telefon tarafında **iki ayrı bağlantı** (`[c5]`, `[c6]`) — `Connection: close` yeniden kullanımı kesiyor |
| `Proxy-Connection` | Upstream'e taşınmıyor (httpbin'in yankıladığı başlıklarda yok) |
| SOCKS5 regresyonu | `200`, değişmemiş |
| 12 paralel karışık (iki port) | 12/12 `200` |
| **Tavan turu, 170 paralel (HTTP portundan)** | `live=128 peak=170 redCap=42` — **Adım 1'in sayılarıyla birebir**; fan-out sonrası `live=0` |
| Hata cevabı istemciye ulaşıyor | `curl: (56) CONNECT tunnel failed, response 502` |
| 9 KB başlık | `502`, logcat: `başlık bloğu 7680 baytı aştı` |
| Çöp bayt (`JUNKJUNK`) | Kapatıldı, logcat: `bozuk istek satırı: JUNKJUNK` |
| Beklenmedik hata sayısı | **0** |
| **Firefox, Windows kurulumunun birebir taklidi** | `type=1`, `http`/`ssl` = `:8080`, `share_proxy_settings=true` → HTTPS siteler açıldı (3.4 MB); 3b'den sonra Firefox'un düz HTTP captive-portal kontrolleri de geçti |
| `flutter analyze` / `--debug` / `--release` / §4.5 izinleri | Temiz |

#### Cihazda yakalanan hata: 16 baytlık kontrol tamponu süreci öldürdü

İlk düz HTTP isteği `BufferOverflowException` ile **bütün süreci** düşürdü. `Conn.outBuf`
16 bayta sabitti — SOCKS5'in en kötü haline göre (yöntem cevabı 2 + REP 10). HTTP'nin ret
cevabı durum satırı + başlık + gövde, yani yüzlerce bayt. Selector thread'inde yakalanmamış
istisna süreci öldürüyor, yani **tek bozuk istek bağlı dizüstünün internetini kesiyordu.**

İki katmanda düzeltildi:

1. Tampon boyutu artık protokolün bildiği bir şey (`ProxyHandshake.controlBufferSize`):
   SOCKS5'te 16, HTTP'de 1 KiB.
2. **§7 sertleştirmesi:** `handle()` artık `RuntimeException`'ı da yakalıyor — yığın izi
   `Log.e` ile basılıyor ve **yalnız o bağlantı** kapanıyor. Hata yutulmuyor, ama bir
   bağlantının hatası bütün tüneli öldürmüyor. §7 "uygulamanın ölmesi diğer bütün
   hatalardan yıkıcı" diyor; bu kural artık kodda da yazılı.

Düzeltme sonrası 170 paralel ret turu (çökmenin çıktığı kod yolu) sorunsuz geçti.

#### Düz HTTP'nin tasarımı — keep-alive niçin sorun, `Connection: close` niçin çözüm

ARCHITECTURE.md §10 düz HTTP ayrıştırmayı "yapılmayacak — **somut ihtiyaç çıkarsa**" diye
bırakmıştı. İhtiyaç çıktı: sistem HTTP proxy ayarlandığında `https://` CONNECT ile gelir
ama `http://` **absolute-form** istek olarak gelir (`GET http://site/yol HTTP/1.1`).
Kullanıcı düz http sitelerin de açılmasını istedi.

Zor olan düz HTTP değil, **keep-alive**: bir proxy bağlantısı arka arkaya farklı host'lara
istek taşıyabiliyor; körü körüne röle yapan proxy ikinci isteği yanlış sunucuya gönderir —
sessiz ve kötü bir hata. Doğru çözümü cevabı ayrıştırmak, yani tam bir HTTP proxy yazmak.
Gerekmedi: istek başlığı yeniden yazılırken `Connection: close` konuyor, sunucu cevabı
verip kapatıyor, istemci sonraki istek için yeni bağlantı açıyor. **Cevaba hiç
dokunulmuyor** — §10'un sınırı duruyor. Ölçümde doğrulandı: iki farklı host iki ayrı
bağlantıya düştü.

**Kabul edilen sınır:** istemci cevabı beklemeden aynı bağlantıda ikinci bir istek
gönderirse (HTTP pipelining) o istek ilk host'a gider. Tarayıcılar pipelining'i varsayılan
kapalı tutuyor ve `Connection: close` yeniden kullanımı zaten caydırıyor.

#### Ortam notu: `neverssl.com` bu operatörde kararsız

Düz HTTP testinde `neverssl.com` bazen boş cevap verdi. **Kod suçsuz:** aynı host `:443`
üzerinden hem CONNECT'te hem **SOCKS5'te** (günlerdir çalışan kod yolu) düşüyor, `:80` ise
tekrarlarda bir kez `200` verdi. Host'a/rotaya özgü; `example.com`, `info.cern.ch` ve
`httpbin.org` istikrarlı çalışıyor.

Ayrıca yarım saatlik bir yanlış iz: `adb forward` kuralları sessizce düşmüştü ve **bütün**
testler `000` vermeye başlamıştı. Kontrol komutu: `adb forward --list` — boşsa kuralları
yeniden kur. Tuzak tablosuna eklendi.


- [x] **Adım 0** — Boşta zaman aşımı + ölçüm yolunun USB'ye taşınması
      · **doğrulandı: test device ↔ MacBook / 01.10 akşam**
      · `net/ConnectionRelay.kt` (boşta takibi + `abort`), `net/BlockingSocksServer.kt`
        (röle kaydı, süpürücü, `stop()` düzeltmesi, loopback izni),
        `net/CellularBinder.kt` (`readyForMs`), `engine/ProxcellEngine.kt` (iki düzeltme)
      · Yeni betikler: `usbtest.sh`, `idletest.sh`, `netfix.sh`, `precheck.sh`,
        `lib/macnet.sh`; `mactest.sh` ve `browsetest.sh` ortak kütüphaneye bağlandı
- [x] **Adım 1** — Selector döngüsü (`NioProxyServer.kt`)
      · **doğrulandı: test device ↔ MacBook / 01.10 gece** — ölçümler aşağıda
      · `net/NioProxyServer.kt` (yeni), `net/Socks5Handshake.kt` (artımlı ayrıştırıcı),
        `net/ConnectionRelay.kt` (thread'siz röle + geri baskı), `net/CellularBinder.kt`
        (`bindChannel`, soket kaydı kaldırıldı), `engine/ProxcellEngine.kt`;
        `net/BlockingSocksServer.kt` **silindi**
      · Yanında: ölü proxy düzeltmesi cihazda üretildi, Adım 4 ölçümle kapandı
- [x] **Adım 3** — HTTP proxy, ikinci portta (8080) · **doğrulandı: test device / 05.10**
      · `net/ProxyHandshake.kt` (yeni ortak sözleşme), `net/HttpProxyHandshake.kt` (yeni),
        `net/Socks5Handshake.kt`, `net/NioProxyServer.kt`, `net/ConnectionRelay.kt`,
        `net/ProxyState.kt`, `bridge/Channels.kt`, `service/NotificationFactory.kt`,
        `lib/` (iki satırlı proxy kartı)
      · 3a CONNECT + 3b düz HTTP; ölçümler aşağıda. **Windows dizüstü hâlâ denenmedi**
        (cihaz yok) — §10 soru 2 açık
- [x] **Adım 2** — Tampon havuzu → **yazıldı, ölçüldü, çıkarıldı** · **doğrulandı: test device / 05.10**
      · `net/NioProxyServer.kt` (el sıkışma tamponları bırakılabilir hale geldi),
        `net/ConnectionRelay.kt` (yalnız yorum), `scripts/browsetest.sh` +
        `scripts/lib/macnet.sh` (iki portlu ölçüm + bellek/GC örnekleme)
      · `net/BufferPool.kt` yazıldı, üç turda ölçüldü ve **silindi** — ölçüm aşağıda
      · Adımdan kalan: **el sıkışma tamponlarının erken bırakılması**, ölçülü kazanç
- [x] ~~**Adım 4** — wildcard bind'den dönüş~~ → **kapandı, ölçümle** (aşağıda)

### Adım 1 ölçümü — selector döngüsü (01.10 gece, test device ↔ MacBook)

Aşamanın asıl kalemi. Ölçümlerin tamamı USB yolundan (`adb forward`), yalnız Wi-Fi Direct
turu `mactest.sh` ile.

#### Thread sayısı — adımın var oluş sebebi

| Ölçüm | Aşama 2 (bloklayan) | Aşama 3 / Adım 1 (selector) |
| --- | --- | --- |
| Boşta | 2 (`accept` + `stats`) | **5** (1 `proxcell-net` + 4 `proxcell-dns`) |
| 51 tünelde (Adım 4a) | **91** | — |
| 60 eşzamanlı tünelde | ~122 (beklenen: 2/tünel) | **5 — tepe, değişmedi** |

Tünel başına thread sıfır. DNS havuzu 30 sn boşta kaldıktan sonra kendini topluyor
(`allowCoreThreadTimeOut`), yani boşta oturumda sayı 1'e iniyor.

#### Fonksiyonel regresyon

| Test | Sonuç |
| --- | --- |
| `usbtest.sh` duman | HTTP 200 / HTTPS 200 (`tls=0`) / çıkış IP'si hücresel / 12 paralel 200 |
| 60 paralel bağlantı | **60/60 `200`**, `peak=60 total=75`, fan-out sonrası `live=0` |
| Hata satırı (60 paralel turunda) | **0** — tek `reddedildi`/`zaman aşımı`/`IO hatası` yok |
| `mactest.sh` (gerçek Wi-Fi Direct) | Mac `192.168.49.201`, HTTP 200 / HTTPS 200 / çıkış IP'si `203.0.113.171`; eş filtresi geçirdi, geri dönüş otomatik |
| `flutter analyze` / `--debug` / `--release` | Üçü de temiz |
| Release izinleri (§4.5 değişmezi) | `INTERNET` var, `NEARBY_WIFI_DEVICES`+`neverForLocation` yerinde, `ACCESS_FINE_LOCATION` **yok** |

#### Tavan ve ret yolu — Adım 4b'nin birebir tekrarı

170 paralel `curl` → `192.0.2.1` (PEP her SYN'i cevapladığı için soketler canlı kalıyor).

| Ölçüm | Adım 4b (bloklayan) | Adım 1 (selector) |
| --- | --- | --- |
| Servis edilen | 128 (curl 52) | **128 (curl 52)** |
| Reddedilen | 42 (curl 97) | **42 (curl 97)** |
| Telefon tarafı `tavan dolu` satırı | 42 | **42** |
| Fan-out sonrası `live` | 0 | **0** |
| Tepe `live` | 156 | **170** |

**`peakLive` 156'dan 170'e çıktı ve bu doğru.** Sayacın anlamı değişmedi ("kabul edilmiş ve
henüz kapanmamış"): bloklayan sürümde reddedilen bağlantı kendi thread'ini bekliyordu ve
bir kısmı tepe ölçülmeden düşüyordu. Selector'da 170 bağlantının hepsi aynı turda kabul
ediliyor, yani tepe artık gerçekten eşzamanlı sayı. Tavanın kendisi (128) etkilenmiyor.

#### Boşta süpürücüsü

Üretim eşiği 300 sn olduğu için iki ayrı tur — Adım 0'ın yöntemi.

| Eşik | Pencere | Sonuç |
| --- | --- | --- |
| 300 sn (üretim) | 105 sn | **0/4 toplandı** — erken toplama yok; tüneller 113-120 sn boşta yaşadı |
| 30 sn (geçici derleme) | 60 sn | **4/4 toplandı**, 30 / 31 / 33 / 30 sn'de, `closedIdle=4` |

Adım 0'ın bloklayan sürümdeki ölçümü 30/31/33/33 sn idi — **granülasyon ve davranış aynı**.
Log biçimi korundu (`boşta Ns — kapatılıyor` + `kapandı … (boşta Ns)`), yani `idletest.sh`'in
grep'leri değişmeden çalışıyor.

#### T1 regresyonu — hücresel kaybında kapatma sahipliği değişti

Açık tünelleri kapatma işi `CellularBinder.onLost`'tan `NioProxyServer`'ın görev kuyruğuna
taşındı (selector'da soketlerin sahibi tek thread; `ConnectivityService`'in thread'inden
kanal kapatmak iptal edilmiş anahtar yarışları üretir). Ölçüt Adım 5'in T1'iyle aynı:

| Ölçüm | Değer |
| --- | --- |
| Kesme anı | indirmenin 8. saniyesi (`svc data disable`), 43.3 MB taşınmışken |
| `onLost` → tünel kapandı | **1 ms** (`23:44:57.254` → `.255`) — Aşama 2'de 3 ms |
| İstemci tarafı | `curl exitcode=18` (kısmi dosya), **aynı saniyede** döndü |
| Hücresel geri gelişi | 0.47 sn sonra yeni PDN, uygulama yeniden başlatılmadan |

#### Yan bulgu: hız

| | Adım 3 (5G) | Adım 4 (zayıf LTE) | Adım 1 (selector, LTE) |
| --- | --- | --- | --- |
| Ölçülen | 645 KB/s | 108–119 KB/s | **3.9–5.2 MB/s** (Cloudflare / Hetzner) |

**Kontrollü karşılaştırma değil** — radyo koşulları farklı ve telefonun kendi hızı aynı anda
ölçülmedi (§Adım 4'ün aynı uyarısı). Söylediği tek şey: selector rölesi bu hızlarda darboğaz
değil.

### Adım 1 — ölçülen tasarım kararları

#### Mühürleme probu: `bindSocket(channel.socket())` çalışıyor

Selector `SocketChannel` istiyor, `CellularBinder.openSocket` ise bloklayan `Socket`
üretiyordu. `Network.bindSocket`'in `(Socket)` aşırı yüklemesi derleniyor ama **kanal
adaptörünü gerçekten mühürlediği ölçülmemişti**; kod yazılmadan önce geçici probla ölçüldü
(Aşama 2 / Adım 1'in `DebugCellularProbe` kalıbı). Prob doğrulandıktan sonra silindi.

Koşullar: P2P grubu ayakta, telefon bir AP'ye bağlı, **aktif varsayılan ağ `wlan0`** — yani
§4.4 tablosunun zor vakası (senaryo C), no-op tuzağı (senaryo D) değil.

| Yol | Yerel adres | Çıkış IP'si |
| --- | --- | --- |
| Mühürlü `Socket` (bilinen doğru) | 172.31.0.10 (rmnet) | 198.51.100.154 |
| Mühürlü `SocketChannel` (sınanan) | 172.31.0.10 | **198.51.100.154** |
| Mühürsüz `SocketChannel` (kontrol) | 192.168.1.50 (wlan0) | 203.0.113.31 |

Kontrol sütunu sonradan eklendi: onsuz "kanal hücreselden çıktı" ile "hücresel zaten
varsayılan ağdı" ayrılamıyordu.

#### Adım 4 kapandı: P2P ağı görünüyor ama dinleyici ona mühürlenemiyor

PROGRESS Aşama 2'den beri "Os.socket + P2P ağına `Network.bindSocket(FileDescriptor)` ile
wildcard'dan dönülebilir" diye yazıyordu. İki parça da ölçüldü:

| Soru | Cevap |
| --- | --- |
| P2P arayüzünün uygulamadan görünen bir `Network`'ü var mı | **Var.** `cm.allNetworks` dörtlü döndü: `rmnet1`, `wlan0`, `rmnet0`, **`p2p-wlan0-0`** (netId 154, `Transports: WIFI`, `LOCAL_NETWORK`, VALIDATED). `dumpsys` değil, uygulamanın kendi görüşü |
| Dinleyici o ağa mühürlenebilir mi | **Hayır — public API yok.** `Network.bindSocket` yalnız `Socket` / `DatagramSocket` / `FileDescriptor` alıyor; `ServerSocketChannel.socket()` bir `ServerSocket` ve fd'sine SDK'dan erişim yok. `Os.socket` + `bindSocket(fd)` yolu fd'yi veriyor ama o fd'den `SocketChannel` üretilemiyor, yani selector'a kaydedilemiyor |

**Sonuç: wildcard + accept anında eş filtresi kalıyor** — artık "açık iş" değil, gerekçesi
ölçülmüş bir karar. Risk zaten ölçülmüştü: hücresel IPv4 CGNAT arkasında, eş filtresi
grup dışından gelen bağlantıya hizmet vermiyor. Yeniden açılması için ya SDK'nın
`ServerSocket` aşırı yüklemesi eklemesi ya da §9'un `Os.poll` tabanlı bir röleye geçmesi
gerekir; ikincisi bu oturumda açıkça reddedildi.

#### Ölü proxy düzeltmesi — artık ölçüldü

`Failed` → `proxy = null` (Adım 0) kod okumasıyla kalmıştı. Üretildi:

1. `adb shell toybox nc` ile `:1080` kapıldı (shell UID, wildcard).
2. Başlat → **5 bind denemesi** `Address already in use` → `ProxyState.Failed`.
3. Ekran: **"Tünel hazır değil — Dinleyici açılamadı: Address already in use / Bu haldeyken
   dizüstü internete çıkamaz."** Grup ayakta, SSID ve parola görünüyor.
4. `nc` öldürüldü, MacBook gruba katıldı (`CONNECTION_CHANGED` → `Active` → `ensureProxy`).
5. **`23:48:21 Failed` → `23:49:16 SOCKS5 dinliyor`** — dinleyici uygulama yeniden
   başlatılmadan geri geldi, ardından HTTP 200 / HTTPS 200 / hücresel çıkış IP'si.

Düzeltme olmasaydı `ensureProxy` aynı adres için erken dönüp proxy'yi kalıcı ölü bırakacaktı.

### Adım 1 — davranışta bilerek değişen tek şey

El sıkışma zaman aşımı bloklayan sürümde `soTimeout` ile **okuma başına** 10 sn idi (Adım 2b'de
10 007 ms ölçülmüştü), yani damla damla gönderen bir istemci slotu süresiz tutabilirdi.
Selector'da süre **el sıkışmanın tamamı** için ve 5 sn'lik tikin çözünürlüğü kadar sapıyor:
10–15 sn. Daha sıkı bir kural, daha gevşek bir ölçüm.

### Adım 0 ölçümü — boşta tünel toplama (01.10, test device)

Ölçüm **USB üzerinden** (`adb forward`) koşuldu: MacBook kendi Wi-Fi'ında kaldığı için
pencere dakikalarca sürebildi. Gruba katılarak ölçmek 6 dakikalık bir kopma demekti.

| Ölçüm | 30 sn'lik eşik | 300 sn'lik eşik (üretim) |
| --- | --- | --- |
| Toplanan tünel | **4/4** | **3/3** |
| Toplanma anı (telefon tarafı `boşta Ns`) | 30 / 31 / 33 / 33 sn | 300 / 301 / 303 sn |
| Erken toplama | **yok** | **yok** |
| `closedIdle` sayacı | 4 | 3 |
| Başka sebeple kapanan | 0 | 0 |
| Fan-out sonrası `live` | 0 | 0 |

Granülasyon 5 sn: süpürme `statsLoop`'un mevcut tikinde koşuyor, yeni thread yok. Yani
"eşik + 0-5 sn" beklenen davranış, sapma değil.

**Erken toplama olmaması ölçümün asıl kalemi.** Boşta zaman aşımının riski tarayıcıyı
rahatsız etmek değil, sessiz ama canlı bir oturumu (SSH, IMAP IDLE) kesmek; 300 sn'lik
eşikte hiçbir tünel 300 sn dolmadan kapanmadı.

#### Beklenmedik: hiç bayt taşımamış tünel ~15 sn'de kopuyor

İlk ölçüm turu geçersiz çıktı: 5 sessiz tünelin hepsi **15.7 sn**'de kapandı ve
`closedIdle=0` idi — yani kapatan biz değildik. Hedef değiştirince de değişmedi:

| Hedef | Sıfır baytlı tünelin ömrü |
| --- | --- |
| example.com:443 | 15.7 sn |
| one.one.one.one:443 | 15.0 sn |
| tcpbin.com:4242 | 15.3 sn |
| github.com:22 (banner gönderiyor) | 24.1 sn |
| smtp.gmail.com:25 | 0.2 sn (operatör engeli) |

Hedeften bağımsız ~15 sn, operatör tarafını işaret ediyor — Adım 3'te bulunan PEP'in
sıfır baytlı akışları toplaması. **Sonuç ölçüm yöntemine ait:** boşta testinde tünel
gerçek bir istekle ısıtılmalı. `scripts/idletest.sh` artık TLS + GET koşup gövdeyi
boşaltıyor, sonra susuyor — tarayıcı keep-alive'ının birebir taklidi. Isıtılmış tünel
example.com'da 5 dakika boyunca ayakta kaldı, yani süpürücüyü gerçekten test etti.

### Adım 0 — `stop()` düzeltmesi (01.10, cihazda)

3 ısıtılmış tünel açıkken Durdur'a basıldı:

```
3 tünel kapatılıyor (proxy durduruldu)
[c35] example.com:443 proxy durduruldu — kapatılıyor     (×3)
[c35] … kapandı up=1679 down=6608 ms=13766 (proxy durduruldu)
[stats] bitti: peak=13 total=36 live=0 redCap=0 closedIdle=3
```

İstemci tarafı üç tünelde de **aynı saniyede** EOF gördü. Eskiden `stop()` yalnızca
dinleyiciyi kapatıyordu; tüneller kendi thread'lerinde bloklayan `read()`'te yaşamaya
devam ediyordu. `Engine.stop()` yolunda `CellularBinder.closeAllUpstream()` tesadüfen
temizliyordu ama `ensureProxy()` grup adresi değişince yeniden kurduğunda o yol hiç
çalışmıyor — eski tüneller sızıyordu.

### Adım 0 — ölçüm yolu: USB (`adb forward`)

**Problem:** MacBook Proxcell grubuna katıldığı an bu makineden çıkan her şey kesiliyor,
the coding assistant oturumu dahil; uzun ölçüm pencereleri oturumu kesiyordu.

**Çözüm:** fonksiyonel testlerin gruba katılmaya ihtiyacı yok. `adb forward tcp:1080
tcp:1080` ile Mac'in `127.0.0.1:1080`'i USB üzerinden telefonun dinleyicisine bağlanıyor;
SOCKS el sıkışması, hücresel mühürleme, röle, tavan ve zaman aşımı **aynı kod yolu**.
Ölçmediği tek şey Wi-Fi Direct L2/L3 yolu — onun için kısa `mactest.sh` turu var.

Tek gereken: eş filtresinin loopback'e geçit vermesi. `allowLoopback` yalnızca
`debuggable` derlemede açık (`ApplicationInfo.FLAG_DEBUGGABLE`), yayında kapalı.

| Doğrulanan | Sonuç |
| --- | --- |
| USB duman testi | HTTP 200 / HTTPS 200 / çıkış IP'si `198.51.100.203` (hücresel) |
| USB paralel tur | 12/12 `200`, hata yok |
| **Mac ağ durumu** | **Hiç değişmedi** — oturum boyunca `gw 192.168.1.1` |
| Wi-Fi yolu (`mactest.sh`) | Mac `192.168.49.201`, HTTP 200 / HTTPS 200 / çıkış IP'si `203.0.113.9` |
| Wi-Fi sonrası geri dönüş | **Otomatik** — üç turda da `AG GERI DONDU (gw=192.168.1.1)`, elle bağlanma yok |
| `netfix.sh` idempotans | Ağ normalken koşuldu: "zaten ev ağındaydı", zarar yok |

#### Geri dönüşün neden bozuk olduğu — kök sebep

`mactest.sh` eski ağa dönmek için SSID'yi `ipconfig getsummary en0`'dan okuyordu.
**macOS 15 SSID'yi terminalden gizliyor:**

```
ipconfig getsummary en0 | grep SSID   →   SSID : <redacted>
networksetup -getairportnetwork en0   →   "You are not associated with an AirPort network."
```

Yani değişkene `<redacted>` dizesinin kendisi yazılıyor ve geri dönüş
`networksetup -setairportnetwork en0 "<redacted>"` çağırıyordu. Üstüne her komutun çıktısı
`>/dev/null 2>&1` ile yutulduğu için **hata hiç görünmüyordu**: Mac grupta kalıyor,
kullanıcı Wi-Fi'ı elle bağlıyordu.

Düzeltme `scripts/lib/macnet.sh`'de, üç bağımsız yol + iki sigorta:

1. Grup SSID'si tercih edilen ağlardan silinir (silinmezse Mac gruba kendiliğinden katılıyor)
2. macOS'un kendiliğinden katılması beklenir — **ölçüldü: asıl çalışan yol bu**
3. Olmazsa açık katılma (bu makinede `Error: -3900` ile başarısız, artık görünür)
4. Olmazsa Wi-Fi radyosu kapat/aç — SSID bilgisi hiç gerekmeyen yol

Sigortalar: `trap EXIT` + `mac_guard` (kopmuş bekçi süreç, betik SIGKILL'lense bile süre
dolunca `netfix.sh` koşuyor). Ayrıca `mac_at_home` çift koşul istiyor: **grup IP'si gitmiş
ve rota gelmiş**. Tek koşul yetmiyordu — P2P grubu da varsayılan rota veriyor
(gw `192.168.49.1`) ve kontrol "döndüm" diyordu.

### Adım 0 — yazılan kod

| Dosya | Değişiklik |
| --- | --- |
| `net/ConnectionRelay.kt` | `lastActivity` (her başarılı `read()`'te), `idleMs()`, `abort(reason, idle)`, `TrafficCounters.closedIdle`; kapanış satırı sebebi yazıyor |
| `net/BlockingSocksServer.kt` | `relays` kaydı, `sweepIdle()` (statsLoop'un tikinde), `idleTimeoutMs` + `allowLoopback` parametreleri, `stop()` tünelleri kapatıyor, `IDLE_TIMEOUT_MS = 300_000` |
| `net/CellularBinder.kt` | `readySinceMs` / `readyForMs()` |
| `engine/ProxcellEngine.kt` | `allowLoopback` (FLAG_DEBUGGABLE), idle parametresi, **`Failed` → `proxy = null`** |

**`IDLE_TIMEOUT_MS = 300_000` gerekçesi.** Alt sınır ölçümden: trafik bittikten 60 sn
sonra 20 tünel hâlâ açıktı. Üst sınır amaçtan: tavanın bir kısmı oturum boyunca dolu
kalmasın. Daha agresif olmamasının sebebi SSH/IMAP: tünelde sessizlik normaldir ve §6
"TCP kullanan her şey geçer" diyor. Bu, §7'nin "boşta otomatik kapanma"sı (10-15 dk
trafiksizlikte **grubu** kapatmak) değil — o Aşama 4'ün `IdleShutdownWatcher`'ı.

**Yan kazanç:** yarı kapanmış tüneller de toplanıyor. Bir yön FIN alıp `shutdownOutput`
yaptıktan sonra karşı taraf hiç kapatmazsa `remaining` 1'de kalıyordu ve tünel süresiz
yaşıyordu; bunu kapatan başka bir şey yoktu.

### Adım 0 — bu oturumun ortam arızası

Üçüncü kez aynı sınıf: **telefon ekranı kapanınca sistem uygulamayı donduruyor**, `accept()`
duruyor, logcat tamamen sessiz kalıyor. İki ölçüm turu bu yüzden boşa gitti. Çözüm, hiçbir
sistem ayarı değiştirmeden: ölçüm betikleri pencere boyunca 15 sn'de bir `KEYCODE_WAKEUP`
gönderiyor (kullanıcı etkinliği sayılıyor, zaman aşımını sıfırlıyor). `screen_off_timeout`
veya "stay awake" **değiştirilmedi** — `precheck.sh` de hiçbir şeyi değiştirmiyor, yalnız
rapor ediyor. Kalıcı çözüm Aşama 4'ün ön plan servisi.


## Aşama 4 — Servise taşı  [3/6]

**03.10'da bu aşamanın bir parçası sıranın başına geçti** — gerekçe yukarıdaki "Sıra neden
değişti". Aşama ikiye ayrıldı: Adım 0 saha belirtisini kaldırıyor, kalanı §7'nin asıl işi.

- [x] **Adım 0 — asgari ön plan servisi.** ✅ **05.10, test device'da doğrulandı** (ölçüm aşağıda). `service/ProxyForegroundService.kt` +
      `service/NotificationFactory.kt`, `connectedDevice` tipi, manifestte eksik üç izin,
      motorun sahipliği Activity'den servise. Pil/ölüm/sağlık **yok**.
      Başarı ölçütü: uygulama ekranda değilken Safari sayfa açmaya devam ediyor.
- [x] **Adım 1 — muafiyet akışı.** ✅ **09.10'da test device'da doğrulandı** (muafiyet
      `deviceidle whitelist`'te). Sunumu Adım 1c'de değişti: kurulum sayfası yerine
      ilk başarılı başlatmadan sonra alt sayfa (§7 savunma katmanı 2 duruyor).
- [x] **Adım 1b — iki sertleştirme (kullanıcı isteği).** ✅ **09.10'da doğrulandı.**
      Bildirim durdurmadan silinemiyor (`bildirim kaydırıldı — geri kondu`); Wi-Fi
      kapalıyken BUSY yerine insan cümlesi + çözüm düğmesi + otomatik yeniden deneme
      (`Wi-Fi açıldı — bekleyen başlatma sürdürülüyor` → `grup kuruldu`). §9'un
      listesinde yoktu, araya girdi. Adım 2'nin yerine geçmiyor.
- [x] **Adım 1c — kapılar kalktı, arayüz yeniden kuruldu (kullanıcı isteği).** ✅
      **09.10.** Ayrıntı aşağıdaki "Adım 1c" bölümünde; oradan dört küçük doğrulama
      açık kaldı.
- [x] **Adım 2 — ölüm tespiti + kendini izleme** (§7 savunma katmanları 3-4). **Kod
      23.10'da yazıldı, cihazda doğrulanmadı.** `RunLedger` + `DeathWatch` +
      `DeathWatchReceiver`; sağlık kontrolü motorun `tick()`'inde. Ayrıntı ve **tespitin
      dürüst sınırı** aşağıdaki "Adım 2" bölümünde.
- [x] **Adım 3 — `IdleShutdownWatcher` + `BatteryPolicy` + `PowerSettings`** (§7'nin en
      etkili kalemi). **Kod 23.10'da yazıldı, cihazda doğrulanmadı.** Üç eşik de
      ayarlanabilir (kullanıcı kararı). Ayrıntı aşağıdaki "Adım 3" bölümünde.
- [ ] **Adım 4 — ekran kapalı 2 saat + pil ölçümü.** Betik yazıldı
      (`scripts/soaktest.sh`, üç alt komut), **ölçüm koşulmadı** — kullanıcı kararı.
      §7'deki tahminler ancak fişsiz turda gerçek sayıyla değişir.

### Adım 2 — ölüm tespiti + kendini izleme (23.10, cihazda doğrulanmadı)

§7 savunma katmanları 3 ve 4. Adım 0 motoru yaşatıyor, Adım 1 Samsung'un iki katmanını
savuşturuyor — bu adım **ölünce ne olacağını** ele alıyor.

#### Tespitin dürüst sınırı — kararın kabul edilen bedeli

Kullanıcı kararı: **sadece bildir, dirilme yok.** `START_NOT_STICKY` olduğu gibi duruyor.
Bedeli açıkça yazılmalı, yoksa §7'nin sessiz başarısızlığı başka kılıkta geri gelir:

> Süreç ölürken telefonda hiçbir şey kalmıyor. Ön plan bildirimi sistem tarafından
> siliniyor — yani **tek teşhis yüzeyi tam ihtiyaç duyulduğu anda kayboluyor.** Hiçbir
> alarm kurulmuyor, hiçbir servis geri gelmiyor. "Tünel koptu" uyarısı ancak süreç bir
> sebeple yeniden ayağa kalktığında görünüyor.

| Tetikleyici | Gecikme | Nasıl |
| --- | --- | --- |
| Kullanıcı uygulamayı açar | **Saatler olabilir** | `MainActivity.configureFlutterEngine` |
| Telefon şarja takılır | Dakikalar | `DeathWatchReceiver` · §7'nin "şarjda kullanılacak bir uygulama" sonucu bunu pratikte en sık yol yapıyor |
| Telefon yeniden başlar | Hemen | `DeathWatchReceiver` (`BOOT_COMPLETED`) |

Reddedilen iki alternatif: periyodik alarm (pil maliyeti — §7'nin kendi disiplinine
aykırı) ve otomatik dirilme (grup yok ama servis ayakta; `ProxyForegroundService`'in
`START_NOT_STICKY` yorumu bunu zaten "yarım dirilme sessiz başarısızlığın ta kendisi"
diye yazıyordu).

#### Yazılan kod

| Dosya | İş |
| --- | --- |
| `engine/RunLedger.kt` (yeni) | Kalıcı bayrak + dakikalık nabız. `UsageStore` kalıbı, aynı prefs dosyası. `RunExit` sabitleri teşhis için (`user`/`idle`/`battery`/`wifiTimeout`/`killed`/`disposed`) |
| `service/DeathWatch.kt` (yeni) | Tek karar yeri; süreç başına bir kez (`@Volatile reported`). Bayrağı okur, bildirimi atar, bayrağı indirir, receiver'ı kapatır |
| `service/DeathWatchReceiver.kt` (yeni) | `BOOT_COMPLETED` + `ACTION_POWER_CONNECTED`; manifestte **`enabled="false"`** |
| `ProxcellEngine.healthCheck()` | Dört kontrol — grup / hücresel / dinleyici / muafiyet |
| `NioProxyServer.isListening` | Üç satır; üç alan zaten `@Volatile`ydı |
| `NotificationFactory` | İki yeni kanal + `deathAlert()` |

**Bayrağın tek değişmezi:** yalnız motorun çıkış yolları indiriyor (`stop`, `abandon`,
`dispose`). `kill -9`'da hiçbiri koşmuyor → bayrak `true` kalıyor → tanım gereği
"öldürüldüm". Üçüncü bir hal yok. Servis tarafına koymak aynı işi iki yerde yapmak olurdu
(`onDestroy`'un emniyet ağı zaten `stop()`'tan geçiyor).

**Receiver niçin kapalı doğuyor.** Sürekli açık bırakmak, uygulama kapalıyken her şarj
takmada ve her yeniden başlatmada süreci ayağa kaldırmak demek — §7'nin pil disiplinine
aykırı. Bileşen durumu süreç ölümünden ve reboot'tan **sağ çıkıyor**, yani tam ihtiyaç
duyulan anda açık kalıyor ve bildirimi attıktan sonra kendini kapatıyor.

#### Kapanan iki somut sessiz başarısızlık

İkisi de depoda duruyordu ve ikisi de bu oturumda kodda doğrulandı.

| Bulgu | Niçin önemli |
| --- | --- |
| **`refreshGroupInfo()`'nun null dalı** (`P2pGroupManager`): `if (group == null) { if (!wanted) publish(Idle) }` — yani grup istiyorken boş cevap gelirse **hiçbir şey yayınlanmıyordu** | Grup altımızdan kalkarsa ekran "Tünel hazır" demeye devam ediyordu. Sağlık kontrolünün grup ayağı tam buraya dayanıyor; düzeltilmeden o ayak yalan söylerdi. Artık iki ardışık boş cevap → `Failed(CHANNEL_LOST)`. Çift koruma: sayaç yalnız durum `Active` iken artıyor, yani `createGroup` sonrası bilinen geçici null hiç sayılmıyor |
| **Ölü proxy** (`ProxcellEngine.onProxyState`): `Failed`'de `proxy = null`, yeniden kurulum **yalnız** bir sonraki P2P olayına bağlı — istemci girip çıkmazsa o olay hiç gelmiyor | Grup ayakta, bildirim "Dinleyici açılamadı" diyor, kendi kendine düzelmiyor. Kodun kendi kdoc'u bu tuzağı yazıyordu ama tetikleyicisi yoktu. Sağlık kontrolü artık onarıyor: dakikada bir, `shutdownProxy()` + `ensureProxy()`. Kurulum yarışına karşı koşul `proxyState is Listening && !isListening` üzerinden kuruldu — taze kurulmuş proxy'nin birkaç yüz ms'lik gecikmesi onarım sebebi değil |

Onarımın reddedilen "yarım dirilme" ile aynı kategoride **olmamasının** sebebi: orada grup
yoktu, burada grup **ayakta** ve eksik olan tek şey kendi dinleyicimiz. Süreç içi, yeni
izin yok, yeni thread yok.

#### Üç bildirim kanalı

Tek kanal `IMPORTANCE_LOW` kalıcı bildirime doğru, "tünel koptu"ya yanlış: sessiz ve
heads-up'sız bir ölüm uyarısı sessiz başarısızlığın başka kılığı olurdu. Ters yön de
geçerli — saatlerce duran bir göstergeyi `HIGH` yapmak kullanıcıyı kanalı tamamen
kapatmaya iter ve uyarıyı da beraberinde götürür.

| Kanal | Önem | ID | İş |
| --- | --- | --- | --- |
| `proxcell.service` | LOW | 4601 | Kalıcı gösterge (mevcut) |
| `proxcell.alert` | **HIGH** | 4602 | "Tünel koptu" |
| `proxcell.notice` | DEFAULT | 4603 | Boşta/pil haberleri — **tek id**, son hal eskisini değiştiriyor |

**Bilinen sınır:** `proxcell.notice` kullanıcı tarafından kısılabilir; o zaman boşta/pil
kapanmaları yalnız ekranda ve logcat'te görünür. Zorla açık tutmak platformda mümkün değil
(§6'nın bildirim maddesiyle aynı sınıf).

#### `[health]` satırı

`[stats]` kalıbı birebir: **değer değişmediyse susuyor** (boşta logcat kirletmek Adım 4'ün
2 saatlik ölçümünü bozar — tampon dolar, geçmiş kaybolur). Karar satırları bunun dışında,
her zaman basılıyor.

```
[health] group=active dev=1 listener=ok cell=rmnet0/validated exempt=yes quiet=0s batt=78/charging
[health] onarım: proxy yeniden kuruluyor (192.168.49.1) repair=1
```

Betiklerin grep'leyeceği etiketler: `[health]`, `[idle]`, `[power]`, `[death]`, `onarım:`.

### Adım 3 — boşta kapanma + pil politikası (23.10, cihazda doğrulanmadı)

§7'nin en etkili optimizasyon kalemi. **Üçü de ayarlanabilir** (kullanıcı kararı):
boşta süresi kapalı/10/15/30 dk (varsayılan 15), pil uyarısı %20, pil kapanması %10.

#### En kritik karar: kapanma hata değil

Dört seçenek elendi:

| Reddedilen | Niçin |
| --- | --- |
| `Failed(reason, ErrorCode.idleShutdown)` | Ekran `Failed`'i kırmızı "Hata" çiziyor. Boşta kapanma **başarılı bir politika uygulaması.** Üstelik `ErrorCode`'un sözleşmesi "her kod ekranda bir çözüm düğmesi üstlenir" — çözümü olmayan bir kodu o listeye sokmak kuralı çürütürdü |
| Yeni `Status.CLOSED` | Dürüst model ama Dart'ta üç tükenmiş `status` switch'ine dal ister ve ayrımı **hiçbir mantık** kullanmıyor, yalnız metin kullanıyor |
| `stop()`'u olduğu gibi kullanmak | `Idle` yayınlayıp açıklamayı siliyor — kodun kendi kdoc'u bu tuzağı zaten yazıyordu |
| `abandon()`'u genelleştirmek | Grubu kaldırmıyor ("hiç kurulmadı" varsayımı). Boşta kapanmada grup **ayakta** — kaldırılmazsa en etkili optimizasyon hiç uygulanmamış olurdu |

**Seçilen:** `P2pState.Idle` niçin'i taşıyor — `data object` → `data class Idle(notice:
ShutdownNotice?)`. Anlam doğru: kapanmadan sonra gerçekten grup yok, `Idle` yalan
söylemiyor; eklenen tek şey "niçin yok". Yeni `Channels.CloseCode` (`idleShutdown`,
`batteryLow`) ve iki durum anahtarı; **`ErrorCode`'a dokunulmadı.** Ekranda etiket "Kapalı"
(gri) kalıyor, değişen yalnız `_detail`'in `idle` dalı.

**Mekanik incelik — notice `p2p.stop()`'tan geçmek zorunda.** `removeGroup` asenkron ve
`Idle`'ı dört ayrı callback dalından basıyor; motordan `publish(Idle(notice))` demek
saniyeler sonra gelen `Idle()` yayınıyla **sessizce ezilmek** olurdu. Bu, kodu yazarken
değil okurken yakalandı.

#### "Boşta" = bayt, bağlantı değil

Bağlantı sayısına bakan eşik hiç ateşlemezdi: Aşama 3 / Adım 0'da trafik bittikten 60
saniye sonra **20 tünel hâlâ açıktı** (tarayıcılar keep-alive'ı dakikalarca tutuyor).
§7 de "trafiksizlik" diyor. Ölçü `sessionBytes()` farkı — monoton, proxy yenilenmesinde
sıfırlanmıyor, **yeni sayaç gerekmedi.**

`connectedDeviceCount > 0` **veto etmiyor**: uyuyan dizüstü gruba bağlı kalıyor ve hiç
bayt taşımıyor; §7'nin kapatmak istediği tam olarak bu hal. `NioProxyServer`'ın tünel
başına `IDLE_TIMEOUT_MS = 300_000` sabitine **dokunulmadı** — ayrı katman, kdoc'u da
böyle söylüyordu.

**Kabul edilen davranış bedeli:** keep-alive'ı olmayan uzun bir SSH/IMAP oturumu eşik
kadar sessiz kalırsa tünelle birlikte düşüyor. Ayar sayfasının yardımcı satırı bunu
yazıyor; rahatsız edici çıkarsa varsayılan 30'a taşınır.

#### Zaman ölçüsü: `elapsedRealtime`, tick sayısı değil

Servisin tick'i `postDelayed` ile kuruluyor ve o `uptimeMillis` tabanlı; wakelock bilerek
alınmıyor, yani derin uykuda tick **geciyor**. "15 tick geçti = 15 dakika" yanlış. Bütün
eşikler `elapsedRealtime` farkıyla: eşik asla **erken** ateşlemiyor, geç ateşliyor ve
muhasebe doğru kalıyor. **Gecikmenin büyüklüğü ölçülmedi** — Adım 4'ün birinci çıktısı bu.

#### Pil: "şarjda askıya al" değil, "pil düşmüyorsa askıya al"

İki yanlıştan birlikte kaçınıyor:

1. Şarjdayken %10'da kapatmak **hatalı** — %8'deki telefon yarım saat sonra %30'da olacak,
   ve §7'nin kendi sonucu *"şarjda kullanılacak bir uygulama"*: birincil senaryoda ateş
   eden kural hatadır.
2. Ama "takılı = güvende" de yanlış ve bu projede somut: telefon dizüstüne USB ile
   takılıyken 5G + AP yükü şarj akımını aşabiliyor, yani `isCharging == true` iken pil
   **düşüyor**. Saf "şarjdaysa askıya al" o halde kuralı tamamen kaldırır.

Çözüm dakikalık örnek: son 10 örnek tutuluyor, `şarjda **ve** pencere boyunca düşmemiş`
ise askıda. Düşüyorsa kural işliyor ve mesaj bunu söylüyor ("şarjda ama pil düşüyor").
Dördüncü ayar knob'u bilerek yok — kullanıcıya ölçemeyeceği bir karar yüklemek olurdu.

**Okuma `getIntProperty`, receiver değil.** `ACTION_BATTERY_CHANGED` yüzde değişmeden de
(voltaj, sıcaklık) dakikada birkaç kez düşüyor; her biri servisin looper'ında bir callback,
yani §7'nin "uyanan çağrı sayısını artırmama" disiplinine aykırı ve kazancı yok — bu yük
altında pil yüzde başına ~4-5 dakika harcıyor, 60 sn örnekleme fazlasıyla keskin.

#### Ayarların yeri

| Soru | Karar |
| --- | --- |
| Nerede yaşasın | `power/PowerSettings.kt`, aynı prefs dosyası. `GroupSettings`'i genişletmek reddedildi: onun kimliği "`WifiP2pConfig`'in istediği şey" ve sahibi `p2p/` |
| Köprü | İki yeni metot (`getPowerSettings`/`savePowerSettings`). `saveSettings`'in **yan etkisi grubu yeniden kurmak** — bağlı dizüstü düşüyor; pil eşiğinin böyle bir bedeli olmamalı. Hata yolu bedava: `ControlChannelHandler` zaten `IllegalArgumentException` → `invalidSettings` çeviriyor |
| Arayüz | İkinci alt sayfa (`features/power/`). Mevcut sayfaya bölüm eklemek olmazdı: yarısı dizüstünü düşüren, yarısı düşürmeyen tek bir Kaydet açıklanamaz |
| Giriş yolu | **İkisi de akışın içinde, yeni AppBar ikonu yok** (kullanıcının "kurulum sayfası yok, yazı duvarı yok" tercihi): ağ ayarları sayfasının dibindeki özet satırı (`15 dk · %20 / %10`) ve pil uyarısı satırı — kullanıcı sorunu gördüğü yerde ayarı buluyor |
| Form | Metin alanı yok: `SegmentedButton` + iki `Slider`, sınırlar native'den. Doğrulama hatası yolu neredeyse hiç oluşmuyor (SSID önekinin kilitli olmasıyla aynı felsefe) |

#### Yakalanan tuzak: tick'in koşulsuz yeniden kurulması

Servisin eski tick gövdesi sonunda koşulsuz `postDelayed` vardı. Kapanma yolunda
`stopEngine()` tick'i iptal ediyor, **ama aynı `run()` onu hemen yeniden kuruyor** ve ölü
servise bir tur daha atıyordu. Adım 0'da cihazda yakalanan "çift durdurma → sahte BUSY"
hatasının aynı sınıfı: yazarken değil ölçümde görünürdü. Çözüm, kapanma dalında `return`
— ve kararın serviste, motorda değil uygulanmasının sebebi de bu (`tick()` kararı
döndürüyor, eylemi servis yapıyor).

İkinci küçük tuzak: bildirim notları (`pil %18`, `2 dakika içinde kapanacak`) servis
alanında tutuluyor. Bildirim iki yoldan tazeleniyor — dakikalık tick (notları üreten) ve
durum yayını (bilmeyen); alan olmasa bir ağ olayı uyarı satırını sessizce silerdi.

#### Derleme kapıları (23.10)

| Kontrol | Sonuç |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | Geçti. İki uyarı var ve **ikisi de dokunulmayan satırlarda** (`manager?.` smart-cast, önceden de vardı) |
| `flutter analyze` | **Temiz** |
| `flutter build apk --debug` / `--release` | İkisi de derlendi (release 48.7 MB) |
| §4.5 değişmezi | **Bozulmadı.** Release izinleri = §8 tablosu + yeni `RECEIVE_BOOT_COMPLETED`; `ACCESS_FINE_LOCATION`/`COARSE` **yok**, tek `LOCATION` eşleşmesi `NEARBY_WIFI_DEVICES`'ın `neverForLocation` bayrağı |
| Yeni kod gerçekten derlendi mi | **Debug dex'te 13/13 sembol var** (`RunLedger`, `DeathWatch`, `DeathWatchReceiver`, `IdleShutdownWatcher`, `BatteryPolicy`, `PowerSettings`, `ShutdownNotice`, `TickOutcome`, `isListening`, `groupMisses`, `shutdownQuiet`, `healthCheck`, `RunExit`). **Release dex'te sınıf adları R8 ile değiştiği için aranmamalı** — ilk denemede "YOK" çıktı ve yanıltıcıydı; kalıcı not |

### Adım 2-3 doğrulama turu — sıradaki telefon oturumu

Sıra bilinçli: en az durum bozan → en çok bozan. Adım 1c'den kalan dört kalem de içinde.
**2 saatlik pencere bu turda yok.**

| # | İş | Beklenen |
| --- | --- | --- |
| 1 | `precheck.sh` + `usbtest.sh` **(1c kalanı)** | HTTP 200 / HTTPS 200 / 12 paralel. Önce koşuyor: ağ katmanına yalnız `isListening` girdi, taban buradan |
| 2 | `[health]` satırı | Başlat → 3 dk logcat: dakikada en çok bir satır, değer sabitken **sessiz**, `quiet=` artıyor |
| 3 | **Ölüm tespiti — pozitif** | `kill -9 $(pidof com.nibbl4.proxcell)` → ön plan bildirimi kayboluyor → uygulamayı aç → 4602'de HIGH "tünel koptu, ~hh:mm", logcat `[death]`. **`force-stop` KULLANILMAYACAK:** durdurulmuş uygulamanın receiver'ları elle açılana kadar hiç ateşlemiyor, yani şarj dalını yanlışlıkla "çalışmıyor" sanırız |
| 4 | Ölüm tespiti — bayrak | `run-as com.nibbl4.proxcell cat shared_prefs/proxcell.xml \| grep 'run\.'` → bildirimden sonra `run.wanted=false`, `run.exit=killed`, `run.aliveWall` dolu |
| 5 | Ölüm tespiti — şarj dalı | `kill -9` → kabloyu çıkar-tak → bildirim kabloyu takınca geliyor; sonra `dumpsys package` receiver'ı devre dışı gösteriyor |
| 6 | **Ölüm tespiti — negatif (yanlış alarm yok)** | Normal Durdur → kapat-aç → **bildirim YOK.** Boşta ve pil kapanmaları sonrası da yok (temiz çıkış) |
| 7 | **Boşta kapanma** | Ayar 10 dk, trafik yok, ekran kapalı → ~8. dk uyarı bildirimi, ~10-25. dk `[idle]` + `grup kaldırıldı` + servis kaydı 0; uygulamayı açınca **"Kapalı · boşta kaldığı için kapandı"**. **Gerçek dakikayı not et** = Doze kaymasının ilk ölçüsü |
| 8 | **Pil eşikleri** | `dumpsys battery unplug; set level 19` → uyarı; `set level 9` → kapanma + "pil %10"; `set ac 1` → kural askıda. **Mutlaka `dumpsys battery reset`** |
| 9 | **Pil alt sayfası (1c kalanı)** | Muafiyeti geri al (`deviceidle whitelist -com.nibbl4.proxcell`) + `rm shared_prefs/proxcell.permissions.xml` → Başlat → alt sayfa bir kez açılıyor. **Veri sayacı etkilenmiyor** (başka dosya: `proxcell.xml`). Bitince muafiyeti geri ver |
| 10 | **Hücresel uyarısı + internet paneli (1c kalanı)** | Mobil veriyi **hızlı ayarlardan elle** kapat → ~5 sn sonra ipucu + düğme; logcat `panel.action.INTERNET_CONNECTIVITY`. `svc data disable` **kullanılmayacak** — sistem 1-3 sn'de yeni PDN kaldırıyor (tuzak tablosu) |
| 11 | **Vazgeçme zamanlayıcısı (1c kalanı)** | `svc wifi disable` → Başlat → >2 dk → `hata [wifiOff]: … iptal edildi` + `ön plan servisi durdu`; `svc wifi enable` → grup **kurulmuyor** |
| 12 | `soaktest.sh` kuru çalıştırma | `soaktest.sh watch 180 probe --allow-settings` — 3 dakikalık mini tur: örnekler, özet, ayarların geri alınması |
| 13 | Ekran gözden geçirme | Pil uyarısı satırı + muafiyet satırı **aynı anda** görünebiliyor (farklı iş söylüyorlar); ayar sayfası iki yoldan açılıyor |
| 14 | Regresyon | `usbtest.sh` tekrar + `browsetest.sh` (§9'un Aşama 3 ölçütü, bu turda fırsat varsa) |

**Cihazda tetiklenemeyecek, kod okunarak doğrulanacak** (`REP 0x03` ve "resolve edilemeyen
dal" precedentiyle aynı statü): sağlık kontrolünün **proxy onarım dalı** (portu tutan
ikinci bir uygulamayı güvenilir şekilde tetiklemenin yolu yok) ve `requestGroupInfo == null`
dalı (grubu sistem tarafından düşürmenin yolu yok). İkisine de log satırı konuldu ki gerçek
bir olayda sonradan tanınsın.

### Adım 4 — iki açık ölçüm (betik hazır, koşulmadı)

Kullanıcı kararı: kod bitti, ölçüm sonraya. **Aşama 4 bu ikisi alınana kadar tamam
değil** ve §7'nin "%15-25 → %11-17" cümlesi olduğu gibi duruyor.

| Ölçüm | Komut | Ne verir | Ne vermez |
| --- | --- | --- | --- |
| **Fişte 2 saat** | `soaktest.sh watch 7200 probe --allow-settings` | §9'un başarı ölçütü (ekran kapalı 2 saat kesintisiz), 60 sn'de bir canlı örnekleme, **`[health]` satırları arası gerçek aralık = `postDelayed` kayması** | Pil — telefon şarjda |
| **Fişsiz pil eğrisi** | `soaktest.sh arm` → fişi çek, 2 saat → `soaktest.sh collect` | §7'yi güncelleyecek %/saat sayısı + `batterystats` dağılımı | Koşu boyunca adb yok; teşhis sonradan 16 MB logcat tamponundan |

Üçüncü tur: `soaktest.sh arm --baseline` (grup kapalı, 1 saat) — **Proxcell'in gerçek
maliyeti iki eğrinin farkı**; tek eğri cihazın kendi dinlenme tüketimini bize yazar.

**Boşta kapanma ölçümü keser** ve betik bunu biliyor: `probe` turu 5 dakikada bir ~50 kB
trafik üretip sayacı sıfırlıyor, `quiet` turu hiç üretmeyip ateşlemenin kendisini ölçüyor.
Betik ayarı **değiştirmiyor, okuyup reddediyor** — prefs'e dışarıdan yazmak kırılgan
(çalışan sürecin bellekteki kopyası üstüne yazıyor) ve `precheck.sh`'in sözleşmesi "oku,
komutu bas, kararı kullanıcıya bırak".

**PROGRESS'e kalıcı uyarı:** AP modunun tüketimi sistem uid'ine de düşüyor, yani
`batterystats`'ta uygulamanın mAh'ı **tüketimin tamamı değil.** Manşet sayı seviye
eğrisinden geliyor, mAh dağılımı yalnız kontrol amaçlı.

### Adım 1c — arayüz yeniden kuruldu (09.10, kullanıcı isteği)

Doğrulama turunun ortasında kullanıcı akışı reddetti: *"açılış sayfası zaten rezalet ama
izinleri bu şekilde almamız saçma geldi, indirdiğim vpnler falan daha modern ve kolay."*
İtiraz haklıydı — uygulama kullanıcıyı **iki kapıyla** karşılıyordu (izin ekranı, sonra
kurulum sayfası) ve asıl ekranı görmeden iki ekran dolusu metin okutuyordu.

#### Ne değişti

| Önce | Sonra |
| --- | --- |
| `PermissionGate` uygulamanın önünde bloklayan tam ekran | **Silindi.** İzin Başlat'a basınca isteniyor (`features/setup/permission_prompt.dart`) — o noktada *niçin* istendiği zaten belli. Kalıcı rette snackbar + "Ayarlar" eylemi |
| `SetupStepsScreen` + `SetupGate` — iki adımlı kurulum sayfası, açılışta | **Silindi.** Muafiyet **ilk başarılı başlatmadan sonra** tek düğmelik alt sayfayla soruluyor (`features/setup/battery_sheet.dart`); kullanıcı neyi koruduğunu görmüş oluyor |
| Samsung uyku adımı: açıklama + "yaptım" onay kutusu | Alt sayfada **ikincil bir bağlantı**. Durumu zaten okunamıyordu (public API yok); onay kutusu kullanıcıya iş çıkarmaktan başka bir şey değildi. `markSleepStepDone`/`setupSeen` native taraftan da kalktı, yerine tek bayrak: `batteryPromptShown` |
| Ana ekran: yukarıdan aşağı altı kart, üçü aynı anda hata anlatabiliyordu | Tek durum göstergesi (büyük halka + tek cümle + varsa çözüm düğmesi), dipte tek birincil düğme, altında tek bağlantı kartı ve tek satırlık veri sayacı |

**§7 savunma katmanı 2 silinmedi, sunumu değişti** — ARCHITECTURE.md'ye de bu şekilde yazıldı.
Muafiyet alınmadıkça ana ekrandaki satır hatırlatmaya devam ediyor.

#### Aynı turda çıkan iki gerçek kusur

**1. Bekleyen ön plan servisi.** Kullanıcı sordu: *"hata olunca arkada sürekli deniyor
mu?"* Deneme döngüsü yoktu (tetikleyici tek bir sistem yayını, en fazla bir kez, 2
dakikalık pencerede) **ama** Wi-Fi kapalıyken Başlat'a basılınca servis ön planda
başlıyor, grup kurulamıyor ve "Wi-Fi kapalı" bildirimi kullanıcı Durdur'a basana kadar
duruyordu. Pencere dolduğunda onu durduran hiçbir şey yoktu. Eklendi: pencere dolunca
bekleme bitiyor, motor kapanıyor (`ProxcellEngine.abandon` → `onSelfStop` → servis),
ekranda *"Wi-Fi açılmadı, başlatma iptal edildi"* kalıyor. `stop()` kullanılamıyordu —
o `Idle` yayınlayıp kullanıcının görmesi gereken açıklamayı siliyor.

**2. Teşhis körlüğü.** Kullanıcı "Wi-Fi'ı aç düğmesi ayara gitmiyor" dedi ve **logda
hiçbir iz yoktu**: `publishWifiOff` da sistem ekranı açma yolu da hiçbir şey
loglamıyordu. Bu projede logcat tek teşhis kaynağı (§7); "ekranda ne gördün" sorusunun
cevabı kullanıcının hafızasında kalıyordu. Kapatıldı: her `Failed` yayını
`hata [kod]: mesaj` olarak, her sistem ekranı açılışı `sistem ekranı açıldı: <action>`
olarak loglanıyor — **başarı da**, yoksa "açtığını sandı" ile "hiç denemedi" ayrılamıyor.

#### Cihazda doğrulananlar (09.10, test device)

| Doğrulanan | Kanıt |
| --- | --- |
| Pil muafiyeti akışı | Diyalog → `dumpsys deviceidle whitelist` → `user,com.nibbl4.proxcell,10359`; ekran kendini tazeledi (adım yeşile döndü) |
| **Bildirim durdurmadan silinemiyor** | Kaydırıldı → logcat `bildirim kaydırıldı — geri kondu`, bildirim anında geri geldi |
| **Wi-Fi kapalıyken doğru mesaj** | `hata [wifiOff]: Wi-Fi kapalı. Açınca erişim noktası kendiliğinden kurulacak.` — **BUSY yok** |
| **Çözüm düğmesi paneli açıyor** | `sistem ekranı açıldı: android.settings.panel.action.WIFI` (ilk şüphe düğmedeydi; panel kabuktan da açılıp ekranda kaldığı için aklandı) |
| **Otomatik yeniden deneme** | `Wi-Fi açıldı — bekleyen başlatma sürdürülüyor` → 5 sn sonra `grup kuruldu (band: 5GHz)`, kullanıcı Başlat'a bir daha basmadan |
| Yeni arayüz kapısız açılıyor | Ekran görüntüsü: doğrudan kontrol ekranı, kurulum sayfası yok |
| `adb install -r` kalıcı veriyi koruyor | Kurulum öncesi/sonrası `proxcell.xml` birebir aynı (ad, parola, ↑1970106 ↓66174065 = toplam 68 MB) |
| Derleme | `flutter analyze` temiz, debug + release derlendi; release izinleri değişmedi (§4.5 sağlam) |

#### Doğrulanmayanlar

- **Vazgeçme zamanlayıcısı** — 2 dakika beklemek gerekiyor; kod yolu yazıldı, tetiklenmedi
- **Hücresel uyarısı ve internet paneli** — hücresel veri kapatılmadı
- **Pil alt sayfası** — muafiyet zaten verili olduğu için tetiklenemedi; görmek için
  `dumpsys deviceidle whitelist -com.nibbl4.proxcell` ile muafiyeti geri almak lazım
- **`usbtest.sh` regresyonu** — bu turda koşulmadı. Ağ katmanına tek satır girmedi ama
  ölçülmedi
- **Samsung uyku bağlantısı** alt sayfadan açılmadı

**Dördü de 23.10'da "Adım 2-3 doğrulama turu"na taşındı** (madde 1, 9, 10, 11): aynı
telefon oturumunda Adım 2-3'ün doğrulamalarıyla birlikte koşulacak.

### Adım 1 — yazılan kod ve neden cihazda doğrulanmadı (08.10)

Adım 0 motoru yaşatıyor ama §7'nin dört Samsung katmanından yalnız **Doze**'u
savuşturuyor (`connectedDevice` tipi muaf). Kalan iki katman — "uygulamayı uyut" ve
"adaptif pil" — kodla aşılamıyor: ikisi de kullanıcının bir sistem ekranında işaretleme
yapmasını istiyor. Bu adımın tek işi o ekranlara **güvenilir biçimde** götürmek.

#### İki adım, iki ayrı güven seviyesi

Bu ayrım koda ve ekrana birlikte girdi; gizlenmesi §7'nin sessiz başarısızlığı olurdu.

| Adım | Okunabilir mi | Nasıl |
| --- | --- | --- |
| Pil optimizasyonu muafiyeti | **Evet** | `PowerManager.isIgnoringBatteryOptimizations` — gerçek durum |
| Samsung "uygulamayı uyut" | **Hayır** | Public API yok. Kullanıcının "yaptım" onayı `SharedPreferences`'ta; ekran bu adımın doğrulanamadığını **yazıyor** ve tikini farklı çiziyor |

#### Yazılan kod

| Dosya | İş |
| --- | --- |
| `bridge/SetupGateway.kt` (yeni) | Port — `PermissionGateway`'in ikizi; `ControlChannelHandler` Android API'si görmüyor |
| `permission/BatteryExemption.kt` (yeni) | Muafiyeti okuyor, üç sistem ekranını açıyor. `startActivity` hiçbir dalda çıplak değil |
| `bridge/Channels.kt` + `ControlChannelHandler.kt` + `MainActivity.kt` | Beş komut, mevcut izin dallarının kalıbında |
| `AndroidManifest.xml` | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + Samsung paketi için `<queries>` |
| `core/models/setup_status.dart` (yeni) | Elle model (`freezed` yok, §8 sapması aynen) |
| `features/setup/setup_steps_screen.dart` (yeni) | Kurulum ekranı + `SetupGate` |
| `main.dart`, `hotspot_screen.dart` | Kapı zinciri ve muafiyet alınmadıkça duran kart |

#### Sunum kararı: kapı değil, atlanabilir ekran + kalıcı kart

`PermissionGate`'in **bloklaması doğru** — `NEARBY_WIFI_DEVICES` olmadan grup hiç
kurulamıyor. Muafiyet öyle değil: proxy muafiyetsiz de çalışıyor, yalnız öldürülmeye açık
kalıyor. Üstelik ikinci adım okunamıyor, yani bloklayan bir kapı "yaptım" onayına güvenmek
zorunda kalır ve kullanıcı hiçbir şey yapmadan geçebilir — **kapı olmayan bir kapı**.
Onun yerine: ekran ilk açılışta bir kez öne çıkıyor (`setupSeen`), atlanabiliyor, ve
muafiyet alınmadıkça hotspot ekranındaki kart durup oraya geri götürüyor.

#### Cihazdan öğrenilen ve kodu değiştiren şey

Telefonda **hiçbir değişiklik yapılmadı** (kullanıcının isteği); yalnız salt okunur
`dumpsys package com.samsung.android.lool` dökümü okundu. İlk taslak Samsung ekranını
`ComponentName` ile açıyordu; döküm daha iyisini gösterdi:

| Bulgu | Sonuç |
| --- | --- |
| Ekranların **kendi action'ları** var ve `category.DEFAULT` ile ilan edilmiş | Intent `ComponentName` yerine action tabanlı; dışarıdan açılmak üzere tasarlanmışlar |
| `...sm.ACTION_START_APP_POWER_MANAGEMENT_SETTING` → `AppPowerManagementActivity` | Kullanıcının işaretleme yapacağı **tam ekran** ("Arka planda kullanım sınırları"), yedek olarak `...ACTION_BATTERY` (Pil ana sayfası) |
| Bileşen adı sürümle değişmiş (`sm.ui.battery` → `sm.battery.ui`) | Sabit bileşen adına güvenmek, bir sonraki One UI'da **sessizce yedeğe düşmek** olurdu; action sabit kalıyor |

Kod `resolveActivity` ile yokluyor, çözülen adayları **tek tek deniyor** (çözülmek
açılmayı garanti etmiyor — `exported=false` olabilir), hiçbiri açılmazsa uygulama detay
ayarlarına düşüyor ve köprüye `false` dönüyor; ekran o zaman hangi ekranda olduğunu
söylüyor.

#### Doğrulanan

| Kontrol | Sonuç |
| --- | --- |
| `flutter analyze` | Temiz |
| `flutter build apk --debug` / `--release` | İkisi de derlendi |
| Yeni action'lar gerçekten derlendi mi | APK dex'inde `ACTION_START_APP_POWER_MANAGEMENT_SETTING` + `BatteryExemption` var |
| §4.5'in tek izin yolu bozuldu mu | **Bozulmadı.** Release APK'da izinler §8'in tablosu + yeni `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; `ACCESS_FINE_LOCATION`/`COARSE` **yok**, tek `LOCATION` eşleşmesi `NEARBY_WIFI_DEVICES`'ın `neverForLocation` bayrağı |
| Samsung ekranı bu cihazda var mı | İki action da test device'da çözülüyor (salt okunur döküm) |

#### Doğrulanmayan — sonraki telefon oturumunun işi

Kullanıcı bu oturumda telefona kurulum/ayar değişikliği yapılmasını istemedi, o yüzden
**akışın hiçbir adımı cihazda çalıştırılmadı.** Doğrulama sırası:

1. `adb install -r build/app/outputs/flutter-apk/app-debug.apk` — **`-r`, kaldırma yok:**
   temiz kurulum kalıcı veri sayacını sıfırlar (Adım 0'ın notu)
2. Taban: `adb shell dumpsys deviceidle whitelist | grep -i proxcell` → **şu an listede
   yok** (08.10'da okundu)
3. İlk açılışta kurulum ekranı geliyor mu; "İzin ver" → diyalog → whitelist'te görünüyor
   mu, kart düşüyor mu
4. **Reddetme yolu:** diyalogda reddet → whitelist'te yok, kart duruyor (sessiz
   başarısızlık yok)
5. "Ayarları aç" → `dumpsys activity activities | grep topResumedActivity` Device Care'in
   `AppPowerManagementActivity`'sini göstermeli; "yaptım" işareti
   `run-as com.nibbl4.proxcell cat shared_prefs/proxcell.permissions.xml`'de
6. Motor regresyonu: `scripts/usbtest.sh` — bu adım ağ katmanına tek satır girmedi,
   HTTP 200 / HTTPS 200 / 12 paralel beklenir
7. **Resolve edilemeyen dal** test device'da tetiklenemez (iki ekran da var); kod yolu okunarak
   doğrulandı

Adımın uzun vadeli etkisi (muafiyetli süreç gerçekten ölmüyor mu) **Adım 4'ün ölçümü** —
bu adım onu iddia etmiyor.

### Adım 1b — iki sertleştirme (08.10, kullanıcı isteği)

Kullanıcı gerçek kullanımda iki belirti bildirdi. İkisi de kod hatası değil; ikisi de
§7'nin aynı maddesine çarpıyor — *sessiz başarısızlık*.

#### Belirti 1: bildirim durdurmadan silinebiliyordu

**Kullanıcının gerekçesi:** *"durdurmadan silmek mümkün olmasın çünkü o zaman açık
olduğunu unutabilirim."* Doğru teşhis: bildirim uygulama kapalıyken **tek teşhis
yüzeyi**, silinince açık tünel farkında olmadan pil ve veri yakıyor.

| Bulgu | Sonuç |
| --- | --- |
| Bildirim `setOngoing(true)` ile kuruluyordu, yani kod eksik değildi | Android 13'ten beri ön plan servisi bildirimleri atılabiliyor; `setOngoing` yalnız sıralamada sabitliyor. **Yasaklamak mümkün değil** |
| Dakikalık servis tick'i bildirimi zaten yeniden çiziyordu | Yani geri gelme davranışı vardı, ama bir dakikaya kadar gecikiyordu — o pencerede kullanıcı tünelin kapandığını sanıyor |
| Yapılan | `setDeleteIntent` → servis `ACTION_NOTIFICATION_DISMISSED` alıyor ve bildirimi **anında** geri koyuyor. Gecikme bir dakikadan sıfıra indi |
| Yarış koruması | Geri koyma yalnız `foregrounded` iken; durdurduktan sonra geri gelen bir bildirim düzeltilen hatanın aynadaki hali olurdu |

Kaldırmanın tek yolu bildirimdeki **Durdur**. ARCHITECTURE.md §6'ya platform sınırı olarak
yazıldı.

#### Belirti 2: Wi-Fi kapalıyken "Grup kurulamadı: BUSY"

**Bu tuzak PROGRESS'te zaten yazılıydı** (oturum öncesi kontrol listesi, madde 3:
*"belirti yanıltıcı… çözüm `svc wifi enable`"*). Yani *biz* biliyorduk, kullanıcı
bilmiyordu — teşhis dokümanda kalmış, ekrana hiç çıkmamış. Düzeltmenin asıl içeriği bu.

| Yapılan | Ayrıntı |
| --- | --- |
| **Ön kontrol** | `WifiManager.isWifiEnabled` kapalıysa `createGroup`'a hiç girilmiyor. Eski yol BUSY → 5 GHz düşer → AUTO düşer → ham `reasonName` idi |
| **İnsan cümlesi + makine kodu** | `P2pState.Failed(reason, code)`; `Channels.ErrorCode` altı değer. Ekran düğmeyi **koddan** seçiyor, metinden değil: metin değişir, kod değişmez |
| **Ham sebep atılmıyor** | "Wi-Fi meşgul (BUSY) — Wi-Fi'ı kapatıp açmak genelde çözüyor." Teşhis cümlenin içinde duruyor |
| **Çözüm düğmesi** | `Settings.Panel.ACTION_WIFI` — kayan panel, kullanıcı uygulamadan çıkmıyor. `setWifiEnabled` **kullanılmadı**: Android 10'dan beri uygulamalar için no-op |
| **Otomatik yeniden deneme** | Wi-Fi açılınca bekleyen başlatma sürüyor; pencere 2 dakika (kullanıcı kararı). Sınır olmasa sabah reddedilen başlatma akşam Wi-Fi açılınca grup açardı |
| **Yan fayda** | Oturum ortasında Wi-Fi'ı kapatmak eskiden çözümsüz "Wi-Fi Direct kapalı" diyordu; artık aynı mesaj + düğme + otomatik dönüş |
| **Hücresel uyarısı** | `_ProxyCard`'ın "Hücresel ağ yok" satırına "veri kapalı **olabilir**" ipucu + internet paneli düğmesi. Engellemiyor — grup kurulabiliyor |

**Yeni sinyal gerekmedi.** `P2pBroadcastReceiver` zaten `WIFI_P2P_STATE_CHANGED_ACTION`
dinliyor ve P2P kullanılabilirliği Wi-Fi radyosunu izliyor; yeni bir alıcı ya da
`WIFI_STATE_CHANGED` filtresi eklenmedi.

#### Yazılırken yakalanan tuzak: çift `createGroup`

İlk tasarımda yeniden deneme doğrudan "P2P etkinleşti" yayınına bağlıydı.
`WIFI_P2P_STATE_CHANGED_ACTION` bazı sürümlerde **alıcı kaydedildiği anda** mevcut
durumla (`enabled=true`) düşüyor; bu haliyle `beginStart()` kendi kaydının yayınıyla
ikinci kez çalışır, iki `createGroup` çağrılır ve ikincisi BUSY alırdı — düzeltilmek
istenen belirtinin ta kendisi. Çözüm açık bir bekleme bayrağı (`awaitingWifi`): yalnız
"Wi-Fi kapalı" yolunda kalkıyor, `beginStart()` girişinde iniyor. Pencere kontrolü tek
başına yetmezdi.

#### Ortaklaştırma

Adım 1'in `launch()` + `Intent.label()` disiplini (`startActivity` çıplak çağrılmaz, her
dalın yedeği var, log satırı kimlikli) `permission/SystemScreen.kt`'ye çıkarıldı; ikinci
çağıran `SystemScreens` onu kullanıyor. Kural: **bu paketten çıplak `startActivity`
çağrılmaz.**

#### Doğrulanan

| Kontrol | Sonuç |
| --- | --- |
| `flutter analyze` | Temiz |
| `flutter build apk --debug` / `--release` | İkisi de derlendi |
| Yeni kod gerçekten derlendi mi | `P2pGroupManager.class` içinde `awaitingWifi`, `beginStart`, `maybeRetryAfterWifiOn`, `publishCreateFailure`; dex'te `action.NOTIFICATION_DISMISSED`, `panel.action.WIFI`, `panel.action.INTERNET_CONNECTIVITY`, `wifiOff` |
| **Yeni izin eklenmedi** | Release APK izinleri Adım 1'le birebir aynı: panelin izni yok, `ACCESS_WIFI_STATE` zaten vardı. §4.5 bozulmadı |

#### Doğrulanmayan — telefon oturumunun işi

Telefona kurulum/ayar değişikliği yapılmadı (kullanıcının isteği: cihaz salt okunur
teşhis kaynağı, uyum sağlayan taraf uygulama). Sıra:

1. `adb install -r build/app/outputs/flutter-apk/app-debug.apk` — **kaldırmadan**
2. **Bildirim:** Başlat → kaydır → anında geri gelmeli, logcat `bildirim kaydırıldı —
   geri kondu`. "Tümünü temizle" ile de aynı. Sonra **Durdur** → gitmeli ve **geri
   gelmemeli**
3. **Wi-Fi yolu:** Wi-Fi kapalı → Başlat → "Wi-Fi kapalı…" + düğme, **BUSY yazmamalı**;
   düğme → panel; Wi-Fi'ı aç → grup kendiliğinden kurulmalı
4. **Pencere sınırı:** 2 dakikadan fazla bekleyip aç → grup **kurulmamalı**
5. **Oturum ortası:** grup ayakta, Wi-Fi'ı kapat → aynı mesaja düşmeli
6. **Hücresel:** veri kapalı → Başlat → grup kurulur, ~5 sn sonra ipucu + düğme
7. **Regresyon:** `scripts/usbtest.sh` — ağ katmanına tek satır girmedi

### Adım 0 ölçümü — ön plan servisi (05.10, test device)

Ölçümlerin tamamı **USB yolundan** (`adb forward`): Mac kendi ağında kaldı, oturum kesilmedi.
Wi-Fi Direct L2/L3 yolu bu turda ölçülmedi — gerekçe aşağıda "Ölçülmeyen".

#### Adımın asıl ölçütü — uygulama ekranda değilken

| Koşul | `topResumedActivity` | Sonuç |
| --- | --- | --- |
| Uygulama önde (regresyon) | `com.nibbl4.proxcell` | HTTP 200 / HTTPS 200 / çıkış IP `203.0.113.240` / 12 paralel 200 |
| **Arka planda** (Home'a basıldı) | `com.sec.android.app.launcher` | **Aynı sonuç**, logcat `[c19]`–`[c30]` tünellerini bastı |
| **Ekran kapalı** (`mScreenState=DOZE`, 140 sn) | — | HTTP 200 + hücresel çıkış IP'si |
| **Görev son kullanılanlardan silindi** | Activity ve Flutter motoru yok | `onTaskRemoved` logladı, PID değişmedi, **12/12 paralel 200** |

Aşama 2 ve 3'te bu koşulların hepsinde belirti *ping geçiyor + dinleyici açık + logcat
sessiz* idi. Üçü de ortadan kalktı.

#### Servis ve bildirim

| Doğrulanan | Sonuç |
| --- | --- |
| Servis tipi | `isForeground=true foregroundId=4601 **types=0x00000010**` — `CONNECTED_DEVICE`. `startForeground` istisna atmadı, yani tipin Android 14+ ön koşulu (`CHANGE_NETWORK_STATE`/`CHANGE_WIFI_STATE`) gerçekten karşılanıyor |
| Sıra değişmezi | Logcat: `ön plan servisi başladı (connectedDevice)` satırı `grup kuruldu` ve `SOCKS5 dinliyor`dan **önce** — soketler ön plan garantisi altında açılıyor |
| Bildirim metni, hazırken | `Proxcell — tünel hazır` / `DIRECT-px-Macbook · SOCKS5 192.168.49.1:1080 · 50 MB` |
| Bayt satırı sıfırken | Yazılmıyor (yeni oturumda yalnız SSID + adres) |
| Bildirim bayrakları | `ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE`, `actions=1` |
| Durdurma — bildirimden | `[stats] bitti` → `dinleyici kapandı` → `ön plan servisi durdu` → `grup kaldırıldı`; servis kaydı 0, bildirim yalnız arşivde |
| Durdurma — uygulamadan | Aynı sonuç; ekran "Kapalı"ya döndü |
| Thread | Boşta **3** (`proxcell-net` + 2 DNS), durdurmadan sonra **0** — sızıntı yok, Adım 1'in kazancı korundu |

#### Kalıcı sayaç — bu adımın ikinci işi

`UsageStore.observe` yalnız ekranın 2 sn'lik `getState` nabzından besleniyordu; motor
Activity'den koptuktan sonra arka planda o nabız durur, yani **kalıcı toplam hiç ilerlemezdi.**
Servise dakikada bir çalışan bir tick eklendi (`ProxcellEngine.pollUsage`).

| Ölçüm | Değer |
| --- | --- |
| `shared_prefs/proxcell.xml`, indirmeden önce | ↑6.563 ↓40.854 |
| Uygulama **arka plandayken** indirilen | 50.000.000 bayt (83.3 sn, Cloudflare) |
| 70 sn sonra prefs | ↑17.743 **↓50.213.149** — tick diske yazdı, Dart timer'ı hiç çalışmadan |
| Canlı `[stats]` ile tutarlılık | `down=50213149` — **birebir aynı** |
| Oturum sayacı, görev silindikten sonra | Uygulama yeniden açıldığında **50 MB** duruyordu: motor Activity'den uzun yaşadı |

#### Cihazda yakalanan hata: çift durdurma

İlk turda her durdurmada logcat'e `W Proxcell: removeGroup başarısız: BUSY` düşüyordu.
Sebep: servis `onDestroy`'daki emniyet ağı `stop()`'u ikinci kez çağırıyor ve
`P2pGroupManager.stop()` `removeGroup`'u yeniden tetikliyordu. Zararsız ama **yanıltıcı** —
bu projede logcat tek teşhis kaynağı, her durdurmada sahte bir hata satırı sonraki oturumları
yanlış yere baktırır.

İlk düzeltme serviste bir bayraktı ve **yalnız bildirim yolunu kapsıyordu**; uygulamadaki
Durdur hâlâ BUSY üretti. Koruma motora taşındı (`ProxcellEngine.running`): "iki kez durdurmak
zararsız olmalı" motorun sözleşmesi, çağıranın dikkatine bırakılacak bir şey değil. Düzeltme
sonrası iki yolda da **sıfır BUSY**.

#### Ölçülmeyen

- ~~**Wi-Fi Direct üzerinden Safari turu.**~~ ✅ **Kullanıcı aynı gün doğruladı:** Mac grupta,
  uygulama kapalı/arka planda, Safari sorunsuz. Adımın ölçütü artık uçtan uca kanıtlı —
  USB yolu yalnız telefon tarafını ölçüyordu.
- **Ekran kapalı 2 saat** — Aşama 4'ün başarı ölçütü, Adım 4'ün işi. Bu tur 140 saniye.
- **Pil** — Adım 4.
- **Temiz kurulumda bildirim izni diyaloğu.** `NEARBY` zaten verili olduğu için `request()`
  erken dönüyor; izin `pm grant` ile verildi. Gerçek akış ancak yeniden kurulumda görülür ve
  o kalıcı sayacı sıfırlar.
- Ekran kapalı turu için **`stay_on_while_plugged_in` geçici olarak 0 yapıldı, tur bitince
  15'e geri alındı** (cihaz USB'de şarjdayken ekran kapanmıyor).

#### Yan iş: `usbtest.sh`'in ayık tutma döngüsü kaldırıldı

Betik 15 saniyede bir `KEYCODE_WAKEUP` basıyordu ve yorumu sebebini yazıyordu: *"Ön plan
servisi Aşama 4'ün konusu; o gelene kadar ölçüm boyunca cihaz ayık tutuluyor."* O gün geldi —
dahası döngü artık **ekran kapalı ölçümünü imkânsız kılıyordu**. Varsayılan kapalı;
`KEEP_AWAKE=1` ile geri açılabiliyor.

## Aşama 5 — Arayüz  [0/?]

### Aşama 5'ten öne çekilenler (02.10, cihazda doğrulandı)

§11 "her oturumda tek aşama" diyor ve bu iki kalem §9'a göre Aşama 5'in işi. Kullanıcı
isteğiyle öne çekildi; sapma bilinçli ve kapsamı dar tutuldu — istemci listesi, canlı hız
ve QR hâlâ Aşama 5'te.

**Neden zararsız olduğu:** ikisi de yalnız **mevcut** veriyi kullanıyor. Parola zaten
`P2pGroupManager` tarafından üretiliyordu (`setPassphrase` Aşama 1'den beri çağrılıyor),
bayt sayaçları zaten `TrafficCounters`'ta duruyor ve `getState` onları zaten servis ediyordu
— PROGRESS'in "`getState`i çağıran yok" borcu bu oturumda kapandı. Ağ katmanına tek satır
girmedi.

#### 1. Ağ adı ve parola artık kullanıcının

| Karar | Gerekçe |
| --- | --- |
| Ayarların sahibi **native taraf** (`p2p/GroupSettings.kt`, `SharedPreferences`) | §3 Flutter'a yalnız arayüzü veriyor; Aşama 4'te motor servise taşınınca grup, Flutter hiç açılmadan kurulabilmeli |
| Doğrulama da native tarafta | Kuralı dayatan `WifiP2pConfig` (SSID öneki, 32 bayt, WPA2'nin 8-63 karakteri). Kuralın kopyasını ekranda tutmak iki yerin ayrışması demek; mesaj olduğu gibi forma dönüyor |
| SSID öneki (`DIRECT-px-`) **sabit**, kullanıcı yalnız kuyruğu yazıyor | Wi-Fi Direct standardı `DIRECT-` şart koşuyor. Tam SSID yazdırmak kaydedilemeyen bir değer üretmeye açık kapı; önek alanın solunda sabit duruyor ve hata yolu hiç oluşmuyor |
| Kaydetmek grubu **yeniden kuruyor** | Yayındaki bir grubun SSID'si/parolası değiştirilemiyor. Ekran bunu basmadan önce yazıyor: "bağlı dizüstü düşer" |
| Parola artık **her `start()`'ta değişmiyor** | Eski davranışın iki maliyeti vardı: kullanıcı her başlatmada dizüstüne yeni parola giriyordu, ölçüm betikleri parolayı ekrandan okumak zorundaydı (`dumpsys wifip2p` `<empty>` dönüyor). İlk açılışta bir kez üretilip saklanıyor |

#### 2. Taşınan veri: oturum + kalıcı toplam

`TrafficCounters` proxy nesnesine bağlı ve `ensureProxy()` yeni sunucu kurunca sıfırlanıyor,
süreç ölünce de gidiyor. Oysa sorulan soru "bugüne kadar ne kadar veri yaktım". Yeni
`engine/UsageStore.kt` farkı biriktirip `SharedPreferences`'a yazıyor.

| Karar | Gerekçe |
| --- | --- |
| Proxy sayaçları **sıfırlanmıyor**, taban (`baseUp/baseDown`) tutuluyor | `[stats]` satırı ve Adım 0-4'ün bütün ölçümleri o sayaçlara dayanıyor. Proxy değişince taban sıfırlanıyor, yoksa fark negatife düşer ve toplam geri giderdi |
| Diske yazma **dakikada bir** + durdurmada zorla | §7 uygulamanın öldürülebileceğini varsayıyor: yalnız kapanışta yazmak ölümde oturumu kaybetmek olurdu. 2 sn'de bir disk yazmak da gereksiz I/O |
| Ekran sayaçları **akıştan değil** `getState`ten çekiyor (2 sn'lik timer) | Akış olayları sayaç taşımıyor (§7, "seyrek arayüz güncellemesi"); taşısaydı bir sayfa yüklemede binlerce yayın olurdu. Timer ekran arkaya düşünce duruyor (`WidgetsBindingObserver`) |
| Ayar değişikliği oturum sayacını **sıfırlamıyor** | Kullanıcı açısından Başlat'tan beri aynı oturum; `startInternal(newSession = false)` |
| 1000 tabanı (1 GB = 10⁹) | Operatörün ve işletim sistemlerinin veri kotasında kullandığı taban bu |

#### Ölçümler (02.10, test device)

| Doğrulanan | Sonuç |
| --- | --- |
| Doğrulama yolu | Kısa parola → native mesaj formda kırmızı: "Parola 8-63 karakter olmalı", kaydedilmedi |
| Kullanıcı değerleriyle grup | `DIRECT-px-Macbook` / `proxcell2026` ile kuruldu, 5 GHz, ekranda göründü |
| Veri sayacı | 100 MB indirme → **oturum 105 MB (↓105 MB ↑550 B), toplam 105 MB** (1000 tabanı) |
| **Grup ayaktayken parola değişimi** | `ayarlar değişti — grup yeniden kuruluyor` → grup 0.3 sn'de yeniden kuruldu, ekranda yeni parola, **oturum sayacı 105 MB'ta korundu** |
| Yeniden kurulumda dinleyici | **Hiç kapanmadı** — grup aynı adrese (`192.168.49.1`) kurulduğu için `ensureProxy` erken dönüyor. Wildcard bind'in beklenmedik yan faydası: P2P arayüzü gidip gelirken dinleyici etkilenmiyor. Tünel hemen sonra duman testini geçti |
| **Kalıcılık** | `am force-stop` (sistem öldürmesinin taklidi) → yeniden açılışta **toplam 105 MB korundu**, oturum 0'a döndü |
| Sıfırla | Onay diyaloğu → `veri sayacı sıfırlandı`, `shared_prefs/proxcell.xml`'de `totalBytesUp/Down = 0`, ad ve parola korundu |
| `flutter analyze` / `--debug` / `--release` | Üçü de temiz; release izinleri (§4.5) bozulmadı |
| Selector regresyonu | `usbtest.sh`: HTTP 200 / HTTPS 200 / hücresel çıkış IP'si / 12 paralel 200 |

**Ölçülmeyen:** ekran kapalıyken timer'ın gerçekten durduğu (kod yolu `AppLifecycleState`
ile yazıldı, cihazda tetiklenmedi); SSID adında ASCII dışı karakter reddi (kural yazıldı,
Türkçe klavyeyle denenmedi).

---

## Kararlar (ARCHITECTURE.md'den sapmalar)

| Sapma | Gerekçe |
| --- | --- |
| `freezed` + `json_serializable` + `build_runner` yok | Tek model var. Aşama 5'te
  model sayısı artınca eklenecek. |
| `riverpod` yok | Tek ekran, tek stream; `StreamBuilder` yeterli. Aşama 5'te. |
| ~~**`NioProxyServer.kt` adı Aşama 2'de kullanılmadı**~~ **kapandı** | Aşama 2 bloklayan
  sunucuya `BlockingSocksServer` adını vermişti (içerikle çelişen dosya adı bırakmamak için).
  Aşama 3 / Adım 1 `NioProxyServer.kt`'yi getirdi ve o dosyayı sildi: §8'in ağacı artık
  birebir. |
| **`engine/` paketi §8'in ağacında yok** | §8 bu koordinatör rolünü Aşama 4'ün
  `ProxyForegroundService`'ine veriyor; servis yokken birinin yapması gerekiyor.
  `ProxcellEngine`'in gövdesi Aşama 4'te servise taşınacak. Kural: `engine/` ve `net/`
  `io.flutter`'dan hiçbir şey import etmez, `bridge/`'den yalnızca Flutter'dan bağımsız
  port'ları kullanır — bu sayede Aşama 4 bir dosya taşıma işi. |
| **`HttpProxyHandshake.kt`, §8'de `HttpConnectHandshake.kt` yazıyor** | Dosya yalnız CONNECT'i değil düz HTTP'nin absolute-form dalını da servis ediyor; ad içerikle çelişmesin diye değişti. Aşama 2'de `BlockingSocksServer` adının gerekçesi de aynı disiplindi. |
| **`BufferPool.kt` §8'in ağacında var ama depoda yok** | Yazıldı, cihazda üç derlemede
  ölçüldü ve **ölçümle çıkarıldı** (Aşama 3 / Adım 2): tahsisten tetiklenen GC yok,
  tepe tahsis değişmiyor, havuz dinlenmede ~1.5 MB tutuyor. Adımdan kalan erken bırakma
  `NioProxyServer.Conn`'da. Gerekçe "Adım 2 ölçümü"nde; başka bir iş yükünde (çok daha
  yüksek bağlantı açılma hızı) yeniden değerlendirilebilir. |
| **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` §8'in izin tablosunda yoktu** | Aşama 4 / Adım 1
  ekledi ve **ARCHITECTURE.md §8 tablosuna da yazıldı**. İzinsiz yol
  (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`) kullanıcıyı sistem listesinde uygulamayı
  aratmaya bırakıyor; §7 savunma katmanı 2 muafiyeti "opsiyonel ayar değil, kurulum adımı"
  diye yazıyor. Play politikası bu izne hassas, uygulama sideload dağıtıldığı için
  bağlayıcı değil. |
| **`permission/` paketi §8'in ağacında yok** | Aşama 1'de `NearbyWifiPermission.kt`
  (`permission_handler` düşünce), Aşama 4 / Adım 1'de `BatteryExemption.kt`. İkisi de
  "kurulumun neresindeyiz" bilgisini tutuyor ve aynı prefs dosyasını paylaşıyor
  (`proxcell.permissions`) — teşhiste tek yere bakılsın. §8 `power/`'ı ayrı tutuyor ve o
  hâlâ Adım 3'ün işi (pil profilleri), bu paket izin/kurulum akışı. |
| **`permission_handler` yok** | Paket `compileSdk 37` dayatıyor, AGP 9.0.1 azami 36
  öneriyor ve android-37 platformu kurulu değil. İzin native tarafa alındı
  (`permission/NearbyWifiPermission.kt` + köprüde 3 metot), UI Flutter'da kaldı.
  **Sonuç: Flutter tarafı sıfır bağımlılık.** |

## Betikler

Hepsi `scripts/` altında. **Varsayılan yol USB'dir**: Mac ağdan düşmez, oturum kopmaz.

| Betik | Ne yapar | Mac ağdan düşer mi |
| --- | --- | --- |
| `precheck.sh` | Oturum öncesi ortam kontrolü — **salt okunur, hiçbir ayarı değiştirmez** | hayır |
| `usbtest.sh` | `adb forward` ile duman testi + paralel tur; argüman verilirse kendi komutların (`$P`) | **hayır** |
| `idletest.sh <sn> [tünel]` | Isıtılmış sessiz tüneller açıp boşta toplanmayı ölçer | **hayır** |
| `mactest.sh <parola>` | Gerçek Wi-Fi yolu, kısa (~60-90 sn), katıl → ölç → dön | evet, kısa |
| `browsetest.sh <parola> [sn]` | İnsan gezinmesi penceresi + telefon tarafı örnekleme | evet, pencere boyunca |
| `soaktest.sh watch <sn> [probe\|quiet]` | **Aşama 4 / Adım 4:** ekran kapalı dayanıklılık, 60 sn'de bir örnekleme, Doze + tick kayması | **hayır** (fişte, `adb forward`) |
| `soaktest.sh arm` / `collect` | Fişsiz pil turu: taban al → 2 saat → topla ve %/saat türet | fişsizken adb hiç yok |
| `netfix.sh` | **Ağ kopuk kaldıysa bu.** İdempotent, her an koşulabilir | geri getirir |
| `lib/macnet.sh` | Ortak Mac ağ yardımcıları (katıl / geri dön / bekçi) — `source` edilir | — |

`macnet.conf` ev ağının SSID'sini tutuyor ve **gitignore'da** (depo açık kaynak). Örnek:
`macnet.conf.example`. SSID yazılı olmak zorunda — macOS 15 terminalden okutmuyor.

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

## 11.12 — Arayüz teması (sıcak minimal, aydınlık/karanlık)

- `lib/shared/theme/` (renk paleti `ThemeExtension` + `AppTheme.light/dark`); Manrope + JetBrains Mono `assets/fonts/` altında gömülü (OFL).
- Tema modu (Sistem/Aydınlık/Karanlık) AppBar'daki menüden seçiliyor, native `UiPrefs` ile kalıcı (`getThemeMode`/`setThemeMode`).
- Açılış/pencere zemini `values{,-night}/colors.xml` (`proxcell_bg`).
- Cihazda doğrulandı: karanlık + aydınlık "Tünel hazır" ekranı. Doğrulanmadı: kalıcılık (yeniden başlatma canlı tüneli keseceği için denenmedi), Kapalı/Hata durumları aydınlıkta, alt sayfalar.
