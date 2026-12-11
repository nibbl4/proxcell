# Proxcell — P2P Tethering Proxy

> Bu dosya projenin tek referans kaynağı. geliştirme oturumlarında bağlam olarak
> kullanılır. Kararlar tartışılmış ve gerekçelendirilmiştir; yeniden önerilmemelidir.

---

## 1. Amaç

Android telefonu yerel bir Wi-Fi erişim noktasına çeviren, bağlanan dizüstü
bilgisayarların TCP trafiğini cihaz üzerindeki bir proxy sunucusundan hücresel ağa
taşıyan açık kaynaklı uygulama. NetShare'in yerini alacak.

İki hedef var, ikisi de gerçek:

1. **Kullanım:** Sınırsız hücresel paketi MacBook ve Windows dizüstünde kullanmak,
   bunu kapalı kaynak bir uygulamaya güvenmeden yapmak.
2. **Mühendislik:** Düşük seviye soket programlama, Android native servis yaşam
   döngüsü ve platform köprüsü konularında gösterilebilir iş çıkarmak.

İkinci hedef mimari kararları etkiliyor — proxy motorunun Kotlin'de yazılması hem
teknik olarak doğru hem portföy açısından anlamlı olan seçenek.

### Hedef cihazlar

| Rol | Cihaz | Not |
| --- | --- | --- |
| Sunucu | Samsung test device | Android sürümü teyit edilecek |
| İstemci | MacBook | Sistem proxy ayarı SOCKS5 destekliyor |
| İstemci | Windows dizüstü | SOCKS'ta zayıf, PAC gerekebilir |

---

## 2. Sistem nasıl çalışıyor

Temel ayrım: bu bir **yönlendirici (router)** değil, **aracı (proxy)**.

### Normal hotspot neden yakalanıyor

Standart tethering'de telefon router gibi davranır. Dizüstünün ürettiği IP paketi
telefona gelir, telefon başlığını değiştirip operatöre iletir. Paket bir cihazdan
geçtiği için TTL alanı bir azalır. Operatör düşük TTL görünce arkada başka cihaz
olduğunu anlar.

### Bu mimaride ne oluyor

Dizüstünün paketi telefonda **bitiyor**. Telefon o isteği okuyup hedefe kendi
soketini açıyor. Çıkan paket kernel'in yeni ürettiği paket: TTL 64, hiçbir yerden
geçmemiş, telefonun kendi trafiği.

Akış:

1. Dizüstü telefondaki proxy'ye bağlanır (`192.168.49.1`, belirlenen port).
2. Dizüstü proxy'ye hedefi söyler: "şu adrese, şu porta bağlan."
3. Proxy, telefonun hücresel arayüzü üzerinden hedefe **yeni bir soket açar**.
4. İki soket arasında bayt taşınır.
5. Operatör açısından: tek cihaz, tek IP, normal TTL.

### TLS — yapılacak bir şey yok

Şifreleme laptop ile hedef site arasında kuruluyor. Proxy anahtarı bilmiyor, elinde
anlamsız baytlar var.

**Proxy TLS'i sonlandırmaz, kör röle olarak çalışır.** Proxy kodunda TLS kütüphanesi,
sertifika yönetimi veya şifreleme kodu bulunmayacak. Bayt taşıma kodu yeterli.

### İki proxy protokolü

| | SOCKS5 | HTTP CONNECT |
| --- | --- | --- |
| Ne bilir | Hiçbir şey; sadece adres + port | HTTP protokolünü |
| Taşıdığı | TCP kullanan her şey | Proxy-farkında uygulamalar |
| El sıkışma | 4 kısa ikili mesaj, sabit format | Metin tabanlı, ayrıştırma gerekir |
| Yazma zorluğu | Düşük | Orta |

SOCKS5 hem daha kolay hem daha yetenekli. Sıra: önce SOCKS5, sonra HTTP CONNECT.

İkisi tek portta da karşılanabilir: gelen ilk bayt `0x05` ise SOCKS5, harf ise
(`C`, `G`, `P`) HTTP. Zarif ama zorunlu değil.

---

## 3. Mimari

```
┌──────────────────────────────────────────────────────┐
│  Flutter — sadece arayüz                             │
│  Kontrol ekranı, istemci listesi, izin akışı         │
└───────────┬──────────────────────────▲───────────────┘
            │ MethodChannel            │ EventChannel
            │ (başlat, durdur)         │ (durum akışı)
┌───────────▼──────────────────────────┴───────────────┐
│  ProxyForegroundService — Kotlin motoru              │
│                                                      │
│  ┌────────────────────────────────────────────────┐  │
│  │ P2pGroupManager                                │  │
│  │ Otonom Wi-Fi Direct grubu, SSID + parola       │  │
│  └────────────────────────────────────────────────┘  │
│  ┌────────────────────────────────────────────────┐  │
│  │ NioProxyServer                        ◄── Dizüstü
│  │ SOCKS5 + HTTP CONNECT, tek selector thread     │  │
│  │ İstemci adresleri ve sayaçlar buradan          │  │
│  └───────────────────┬────────────────────────────┘  │
│  ┌───────────────────▼────────────────────────────┐  │
│  │ CellularBinder                                 │──┼──► Hücresel ağ
│  │ Dış soketleri hücresel ağa mühürler            │  │
│  └────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────┘
```

Köprü iki yönlü ama asimetrik: komutlar `MethodChannel` üzerinden aşağı iner ve cevap
bekler, durum bilgisi `EventChannel` üzerinden yukarı akar ve Flutter sormadan gelir.

**Flutter tarafında soket kodu belirirse yanlış yoldayız demektir.**

---

## 4. Kritik teknik kararlar

Beş karar; her biri ilk taslaktaki bir hatanın düzeltilmesi.

### 4.1 Ağ motoru Kotlin'de, Flutter sadece arayüz

**Reddedilen:** Proxy Dart Isolate'inde, Foreground Service altında.

**Sorun:** Flutter'ı arka planda yaşatmak başsız bir Flutter motoru gerektirir —
30–50 MB ek RAM. Android bellek sıkıştığında büyük süreçleri önce öldürür; bu sadece
israf değil, **öldürülme sırasında öne geçmek**. Ayrıca Dart'ın soket API'si tampon
seviyesinde kontrol vermiyor; 100+ eşzamanlı sokette GC baskısı gecikmeyi dalgalandırır.

**Karar:** Motorun tamamı Kotlin. Kotlin-only servis ~10–15 MB'da kalır, Flutter'lı
versiyon 50–60 MB'a çıkar — aynı telefonda biri yaşarken diğeri ölür.

### 4.2 SOCKS5 önce, HTTP CONNECT sonra

**Reddedilen:** "HTTP/HTTPS proxy motoru."

**Sorun:** HTTP proxy hem daha zor (başlık ayrıştırma, chunked encoding, pipeline)
hem daha dar.

**Karar:** Önce SOCKS5 — sabit formatlı kısa el sıkışma, sonrası saf bayt taşıma.
SSH, git, veritabanı, mail hepsi geçer. HTTP CONNECT ikinci aşamada eklenir; bayt
taşıma kodu zaten yazılmış olur. Düz HTTP ayrıştırma muhtemelen hiç gerekmez.

### 4.3 İstemci IP'leri proxy katmanından gelir

**Reddedilen:** `WifiP2pManager` üzerinden istemci IP listesi.

**Sorun:** API sadece MAC adresi veriyor. MAC→IP için `/proc/net/arp` gerekir;
Android 10'dan beri uygulamalara kapalı. DHCP lease dosyası da root'suz okunmuyor.

**Karar:** Bilginin gerçek kaynağı proxy.

| Katman | Verdiği bilgi |
| --- | --- |
| P2P yöneticisi | Bağlı cihaz sayısı, MAC adresleri |
| Proxy motoru | Aktif IP'ler, bağlantı sayısı, aktarılan bayt |

MAC ile IP eşleşmiyor ama kullanıcının görmek istediği "kim ne kadar veri yakıyor"
bilgisi proxy tarafında mevcut.

### 4.4 Hücresel ağa açık bağlama

**İlk planda yoktu. En çok zaman kaybettirecek problem bu.**

**Sorun:** P2P grubu ve hücresel arayüz aynı anda aktif. Proxy yeni soket açtığında
Android hangisinden çıkacağına kendi karar veriyor. Bazı cihazlarda P2P grubu açılır
açılmaz sistem onu varsayılan ağ sanıyor — proxy'nin dış bağlantısı hiçbir yere
gitmiyor, sessizce zaman aşımına uğruyor.

**Karar:** Sistemden hücresel ağ referansı alınır, proxy'nin açtığı **her** dış soket
açıkça o referansa mühürlenir. Ayrı bileşen (`CellularBinder`), sonradan yamanacak bir
şey değil. Uçak modu ve sinyal kaybında referans geçersizleşir; bileşen ağ
değişimlerini de dinlemeli.

### 4.5 Tek izin yolu (Android 13+)

**Karar:** Sadece `NEARBY_WIFI_DEVICES`, `neverForLocation` bayrağıyla. Eski
`ACCESS_FINE_LOCATION` dalı hiç yazılmayacak.

**Kazanç:** Gereksiz konum izni istenmiyor, izin akışı kodu yarı yarıya azalıyor.

---

## 5. Kapsam dışı — her biri ayrı sebeple

### Mimari olarak mümkün değil: operatör tespiti atlatma

TLS parmak izi taklidi, User-Agent değiştirme, paket profili gizleme.

Kör röle trafiği görmüyor — TLS el sıkışması laptop ile hedef arasında. Değiştirmek
için proxy'nin TLS'i sonlandırması, yani laptop'a kök sertifika kurulması gerekir. O
noktada telefon laptop'un tüm HTTPS trafiğini açık görür; projeye başlama sebebinin
tersi.

Ayrıca gereksiz: NetShare sorunsuz çalışıyor, operatör bu seviyede tespit yapmıyor.
Taklit yapılsa bile tarayıcı sürümü değiştiğinde imza eskir ve "hiçbir gerçek
istemciye benzemeyen imza" gerçek imzadan daha dikkat çekicidir.

Not: bu katman yazılmıyor — tek işlevi bir tarafın tespitini bozmak olan kod
olduğu için. Teknik gerekçelerden bağımsız bir tercih; konunun kendisi (DPI, JA3,
parmak izi analizi) tartışmaya açık.

### İstemci desteği yok: UDP taşıma

Oyun, görüntülü görüşme, QUIC.

SOCKS5'in `UDP ASSOCIATE` modu standartta var ama istemci tarafında kimse kullanmıyor:
macOS ve Windows sistem ayarları UDP yapmıyor, tarayıcılar SOCKS UDP rölesi
kullanmıyor, WebRTC kendi NAT geçişini kullanıyor. Sunucu tarafı yazılsa bile
bağlanacak istemci yok.

**Pratik tuzak:** Chrome varsayılan olarak QUIC deniyor. Chrome'da QUIC'i kapatmak
kurulum adımlarından biri olmalı, yoksa "proxy bozuk" sanılır.

### Farklı proje: VpnService yaklaşımı

UDP'nin gerçek çözümü. Sanal ağ arayüzü açıp ham IP paketlerini yakalamak, TCP ve
UDP'yi kendi kullanıcı alanı yığınında sonlandırmak. İstemcide hiç ayar gerekmez.

Maliyeti: kendi TCP yığınını yazmak, ciddi şekilde daha fazla pil, kalıcı VPN
anahtar simgesi. Proxy yaklaşımı çalışırken oraya gitmek mantıksız.

### Hedefte değil: iOS istemci

Sadece macOS ve Windows dizüstü hedefleniyor.

---

## 6. Bilinen sınırlar

### İstemci tarafında çalışmayanlar

| Ortam | Durum |
| --- | --- |
| macOS sistem proxy | SOCKS5 ayrı satır, sağlam |
| **Firefox** | Sistem **SOCKS** ayarını devralmıyor — `network.proxy.type=5` varsayılanıyla hiçbir sayfa açmıyor. Sistem **HTTP/HTTPS** alanlarını (`:8080`) ya da kendi elle ayarını devralıyor; ikisiyle de çalışıyor (05.10'da cihazda doğrulandı) |
| Windows sistem proxy | SOCKS desteği zayıf; PAC daha güvenilir |
| **PAC** (telefon sunuyor: `http://192.168.49.1:8080` — kök tarayıcıya sayfayı, sisteme PAC'i veriyor; `/proxy.pac` da geçerli) | Sistem ayarını okuyan her şey. Ayar bir kez girilir; ev ağında PAC'e erişilemeyince sistem doğrudan bağlantıya düşüyor. Dizüstüne program kurulmuyor |
| Node / the coding assistant, terminal araçları | Sistem ayarını ve PAC'i okumuyor — `HTTPS_PROXY` satırı (kurulum sayfasında; adımların kendisi uygulamada). İstemciye TUN aracı kurmak (sing-box) 11.12'de denendi, son kullanıcıya uygun olmadığı için reddedildi |
| .NET / Java uygulamaları | Sistem ayarını sıklıkla okumuyor |
| VPN istemcileri | Proxy üzerinden çalışmaz |
| Bazı Electron uygulamaları | Proxy ayarını yok sayabiliyor |

### Platform sınırı: bildirim kaydırılarak atılabiliyor

Android 13'ten beri ön plan servisi bildirimleri kullanıcı tarafından atılabiliyor ve
`setOngoing(true)` bunu engellemiyor. Bu bildirim uygulama kapalıyken **tek teşhis
yüzeyi** (§7): silinince tünelin açık olduğu unutuluyor, pil ve veri sessizce akıyor.

Atılmayı yasaklamak mümkün değil. Uygulama bildirimin `deleteIntent`'ini dinliyor ve
kaydırıldığı an yeniden basıyor; kaldırmanın tek yolu bildirimdeki **Durdur** eylemi.

### Sözleşme riski

Bu kullanım büyük olasılıkla abonelik sözleşmesini ihlal ediyor. Tespit edilirse hız
kısıtlaması veya ek ücretlendirme gelebilir. Teknik değil, ticari risk.

### Cihaz sınırı

Eşzamanlı istemci sayısı test edilmedi. İlk sürüm hedefi tek dizüstü.

---

## 7. Hayatta kalma ve pil

Bu mimaride uygulamanın ölmesi diğer bütün hatalardan yıkıcı. Proxy öldüğünde dizüstü
internetini kaybeder ama kullanıcı anında anlamaz. Sessiz başarısızlık.

İki ayrı problem, farklı çözümler:

- **A — Öldürülme:** Sistem servisi kapatıyor, trafik kesiliyor.
- **B — Tüketim:** Servis yaşıyor ama telefon hızla bitiyor.

### A. Samsung'un dört katmanı

| Katman | Ne yapar | Nasıl geçilir |
| --- | --- | --- |
| Doze | Ekran kapalı + hareketsizken ağı kısar | Ön plan servisi muaf |
| Uygulamayı uyut | Kullanılmayanı uykuya atar | Kullanıcı "Kısıtlanmamış" işaretlemeli |
| Adaptif pil | Yeni uygulamayı "nadir" sayar | Birkaç günde gevşer; geçici |
| Bellek baskısı | RAM sıkışınca ön plan servisini öldürür | Küçük RAM ayak izi (bkz. 4.1) |

### Savunma katmanları

1. **Doğru servis tipi.** `connectedDevice` — Android 15'in ön plan servisi zaman
   aşımlarının dışında.
2. **Muafiyet akışı.** Pil optimizasyonu muafiyeti ve Samsung uygulama uyku ayarı.
   Opsiyonel ayar değil, kurulum adımı olarak sunulmalı.

   **Sunum 09.10'da değişti (katman değil).** İlk sürüm bunu açılışta tam ekran bir
   kurulum sayfası yapmıştı; kullanıcı reddetti ("indirdiğim vpnler daha modern ve
   kolay"). Artık: muafiyet **ilk başarılı başlatmadan sonra** tek düğmelik bir alt
   sayfayla isteniyor, alınmadıkça ana ekranda bir satır hatırlatıyor. Samsung uyku
   adımı o sayfada ikincil bir bağlantı — durumu okunamadığı için (public API yok)
   onay kutusu tutulmuyor.
3. **Ölüm tespiti.** Servis öldürülüp yeniden başlatıldığında P2P grubu ve soketler
   gitmiş olur. "Yeniden doğdum ama durumum kayıp" hali fark edilip bildirim atılmalı.

   **Kabul edilen sınır (Adım 2'de yazıldı): tespit anında değil.** Süreç ölürken
   telefonda hiçbir şey kalmıyor — ön plan bildirimi sistem tarafından siliniyor, hiçbir
   alarm kurulmuyor, `START_NOT_STICKY` olduğu için hiçbir servis geri gelmiyor. Kalıcı
   bir "çalışıyordum" bayrağı (`RunLedger`) diskte duruyor ve uyarı ancak süreç bir
   sebeple yeniden ayağa kalktığında veriliyor: kullanıcı uygulamayı açtığında, telefon
   **şarja takıldığında** ya da yeniden başlatıldığında (`DeathWatchReceiver`). Arada
   geçen sürede dizüstü internetsiz ve telefonda bunu söyleyen hiçbir şey yok.

   Kapatmanın iki yolu vardı ve ikisi de reddedildi: periyodik alarm (pil maliyeti, §7'nin
   kendi disiplinine aykırı) ve otomatik dirilme (grup yok ama servis ayakta — sessiz
   başarısızlığın ta kendisi). Şarj yayınının seçilme sebebi bu bölümün son cümlesi:
   bu, şarjda kullanılacak bir uygulama, yani şarja takmak gecikmeyi saatlerden
   dakikalara indiren tek bedelsiz yol.
4. **Kendini izleme.** Periyodik sağlık kontrolü: P2P grubu ayakta mı, hücresel
   referans geçerli mi, dinleyici soket açık mı.

### B. Tüketim dağılımı

| Kaynak | Pay |
| --- | --- |
| Hücresel modem (5G) | %35–50 |
| Wi-Fi vericisi (AP modu) | %25–35 |
| CPU (proxy işi) | %10–15 |
| Diğer | %5–10 |

**Proxy kodu tüketimin küçük parçası.** Asıl kazanç radyolarda.

### Optimizasyon kolları

| Hamle | Kazanç | Kimde |
| --- | --- | --- |
| LTE'ye düşme (5G kapatma) | %15–25 | Kullanıcı — uygulama yönlendirir |
| Boşta otomatik kapanma | Çok yüksek | Uygulama |
| 5 GHz band seçimi | %5–10 | Uygulama |
| Boşta soket temizliği | %5–10 | Uygulama |
| Seyrek arayüz güncellemesi | dahil | Uygulama |
| Wakelock almamak | %5–10 | Hata yapmamak |
| Kod optimizasyonu | %3–5 | Uygulama |

Üç not:

- **5 GHz sezgiye ters çalışıyor.** Anlık tüketimi yüksek ama bayt başına düşük — iş
  çabuk biter, radyo boşa düşer. Varsayılan olmalı.
- **Wakelock tuzağı.** Ön plan servisi zaten koruyor; üstüne wakelock alınırsa CPU
  hiç uyuyamaz.
- **Otomatik kapanma en etkili madde.** 10–15 dakika trafiksizlikte grubu kapatmak,
  diğer bütün optimizasyonların toplamından fazla kazandırır.

  **Adım 3'te yazıldı ve ayarlanabilir oldu** (kullanıcı kararı): kapalı / 10 / 15 / 30
  dakika, varsayılan 15. Ölçü **bayt**, bağlantı değil — trafik bittikten 60 saniye sonra
  20 tünelin hâlâ açık olduğu ölçüldü (Aşama 3 / Adım 0), yani bağlantı sayısına bakan bir
  eşik hiç ateşlemezdi. Kapanmadan 2 dakika önce bildirim veriliyor; eylemsiz bir kapanma
  kullanıcı açısından tünelin kendi kendine ölmesinden ayırt edilemez.

  Pil eşikleri de aynı sayfada ve aynı gerekçeyle ayarlanabilir. Tek incelik: "şarjda
  askıya al" **ayar değil**, ölçüm — telefon dizüstünü beslerken `isCharging` true olduğu
  halde pil düşebiliyor, o yüzden kural "şarjda **ve** son 10 dakikada düşmemiş" ise
  askıya alınıyor.

### Gerçekçi beklenti

Saatte %15–25'ten saatte %11–17'ye iner. 4–6 saat yerine 6–8 saat.

**Tasarım sonucu:** Şarjda kullanılacak bir uygulama. Arayüzde kalan süre tahmini,
%20'de uyarı, %10'da otomatik kapanma.

---

## 8. Proje yapısı

> **Aşağıdaki ağaç gerçek durumdur** (Aşama 4 / Adım 3 sonu), ilk taslaktaki plan değil.
> Yoldan sapan üç şey: `BufferPool.kt` ölçümle çürüdüğü için hiç kalmadı (Aşama 3 / Adım 2),
> `HttpConnectHandshake` düz HTTP'yi de taşıdığı için `HttpProxyHandshake` oldu, ve
> plandaki `engine/` + `permission/` paketleri yolda doğdu.

```
proxcell/
├── android/app/src/main/
│   ├── AndroidManifest.xml
│   └── kotlin/com/nibbl4/proxcell/
│       ├── MainActivity.kt                (yalnız kablolama)
│       ├── bridge/                        (Flutter sınırı — buradan içeri io.flutter girmez)
│       │   ├── Channels.kt                (kanal isimleri, durum anahtarları, hata/kapanma kodları)
│       │   ├── ControlChannelHandler.kt   (MethodChannel — komut)
│       │   ├── GroupController.kt         (köprünün motordan beklediği arayüz)
│       │   ├── StateEventStreamer.kt      (EventChannel — durum akışı)
│       │   ├── PermissionGateway.kt       (port: izin)
│       │   ├── SetupGateway.kt            (port: muafiyet durumu)
│       │   └── SystemScreenGateway.kt     (port: çözüm düğmelerinin açtığı ekranlar)
│       ├── engine/                        (motorun ömrü ve durumun birleştiği yer)
│       │   ├── ProxcellEngine.kt          (tek sahip; start/stop/tick/healthCheck)
│       │   ├── EngineHolder.kt            (süreçteki tek motorun adresi)
│       │   ├── StateRelay.kt              (tek sink, çok dinleyici; son durumu tutar)
│       │   ├── UsageStore.kt              (kalıcı bayt sayacı)
│       │   └── RunLedger.kt               (ölüm tespitinin bayrağı + nabzı — §7 katman 3)
│       ├── p2p/
│       │   ├── P2pGroupManager.kt
│       │   ├── P2pBroadcastReceiver.kt
│       │   ├── P2pState.kt                (+ ShutdownNotice: tünel niçin kapandı)
│       │   └── GroupSettings.kt           (kalıcı ağ adı/parola)
│       ├── net/
│       │   ├── CellularBinder.kt          (hücresel ağa mühürleme)
│       │   ├── NioProxyServer.kt          (selector döngüsü, tek thread)
│       │   ├── ProxyHandshake.kt          (iki protokolün ortak arayüzü)
│       │   ├── Socks5Handshake.kt
│       │   ├── HttpProxyHandshake.kt      (CONNECT + düz http://)
│       │   ├── SetupPages.kt              (8080'in kendi sunduğu PAC + kurulum sayfası)
│       │   ├── ConnectionRelay.kt         (çift yönlü bayt taşıma + TrafficCounters)
│       │   └── ProxyState.kt
│       ├── permission/
│       │   ├── NearbyWifiPermission.kt    (§4.5'in tek izin yolu)
│       │   ├── BatteryExemption.kt        (muafiyet okuma + sistem ekranları)
│       │   ├── SystemScreen.kt            (çıplak startActivity yasağı)
│       │   └── SystemScreens.kt           (Wi-Fi / internet paneli)
│       ├── service/
│       │   ├── ProxyForegroundService.kt  (ömrün sahibi; dakikalık tick)
│       │   ├── ProxyServiceClient.kt      (komut servise, sorgu motora)
│       │   ├── NotificationFactory.kt     (üç kanal: gösterge / ölüm uyarısı / haber)
│       │   ├── DeathWatch.kt              (öldük mü — tek karar yeri)
│       │   └── DeathWatchReceiver.kt      (BOOT_COMPLETED + POWER_CONNECTED, enabled=false)
│       └── power/
│           ├── BatteryPolicy.kt           (seviye + şarj trendi + histerezis)
│           ├── IdleShutdownWatcher.kt     (boşta kapanma — saf karar, Android API'si yok)
│           └── PowerSettings.kt           (üç kalıcı eşik)
├── lib/
│   ├── main.dart
│   ├── core/
│   │   ├── bridge/native_bridge.dart
│   │   └── models/
│   │       ├── engine_state.dart
│   │       ├── group_settings.dart
│   │       ├── power_settings.dart
│   │       └── setup_status.dart
│   ├── features/
│   │   ├── hotspot/   (kontrol ekranı — uygulamanın tek ekranı + ağ ayarları sayfası)
│   │   ├── power/     (pil ve boşta kapanma ayarları sayfası)
│   │   └── setup/     (izin istemi + pil alt sayfası; kapı/kurulum sayfası yok)
│   └── shared/format.dart
└── pubspec.yaml
```

**Aşama 5'e bırakılanlar:** `features/clients/` (istemci listesi) ve `shared/widgets/`
henüz yok — tek ekran onları gerektirmedi.

### Flutter bağımlılıkları

Kasıtlı olarak minimal. **Arka plan servisi paketi yok** — servis Kotlin'de.

| Paket | Ne için |
| --- | --- |
| `flutter_riverpod` | Durum yönetimi |
| `freezed_annotation` + `freezed` | Değişmez model sınıfları |
| `json_annotation` + `json_serializable` | Köprü verisini ayrıştırma |
| `permission_handler` | İzin akışı — **kullanılmadı, bkz. aşağıdaki not** |
| `qr_flutter` | SSID/parola paylaşımı |
| `build_runner` | Kod üretimi (dev) |

**Aşama 1'de gerçekleşen:** Flutter tarafı **sıfır bağımlılıkla** çıktı. `permission_handler`
`compileSdk 37` dayatıyor, AGP 9.0.1 ise azami 36 öneriyor — izin native tarafa alındı
(`permission/NearbyWifiPermission.kt` + köprüde üç metot), izin *akışı* Flutter'da kaldı.
`freezed` ve `riverpod` tek model / tek ekran olduğu için Aşama 5'e ertelendi.

Kotlin tarafında ek bağımlılık yok: `java.nio` ve `kotlinx-coroutines-android` yeterli.

### Manifest izinleri

| İzin | Gerekçe |
| --- | --- |
| `INTERNET` | Proxy'nin dış bağlantıları |
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` | P2P grup yönetimi |
| `ACCESS_NETWORK_STATE` / `CHANGE_NETWORK_STATE` | Hücresel ağ referansı |
| `NEARBY_WIFI_DEVICES` | Wi-Fi Direct — `neverForLocation` bayrağıyla |
| `FOREGROUND_SERVICE` | Servis temeli |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Servis tipi izni |
| `POST_NOTIFICATIONS` | Kalıcı bildirim |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | §7 savunma katmanı 2'nin muafiyet diyaloğu (Aşama 4 / Adım 1'de eklendi) |
| `RECEIVE_BOOT_COMPLETED` | §7 savunma katmanı 3'ün ölüm tespiti (Aşama 4 / Adım 2'de eklendi). Çalışma zamanı izni değil, konumla ilgisi yok — §4.5 bozulmuyor |

Servis bildirimi: `android:foregroundServiceType="connectedDevice"`.

---

## 9. Yol haritası

Her aşamada çalışan bir şey olmalı. Sıradakine geçmeden önceki çalışmalı.

### Aşama 1 — P2P grubu

Buton bas, grup kurulsun, SSID ve parola ekranda görünsün, laptop bağlansın.

- **Başarı ölçütü:** macOS/Windows "bağlandı" diyor.
- **İnternet gelmeyecek**, gelmemeli.
- İzin akışı bu aşamada.

### Aşama 2 — En basit proxy

İzinleri, havuzları, servisi boşver. Tek bağlantı kabul eden, tek hedefe tünel açan,
bir şey çalışınca duran bir şey.

- **Başarı ölçütü:** Laptop'ta bir sayfa açılıyor.
- **En riskli aşama.** 4.4'teki yanlış arayüz problemi burada çıkacak.

### Aşama 3 — Proxy'yi ciddileştir

Selector döngüsü, tampon havuzu, çoklu bağlantı, zaman aşımı yönetimi,
HTTP CONNECT eklenmesi.

- **Başarı ölçütü:** Normal gezinme akıcı, birden fazla sekme sorunsuz.

### Aşama 4 — Servise taşı

Ekran kapalıyken yaşasın. Samsung'un dört katmanıyla savaş burada.

- **Başarı ölçütü:** Ekran kapalı, 2 saat kesintisiz.
- Pil ölçümü burada yapılır; bölüm 7'deki tahminler güncellenir.

### Aşama 5 — Arayüz

İstemci listesi, canlı hız, veri sayacı, QR kod, pil uyarıları.

**Aşama 2 ile 3 arasını atlama.** Çalışan çirkin bir şey görmeden optimize etmek,
neyi optimize ettiğini bilmemek demek.

---

## 10. Açık kararlar

### Cevaplananlar

1. **Android sürümü: 16 (API 36).** Test cihazı test device / test device model. Ön plan servisi
   zaman aşımı kuralları en sıkı sürüm; `connectedDevice` tipi kararı bu yüzden kritik,
   Aşama 4 buna göre tasarlanacak.
2. **minSdk 33.** §4.5'in tek izin yolunun zorunlu sonucu.

### Hâlâ cevaplanmamış

1. **NetShare hangi portları ve protokolü kullanıyor?** Kendi varsayılanlarımızı ona
   göre seçeriz. Aşama 2'den önce bakılmalı.
2. **Dizüstünde proxy ayarı elle mi giriliyor, PAC mi?** Windows'un SOCKS desteği
   zayıf olduğu için PAC yolu muhtemelen gerekecek.
   **11.12: PAC seçildi** — telefon kendisi sunuyor; kurulum sayfası `http://192.168.49.1:8080`. Windows'ta doğrulanmadı.

### Sonraki aşamaya bırakılanlar

| Konu | Şimdilik | Ne zaman |
| --- | --- | --- |
| PAC dosyası sunumu | **Yapıldı (11.12)** — kullanıcı isteğiyle öne çekildi | Windows'ta doğrulanacak |
| Tek port / çift port | Çift port | SOCKS5 çalıştıktan sonra |
| Çoklu istemci desteği | Tek dizüstü hedefi | Aşama 3 sonrası |
| Proxy kimlik doğrulama | Yok | Ağ parolası yeterli |
| Düz HTTP ayrıştırma | Yapılmayacak | Somut ihtiyaç çıkarsa |

---

## 11. the coding assistant ile çalışma notları

- **Önce `PROGRESS.md`'yi oku.** Hangi aşamadayız, ne doğrulandı, hangi ölçümler
  alındı, hangi kararlar bu dokümandan saptı — hepsi orada. Bu dosya mimariyi anlatır,
  `PROGRESS.md` nerede olduğumuzu.
- **Aşamaları karıştırma.** Her oturumda tek aşama. "Aşama 2'deyiz, henüz servise
  taşımadık" demek üretilen kodun kapsamını daraltır.
- **Bölüm 4'teki kararlar tartışılmıştır.** Model bunları yeniden önermeye çalışırsa
  (örneğin proxy'yi Dart'a taşımak) dokümandaki gerekçeye işaret et.
- **Kotlin/Dart sınırı net.** Flutter tarafında soket kodu belirirse yanlış yoldayız.
- **TLS kodu yazılmayacak.** Proxy kör röle; sertifika veya şifreleme kodu isteme.
- **Test cihazı tek.** Emülatörde Wi-Fi Direct çalışmıyor; her aşamanın doğrulaması
  gerçek telefonda.

### Bilinmeyenler

Bölüm 7'deki pil yüzdeleri yaklaşık — ölçülmüş değil, tipik değerlere dayanıyor.
Aşama 4'te gerçek ölçüm yapıldığında güncellenmeli.
