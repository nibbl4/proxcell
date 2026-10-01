package com.nibbl4.proxcell.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.nio.channels.SocketChannel

/** Hücresel ağ referansı yokken dış soket açma denemesi. SOCKS5'te `REP 0x03`. */
class NoCellularException(message: String = "Hücresel ağ yok") : IOException(message)

/**
 * Proxy'nin açtığı **her** dış soketi hücresel ağa mühürler (ARCHITECTURE.md §4.4).
 *
 * Dinlemez, röle yapmaz, protokol bilmez — tek sorumluluğu "doğru arayüzden çık".
 *
 * Neden gerekli: P2P grubu ve hücresel arayüz aynı anda aktif. Proxy yeni bir soket
 * açtığında hangisinden çıkacağına Android karar veriyor; bazı cihazlarda P2P grubu
 * varsayılan ağ sanılıyor ve dış bağlantı sessizce zaman aşımına uğruyor.
 *
 * Bu sınıf `io.flutter` ve `bridge/` paketlerinden hiçbir şey import etmez — Aşama 4'te
 * foreground service'e taşınması bir dosya taşıma işi olsun diye.
 */
class CellularBinder(context: Context) {

    fun interface Listener {
        fun onCellularChanged(ready: Boolean)
    }

    private val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java)) {
        "ConnectivityManager alınamadı"
    }

    @Volatile
    private var network: Network? = null

    @Volatile
    private var capabilities: NetworkCapabilities? = null

    @Volatile
    private var link: LinkProperties? = null

    @Volatile
    private var listener: Listener? = null

    /** `requestNetwork`'e verilen callback. null ise istek dosyalanmamış demektir. */
    private var callback: ConnectivityManager.NetworkCallback? = null

    val isReady: Boolean get() = network != null

    /** [network]'ün geldiği an. 0 ise ağ yok. */
    @Volatile
    private var readySinceMs: Long = 0L

    /**
     * Hücresel ağ kaç ms önce geldi; ağ yoksa 0.
     *
     * Teşhis için: taze bir PDN'de `network` dolu ama DNS henüz çalışmıyor (ölçüldü,
     * pencere 1-3 sn). Bu değer sayesinde proxy "çözümlenemedi" (`REP 0x04`) yerine
     * "ağ hazır değil" (`REP 0x03`) diyebiliyor.
     */
    fun readyForMs(): Long {
        val since = readySinceMs
        return if (since == 0L) 0L else System.currentTimeMillis() - since
    }

    /** `rmnet_data0` gibi. Teşhis için: "internet yok" yerine "hücresel arayüz yok". */
    val interfaceName: String? get() = link?.interfaceName

    val localAddresses: List<InetAddress> get() = link?.linkAddresses?.map { it.address } ?: emptyList()

    val dnsServers: List<InetAddress> get() = link?.dnsServers ?: emptyList()

    /**
     * Sadece teşhis. İsteğe `NET_CAPABILITY_VALIDATED` **eklenmiyor**: bazı APN'lerde
     * doğrulama hiç tamamlanmıyor, o zaman `onAvailable` hiç gelmez ve hata da vermez.
     */
    val validated: Boolean
        get() = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    /**
     * Hücresel ağ isteğini dosyalar. Idempotent — ikinci çağrı no-op.
     *
     * `requestNetwork`, `registerNetworkCallback` değil: ikincisi pasif, telefon Wi-Fi'de
     * iken hücresel [Network] hiç var olmayabilir. `requestNetwork` sistemden onu *ayağa
     * kaldırmasını* ister ve uygulamanın varsayılan ağını değiştirmez.
     *
     * @return izin veya kota sebebiyle dosyalanamadıysa false.
     */
    fun start(listener: Listener?): Boolean {
        if (callback != null) {
            this.listener = listener
            return true
        }
        this.listener = listener

        // NetworkRequest.Builder() zaten NOT_VPN + NOT_RESTRICTED + TRUSTED ile başlıyor;
        // eklemek no-op. clearCapabilities() ASLA — başka uygulamanın VPN'i isteğe uyar.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {

            override fun onAvailable(net: Network) {
                network = net
                readySinceMs = System.currentTimeMillis()
                capabilities = cm.getNetworkCapabilities(net)
                link = cm.getLinkProperties(net)
                Log.i(TAG, "hücresel ağ hazır: ${describe()} (netId=$net)")
                listener?.onCellularChanged(true)
            }

            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                if (net == network) capabilities = caps
            }

            override fun onLinkPropertiesChanged(net: Network, props: LinkProperties) {
                if (net == network) link = props
            }

            override fun onLost(net: Network) {
                // Eski bir referansın kaybı ilgilendirmiyor.
                if (net != network) return
                network = null
                readySinceMs = 0L
                capabilities = null
                link = null
                Log.w(TAG, "hücresel ağ kayboldu (netId=$net)")
                // Açık tünelleri kapatmak şart (yıkılan bir Network'e bağlı soket RST
                // almıyor, kernel TCP timeout'una kadar asılı kalıyor) ama o iş artık
                // burada değil: soketlerin sahibi NioProxyServer'ın tek thread'i ve
                // kapatma onun kuyruğundan geçiyor. Bu callback ConnectivityService'in
                // thread'inden geliyor; kayıtlı bir kanalı oradan kapatmak iptal edilmiş
                // anahtar yarışları üretirdi. Motor bu bildirimi proxy'ye iletiyor.
                listener?.onCellularChanged(false)
            }
        }

        return try {
            // Zaman aşımlı aşırı yükleme KULLANILMIYOR: onUnavailable sonrası sistem isteği
            // bırakıyor, yani flap'lerden sağ çıkmıyor — ihtiyacımız olan tek şey o.
            cm.requestNetwork(request, cb)
            callback = cb
            Log.i(TAG, "hücresel ağ isteği dosyalandı")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "CHANGE_NETWORK_STATE yok: ${e.message}")
            false
        } catch (e: RuntimeException) {
            // Beklenen tek vaka: UID başına 100 bekleyen istek sınırı
            // (ConnectivityManager.TooManyRequestsException — public SDK'da @hide,
            // o yüzden tipiyle yakalanamıyor). Buraya düşmek start/stop'un dengesiz
            // olduğunun kanıtı; çökmek yerine sınıf adıyla logla ve başarısız ol.
            Log.e(TAG, "ağ isteği dosyalanamadı (${e.javaClass.simpleName}): ${e.message}")
            false
        }
    }

    /** Her zaman güvenli, kaç kez çağrıldığı önemsiz. */
    fun stop() {
        val cb = callback
        callback = null
        listener = null
        if (cb != null) {
            // Zaten kaldırılmışsa IllegalArgumentException atıyor.
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "callback zaten kaldırılmış: ${e.message}")
            }
        }
        network = null
        readySinceMs = 0L
        capabilities = null
        link = null
    }

    /**
     * Hücresel ağın DNS sunucularıyla çözümler.
     *
     * `InetAddress.getByName` **kullanılamaz**: varsayılan ağın resolver'ını kullanır,
     * P2P grubu ayaktayken ya asılır ya `UnknownHostException` atar.
     *
     * Bloklar — asla main thread'den çağrılmaz.
     */
    @Throws(IOException::class)
    fun resolve(host: String): Array<InetAddress> {
        val net = network ?: throw NoCellularException()
        val addresses = net.getAllByName(host)
        if (addresses.isNullOrEmpty()) throw IOException("$host için adres yok")
        return addresses
    }

    /**
     * Bir **bağlanmamış** [SocketChannel]'i hücresel ağa mühürler — projenin bütün sebebi
     * (ARCHITECTURE.md §4.4).
     *
     * Selector döngüsünün giriş kapısı ve bu sınıftaki tek "soket aç" yolu: bağlanmayı
     * çağıran kendi yapıyor (non-blocking `connect` + `OP_CONNECT` + `finishConnect`),
     * çünkü bloklayan bir `connect` selector thread'inde bütün bağlantıları durdurur.
     *
     * Sıra her zaman **bind → connect**: `Network.bindSocket` soketin bağlanmamış olmasını
     * şart koşuyor, bağlandıktan sonra bind etmek etkisiz değil `SocketException`.
     *
     * Kanal adaptörünün (`channel.socket()`) gerçekten mühürlendiği **ölçüldü** (Aşama 3 /
     * Adım 1, geçici prob): varsayılan ağ Wi-Fi iken mühürlü kanal ile mühürlü `Socket`
     * aynı hücresel yerel adresi ve aynı çıkış IP'sini verdi, mühürsüz kanal ise Wi-Fi'dan
     * çıktı.
     */
    @Throws(IOException::class)
    fun bindChannel(channel: SocketChannel) {
        val net = network ?: throw NoCellularException()
        net.bindSocket(channel.socket())
    }

    fun describe(): String {
        if (network == null) return "yok"
        val ip = localAddresses.firstOrNull()?.hostAddress ?: "?"
        return "${interfaceName ?: "?"} / $ip / ${if (validated) "validated" else "unvalidated"}"
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
