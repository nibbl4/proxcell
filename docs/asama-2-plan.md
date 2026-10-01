# Aşama 2 — En basit proxy

> **Durum: Aşama 2 tamamlandı ve cihazda doğrulandı (01.10, test device ↔ MacBook).**
> Altı adımın hepsi geçti; tavan ret yolu 170 bağlantıyla ateşlendi (128 servis / 42
> `REP 0x01`), Adım 5'in dört geçerli testi geçti, durum arayüze taşındı, geçici prob
> silindi. Bütün ölçümler PROGRESS.md'de. Sıradaki: **Aşama 3.**
> Tünel çalışıyor: `curl -x socks5h://… https://api.ipify.org` telefonun hücresel public
> IP'sini döndürüyor.
>
> **Adım 2b sürprizsiz geçti** — planın bayt düzeni, REP eşlemesi ve ilk-bayt teşhisi
> olduğu gibi uygulandı. İki ek bulgu PROGRESS.md'de: macOS sistem SOCKS'ı gerçekten
> `ATYP 0x03` gönderiyor (ölçüldü, varsayılmadı) ve `socks5://` testi `EOFException`
> dalını bedavaya doğruladı.
> Nerede olduğumuz ve bütün ölçümler için `PROGRESS.md`'ye bak — bu dosya *tasarım*,
> o dosya *durum*. Çelişirlerse PROGRESS.md doğrudur.
>
> **Uygulanırken bir karar ölçümle değişti:** Adım 2a dinleyiciyi `192.168.49.1`'e
> açıkça bind etmeyi söylüyordu; cihazda çalışmadı, wildcard + eş filtresine geçildi.
> Aşağıdaki Adım 2a bölümü düzeltildi, gerekçe PROGRESS.md'de.


## Context

Aşama 1 bitti: butona basınca Wi-Fi Direct grubu kuruluyor, MacBook `DIRECT-px-Proxcell`
ağına bağlanıyor, `192.168.49.94` alıyor, telefona ping 4/4 geçiyor. İnternet gelmiyor —
ve ARCHITECTURE.md §9'a göre gelmemeliydi.

Aşama 2 o eksik parçayı koyuyor: telefonda dinleyen bir SOCKS5 sunucusu, laptop'tan gelen
TCP bağlantısını **telefonun hücresel arayüzünden** çıkan yeni bir sokete bağlayacak.
Başarı ölçütü ARCHITECTURE.md §9'dan: **laptop'ta bir sayfa açılıyor.**

Kapsam dışı (kasıtlı, ARCHITECTURE.md §9): NIO selector döngüsü, tampon havuzu, HTTP CONNECT,
foreground service. Bunlar Aşama 3 ve 4. Aşama 2 **bloklayan IO + bağlantı başına thread**.

Bu aşamanın asıl riski kod miktarı değil, ARCHITECTURE.md §4.4: P2P grubu ayaktayken Android'in
proxy'nin açtığı dış soketi hangi arayüze koyacağı belirsiz. Yanlış arayüz → sessiz zaman
aşımı. Plan bu yüzden §4.4'ü **proxy kodundan önce ve ondan bağımsız** kanıtlıyor.

### Karar verilenler (bu oturumda)

| Soru | Karar |
| --- | --- |
| İlk adım izole hücresel prob olsun mu | **Evet** — atılacak `debugProbeCellular` metodu |
| SOCKS5 portu | **1080** (IANA SOCKS portu; NetShare uyumluluğu aranmıyor, §10 soru 1 kapandı) |
| Arayüz kapsamı | **Sadece proxy kartı** — canlı sayaç yok, bayt sayaçları `getState` ile çekilir (§7) |

---

## Mimari: motor nereye oturuyor

Bugün `MainActivity` doğrudan `P2pGroupManager`'ı kuruyor ve o da `StateEventStreamer`'a
yayın yapıyor. Aşama 2'de ikinci bir durum kaynağı (proxy) var ve **bu haliyle bozuk**:
`StateEventStreamer.emit` son haritayı bütünüyle değiştiriyor, `P2pState.Idle.toMap()`
içinde `ssid` anahtarı yok — yani proxy'nin yaptığı bir yayın SSID'yi ekrandan siler,
P2P'nin yaptığı bir yayın `proxyStatus`'ü siler. Tek birleştirme noktası zorunlu.

Çözüm, en küçük diff:

```
MainActivity
  └── ProxcellEngine : GroupController          ← YENİ, tek birleştirme noktası
        ├── P2pGroupManager(context, (P2pState) -> Unit)   ← ctor değişir
        ├── CellularBinder(context)                        ← YENİ
        └── BlockingSocksServer(bindAddr, port, binder)    ← YENİ
```

`P2pGroupManager` artık `GroupController` **değil** — motor o. Dosyada tek değişiklik:
`StateEventStreamer` yerine `(P2pState) -> Unit` sink alıyor, `publish()` onu çağırıyor.

`MainActivity`'de tek satır:
```kotlin
val engine = ProxcellEngine(applicationContext, streamer::emit)
```

`ControlChannelHandler`, `GroupController`, `StateEventStreamer` **hiç değişmiyor**.

### Aşama 4'ü ucuza getiren tek kural

> `engine/` ve `net/` paketleri `io.flutter`'dan ve `bridge/`'den hiçbir şey import etmez —
> tek istisna `Channels` (anahtar sabitleri için).

Motor `StateEventStreamer` yerine `(Map<String, Any?>) -> Unit` alıyor. Aşama 4'te
`ProxyForegroundService` motoru devraldığında sink, bildirime + bağlı Activity'ye dağıtan
bir servis callback'i olur. Bu kural sayesinde Aşama 4 bir **dosya taşıma** işi olur.

---

## Adımlar

Her adımın sonunda cihazda doğrulama var. `adb` PATH'te değil:
`~/Library/Android/sdk/platform-tools/adb`.

### Adım 0 — `INTERNET` izni + port (kod yok)

`INTERNET` şu anda sadece `src/debug/` ve `src/profile/` manifestlerinde. `flutter run`
bunu maskeliyor; ilk `--release` build `SocketException: Permission denied (EACCES)` ile
patlar ve tam olarak bir §4.4 hatası gibi görünür.

- [android/app/src/main/AndroidManifest.xml](android/app/src/main/AndroidManifest.xml) —
  `INTERNET` iznini buraya taşı (debug manifestindeki satır Flutter aracı için kalsın,
  birleştirmede zararsız).

> **Doğrulama:** `flutter build apk --release` sonrası
> `adb shell dumpsys package com.nibbl4.proxcell | grep -i INTERNET` → `granted=true`.

---

### Adım 1 — `CellularBinder`, izole, kontrol grubuyla

**Bu adım §4.4'ü folklordan ölçüme çeviriyor.** Proxy kodu yok.

Yeni: `net/CellularBinder.kt`

```kotlin
package com.nibbl4.proxcell.net

class NoCellularException(msg: String = "Hücresel ağ yok") : IOException(msg)

/**
 * Proxy'nin açtığı her dış soketi hücresel ağa mühürler (ARCHITECTURE.md §4.4).
 * Dinlemez, röle yapmaz — tek sorumluluk: doğru arayüzden çıkmak.
 */
class CellularBinder(context: Context) {
    fun interface Listener { fun onCellularChanged(ready: Boolean) }

    fun start(listener: Listener?): Boolean   // idempotent; SecurityException → false
    fun stop()                                // her zaman güvenli

    val isReady: Boolean
    val interfaceName: String?                // LinkProperties.interfaceName
    val localAddresses: List<InetAddress>
    val dnsServers: List<InetAddress>
    val validated: Boolean                    // NET_CAPABILITY_VALIDATED, sadece teşhis

    @Throws(IOException::class) fun resolve(host: String): Array<InetAddress>
    @Throws(IOException::class) fun openSocket(targets: Array<InetAddress>, port: Int, timeoutMs: Int): Socket
    fun release(socket: Socket)
    fun describe(): String                    // "rmnet_data0 / 10.24.x.y / validated"
}
```

Uygulama kuralları — her biri bir saat kazandırıyor:

1. **`requestNetwork`, `registerNetworkCallback` değil.** İkincisi pasif: telefon Wi-Fi'de
   iken hücresel `Network` hiç var olmayabilir. `requestNetwork` sistemden onu *ayağa
   kaldırmasını* ister ve **uygulamanın varsayılan ağını değiştirmez** — tam istediğimiz
   semantik.
2. **İzin yeterli.** `CHANGE_NETWORK_STATE` manifestte var. `WRITE_SETTINGS`/`canWrite`
   tuzağı Android 6.0'da bir sürüm için gerçekti, 6.0.1'de `normal`'e geri alındı; izni
   manifestte beyan eden uygulama o dala hiç girmiyor. Yine de `SecurityException` yakala
   ve okunur bir hata yayınla.
3. **İstek: `TRANSPORT_CELLULAR` + `NET_CAPABILITY_INTERNET`, başka hiçbir şey.**
   `NetworkRequest.Builder()` zaten `NOT_VPN` + `NOT_RESTRICTED` + `TRUSTED` ile başlıyor;
   eklemek no-op. **`clearCapabilities()` asla** — başka bir uygulamanın VPN'i isteğe
   uyabilir. `VALIDATED` **eklenmeyecek**: bazı APN'lerde doğrulama hiç tamamlanmıyor,
   `onAvailable` hiç gelmez ve hata da vermez. `NOT_METERED` de eklenmeyecek — hücresel
   tanım gereği metered, istek hiç uymaz.
4. **Soket: `network.socketFactory.createSocket()` (parametresiz) + `connect(addr, timeout)`.**
   Bu çağrı birebir `Socket()` + `bindSocket()` demek. `Network.bindSocket` soketin
   **bağlanmamış** olmasını şart koşar — bağlandıktan sonra bind etmek etkisiz değil,
   `SocketException`. `createSocket(host, port)` aşırı yüklemeleri kullanılmayacak: zaman
   aşımı veremiyorsun ve kendi çözümlemesini yapıyor.
5. **DNS: `network.getAllByName(host)`, ve dönen *her* adresi dene.** `InetAddress.getByName`
   varsayılan ağın resolver'ını kullanır — P2P grubu ayaktayken ya asılır ya
   `UnknownHostException`. Hücresel sıklıkla IPv6-only (464XLAT); sadece `[0]`'a bağlanmak
   bazı hedeflerde aralıklı hata verir ve proxy hatası gibi görünür.
6. **`onLost` açık soketleri kapatmalı.** Sadece referansı null'lamak yetmez: yıkılan bir
   `Network`'e bağlı soket RST almaz, kernel TCP timeout'una kadar (~dakikalar) `read()`'te
   asılı kalır. Laptop'ta sonsuz spinner — ARCHITECTURE.md §7'nin "sessiz başarısızlık"ı birebir.
   `openSocket`'in eklediği, röle'nin `finally`'de düştüğü senkronize bir `Set<Socket>`
   tut; `onLost` hepsini kapat. Soketi kapatmak bloklayan `read()`'i uyandırmanın tek yolu.
7. **`onLost`'ta callback'i unregister ETME.** İstek dosyada kalsın: hücresel döndüğünde
   `onAvailable` *yeni* bir netId ile tekrar gelir, binder sıfır kodla iyileşir. Unregister
   sadece `stop()`'ta. Zaman aşımlı `requestNetwork(req, cb, timeoutMs)` aşırı yüklemesi de
   kullanılmayacak: `onUnavailable` sonrası sistem isteği bırakıyor, yani flap'lerden sağ
   çıkmıyor — ihtiyaç duyduğumuz tek şey o.
8. **Kota: UID başına 100 bekleyen istek**, aşılırsa `TooManyRequestsException` (unchecked →
   çökme). Tek istekle 100'e çıkılmaz; `start()` idempotent değilse ve `stop()` unregister
   etmezse bir öğleden sonrada çıkılır. `start()` → `callback != null` ise erken dön.
   `stop()` → `runCatching { unregisterNetworkCallback() }` + `finally`'de null'la.
9. **`@Volatile network`'ü metot başında bir kez local'e oku.** Döngü içinde iki kez okumak,
   araya giren `onLost` ile iki farklı ağ verir.
10. **`bindProcessToNetwork` kullanılmayacak.** Süreç geneli: debug build'de Flutter'ın
    VM-service bağlantısını ve motorun HTTP çağrılarını da yakalar — hot reload bozulur.
    Soket başına kapsanamıyor. `Network.bindSocket`'in süreç bağlamasını *ezmesi*,
    platformun hangisini hassas araç saydığını söylüyor.

Geçici köprü metodu — **Adım 6'da silinecek**:

- `Channels.Method.DEBUG_PROBE_CELLULAR = "debugProbeCellular"`
- `ControlChannelHandler` içinde bir dal, `ProxcellEngine`'e devredilir.

Prob **aynı bağlantıyı iki kez** kurar ve ikisini de rapor eder:

| | Nasıl | Ne kanıtlar |
| --- | --- | --- |
| Kontrol (mühürsüz) | `InetAddress.getByName` + düz `Socket` | Varsayılan ağ nereye gidiyor |
| Deney (mühürlü) | `binder.resolve` + `binder.openSocket` | Mühürleme çalışıyor mu |

Hedef: bir düz-HTTP IP yankı servisi, ham soket üzerinden elle yazılmış tek satır
`GET / HTTP/1.1`. **`network.openConnection(url)` veya `HttpURLConnection` kullanılmayacak**
— cleartext politikası (`usesCleartextTraffic`, targetSdk ≥ 28'de varsayılan `false`) tam
olarak o API'leri bağlar, `java.net.Socket`'i bağlamaz. Bu aynı zamanda SOCKS rölesinin
neden cleartext politikasından hiç etkilenmediğinin cevabı — `network-security-config`
dosyasına ihtiyaç yok.

Prob dönüşü: `defaultLocalIp`, `defaultRemoteOk`, `defaultPublicIp`, `cellLocalIp`,
`cellRemoteOk`, `cellPublicIp`, `cellIface`, `cellDns`, `activeNetworkTransports`,
`validated`, `restrictBackgroundStatus`.

**`NetworkOnMainThreadException`:** `ControlChannelHandler` platform main thread'inde
çalışıyor; `resolve`/`connect` bloklar. Probu bir `Thread`'e devret, `result.success(map)`'i
`Handler(Looper.getMainLooper())` ile geri postala — `MethodChannel.Result` sadece main
thread'den çağrılabilir. Bu adımda ilk bozulacak şey budur.

Test matrisi. **Eksen "Wi-Fi açık/kapalı" değil** — Samsung'da Wi-Fi radyosunu kapatmak P2P
grubunu da öldürebilir. Değişken: STA'nın internet veren bir AP'ye *bağlı* olup olmaması.
Radyo açık kalsın, AP bağlantısı kesilsin.

| | P2P grubu | STA bir AP'ye bağlı | Soru |
| --- | --- | --- | --- |
| A | kapalı | evet | Mühürleme bir şey değiştiriyor mu? İki public IP farklı mı? |
| B | **açık** | hayır | **Üretim hali.** Mühürsüz soket hücreselden mi çıkıyor, p2p'de mi ölüyor? **§4.4'ün gerçek testi.** |
| C | **açık** | evet | En kötü hal. |

> **Doğrulama:** `cellLocalIp`, `adb shell ip -4 addr show` çıktısında `rmnet_data0`
> altında görünüyor. A ve C satırlarında iki public IP farklı. Üç satır da PROGRESS.md
> ölçüm tablosuna yazılıyor — bu aşamanın var oluş sebebi bu ölçüm.
>
> `restrictBackgroundStatus` da loglanıyor: Data Saver açıkken uygulama ön planda değilse
> **açıkça mühürlenmiş soket bile** engellenir. Aşama 2'de Activity ön planda, sorun yok;
> ama Aşama 4'ün "masamda çalıştı, ekran kapanınca öldü" vakasının bir numaralı şüphelisi.
> Teyit: `adb shell cmd netpolicy get restrict-background`.

---

### Adım 2a — Sadece dinle

`ServerSocket`, `ownerAddress:1080`'e bind, accept, peer'i logla, kapat. SOCKS yok.

**~~`0.0.0.0` değil, `ownerAddress`'e bind.~~ — ÖLÇÜMLE DEĞİŞTİ (01.10).**

Plan `ownerAddress`'e açık bind diyordu; gerekçe güvenlikti (wildcard hücresel arayüzde
de dinler). **Cihazda çalışmadı:** app UID'li bir soket belirli P2P adresine bind edilince
gelen SYN `accept()`'i hiç tetiklemiyor, istemci zaman aşımına uğruyor — oysa ping 4/4
geçiyor ve aynı anda sistem/shell UID'li dinleyiciler aynı arayüzde cevap veriyor.
Sebep app soketlerinin ağ başına `fwmark`'ı: belirli adrese bind edilmiş app soketinin
cevabı P2P yerine varsayılan ağa çıkıyor. Beş kontrollü ölçümün tablosu PROGRESS.md'de.

**Yürürlükteki karar:** wildcard bind + accept anında eş filtresi (`isGroupClient`) —
grup `/24`'ü dışından gelen bağlantı hizmet almadan kapatılır. Kalan risk ölçüldü:
hücresel IPv4 CGNAT arkasında erişilemiyor; IPv6 test ortamında elenemedi.
**Aşama 3'e açık iş:** `Os.socket` + P2P ağına `Network.bindSocket(FileDescriptor)` ile
belirli adrese dönülebilir (`ServerSocket`'in FD'sine public API yok).

İki tuzak:

- **`BindException: Cannot assign requested address`.** `WifiP2pInfo.groupOwnerAddress`,
  adres `p2p-wlan0-0` üzerinde gerçekten yapılandırılmadan önce raporlanabiliyor. 300 ms
  arayla 5 kez dene (worker thread'de), sonra `ProxyState.Failed`. Bu adımın muhtemel
  sürprizi.
- **`setReuseAddress(true)`, bind'den önce.** Grubu yeniden kurmak eski dinleyicinin
  portunu `TIME_WAIT`'te bırakır; `SO_REUSEADDR` olmadan ikinci başlatma "Address already
  in use" ile düşer ve sızıntı gibi görünür.

> **Doğrulama:** `adb shell ss -ltn | grep 1080` → `192.168.49.1:1080`.
> Mac'ten `nc -vz 192.168.49.1 1080` → succeeded. Logcat: `[c1] 192.168.49.94:xxxxx bağlandı`.

Bu adım bind/routing sorunlarını protokol şeklindeki her şeyden izole ediyor. Patlarsa
SOCKS parser'ın olmadığını biliyorsun.

---

### Adım 2b — El sıkışma, her zaman hata cevabı  ✅ (01.10)

Yeni: `net/Socks5Handshake.kt` (§8'deki isim).

```kotlin
class Socks5Handshake(
    private val input: DataInputStream,   // çağıran sahibi; röle AYNI stream'i kullanır
    private val output: OutputStream,
) {
    @Throws(IOException::class) fun negotiate(): Socks5Target
    fun replySuccess()
    fun reply(rep: Int)
}

data class Socks5Target(val host: String?, val literal: InetAddress?, val port: Int) {
    val label: String get() = "${host ?: literal?.hostAddress}:$port"
}
```

**Tasarımdan çıkarılacak hata:** Bağlantı işleyicisi stream'i **bir kez** kurar

```kotlin
val input  = DataInputStream(BufferedInputStream(client.getInputStream(), 8192))
val output = BufferedOutputStream(client.getOutputStream(), 8192)
```

ve **aynı `input`'u** `ConnectionRelay`'e geçirir. `ConnectionRelay` `Socket` alıp
stream'i yeniden türetmez — türetirse istemcinin pipeline'ladığı baytlar atılan tamponda
kalır ve sessizce kaybolur. SOCKS5'te istemci normalde cevabı bekler, yani nadir — tam bu
yüzden gerçekleştiğinde bir gün yiyor.

**Bayt düzeni (RFC 1928).**

Selam, istemci → sunucu: `VER(1)=0x05 | NMETHODS(1) | METHODS(1..255)`.
İki bayt oku, sonra `readFully(nmethods)`. `VER != 0x05` → cevap vermeden kapat
(protokolü bilmiyorsun).

Yöntem seçimi, sunucu → istemci, 2 bayt: `05 00` (no-auth) veya `05 FF` + kapat.
§10 kimlik doğrulamayı kapattı — sınır ağ parolası. Sadece `0x00` kabul.

İstek: `VER(1) | CMD(1) | RSV(1)=0x00 | ATYP(1) | DST.ADDR | DST.PORT(2, big-endian)`
`CMD`: `01` CONNECT, `02` BIND, `03` UDP ASSOCIATE.
`ATYP`: `01` IPv4 (4 bayt), `03` domain (1 uzunluk baytı + o kadar US-ASCII, **null
sonlandırmasız**), `04` IPv6 (16 bayt).

**Kotlin `Byte` işaretli.** `nmethods`, domain uzunluk baytı ve iki port baytı — hepsi
`and 0xFF` ister. Beklediğim el sıkışma hatalarının dördünden üçü burada yaşıyor.
Port: `((hi.toInt() and 0xFF) shl 8) or (lo.toInt() and 0xFF)`. Yanlışı negatif port ve
`InetSocketAddress`'in derinlerinde `IllegalArgumentException` verir.

`ATYP 01/04` için `InetAddress.getByAddress(bytes)` — ham baytlardan kurar, **DNS yapmaz**
(mühürleme çıkış yolunu zaten belirledi). Domain için `String(bytes, Charsets.US_ASCII)`;
IDN'leri istemci punycode'luyor. `RSV` `0x00` değilse logla, reddetme.

Cevap (başarı da hata da): `VER | REP | RSV=0x00 | ATYP | BND.ADDR | BND.PORT`.
Her durumda `ATYP=0x01`, `BND.ADDR=0.0.0.0`, `BND.PORT=0` → sabit 10 baytlık dizi.
İstemciler CONNECT için BND.*'ı yok sayar; hücresel yerel adresin IPv6 olma sorusunu da
ortadan kaldırır.

**Cevap vermeden asla kapatma.** curl'ün "proxy el sıkışma ortasında kapattı" teşhisi
işe yaramaz; açık bir REP kodunun teşhisi kodun adını verir. Tüm el sıkışmanın en değerli
üç satırı bu.

REP eşlemesi:

| Durum | REP |
| --- | --- |
| Bağlandı | `0x00` |
| `isReady == false` / `NoCellularException` | `0x03` network unreachable |
| `UnknownHostException` | `0x04` host unreachable (RFC'de "DNS başarısız" yok) |
| `ConnectException` | `0x05` connection refused |
| `SocketTimeoutException` (connect) | `0x04` — `0x06` TTL expired **yanlış**, kullanma |
| `NoRouteToHostException` | `0x03` |
| `CMD != 0x01` (BIND, UDP ASSOCIATE) | `0x07` command not supported — §5 UDP'yi kapattı |
| Bilinmeyen `ATYP` | `0x08` address type not supported |
| Bağlantı tavanı, diğer her şey | `0x01` general failure |

`CMD != 0x01` → `0x07` yaz ve hemen kapat; adresi senkron kalmak için ayrıştırmaya gerek yok.

**El sıkışma zaman aşımı:** `negotiate()`'ten önce `client.soTimeout = 10_000`, röleden
önce `client.soTimeout = 0`. Yoksa bağlanıp hiçbir şey söylemeyen bir istemci iki thread'i
süreç ömrü boyunca tutar. Gerçek zaman aşımı yönetimi Aşama 3'ün (§9); bu tek satır test
oturumunu hayatta tutan iskele.

Ucuz ilk-bayt teşhisi (her biri bir hata ayıklama oturumu kurtarır):
- `0x04` → "SOCKS4 istemci, desteklenmiyor"
- `'C'`/`'G'`/`'P'` → "HTTP istemci SOCKS portuna geldi — Aşama 3". Mac'te yanlışlıkla
  *HTTP* proxy alanı doldurulduğunda tam olarak bu olur.

> **Doğrulama:** `curl -v -x socks5h://192.168.49.1:1080 http://example.com` → curl
> `Can't complete SOCKS5 connection` diyor, logcat `ATYP=0x03 host=example.com port=80`
> gösteriyor. **O logcat satırı uzak DNS'in çalıştığının kanıtı.**

#### Uzak DNS pazarlık konusu değil

Laptop'ın tek ağı P2P grubu; Android'in P2P DHCP'si adres + gateway veriyor, arkasında
upstream resolver yok. Sonuç: laptop'ta `dig`, `ping google.com`, Spotlight, App Store,
Time Machine — **hepsi ölü**, kalıcı olarak. UDP yolu yok ve §5'e göre hiç olmayacak.

Yani **yerel** DNS yapan her istemci tek SOCKS baytı gönderilmeden önce patlar:
`curl --socks5` (h'siz), `socks5://`, `network.proxy.socks_remote_dns=false` olan Firefox.
Proxy bağlantıyı hiç görmez ve bozuk görünür.

`ATYP 0x03` "olsa iyi olur" değil, **sayfa üretebilen tek kod yolu**. `0x01`/`0x04` yine
yazılıyor (~8 satır) — IP literal'i yazıldığında gereken bu, ve rölenin resolver'dan
bağımsız olduğunu kanıtlayan hata ayıklama yolu:
`curl -x socks5h://... http://93.184.215.14/`.

İstemci davranışı:

| İstemci | Durum |
| --- | --- |
| `curl --socks5-hostname` / `-x socks5h://` | ATYP 0x03, hostname proxy'ye. **Her test komutunda `socks5h://`** |
| `curl --socks5` / `socks5://` | Yerel çözümleme → patlar |
| Chrome `socks5://` | Hostname'i proxy çözer. Ama **DNS prefetcher** proxy'yi atlayıp doğrudan çözmeye çalışır; laptop'ta sessizce patlar. Zararsız, ama `chrome://net-export`'u kirletir |
| macOS sistem SOCKS | CFNetwork hostname gönderir. **Varsayma** — Adım 2b'nin logcat satırı Safari'nin ilk isteğinde bunu *gösterecek*. PROGRESS.md'ye ölçüm olarak yaz |
| Firefox | `network.proxy.socks_remote_dns` true olmalı. Modern varsayılan true, ama proxy'yi suçlamadan önce bak |

---

### Adım 3 — Tam tünel, tek bağlantı  ✅ (01.10)

Yeni: `net/ConnectionRelay.kt` (§8'deki isim).

```kotlin
class ConnectionRelay(
    private val id: Long,
    private val label: String,            // "example.com:443", log için
    private val client: Socket,
    private val clientIn: InputStream,    // el sıkışmada kullanılan AYNI stream
    private val clientOut: OutputStream,
    private val upstream: Socket,
    private val counters: TrafficCounters,
) {
    fun run()   // çağıran thread'de çalışır, bitince iki soketi de kapatır
    companion object { const val BUFFER_SIZE = 16 * 1024 }
}
```

**Bağlantı başına iki thread, üç değil.** Accept döngüsü bağlantı başına bir thread açar;
o thread el sıkışmayı yapar, upstream'i açar, sonra *bir* thread daha açıp downstream'i
(upstream → client) ona verir, upstream yönünü (client → upstream) kendi koşturur, sonra
`join()`.

**Tampon 16 KiB, yön başına bir `ByteArray`.** ~11 tam MSS segmenti, tipik başlangıç
congestion window'unun rahat üstünde. 32 KiB/bağlantı × 64 bağlantı = 2 MiB en kötü hal —
§4.1 bütçesi içinde. 64 KiB HTTPS gezinmede hiçbir şey kazandırmıyor, ayak izini
dörtleyor. `BufferPool` Aşama 3'ün kalemi (§8/§9), önceden yazılmayacak.

**Yarı kapanma:** bir yönün `read()`'i `-1` dönerse karşı taraf FIN gönderdi. İlet ve
**sadece o yönü** durdur: `runCatching { dst.shutdownOutput() }`. HTTP/1.1
`Connection: close` cevapları gövde sonunu FIN ile işaretliyor; `shutdownOutput` olmadan
istemci hiç gelmeyecek bir gövde sonunu sonsuza kadar bekler. Belirti: "sayfalar yarı
yükleniyor ve asılıyor" — röle hatası gibi okunur, değildir.

**Temiz kapanma:** `AtomicInteger(2)`; her yön `finally`'de azaltır, 0'a ulaşan iki soketi
de kapatır ve `binder.release(upstream)` çağırır. Bloklayan soket IO'su için interrupt
yok — soketi kapatmak diğer thread'in `read()`'ini uyandırmanın tek yolu.
`SocketException("Socket closed")` beklenen, yutulacak.

**Thread isimleri** (`adb shell ps -T` ve logcat thread kolonunda görünür):
`proxcell-accept`, `proxcell-c17` (el sıkışma + up), `proxcell-c17-down`.
Log etiketi Aşama 1 geleneğiyle `Proxcell`, mesajlar `[c17]` önekli — tek
`adb logcat -s Proxcell:V` düzgün iç içe okunur.

**Bağlantı başına iki log satırı: açılış ve kapanış.** Parça başına değil. 5 GHz
hızlarında parça başına loglama kendisi darboğaz olur ve aldığın her ölçümü bozar.
Kapanış satırı `up=` / `down=` / `ms=` taşır.

> **Doğrulama, bu sırayla:**
> 1. `curl -v -x socks5h://192.168.49.1:1080 http://example.com` → HTML gövde geliyor.
> 2. `curl -v -x socks5h://192.168.49.1:1080 https://example.com` → kör röle + TLS
>    geçişi, yani §2'nin çekirdek iddiası.
> 3. `curl -x socks5h://192.168.49.1:1080 https://api.ipify.org` → **telefonun hücresel
>    public IP'si** dönmeli. Tüm proje tek satırda.
> 4. Logcat kapanış satırı: `[c1] example.com:443 kapandı up=517 down=6841 ms=310`.

---

### Adım 4 — Accept döngüsü, tarayıcı  ✅ ölçüldü ve ret yolu doğrulandı (01.10)

> **Tavan sayısı ölçümle değişti: 64 değil 128.** Plan 64 diyordu ("bir sayfa ~50 soket");
> ölçüm tarayıcı hiç açılmadan, yalnız arka plan uygulamalarıyla **46 eşzamanlı** bağlantı
> gösterdi, Safari + Chrome + YouTube ile tepe **51** oldu. 51 × 2 → 128. Ayrıca boşta
> 60 sn sonra 20 tünel hâlâ açık (tarayıcı keep-alive'ı), yani tavanın bir kısmı sürekli
> dolu — boşta zaman aşımı Aşama 3'e yazıldı. Bütün sayılar PROGRESS.md'de.

Accept döngüsü + bağlantı tavanı + sayaçlar.

§9'un "tek bağlantı"sı havuz ve selector yok demek, literal tek soket demek değil: bir
sayfa ~50 bağlantı, yani "laptop'ta bir sayfa açılıyor" ölçütü döngüyü **zorunlu** kılıyor.

**Bağlantı tavanı:** canlı bağlantı sayısı için `AtomicInteger`; 64 üstünde `REP 0x01` +
kapat. Tarayıcı bir sayfa için ~50 soket açıyor, 64 bir sayfalık pay. Tavan olmadan tek
hatalı istemci thread bombası demek: teşhis edilebilir bir ret yerine OOM alırsın. Bu
"ciddileştirme" değil, bir sayaç ve bir `if`.

> **Doğrulama:**
> `networksetup -setsocksfirewallproxy Wi-Fi 192.168.49.1 1080 && networksetup -setsocksfirewallproxystate Wi-Fi on`
> → Safari'de bir sayfa render ediyor. Sonra Chrome.
> `adb shell ps -T -p $(adb shell pidof com.nibbl4.proxcell) | grep proxcell` → thread
> isimleri görünüyor ve sayfa oturduktan sonra `proxcell-accept`'e geri çekiliyor
> (thread sızıntısı yok).

---

### Adım 5 — Hata yolları  ✅ yeniden tasarlandı ve geçti (01.10)

**Aşama 4 hatalarının doğduğu yer burası.** Planın dört testinden **ikisi bu operatörde
üretilemiyor**: operatör ağındaki TCP hızlandırıcı (PEP) her SYN'i cevaplıyor, yani
`connect()` hedefe değil araya giren kutuya tamamlanıyor (ölçüm: PROGRESS.md, "operatör
her TCP SYN'i cevaplıyor"). Biri de Adım 1'de bedavaya geçti. Kalan tasarım:

> **T4 — idempotans.** "Durdur" → "Başlat" ×3 → `Address already in use` yok, thread
> artışı yok, `adb shell dumpsys connectivity` istek sayısı sabit.
> `reuseAddress` + `bindWithRetry` bunun için yazıldı. **Oturumda ilk koşan test:**
> ucuz, risksiz, uçak moduna dokunmuyor.
>
> **T1 — indirme ortasında uçak modu.** `curl` **saniyeler içinde** hata veriyor
> (dakikalar değil) ve **ekranda proxy kartı "Hücresel ağ yok — Arayüz: rmnet0"** diyor.
> Asılıyorsa Adım 1'in `closeAllUpstream()`'i bağlanmamış. Ekran ölçütü Adım 6'nın
> `cellularReady` yayınına dayanıyor — bu yüzden Adım 6'nın kodu Adım 5'ten **önce**
> yazıldı.
>
> **T2 — uçak modu açıkken yeni bağlantı → `REP 0x03`.** Ölen blackhole testinin yerine
> gelen bu. `NoCellularException` → `REP_NETWORK_UNREACHABLE` yolu, ve **tek
> doğrulanmamış REP kodu** o (`0x01` Adım 2b + 4b'de, `0x04` DNS dalıyla Adım 3'te
> görüldü).
>
> **T3 — uçak modu kapat.** Logcat'te yeni netId ile `onAvailable`, sonraki `curl`
> uygulamayı yeniden başlatmadan çalışıyor. Veri kapat/aç turuyla **iki kez bedavaya
> geçti** (Adım 1 ve 4a); uçak moduyla teyit ediliyor.

**Ölü iki test — koddan silinmiyor:**

| Test | Neden ölü |
| --- | --- |
| ~~`http://192.0.2.1/` (TEST-NET, blackhole) → connect zaman aşımı `REP 0x04`~~ | PEP bu hedefe **bağlanıyor** (~50 ms). Adım 4b'de tam bu özellik tavanın ret yolunu tetiklemek için *araç* olarak kullanılıyor: 170 bağlantı ~7 sn asılı kalıyor |
| ~~Kapalı porta bağlan → `REP 0x05` (connection refused)~~ | Kapalı porta da PEP cevap veriyor (`example.com:81` → ~100 ms'de bağlandı) |

Kod yolları doğru yazılmış, yalnızca bu operatörde tetiklenemiyorlar — başka bir
operatörde ya da Wi-Fi upstream'de üretilebilirler. Silmek, çalışan kodu ölçüm
kolaylığı için atmak olurdu.

**Uçak modu riski biliniyor.** Geçen oturumda tur modemi `EDGE`'de bıraktı
(`mLte=Invalid`, sinyal güçlü ama ping 0.7–4 s). Bu yüzden T1–T3 oturumun **en
sonunda** koşuyor: modem bozulsa bile Adım 4b ve Adım 6 doğrulamaları kurtarılmış olur.
Çözüm telefonu yeniden başlatmak.

---

### Adım 6 — Durumu arayüze taşı + ölçümleri yaz  ✅ doğrulandı (01.10)

> **Sıra bilerek değişti: Adım 6 Adım 5'ten önce yazıldı.** Adım 5'in T1 testinin
> başarı ölçütü "arayüz `cellularReady: false` gösteriyor" ve o alan burada doğuyor;
> ters sırada o test logcat'ten okunmak zorunda kalırdı. Yazılan kodun dökümü ve
> kod okunurken yakalanan iki hata PROGRESS.md'de ("Adım 6 — yazılan kod").
> **Prob henüz silinmedi** — Adım 5'in teşhis aleti, en sonda gidiyor.

`debugProbeCellular`'ı sil (metot sabiti, handler dalı, engine implementasyonu).

**Köprüye eklenen anahtarlar** —
[bridge/Channels.kt](android/app/src/main/kotlin/com/nibbl4/proxcell/bridge/Channels.kt):

```kotlin
object StateKey {
    // ... mevcut yedi anahtar ...
    const val PROXY_STATUS   = "proxyStatus"        // "stopped" | "listening" | "failed"
    const val PROXY_PORT     = "proxyPort"          // Int
    const val PROXY_ERROR    = "proxyErrorMessage"  // String?
    const val CELLULAR_READY = "cellularReady"      // Boolean
    const val CELLULAR_IFACE = "cellularInterface"  // String? — ölçüm/teşhis
    // sadece getState (pull):
    const val ACTIVE_CONNECTIONS = "activeConnections"
    const val BYTES_UP = "bytesUp"
    const val BYTES_DOWN = "bytesDown"
}
object ProxyStatus { const val STOPPED = "stopped"; const val LISTENING = "listening"; const val FAILED = "failed" }
```

**Üçü basılır, üçü çekilir.** `proxyStatus`/`proxyPort`/`cellularReady` olay güdümlü ve
nadir — başlat, durdur, ağ flap'i. Akışa basılır. `activeConnections`/`bytesUp`/`bytesDown`
sayfa yüklemede binlerce kez değişiyor; olay başına basmak §7'nin "seyrek arayüz
güncellemesi"ni doğrudan ihlal eder, throttle'lı basmak ise timer + coalescing tasarımı
ister ve o Aşama 5'in işi. Aşama 2'de `AtomicLong`/`AtomicInteger` olarak sunucuda durur,
`currentState()` haritasına girer (yani `getState` servis eder) ve bağlantı kapanışında
loglanır.

`cellularInterface` yerini hak ediyor: "internet çalışmıyor"u, adb kablosu olmadan,
ekranda "`rmnet_data0` yok"a çeviren şey bu.

**Dart tarafı**, tamamen eklemeli —
[lib/core/models/engine_state.dart](lib/core/models/engine_state.dart):

```dart
enum ProxyStatus { stopped, listening, failed }   // EngineStatus kalıbı, parse() ile
// EngineState alanları: proxyStatus, proxyPort, proxyErrorMessage, cellularReady,
//                       cellularInterface, activeConnections, bytesUp, bytesDown
bool get isTunnelReady => isActive && proxyStatus == ProxyStatus.listening && cellularReady;
```

Kotlin `Long` → Dart `int` (`StandardMessageCodec` int64), yani `bytesUp as int?` doğru —
`num`'a uzanma.

[lib/features/hotspot/hotspot_screen.dart](lib/features/hotspot/hotspot_screen.dart) —
tek anlamlı değişiklik: `_NoInternetNote` (satır 209) silinir, yerine `isTunnelReady`'ye
bağlı bir proxy kartı gelir; macOS'a yapıştırılacak satırı gösterir —
`SOCKS5  192.168.49.1 : 1080` — mevcut `_CopyRow` (satır 140) yeniden kullanılarak.
§7 uygulamanın işini "sessiz başarısızlığı önlemek" diye tanımlıyorsa, Aşama 2'nin o borcu
ödediği yer bu kart.

**PROGRESS.md ölçüm tablosu** — yazılacak alanlar: Adım 1 matrisinin üç satırında mühürsüz
soketin hangi ağı kullandığı; `cellularInterface` değeri; grup kuruldu → dinliyor gecikmesi;
bir sayfanın bağlantı sayısı ve toplam baytı; macOS sistem SOCKS'ının gerçekten ATYP 0x03
gönderdiği (Adım 2b logcat'inden); Chrome'da QUIC kapatmak gerekip gerekmediği.

---

## Dosyalar

### Değişenler

| Dosya | Değişiklik |
| --- | --- |
| [AndroidManifest.xml](android/app/src/main/AndroidManifest.xml) | `INTERNET` buraya taşınır (Adım 0) |
| [p2p/P2pGroupManager.kt](android/app/src/main/kotlin/com/nibbl4/proxcell/p2p/P2pGroupManager.kt) | ctor `(Context, (P2pState) -> Unit)`; `GroupController`'ı bırakır; `publish()` sink'i çağırır. Başka hiçbir şey |
| [MainActivity.kt](android/app/src/main/kotlin/com/nibbl4/proxcell/MainActivity.kt) | tek satır: `ProxcellEngine(applicationContext, streamer::emit)`. Adım 1'de geçici prob kablolaması |
| [bridge/Channels.kt](android/app/src/main/kotlin/com/nibbl4/proxcell/bridge/Channels.kt) | yeni `StateKey` + `ProxyStatus` sabitleri. Dart ile kilitli adımda değişen iki dosyadan biri |
| [lib/core/models/engine_state.dart](lib/core/models/engine_state.dart) | eklemeli proxy/hücresel alanları + `isTunnelReady` |
| [lib/features/hotspot/hotspot_screen.dart](lib/features/hotspot/hotspot_screen.dart) | `_NoInternetNote` → proxy kartı |

`ControlChannelHandler`, `GroupController`, `StateEventStreamer`, `P2pState`,
`NearbyWifiPermission`, `native_bridge.dart` (prob metodu hariç) **değişmiyor**.

### Yeniler

| Dosya | §8'de var mı |
| --- | --- |
| `net/CellularBinder.kt` | ✅ birebir |
| `net/Socks5Handshake.kt` | ✅ birebir |
| `net/ConnectionRelay.kt` | ✅ birebir |
| `net/ProxyState.kt` | — `P2pState` kalıbı, proxy'nin kendi durumu |
| `net/BlockingSocksServer.kt` | ⚠️ sapma |
| `engine/ProxcellEngine.kt` | ⚠️ sapma |

**İki sapma, PROGRESS.md'nin "Kararlar" tablosuna yazılacak:**

- **`NioProxyServer.kt` adı kullanılmıyor.** §8 o dosyayı listeliyor ama §9 selector
  döngüsünü açıkça Aşama 3'e koyuyor. Aşama 2'nin bloklayan sunucusuna o adı vermek,
  içindekiyle çelişen bir dosya adı bırakır. `BlockingSocksServer.kt` olur; Aşama 3
  `NioProxyServer.kt`'yi yanına getirip bunu siler.
- **`engine/` paketi §8'in ağacında yok.** §8 bu koordinatör rolünü Aşama 4'ün
  `ProxyForegroundService`'ine veriyor. Servis yokken birinin yapması gerekiyor; Aşama 4'te
  `ProxcellEngine`'in gövdesi servise taşınır.

### Gradle: yeni bağımlılık yok

`kotlinx-coroutines` eklenmiyor. Aşama 2 bloklayan IO + düz `Thread` (§9: "havuzları
boşver"), `java.net` ve `java.util.concurrent.atomic` yetiyor. `app/build.gradle.kts`
hiç açılmıyor — Flutter tarafının sıfır bağımlılık durumuyla tutarlı.

---

## Orkestrasyon kuralları

```kotlin
// engine/ProxcellEngine.kt
class ProxcellEngine(
    context: Context,
    private val onState: (Map<String, Any?>) -> Unit,   // StateEventStreamer DEĞİL
) : GroupController {
    private val p2p = P2pGroupManager(context, ::onP2pState)
    private val binder = CellularBinder(context)
    private var proxy: BlockingSocksServer? = null
}
```

**`start()`:** `binder.start()` ve `p2p.start()` **paralel** tetiklenir. Radyo boştaysa
hücresel ayağa kalkma saniyeler sürebiliyor; ~345 ms'lik grup kurulumuyla eşzamanlı
koşturmak gecikmeyi tamamen gizler. **Boştayken hücresel isteği tutulmayacak** — §7 açık,
boşta bir `requestNetwork(TRANSPORT_CELLULAR)` modemin uyumasını engelliyor.

**`stop()`:** `proxy.stop()` → `p2p.stop()` → `binder.stop()`.

**Proxy otomatik başlar:** `P2pState.Active` + `ownerAddress != null`. Ama
`refreshGroupInfo()` **her** `WIFI_P2P_CONNECTION_CHANGED_ACTION`'da çalışıyor — yani
istemci her girip çıktığında. `Active` tekrar tekrar, değişen `deviceCount` ile gelecek.
İdempotans zorunlu:

```kotlin
private fun onP2pState(next: P2pState) {
    when (next) {
        is P2pState.Active -> next.ownerAddress?.let { ensureProxy(it) }
        is P2pState.Idle, is P2pState.Failed -> shutdownProxy()
        else -> {}
    }
    publish(next)   // p2p + proxy + cellular haritalarını birleştirip onState'e
}
// ensureProxy: if (proxy?.boundAddress == addr) return
```

`NetworkCallback` çağrıları ConnectivityService'in kendi thread'inden geliyor, main
thread'den değil — yani `onLost`'tan soket kapatmak sorunsuz, ve `StateEventStreamer.emit`
zaten main looper'a postaladığı için oradan durum yayınlamak da sorunsuz.

---

## Doğrulama: uçtan uca

Her adımın kendi doğrulaması yukarıda. Aşama bitti demek için, sıfırdan:

1. `flutter run` → izin ekranı → Başlat → SSID/parola/adres ekranda, proxy kartı
   `SOCKS5 192.168.49.1:1080` ve hücresel hazır gösteriyor.
2. MacBook `DIRECT-px-Proxcell`'e bağlanır.
3. `curl -x socks5h://192.168.49.1:1080 https://api.ipify.org` → telefonun hücresel
   public IP'si. Telefonun tarayıcısında aynı siteyi aç, **aynı IP**.
4. `networksetup -setsocksfirewallproxy Wi-Fi 192.168.49.1 1080` +
   `-setsocksfirewallproxystate Wi-Fi on` → Safari'de sayfa render ediyor.
5. Chrome'da sayfa render ediyor (gerekiyorsa `chrome://flags/#enable-quic` → Disabled).
6. Adım 5'in dört **geçerli** hata yolu testi geçiyor (ikisi PEP yüzünden ölü).
7. PROGRESS.md ölçüm tablosu dolu, `debugProbeCellular` silinmiş,
   `flutter build apk --release` geçiyor.

### Test protokolünün parçası olan şeyler

- **Uygulama ön planda kalacak.** `MainActivity.onDestroy` → `engine.dispose()` → grup ve
  proxy ölür. `configChanges` döndürmeyi karşılıyor, ama test ortasında uygulamayı
  kaydırarak kapatmak çökme gibi görünür. **Ekran kapanınca bozulması tasarım gereği** —
  o Aşama 4'ün bütün konusu, Aşama 2 hatası değil.
- **Laptop'ta ölü kalacaklar:** `ping`, `dig`, Spotlight, App Store, Mail'in IMAP'ı,
  proxy-farkında olmayan her şey. Sadece TCP'yi SOCKS ayarı üzerinden yönlendiren
  uygulamalar çalışır. "İnternet gelmeyecek" Aşama 1'de doğru davranıştı; bu da Aşama 2'de
  doğru davranış — önceden yazılmazsa regresyon gibi okunur.
- **macOS başka ağa kaçabilir.** Mac tek rota olduğu için default route'u korur, ama
  `configd` arayüzü "internet yok" işaretler: Wi-Fi menüsünde ünlem, Captive Network
  Assistant penceresi, ve **bilinen bir ağa otomatik katılıp laptop'ı test ortasında
  sessizce gruptan alabilir.** Test boyunca "Ağlara katılmayı sor"u kapat, diğer SSID'lerin
  otomatik katılımını kapat, P2P SSID'sini servis sırasının başına al.
- **Chrome'u en sona bırak.** Güncel Chromium, SOCKS proxy üzerinden QUIC kullanmıyor, yani
  teorik olarak sorun yok. Ama §5'in uyarısı bağımsız bir sebeple geçerli: macOS sistem
  proxy ayarı **sadece TCP**'yi yakalıyor; laptop'taki her UDP işi (mDNS, NTP, DNS, QUIC
  keşfi, Apple push) sessizce düşüyor. Sıra: curl → Safari → Chrome. Chrome tuhaflık
  yaparsa önce QUIC'i kapat, sonra proxy'den şüphelen.
- **STA kanal kayması.** STA bir AP'ye bağlıyken 5 GHz P2P grubu kurmak STA'yı P2P
  kanalına zorlayabilir veya düşürebilir. Telefon test sırasında Wi-Fi'deyse, senin hatan
  olmayan Wi-Fi tuhaflıkları bekle.
