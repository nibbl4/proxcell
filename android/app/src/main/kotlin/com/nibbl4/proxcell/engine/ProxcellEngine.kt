package com.nibbl4.proxcell.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.net.CellularBinder
import com.nibbl4.proxcell.net.NioProxyServer
import com.nibbl4.proxcell.net.ProxyState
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
 * verilir. Aşama 4'te `ProxyForegroundService` bu sınıfın gövdesini devralacak ve sink,
 * bildirime + bağlı Activity'ye dağıtan bir servis callback'i olacak.
 */
class ProxcellEngine(
    context: Context,
    private val onState: (Map<String, Any?>) -> Unit,
) : GroupController {

    private val p2p = P2pGroupManager(context, ::onP2pState)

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

    // ---------------------------------------------------------------- komutlar

    override fun start() {
        // Paralel tetikleniyor: radyo boştaysa hücresel ayağa kalkma saniyeler sürebiliyor,
        // ~345 ms'lik grup kurulumuyla eşzamanlı koşturmak o gecikmeyi tamamen gizler.
        if (!binder.start(::onCellularChanged)) {
            Log.e(TAG, "hücresel ağ isteği dosyalanamadı — dış bağlantılar çalışmayacak")
        }
        p2p.start()
    }

    override fun stop() {
        // Boştayken hücresel isteği tutulmuyor: §7, boşta bir requestNetwork(CELLULAR)
        // modemin uyumasını engelliyor.
        shutdownProxy()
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
    }

    override fun dispose() {
        shutdownProxy()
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
        val next = NioProxyServer(
            boundAddress = address,
            port = NioProxyServer.SOCKS_PORT,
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
