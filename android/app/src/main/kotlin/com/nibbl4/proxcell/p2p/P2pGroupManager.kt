package com.nibbl4.proxcell.p2p

import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.util.Log

/**
 * Otonom Wi-Fi Direct grubu kurar ve kaldırır (ARCHITECTURE.md §3).
 *
 * "Otonom" = eş keşfi yok. Telefon doğrudan grup sahibi oluyor, ağ adını ve
 * parolasını kendimiz belirliyoruz; dizüstü normal bir Wi-Fi ağı görüyor.
 *
 * Bu sınıf ağa bağlanmaz, soket açmaz — yalnızca grubu yönetir. Proxy'yi ve hücresel
 * mühürlemeyi `engine/ProxcellEngine` koordine eder.
 *
 * Durumu [onState] ile yukarı verir, köprüyü tanımaz: Aşama 2'de ikinci bir durum
 * kaynağı (proxy) var ve tek bir `EventChannel` haritası paylaşıyorlar. İki kaynak
 * doğrudan yayın yaparsa son yazan kazanır — `P2pState.Idle.toMap()` içinde `ssid`
 * anahtarı olmadığı için proxy'nin yayını SSID'yi ekrandan silerdi. Birleştirme
 * motorda, tek yerde.
 */
class P2pGroupManager(
    private val context: Context,
    /**
     * Grubun adı ve parolası — kullanıcının kaydettiği değerler.
     *
     * Eskiden ikisi de bu sınıfta sabitti (`NETWORK_NAME`) ve parola her `start()`'ta
     * yeniden üretiliyordu. Artık ayarların sahibi [GroupSettings]; bu sınıf onları
     * yalnız `WifiP2pConfig`'e taşıyor.
     */
    private val settings: GroupSettings,
    private val onState: (P2pState) -> Unit,
) {

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private var channel: WifiP2pManager.Channel? = null
    private var receiver: P2pBroadcastReceiver? = null

    /**
     * Son yayınlanan durum.
     *
     * `@Volatile`: yazan taraf ana looper (P2P broadcast'leri), ama Aşama 2 / Adım 6'dan
     * beri `ProxcellEngine` bunu `CellularBinder`'ın callback'inden de okuyor — o çağrı
     * ConnectivityService'in kendi thread'inden geliyor.
     */
    @Volatile
    private var state: P2pState = P2pState.Idle

    /** Kullanıcı grubu istiyor mu. Broadcast'ler bunu görerek davranır. */
    private var wanted = false

    /** Grup hangi bandla kuruldu — ölçüm için (§7). */
    private var band = BAND_5GHZ

    /**
     * Grup kurulurken kullanılan parola — [GroupSettings]'ten okunuyor.
     *
     * `start()` anında bir kez okunuyor: kullanıcı ayarı grup ayakta değiştirirse,
     * yayındaki grubun parolası ile kaydedilen değer ayrışmasın (kaydetme yolu grubu
     * zaten yeniden kuruyor).
     */
    private var passphrase = ""

    // ---------------------------------------------------------------- komutlar

    fun start() {
        if (manager == null) {
            publish(P2pState.Failed("Cihaz Wi-Fi Direct desteklemiyor"))
            return
        }
        val channel = ensureChannel() ?: run {
            publish(P2pState.Failed("P2P kanalı açılamadı"))
            return
        }

        wanted = true
        passphrase = settings.passphrase
        publish(P2pState.Starting)
        registerReceiver()

        // Önceki oturumdan kalan grup varsa createGroup BUSY döner.
        clearStaleGroup(channel) { createGroup(channel, WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) }
    }

    fun stop() {
        wanted = false
        val channel = channel
        if (channel == null) {
            publish(P2pState.Idle)
            return
        }
        try {
            manager?.removeGroup(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        Log.i(TAG, "grup kaldırıldı")
                        publish(P2pState.Idle)
                    }

                    override fun onFailure(reason: Int) {
                        // Kaldıracak grup yoksa da varılacak yer aynı.
                        Log.w(TAG, "removeGroup başarısız: ${reasonName(reason)}")
                        publish(P2pState.Idle)
                    }
                },
            )
        } catch (e: SecurityException) {
            publish(P2pState.Idle)
        }
    }

    fun currentState(): P2pState = state

    fun dispose() {
        unregisterReceiver()
        channel?.close()
        channel = null
    }

    // ------------------------------------------------------------- grup kurma

    /**
     * 5 GHz §7'nin tercihi: anlık tüketimi yüksek ama bayt başına düşük.
     * Her cihaz desteklemiyor; başarısızlıkta bir kez AUTO ile denenir ve
     * hangisiyle kurulduğu duruma yazılır.
     */
    private fun createGroup(channel: WifiP2pManager.Channel, operatingBand: Int) {
        val config = WifiP2pConfig.Builder()
            .setNetworkName(settings.networkName) // "DIRECT-" ön eki zorunlu
            .setPassphrase(passphrase)
            .enablePersistentMode(false) // kalıcı grup kaydı bırakma
            .setGroupOperatingBand(operatingBand)
            .build()

        try {
            manager?.createGroup(
                channel,
                config,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        band = bandLabel(operatingBand)
                        Log.i(TAG, "grup kuruldu (band: $band)")
                        // SSID/parola ve sahip adresi ayrı sorgulardan gelir.
                        refreshGroupInfo()
                    }

                    override fun onFailure(reason: Int) {
                        if (operatingBand == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) {
                            Log.w(TAG, "5 GHz olmadı (${reasonName(reason)}), AUTO deneniyor")
                            createGroup(channel, WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                        } else {
                            publish(P2pState.Failed("Grup kurulamadı: ${reasonName(reason)}"))
                        }
                    }
                },
            )
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING))
        }
    }

    /** Eski grubu kaldırıp [then]'i çağırır; grup yoksa doğrudan [then]. */
    private fun clearStaleGroup(channel: WifiP2pManager.Channel, then: () -> Unit) {
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group == null) {
                    then()
                    return@requestGroupInfo
                }
                Log.i(TAG, "önceki grup bulundu (${group.networkName}), kaldırılıyor")
                manager?.removeGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() = then()
                        override fun onFailure(reason: Int) = then()
                    },
                )
            } ?: then()
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING))
        }
    }

    /**
     * Grubun gerçek bilgilerini sistemden okur.
     *
     * SSID ve parola sistemden geri okunuyor — istediğimizi aldığımızın garantisi
     * yok. Sahip adresi de `WifiP2pInfo`'dan geliyor, `192.168.49.1` varsayılmıyor
     * (§2): Aşama 2'de proxy bu adrese bind edecek.
     */
    private fun refreshGroupInfo() {
        val channel = channel ?: return
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group == null) {
                    if (!wanted) publish(P2pState.Idle)
                    return@requestGroupInfo
                }
                manager?.requestConnectionInfo(channel) { info ->
                    publish(
                        P2pState.Active(
                            ssid = group.networkName ?: settings.networkName,
                            passphrase = group.passphrase ?: passphrase,
                            ownerAddress = info?.groupOwnerAddress?.hostAddress,
                            deviceCount = group.clientList?.size ?: 0,
                            band = band,
                        ),
                    )
                }
            }
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING))
        }
    }

    // ---------------------------------------------------------------- altyapı

    private fun ensureChannel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        channel = manager?.initialize(context, context.mainLooper) {
            Log.w(TAG, "P2P kanalı düştü")
            channel = null
            if (wanted) publish(P2pState.Failed("P2P kanalı düştü"))
        }
        return channel
    }

    private fun registerReceiver() {
        if (receiver != null) return
        val r = P2pBroadcastReceiver(
            onConnectionChanged = { if (wanted) refreshGroupInfo() },
            onP2pEnabledChanged = { enabled ->
                if (!enabled && wanted) publish(P2pState.Failed("Wi-Fi Direct kapalı"))
            },
        )
        // Yalnızca sistem yayınları dinleniyor; dışarıya açmaya gerek yok.
        context.registerReceiver(r, P2pBroadcastReceiver.filter(), Context.RECEIVER_NOT_EXPORTED)
        receiver = r
    }

    private fun unregisterReceiver() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    private fun publish(next: P2pState) {
        state = next
        onState(next)
    }

    private companion object {
        const val TAG = "Proxcell"
        const val BAND_5GHZ = "5GHz"
        const val PERMISSION_MISSING = "NEARBY_WIFI_DEVICES izni verilmedi"

        fun bandLabel(operatingBand: Int): String =
            if (operatingBand == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) BAND_5GHZ else "auto"

        fun reasonName(reason: Int): String = when (reason) {
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
            WifiP2pManager.ERROR -> "ERROR"
            else -> "reason=$reason"
        }
    }
}
