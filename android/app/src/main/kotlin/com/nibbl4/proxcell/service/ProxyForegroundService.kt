package com.nibbl4.proxcell.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.nibbl4.proxcell.engine.EngineHolder
import com.nibbl4.proxcell.engine.StateListener

/**
 * Motorun ömrünün sahibi — Aşama 4'ün var oluş sebebi.
 *
 * **Çözdüğü belirti.** Aşama 3'e kadar motor `MainActivity` içinde kuruluyordu: uygulama
 * ekranda açık değilken Android 16 süreci donduruyor, `accept()` duruyor ve dizüstü
 * internetini **sessizce** kaybediyor. Ping geçiyor, dinleyici `/proc/net/tcp6`'da açık
 * görünüyor, logcat tamamen sessiz — PROGRESS'in üç kez karşılaştığı imza. Ön plan
 * servisi bu sınıfı tamamen kaldırıyor.
 *
 * **Servis tipi `connectedDevice`** (ARCHITECTURE.md §7): Android 15+'ın ön plan servisi zaman
 * aşımlarının dışında kalan tip. Android 14+ bu tip için ön koşul olarak birkaç izinden
 * birini istiyor; `CHANGE_NETWORK_STATE` ve `CHANGE_WIFI_STATE` zaten manifestte (§8).
 *
 * **Burada mantık yok, sahiplik var.** Motorun gövdesi `ProxcellEngine`'de kaldı — §8'in
 * "`engine/` ve `net/` `io.flutter` tanımaz" kuralı sayesinde taşımaya gerek olmadı. Bu
 * sınıfın üç işi: ön plana geçmek, motoru başlatıp durdurmak, bildirimi taze tutmak.
 */
class ProxyForegroundService : Service() {

    private val notifications by lazy { NotificationFactory(this) }

    /** Ana looper: servis zaten orada koşuyor, ayrı thread açmak gereksiz. */
    private val ticker = Handler(Looper.getMainLooper())

    @Volatile
    private var foregrounded = false


    /**
     * Relay aboneliği **alanda tutuluyor.**
     *
     * `StateRelay.remove` eşitlik üzerinden çalışıyor ve `::metot` her yazıldığında yeni
     * bir referans üretiyor — satır içinde verilirse abonelik hiç düşmez ve ölü servise
     * durum basılmaya devam eder.
     */
    private val stateListener: StateListener = { state ->
        // Yayınlar olay güdümlü ve nadir (başlat, durdur, ağ flap'i, istemci giriş/çıkış):
        // §7'nin "seyrek arayüz güncellemesi" maddesi burada da geçerli. Sayaçlar bu
        // yoldan gelmiyor, tick'ten geliyor.
        if (foregrounded) refreshNotification(state)
    }

    /**
     * Dakikada bir: kalıcı sayacı besle + bildirimi tazele.
     *
     * **Sayaç tarafı zorunlu.** `UsageStore.observe` ekranın 2 saniyelik `getState`
     * nabzından besleniyordu; uygulama arka plandayken o timer duruyor, yani bu tick
     * olmasa proxy saatlerce veri taşısa bile kalıcı toplam ilerlemez ve süreç ölümünde
     * oturum kaybolurdu. Aralık `UsageStore`'un disk commit kadansıyla aynı.
     *
     * **Wakelock alınmıyor** (§7'nin tuzağı): `postDelayed` `uptimeMillis` tabanlı, yani
     * cihaz derin uykuya girerse tick gecikir. Kabul edilebilir — uyurken trafik de
     * akmıyor, ve `stop()` yolunda `flush()` son farkı yazıyor.
     */
    private val tick = object : Runnable {
        override fun run() {
            EngineHolder.peek()?.pollUsage()
            refreshNotification(EngineHolder.relay.last)
            ticker.postDelayed(this, TICK_MS)
        }
    }

    /** Bağlanma yok: komutlar Intent ile geliyor, sorgular `EngineHolder` üzerinden. */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.ensureChannel()
        EngineHolder.relay.add(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startEngine()
            ACTION_STOP -> stopEngine()
            ACTION_NOTIFICATION_DISMISSED -> restoreNotification()
            else -> {
                // START_NOT_STICKY olduğu için buraya normalde gelinmiyor. Gelirse hiçbir
                // şey varsayma: eylemi bilinmeyen bir başlatma, grubu kurma gerekçesi değil.
                Log.w(TAG, "bilinmeyen servis eylemi: ${intent?.action}")
                if (!foregrounded) stopSelf()
            }
        }
        // START_NOT_STICKY: sistem servisi öldürürse sticky restart `null` intent'le gelir
        // ve o noktada P2P grubu da soketler de gitmiş olur — PROGRESS'in "yeniden doğdum
        // ama durumum kayıp" hali. Diriltmek §7'nin ölüm tespiti kalemi (Aşama 4 / Adım 2);
        // yarım bir dirilme sessiz başarısızlığın ta kendisi olurdu.
        return START_NOT_STICKY
    }

    /**
     * **Sıra kritik: önce ön plan, sonra motor.**
     *
     * Ters sırada soketler açılırken süreç hâlâ dondurulabilir durumda olur — yani
     * düzeltilmek istenen hatanın aynısı, sadece daha dar bir pencerede.
     */
    private fun startEngine() {
        goForeground()
        val engine = EngineHolder.of(this)
        // Motor kendi kendine kapanırsa (Wi-Fi beklemesi zaman aşımı) servis de kapansın:
        // yoksa "Wi-Fi kapalı" bildirimi kullanıcı Durdur'a basana kadar ayakta kalıyordu.
        engine.onSelfStop = { stopEngine() }
        engine.start()
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, TICK_MS)
        Log.i(TAG, "ön plan servisi başladı (connectedDevice)")
    }

    private fun stopEngine() {
        ticker.removeCallbacks(tick)
        // Motor önce duruyor: grup kalkıyor, son fark diske yazılıyor, Idle yayınlanıyor.
        // Ön plandan çıkış ondan sonra — ters sırada durdurma, servisin yaşam döngüsüne
        // bağımlı hale gelirdi.
        EngineHolder.peek()?.stop()
        foregrounded = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Log.i(TAG, "ön plan servisi durdu")
    }

    /**
     * Kullanıcı bildirimi kaydırdı — anında geri konuyor.
     *
     * Android 13'ten beri ön plan servisi bildirimi atılabiliyor ve `setOngoing` bunu
     * engellemiyor; atılmasını **yasaklamak mümkün değil**, yapılabilecek olan atıldığı an
     * yeniden basmak. Gerekçe §7: bildirim uygulama kapalıyken tek teşhis yüzeyi, silinince
     * tünelin açık olduğu unutuluyor ve pil ile veri sessizce akıyor.
     *
     * **`foregrounded` koşulu şart.** `stopForeground(STOP_FOREGROUND_REMOVE)` ile
     * programatik kaldırma `deleteIntent`'i tetiklemiyor, ama durdurma ile kaydırmanın
     * yarıştığı bir anda gelen olay bildirimi diriltmemeli: durdurduktan sonra geri gelen
     * bir bildirim, düzeltilen hatanın aynadaki hali olurdu.
     */
    private fun restoreNotification() {
        if (!foregrounded) return
        Log.i(TAG, "bildirim kaydırıldı — geri kondu (durdurmanın tek yolu Durdur)")
        refreshNotification(EngineHolder.relay.last)
    }

    private fun goForeground() {
        val notification = notifications.build(EngineHolder.relay.last, sessionBytes())
        // minSdk 33: tipli üç argümanlı aşırı yükleme doğrudan çağrılabiliyor, androidx
        // sürümüne bağımlılık yok.
        startForeground(
            NotificationFactory.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        foregrounded = true
    }

    private fun refreshNotification(state: Map<String, Any?>?) {
        if (!foregrounded) return
        runCatching { notifications.notify(notifications.build(state, sessionBytes())) }
            .onFailure { Log.w(TAG, "bildirim tazelenemedi: ${it.message}") }
    }

    /** Oturum toplamı — bildirimin ikinci bilgisi. Motor yoksa satır yazılmıyor. */
    private fun sessionBytes(): Long? = EngineHolder.peek()?.sessionBytes()

    /**
     * Kullanıcı uygulamayı son kullanılanlardan kaydırdı.
     *
     * Manifestte `stopWithTask="false"`, yani servis yaşamaya devam ediyor ve tünel
     * kopmuyor — bu adımın istediği davranış. Satır yalnız logcat'te iz bırakmak için:
     * "görev silindi ama trafik devam ediyor" halini sonradan ayırt edebilmek lazım.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "görev son kullanılanlardan silindi — servis ve tünel yaşıyor")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tick)
        EngineHolder.relay.remove(stateListener)
        // Emniyet ağı: servis sistem tarafından düzgünce durdurulduysa (kill değil)
        // motoru ayakta bırakmak, ön plan koruması olmayan bir proxy demek olur — yani
        // düzeltilen hatanın geri gelmesi. Zaten durmuşsa motor bunu kendisi eliyor
        // (ProxcellEngine.running) — tekrar çağrı sahte hata satırı üretmiyor.
        EngineHolder.peek()?.stop()
        foregrounded = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Proxcell"
        private const val ACTION_START = "com.nibbl4.proxcell.action.START"
        private const val ACTION_STOP = "com.nibbl4.proxcell.action.STOP"
        private const val ACTION_NOTIFICATION_DISMISSED =
            "com.nibbl4.proxcell.action.NOTIFICATION_DISMISSED"

        /** Bildirimin ve kalıcı sayacın tazelenme aralığı. */
        private const val TICK_MS = 60_000L

        fun startIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java).setAction(ACTION_START)

        /** Bildirimdeki "Durdur" eyleminin ve köprünün durdurma yolunun hedefi. */
        fun stopIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java).setAction(ACTION_STOP)

        /** Bildirimin `deleteIntent`'i — kaydırma olayının geldiği yer. */
        fun dismissIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java)
                .setAction(ACTION_NOTIFICATION_DISMISSED)
    }
}
