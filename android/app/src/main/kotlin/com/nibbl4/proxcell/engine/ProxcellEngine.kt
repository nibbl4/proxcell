package com.nibbl4.proxcell.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.net.CellularBinder
import com.nibbl4.proxcell.net.NioProxyServer
import com.nibbl4.proxcell.net.ProxyState
import com.nibbl4.proxcell.p2p.GroupSettings
import com.nibbl4.proxcell.p2p.P2pGroupManager
import com.nibbl4.proxcell.p2p.P2pState

/**
 * Motorun tek sahibi ve durumun tek birleştirme noktası.
 *
 * Aşama 2'de iki durum kaynağı var — P2P grubu ve proxy — ama köprüde tek bir
 * `EventChannel` haritası. İkisi doğrudan yayın yaparsa son yazan kazanır:
 * `P2pState.Idle.toMap()` içinde `ssid` anahtarı olmadığı için proxy'nin yayını SSID'yi
 * ekrandan silerdi. Bu yüzden [P2pGroupManager] artık köprüyü tanımıyor, durumu buraya
 * veriyor; birleştirme [snapshot] içinde, tek yerde.
 *
 * **Aşama 4'ü ucuza getiren kural:** bu paket ve `net/` paketi `io.flutter`'dan hiçbir şey
 * import etmez ve `bridge/` içinden yalnızca Flutter'dan bağımsız *port*'ları kullanır
 * ([GroupController], anahtar sabitleri). `StateEventStreamer`,
 * `MethodChannel`, `EventChannel` buraya girmez — durum `(Map) -> Unit` olarak dışarı
 * verilir.
 *
 * **Aşama 4 / Adım 0'da olan:** kural işe yaradı, bu sınıfın gövdesi **taşınmadı**.
 * Değişen tek şey ömrün sahibi: nesne artık `EngineHolder`'da yaşıyor,
 * `ProxyForegroundService` onu başlatıp durduruyor ve sink `StateRelay` üzerinden hem
 * bildirime hem (varsa) Activity'ye dağılıyor. Bu sınıfa giren tek yenilik [pollUsage].
 */
class ProxcellEngine(
    context: Context,
    private val onState: (Map<String, Any?>) -> Unit,
) : GroupController {

    /** Grubun adı ve parolası — kalıcı, sahibi native taraf (bkz. [GroupSettings]). */
    private val settings = GroupSettings(context)

    /** Taşınan baytların kalıcı toplamı — proxy'den, gruptan ve süreçten uzun yaşıyor. */
    private val usage = UsageStore(context)

    private val p2p = P2pGroupManager(context, settings, ::onP2pState, ::abandon)

    private val binder = CellularBinder(context)

    /**
     * Ölçüm yolu için loopback izni — yalnızca `debuggable` derlemede.
     *
     * `adb forward tcp:1080 tcp:1080` ile MacBook, P2P grubuna katılmadan, kendi Wi-Fi'ında
     * kalarak proxy'yi test edebiliyor (gruba katılmak laptop'u internetsiz bırakıyor, yani
     * uzun ölçüm pencereleri laptop'taki oturumu kesiyor). Yayın derlemesinde kapalı:
     * dinleyici wildcard'a bind edildiği için eş filtresi tek geçit olarak kalmalı.
     *
     * `BuildConfig` yerine `ApplicationInfo`: Flutter modülünde `buildConfig` özelliğini
     * açmaya gerek kalmıyor.
     */
    private val allowLoopback =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    @Volatile
    private var proxy: NioProxyServer? = null

    @Volatile
    private var proxyState: ProxyState = ProxyState.Stopped

    @Volatile
    private var cellularReady = false

    /**
     * Motor ayakta mı — [stop]'un gerçekten idempotent olması için.
     *
     * **Cihazda yakalandı (Aşama 4 / Adım 0).** Durdurmanın iki yolu var (uygulamadaki
     * buton ve bildirimdeki eylem) ve ikisinde de servis `onDestroy`'u bir emniyet ağı
     * olarak `stop()`'u tekrar çağırıyor. İkinci çağrı `removeGroup`'u yeniden tetikliyor
     * ve logcat'e `removeGroup başarısız: BUSY` yazıyordu: zararsız ama **yanıltıcı** bir
     * hata satırı, üstelik her durdurmada. Bu projede logcat tek teşhis kaynağı; sahte
     * hata satırı sonraki oturumları yanlış yere baktırır.
     *
     * Koruma bilerek burada, servis tarafında değil: "iki kez durdurmak zararsız olmalı"
     * motorun sözleşmesi, çağıranın dikkatine bırakılacak bir şey değil.
     */
    @Volatile
    private var running = false

    /**
     * Motor kendi kendine kapandığında servisin de kapanması için.
     *
     * `ProxyForegroundService` başlatırken kuruyor. Tek çağıranı [abandon]: kullanıcının
     * bastığı Durdur zaten servisten geçiyor, bu yol yalnız "kimse istemediği halde
     * ayakta kalan servis" halini kapatıyor.
     */
    @Volatile
    var onSelfStop: (() -> Unit)? = null

    // ---------------------------------------------------------------- komutlar

    override fun start() = startInternal(newSession = true)

    /**
     * @param newSession oturum veri sayacı sıfırlansın mı. Kullanıcı Başlat'a bastığında
     *   evet; ayar değişikliği yüzünden grup yeniden kurulurken **hayır** — o kullanıcı
     *   açısından aynı oturumun devamı.
     */
    private fun startInternal(newSession: Boolean) {
        running = true
        if (newSession) usage.startSession()
        // Paralel tetikleniyor: radyo boştaysa hücresel ayağa kalkma saniyeler sürebiliyor,
        // ~345 ms'lik grup kurulumuyla eşzamanlı koşturmak o gecikmeyi tamamen gizler.
        if (!binder.start(::onCellularChanged)) {
            Log.e(TAG, "hücresel ağ isteği dosyalanamadı — dış bağlantılar çalışmayacak")
        }
        p2p.start()
    }

    override fun stop() {
        // Zaten duruyorsa yalnız durumu tazele: ikinci bir p2p.stop() removeGroup'u
        // tekrar çağırıp sahte bir BUSY hatası basardı (bkz. [running]).
        if (!running) {
            publishCurrent()
            return
        }
        running = false
        // Boştayken hücresel isteği tutulmuyor: §7, boşta bir requestNetwork(CELLULAR)
        // modemin uyumasını engelliyor.
        shutdownProxy()
        // Kalıcı sayaç diske: dakikada bir commit ediliyor, durdurmada son fark da yazılsın.
        usage.flush()
        p2p.stop()
        binder.stop()
        cellularReady = false
        // `binder.stop()` listener'ı null'layarak kaldırıyor, yani onCellularChanged bir
        // daha çağrılmıyor: bu satır olmadan son yayın `cellularReady: true` ile kalır ve
        // durdurulmuş motor ekranda hücresel hazır görünürdü.
        publishCurrent()
    }

    /**
     * `getState`in cevabı — **çekilen** durum: [snapshot] üstüne sayaçlar.
     *
     * Sayaçlar bilerek burada, [publish] yolunda değil. Bir sayfa yüklemede binlerce kez
     * değişiyorlar; olay başına yayın ARCHITECTURE.md §7'nin "seyrek arayüz güncellemesi"
     * maddesini doğrudan ihlal ederdi. Throttle'lı basmak timer + coalescing tasarımı
     * ister ve o Aşama 5'in işi.
     */
    override fun currentState(): Map<String, Any?> = buildMap {
        putAll(snapshot(p2p.currentState()))

        // Proxy yokken üçü de sıfır: "bilinmiyor" diye bir hal yok, dinleyici yoksa
        // taşınan bayt da yok.
        val counters = proxy?.counters
        // `live` (kabulden kapanışa), `relaying` değil: tavanın saydığı sayaç bu ve
        // bağımsız olarak doğrulandı (aynı anda /proc/net/tcp6'da est=5 ↔ live=5).
        put(Channels.StateKey.ACTIVE_CONNECTIONS, counters?.live?.get() ?: 0)
        put(Channels.StateKey.BYTES_UP, counters?.bytesUp?.get() ?: 0L)
        put(Channels.StateKey.BYTES_DOWN, counters?.bytesDown?.get() ?: 0L)

        // Kalıcı sayacın beslendiği tek yer burası: `getState` zaten ekranın saniyelik
        // nabzı, bunun için ayrı bir timer açmak §7'nin "uyanan thread sayısını
        // artırmama" disiplinine aykırı olurdu. Proxy yoksa son bilinen toplam yayınlanıyor.
        if (counters != null) usage.observe(counters.bytesUp.get(), counters.bytesDown.get())
        put(Channels.StateKey.SESSION_UP, usage.sessionUp)
        put(Channels.StateKey.SESSION_DOWN, usage.sessionDown)
        put(Channels.StateKey.TOTAL_UP, usage.totalUp)
        put(Channels.StateKey.TOTAL_DOWN, usage.totalDown)
    }

    /**
     * Wi-Fi beklemesi zaman aşımına uğradı — motoru kapat, **ekrandaki açıklamayı bırak.**
     *
     * [stop] kullanılamıyor: o `p2p.stop()` çağırıp `Idle` yayınlıyor ve kullanıcının
     * görmesi gereken "Wi-Fi açılmadı, başlatma iptal edildi" mesajını siliyor. Burada
     * grup zaten hiç kurulmadı, yani kaldırılacak bir şey de yok.
     */
    private fun abandon() {
        if (!running) return
        running = false
        shutdownProxy()
        usage.flush()
        binder.stop()
        cellularReady = false
        publishCurrent()
        onSelfStop?.invoke()
    }

    /**
     * Kalıcı sayacı besler — **ekran kapalıyken tek besleme yolu.**
     *
     * [UsageStore.observe] Aşama 5'ten öne çekilen oturumda yalnız [currentState]'ten
     * çağrılıyordu, o da ekranın 2 saniyelik Dart timer'ı. Motor Activity'den koptuktan
     * sonra bu yetersiz kaldı: uygulama arka plandayken timer durur, yani proxy saatlerce
     * veri taşısa bile kalıcı toplam ilerlemez ve süreç ölümünde oturum tamamen kaybolur.
     * `ProxyForegroundService` bunu dakikada bir çağırıyor — [UsageStore]'un disk commit
     * kadansıyla birebir aynı aralık.
     *
     * [currentState] yolu olduğu gibi duruyor: ekran açıkken sayaç 2 saniyede bir
     * tazelenmeye devam ediyor. İki yol aynı `@Synchronized observe`'a giriyor, fark
     * hesabı iki kez sayamıyor.
     */
    fun pollUsage() {
        proxy?.counters?.let { usage.observe(it.bytesUp.get(), it.bytesDown.get()) }
    }

    /**
     * Bu oturumda taşınan toplam bayt — bildirimin ikinci bilgisi.
     *
     * [currentState] yerine bunun olması, bildirimin tazelenmesi için durum haritası
     * kurulmasın diye: tazeleme dakikada bir **ve** her durum yayınında çalışıyor.
     */
    fun sessionBytes(): Long = usage.sessionUp + usage.sessionDown

    override fun settings(): Map<String, Any?> = settings.toMap()

    /**
     * Ad/parolayı kaydeder ve gerekiyorsa grubu yeniden kurar.
     *
     * Yeni değerler ancak `createGroup` ile geçerli oluyor — yayındaki bir grubun SSID'si
     * ya da parolası değiştirilemiyor. Yeniden kurulum [P2pGroupManager.start]'ın bilinen
     * yolundan geçiyor: `clearStaleGroup` eski grubu kaldırıyor, yenisi BUSY almadan
     * kuruluyor (Aşama 1 / Adım 3'te ölçüldü).
     */
    override fun saveSettings(groupName: String, passphrase: String) {
        settings.update(groupName, passphrase)
        val live = p2p.currentState()
        if (live is P2pState.Active || live is P2pState.Starting) {
            Log.i(TAG, "ayarlar değişti — grup yeniden kuruluyor (${settings.networkName})")
            startInternal(newSession = false)
        } else {
            // Grup yokken kaydetmek yeterli; yeni değerler bir sonraki Başlat'ta geçerli.
            publishCurrent()
        }
    }

    override fun resetUsage() {
        // Açık proxy'nin sayaçları sıfırlanmıyor (`[stats]` satırı ve bütün ölçümler
        // onlara dayanıyor); sıfırlanan kalıcı toplam. Ardından taban yeniden alınıyor ki
        // bugüne kadar taşınmış baytlar tekrar eklenmesin.
        usage.reset()
        proxy?.counters?.let { usage.observe(it.bytesUp.get(), it.bytesDown.get()) }
        publishCurrent()
    }

    override fun dispose() {
        running = false
        shutdownProxy()
        usage.flush()
        p2p.dispose()
        binder.stop()
        // Yayın yok: Activity gidiyor, dinleyen sink de yok. Alan yine de doğru kalsın.
        cellularReady = false
    }

    // ------------------------------------------------------------------ durum

    private fun onP2pState(next: P2pState) {
        when (next) {
            // Grup ayakta ve adres yapılandırılmış: proxy'yi ayağa kaldır.
            // ownerAddress null olabiliyor — grup kurulduktan sonra bağlantı bilgisi
            // birkaç yüz ms gecikiyor; null'ken bind edilmez.
            is P2pState.Active -> next.ownerAddress?.let(::ensureProxy)
            is P2pState.Idle, is P2pState.Failed -> shutdownProxy()
            else -> Unit
        }
        publish(next)
    }

    /**
     * İdempotans zorunlu: `refreshGroupInfo()` **her** `WIFI_P2P_CONNECTION_CHANGED_ACTION`'da
     * çalışıyor — yani istemci her girip çıktığında. [P2pState.Active] tekrar tekrar,
     * değişen `deviceCount` ile geliyor.
     */
    private fun ensureProxy(address: String) {
        if (proxy?.boundAddress == address) return
        shutdownProxy()
        // Yeni sunucu sayaçları sıfırdan sayıyor: taban sıfırlanmazsa fark negatife
        // düşer ve kalıcı toplam geri giderdi.
        usage.onProxyReplaced()
        val next = NioProxyServer(
            boundAddress = address,
            socksPort = NioProxyServer.SOCKS_PORT,
            httpPort = NioProxyServer.HTTP_PORT,
            binder = binder,
            maxConnections = NioProxyServer.MAX_CONNECTIONS,
            idleTimeoutMs = NioProxyServer.IDLE_TIMEOUT_MS,
            allowLoopback = allowLoopback,
            onState = ::onProxyState,
        )
        proxy = next
        next.start()
    }

    private fun shutdownProxy() {
        // Sayaçlar proxy nesnesiyle birlikte gidiyor: kapatmadan önce son fark alınır.
        proxy?.let { usage.observe(it.counters.bytesUp.get(), it.counters.bytesDown.get()) }
        proxy?.stop()
        proxy = null
    }

    private fun onProxyState(next: ProxyState) {
        proxyState = next
        Log.i(TAG, "proxy durumu: $next")
        // Ölü proxy'yi bırak, yoksa bir daha kurulmuyor: [ensureProxy] aynı adres için
        // erken dönüyor (`proxy?.boundAddress == address`), yani dinleyici bind edemeyip
        // Failed'e düştüyse sonraki HER P2P olayı no-op oluyor ve proxy grup yeniden
        // kurulana kadar kalıcı olarak ölü kalıyordu. Grup ayakta, ekranda hata yazıyor,
        // kendi kendine düzelmiyor — §7'nin sessiz başarısızlığı.
        if (next is ProxyState.Failed) proxy = null
        publishCurrent()
    }

    /**
     * Hücresel ağ geldi/gitti. **ConnectivityService'in thread'inden çağrılıyor**, ana
     * looper'dan değil — [P2pGroupManager.currentState] bu yüzden `@Volatile` okuyor ve
     * `StateEventStreamer.emit` zaten ana looper'a postalıyor.
     */
    private fun onCellularChanged(ready: Boolean) {
        cellularReady = ready
        Log.i(TAG, "hücresel hazır: $ready (${binder.describe()})")
        // Açık tünelleri kapatma işi Aşama 3 / Adım 1'de `CellularBinder`'dan proxy'ye
        // geçti: selector'da soketlerin sahibi tek thread, ve bu callback
        // ConnectivityService'in thread'inden geliyor. Proxy işi kendi kuyruğuna alıyor.
        // Kapatmak zorunlu — yıkılan bir Network'e bağlı soket RST almıyor, kernel TCP
        // timeout'una kadar asılı kalıyor (T1 ölçümü).
        if (!ready) proxy?.onCellularLost()
        publishCurrent()
    }

    /**
     * P2P durumu değişmeden yayın yap — proxy ve hücresel değişimlerinin yolu.
     *
     * Adım 6'ya kadar `publish()` yalnızca [onP2pState]'ten çağrılıyordu, yani
     * `cellularReady` ekrana **hiç ulaşmıyordu**: hücresel ağın düşmesi bir P2P olayı
     * üretmiyor. Adım 5'in "indirme ortasında uçak modu → ekran hücresel hazır değil
     * diyor" ölçütünün dayandığı yol bu.
     */
    private fun publishCurrent() = publish(p2p.currentState())

    private fun publish(p2pState: P2pState) {
        onState(snapshot(p2pState))
    }

    /**
     * P2P + proxy + hücresel durumunu tek haritaya katlar — **basılan** durum.
     *
     * Harita yama değil **tam durum**: her yayın eksiksiz olmalı. Bu yüzden
     * `ProxyState.Stopped` bile `proxyStatus` anahtarını yazıyor, yoksa bir önceki
     * yayının "listening" değeri Dart tarafında ayakta kalırdı.
     *
     * Buradaki anahtarların hepsi olay güdümlü ve nadir: başlat, durdur, ağ flap'i.
     * Sayaçlar burada **değil** — gerekçesi [currentState]'te.
     */
    private fun snapshot(p2pState: P2pState): Map<String, Any?> = buildMap {
        putAll(p2pState.toMap())
        putAll(proxyState.toMap())
        put(Channels.StateKey.CELLULAR_READY, cellularReady)
        put(Channels.StateKey.CELLULAR_IFACE, binder.interfaceName)
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
