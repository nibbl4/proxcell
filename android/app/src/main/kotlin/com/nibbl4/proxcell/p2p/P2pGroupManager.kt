package com.nibbl4.proxcell.p2p

import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels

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
    /**
     * Wi-Fi beklemesi zaman aşımına uğradı: motor da kapansın.
     *
     * Olmadığında **ön plan servisi sonsuza kadar ayakta kalıyordu**: Wi-Fi kapalıyken
     * Başlat'a basıldığında servis başlıyor, grup kurulamıyor ve "Wi-Fi kapalı" bildirimi
     * kullanıcı Durdur'a basana kadar duruyor. Kullanıcı bunu haklı olarak "arkada
     * sürekli deniyor" diye okudu. Deneme döngüsü yok (tetikleyici tek bir sistem yayını)
     * ama bekleyen servis gerçekten vardı.
     */
    private val onGiveUp: () -> Unit = {},
) {

    /** Vazgeçme zamanlayıcısı. Ana looper: bu sınıfın bütün durum geçişleri orada. */
    private val handler = Handler(Looper.getMainLooper())

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    /**
     * Yalnız radyonun açık olup olmadığını okumak için (`ACCESS_WIFI_STATE`, manifestte).
     *
     * `setWifiEnabled` **çağrılmayacak**: Android 10'dan beri uygulamalar için no-op.
     * Radyoyu kullanıcı açıyor, uygulama yalnız doğru ekrana götürüyor.
     */
    private val wifi: WifiManager? = context.getSystemService(WifiManager::class.java)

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
    private var state: P2pState = P2pState.Idle()

    /** Kullanıcı grubu istiyor mu. Broadcast'ler bunu görerek davranır. */
    private var wanted = false

    /**
     * `requestGroupInfo` üst üste kaç kez "grup yok" dedi — grup kaybını yayınlamanın eşiği.
     *
     * **Niçin sayaç (Aşama 4 / Adım 2).** Grup altımızdan kalkarsa ekran bunu söylemek
     * zorunda; eskiden [refreshGroupInfo] o dalda **hiçbir şey yayınlamıyordu** ve ekran
     * "Tünel hazır" demeye devam ediyordu — §7'nin sessiz başarısızlığı, depoda duran
     * somut hali. Ama tek bir null'a güvenmek de olmaz: `createGroup`'tan hemen sonra
     * geçici null bilinen bir hal (`ownerAddress` gecikmesi Aşama 1'de ölçüldü).
     *
     * İki koruma birlikte: sayaç yalnız durum [P2pState.Active] iken artıyor (yani grup
     * bir kez gerçekten kurulmuşken; kurulum anındaki geçici null hiç sayılmıyor) ve
     * yayın için iki ardışık kayıp gerekiyor.
     */
    private var groupMisses = 0

    /**
     * `start()` en son ne zaman istendi (`SystemClock.elapsedRealtime`).
     *
     * Wi-Fi kapalıyken başlatma reddediliyor ama **istek hatırlanıyor**: radyo açılınca
     * grup kendiliğinden kuruluyor. Pencere [RETRY_WINDOW_MS] ile sınırlı — sınır olmasa
     * sabah reddedilen bir başlatma akşam Wi-Fi açılınca beklenmedik şekilde grup
     * açardı. Kullanıcı kararı: otomatik yeniden deneme, ama sınırlı pencerede.
     */
    private var startRequestedAt = 0L

    /**
     * Pencere dolduğunda beklemeyi bitirir.
     *
     * §7'nin disiplini: boşta duran bir ön plan servisi pil yakıyor ve kullanıcıya
     * "çalışıyor" diye görünüyor. Beklemenin sonu açıkça söyleniyor, sessizce bırakılmıyor.
     */
    private val giveUp = Runnable {
        if (!awaitingWifi) return@Runnable
        awaitingWifi = false
        wanted = false
        startRequestedAt = 0L
        unregisterReceiver()
        publish(
            P2pState.Failed(
                "Wi-Fi açılmadı, başlatma iptal edildi. Wi-Fi'ı açıp tekrar dene.",
                Channels.ErrorCode.WIFI_OFF,
            ),
        )
        onGiveUp()
    }

    /**
     * Wi-Fi'ın açılması bekleniyor mu — yeniden denemenin **tek** tetikleyici koşulu.
     *
     * Bayrak zorunlu, pencere kontrolü yetmiyor: `WIFI_P2P_STATE_CHANGED_ACTION` bazı
     * sürümlerde alıcı kaydedildiği anda mevcut durumla (`enabled=true`) düşüyor. O olay
     * doğrudan yeniden denemeyi tetiklerse [beginStart] kendi kaydının yayınıyla ikinci
     * kez çalışır, yani **iki `createGroup`** çağrılır ve ikincisi BUSY alır — düzeltmeye
     * çalıştığımız belirtinin kendisi. Bayrak yalnız [publishWifiOff]'ta kalkıyor.
     */
    private var awaitingWifi = false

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
        startRequestedAt = SystemClock.elapsedRealtime()
        beginStart()
    }

    /**
     * Başlatmanın gövdesi — [startRequestedAt]'e **dokunmuyor.**
     *
     * Ayrım otomatik yeniden deneme için: [maybeRetryAfterWifiOn] bunu çağırıyor ve
     * özgün isteğin zaman damgası korunuyor. `start()`'ı yeniden çağırmak pencereyi her
     * denemede baştan başlatırdı, yani "2 dakika" sınırı Wi-Fi her açılıp kapandığında
     * uzayıp giderdi.
     */
    private fun beginStart() {
        if (manager == null) {
            publish(
                P2pState.Failed(
                    "Cihaz Wi-Fi Direct desteklemiyor",
                    Channels.ErrorCode.UNSUPPORTED,
                ),
            )
            return
        }
        val channel = ensureChannel() ?: run {
            publish(P2pState.Failed("P2P kanalı açılamadı", Channels.ErrorCode.CHANNEL_LOST))
            return
        }

        wanted = true
        awaitingWifi = false
        handler.removeCallbacks(giveUp)
        passphrase = settings.passphrase

        // Alıcı ön kontrolden **önce**: Wi-Fi'ın açılışını duyan şey o. Kapalı Wi-Fi
        // yüzünden erken dönersek bile radyo açıldığında haber gelmeli.
        registerReceiver()

        // Wi-Fi kapalıyken createGroup'a hiç girilmiyor.
        //
        // Eski davranış kullanıcıyı yanıltıyordu: çağrı BUSY ile düşüyor, 5 GHz→AUTO
        // yedeği de düşüyor ve ekranda "Grup kurulamadı: BUSY" yazıyordu. Bu tuzak
        // PROGRESS'in kontrol listesinde zaten yazılıydı ("belirti yanıltıcı… çözüm
        // `svc wifi enable`") — yani bilinen bir sorun, kullanıcıya hiç gösterilmemişti.
        if (wifi?.isWifiEnabled == false) {
            publishWifiOff()
            return
        }

        publish(P2pState.Starting)

        // Önceki oturumdan kalan grup varsa createGroup BUSY döner.
        clearStaleGroup(channel) { createGroup(channel, WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) }
    }

    /**
     * Grubu kaldırır ve [P2pState.Idle] yayınlar.
     *
     * @param notice otomatik kapanmanın açıklaması (boşta, pil); kullanıcının bastığı
     *   Durdur'da null.
     *
     * **Notice'ın buradan geçmesi zorunlu.** `removeGroup` asenkron: `Idle` üç ayrı
     * callback dalından yayınlanıyor. Motor tarafından `publish(Idle(notice))` demek,
     * saniyeler sonra gelen callback'in `Idle()` yayınıyla **sessizce ezilmek** olurdu —
     * kullanıcı ekranda tünelin niçin kapandığını hiç göremezdi.
     */
    fun stop(notice: ShutdownNotice? = null) {
        wanted = false
        groupMisses = 0
        // Bekleyen başlatma iptal: kullanıcı Durdur'a bastıktan sonra Wi-Fi açılınca
        // grup kendiliğinden kurulmamalı.
        startRequestedAt = 0L
        awaitingWifi = false
        handler.removeCallbacks(giveUp)
        val channel = channel
        if (channel == null) {
            publish(P2pState.Idle(notice))
            return
        }
        try {
            manager?.removeGroup(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        Log.i(TAG, "grup kaldırıldı")
                        publish(P2pState.Idle(notice))
                    }

                    override fun onFailure(reason: Int) {
                        // Kaldıracak grup yoksa da varılacak yer aynı.
                        Log.w(TAG, "removeGroup başarısız: ${reasonName(reason)}")
                        publish(P2pState.Idle(notice))
                    }
                },
            )
        } catch (e: SecurityException) {
            publish(P2pState.Idle(notice))
        }
    }

    fun currentState(): P2pState = state

    fun dispose() {
        handler.removeCallbacks(giveUp)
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
                            publishCreateFailure(reason)
                        }
                    }
                },
            )
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    /**
     * `createGroup` iki bandda da düştü — **sebebi kullanıcının diliyle** söyle.
     *
     * Wi-Fi bu arada kapanmış olabilir (kullanıcı denemenin ortasında kapatabiliyor,
     * ya da ön kontrol ile çağrı arasında kapanmış olabiliyor): o zaman doğru mesaj
     * BUSY değil "Wi-Fi kapalı" ve otomatik yeniden deneme de devreye giriyor.
     */
    private fun publishCreateFailure(reason: Int) {
        if (wifi?.isWifiEnabled == false) {
            publishWifiOff()
            return
        }
        val name = reasonName(reason)
        if (reason == WifiP2pManager.BUSY) {
            publish(
                P2pState.Failed(
                    "Wi-Fi meşgul ($name) — Wi-Fi'ı kapatıp açmak genelde çözüyor.",
                    Channels.ErrorCode.BUSY,
                ),
            )
        } else {
            // Ham sebep cümlede duruyor: teşhisi atmadan okunur olmak gerekiyor.
            publish(P2pState.Failed("Grup kurulamadı ($name)"))
        }
    }

    /**
     * Wi-Fi radyosu kapalı — tek mesaj, iki giriş noktası.
     *
     * Hem Başlat'tan önceki ön kontrol hem oturum ortasında Wi-Fi'ın kapanması buraya
     * geliyor. İkincisi eskiden "Wi-Fi Direct kapalı" diyordu: doğru ama çözümsüz, ve
     * kullanıcı açısından Wi-Fi'ın kendisiyle ilgisi kurulamıyordu.
     */
    private fun publishWifiOff() {
        awaitingWifi = true
        // Tek atışlık: pencere dolunca bekleme biter ve motor kapanır. Döngü yok.
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, RETRY_WINDOW_MS)
        publish(
            P2pState.Failed(
                "Wi-Fi kapalı. Açınca erişim noktası kendiliğinden kurulacak.",
                Channels.ErrorCode.WIFI_OFF,
            ),
        )
    }

    /**
     * Wi-Fi (dolayısıyla P2P) açıldı — bekleyen başlatma varsa grup şimdi kurulur.
     *
     * Pencere dışındaysa hiçbir şey yapılmıyor: kullanıcı reddedilen başlatmayı unutmuş
     * olabilir ve saatler sonra kendiliğinden açılan bir erişim noktası, bu projede en
     * istenmeyen şey (§7 — farkında olunmayan açık tünel pil ve veri yakıyor).
     */
    private fun maybeRetryAfterWifiOn() {
        if (!awaitingWifi) return
        val requestedAt = startRequestedAt
        if (!wanted || requestedAt == 0L) return
        val waited = SystemClock.elapsedRealtime() - requestedAt
        if (waited > RETRY_WINDOW_MS) {
            Log.i(TAG, "Wi-Fi açıldı ama başlatma isteği eski (${waited / 1000} sn) — beklemede")
            return
        }
        Log.i(TAG, "Wi-Fi açıldı — bekleyen başlatma sürdürülüyor")
        // beginStart() bayrağı kendisi indiriyor: tek yeniden deneme, zincir değil.
        beginStart()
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
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    /**
     * Grubun gerçek bilgilerini sistemden okur.
     *
     * SSID ve parola sistemden geri okunuyor — istediğimizi aldığımızın garantisi
     * yok. Sahip adresi de `WifiP2pInfo`'dan geliyor, `192.168.49.1` varsayılmıyor
     * (§2): Aşama 2'de proxy bu adrese bind edecek.
     */
    fun refreshGroupInfo() {
        val channel = channel ?: return
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group == null) {
                    if (!wanted) {
                        publish(P2pState.Idle())
                        return@requestGroupInfo
                    }
                    // Grup istiyoruz ama sistem "yok" diyor. Kurulum anındaki geçici
                    // null'ı saymamak için yalnız Active'ken sayılıyor (bkz. groupMisses).
                    if (state !is P2pState.Active) return@requestGroupInfo
                    groupMisses++
                    if (groupMisses < GROUP_MISS_LIMIT) {
                        Log.w(TAG, "grup bilgisi boş geldi ($groupMisses/$GROUP_MISS_LIMIT)")
                        return@requestGroupInfo
                    }
                    // Eskiden burada hiçbir şey yayınlanmıyordu: grup gitmiş, ekran
                    // "Tünel hazır" diyor, kendi kendine düzelmiyor (§7).
                    publish(
                        P2pState.Failed(
                            "Erişim noktası düştü. Yeniden başlatmak gerekiyor.",
                            Channels.ErrorCode.CHANNEL_LOST,
                        ),
                    )
                    return@requestGroupInfo
                }
                groupMisses = 0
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
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    // ---------------------------------------------------------------- altyapı

    private fun ensureChannel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        channel = manager?.initialize(context, context.mainLooper) {
            Log.w(TAG, "P2P kanalı düştü")
            channel = null
            if (wanted) {
                publish(P2pState.Failed("P2P kanalı düştü", Channels.ErrorCode.CHANNEL_LOST))
            }
        }
        return channel
    }

    private fun registerReceiver() {
        if (receiver != null) return
        val r = P2pBroadcastReceiver(
            onConnectionChanged = { if (wanted) refreshGroupInfo() },
            onP2pEnabledChanged = { enabled ->
                // P2P kullanılabilirliği Wi-Fi radyosunu izliyor, yani radyonun açılıp
                // kapanması bu yayından geliyor — ayrı bir WIFI_STATE_CHANGED alıcısı
                // eklemeye gerek yok.
                when {
                    enabled -> maybeRetryAfterWifiOn()
                    wanted -> publishWifiOff()
                }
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
        // Hata **her zaman** loglanıyor: bu projede logcat tek teşhis kaynağı (§7) ve
        // ekranda ne yazdığı sonradan okunabilmeli. Adım 1b'de bu satır yoktu ve
        // "ekranda ne gördün" sorusunun cevabı yalnız kullanıcının hafızasındaydı.
        if (next is P2pState.Failed) Log.w(TAG, "hata [${next.code}]: ${next.reason}")
        state = next
        onState(next)
    }

    private companion object {
        const val TAG = "Proxcell"
        const val BAND_5GHZ = "5GHz"
        const val PERMISSION_MISSING = "NEARBY_WIFI_DEVICES izni verilmedi"

        /** Wi-Fi kapalıyken reddedilen başlatmanın hatırlanma süresi (kullanıcı kararı). */
        const val RETRY_WINDOW_MS = 2 * 60 * 1000L

        /**
         * Kaç ardışık boş `requestGroupInfo` cevabı "grup düştü" sayılıyor.
         *
         * İki: biri geçici olabilir, ikisi arka arkaya olamaz. Sağlık kontrolü dakikada
         * bir sorduğu için gerçek bir kayıp en çok iki dakikada ekrana çıkıyor.
         */
        const val GROUP_MISS_LIMIT = 2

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
