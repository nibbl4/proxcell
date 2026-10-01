package com.nibbl4.proxcell.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.nibbl4.proxcell.bridge.DebugProbe
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.net.BlockingSocksServer
import com.nibbl4.proxcell.net.CellularBinder
import com.nibbl4.proxcell.net.DebugCellularProbe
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
 * ([GroupController], [DebugProbe], anahtar sabitleri). `StateEventStreamer`,
 * `MethodChannel`, `EventChannel` buraya girmez — durum `(Map) -> Unit` olarak dışarı
 * verilir. Aşama 4'te `ProxyForegroundService` bu sınıfın gövdesini devralacak ve sink,
 * bildirime + bağlı Activity'ye dağıtan bir servis callback'i olacak.
 */
class ProxcellEngine(
    context: Context,
    private val onState: (Map<String, Any?>) -> Unit,
) : GroupController, DebugProbe {

    private val p2p = P2pGroupManager(context, ::onP2pState)

    private val binder = CellularBinder(context)

    /** GEÇİCİ — Adım 6'da [DebugCellularProbe] ile birlikte silinecek. */
    private val probe = DebugCellularProbe(context, binder)

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var proxy: BlockingSocksServer? = null

    @Volatile
    private var proxyState: ProxyState = ProxyState.Stopped

    @Volatile
    private var cellularReady = false

    /** [start] çağrıldı mı — geçici prob, kendi açtığı hücresel isteği geri kapatsın diye. */
    @Volatile
    private var running = false

    // ---------------------------------------------------------------- komutlar

    override fun start() {
        // Paralel tetikleniyor: radyo boştaysa hücresel ayağa kalkma saniyeler sürebiliyor,
        // ~345 ms'lik grup kurulumuyla eşzamanlı koşturmak o gecikmeyi tamamen gizler.
        running = true
        if (!binder.start(::onCellularChanged)) {
            Log.e(TAG, "hücresel ağ isteği dosyalanamadı — dış bağlantılar çalışmayacak")
        }
        p2p.start()
    }

    override fun stop() {
        // Boştayken hücresel isteği tutulmuyor: §7, boşta bir requestNetwork(CELLULAR)
        // modemin uyumasını engelliyor.
        running = false
        shutdownProxy()
        p2p.stop()
        binder.stop()
        cellularReady = false
    }

    override fun currentState(): Map<String, Any?> = snapshot(p2p.currentState())

    override fun dispose() {
        running = false
        shutdownProxy()
        p2p.dispose()
        binder.stop()
    }

    // ------------------------------------------------------- GEÇİCİ: §4.4 probu

    override fun probeCellular(onResult: (Map<String, Any?>) -> Unit) {
        // DNS ve iki TCP bağlantısı bloklar; main thread'de NetworkOnMainThreadException.
        // Sonuç main thread'e geri postalanıyor: MethodChannel.Result sadece oradan
        // çağrılabilir.
        // Prob grup kapalıyken de ölçebilmeli (matris satırı A), o yüzden gerekirse
        // hücresel isteği kendisi dosyalar — ve motor çalışmıyorsa geri kapatır, yoksa
        // boşta bir requestNetwork(CELLULAR) modemin uyumasını engeller (§7).
        val ownsRequest = !running
        if (ownsRequest) binder.start(::onCellularChanged)

        Thread({
            val result = try {
                probe.run()
            } catch (e: Throwable) {
                Log.e(TAG, "prob çöktü", e)
                mapOf<String, Any?>("fatal" to "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                if (ownsRequest && !running) binder.stop()
            }
            main.post { onResult(result) }
        }, "proxcell-probe").start()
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
        val next = BlockingSocksServer(
            boundAddress = address,
            port = BlockingSocksServer.SOCKS_PORT,
            binder = binder,
            maxConnections = BlockingSocksServer.MAX_CONNECTIONS,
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
        // Adım 6'da proxyStatus/proxyPort durum akışına girecek.
    }

    private fun onCellularChanged(ready: Boolean) {
        cellularReady = ready
        Log.i(TAG, "hücresel hazır: $ready (${binder.describe()})")
        // Adım 6'da cellularReady durum akışına girecek; şimdilik sadece log + prob.
    }

    private fun publish(p2pState: P2pState) {
        onState(snapshot(p2pState))
    }

    /**
     * P2P + proxy + hücresel durumunu tek haritaya katlar.
     *
     * Adım 6'da `proxyStatus` / `proxyPort` / `cellularReady` anahtarları buraya eklenecek.
     */
    private fun snapshot(p2pState: P2pState): Map<String, Any?> = buildMap {
        putAll(p2pState.toMap())
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
