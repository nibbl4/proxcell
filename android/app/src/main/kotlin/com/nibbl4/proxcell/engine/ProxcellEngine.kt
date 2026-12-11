package com.nibbl4.proxcell.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.net.CellularBinder
import com.nibbl4.proxcell.net.NioProxyServer
import com.nibbl4.proxcell.net.ProxyState
import com.nibbl4.proxcell.p2p.GroupSettings
import com.nibbl4.proxcell.p2p.P2pGroupManager
import com.nibbl4.proxcell.p2p.P2pState
import com.nibbl4.proxcell.p2p.ShutdownNotice
import com.nibbl4.proxcell.permission.BatteryExemption
import com.nibbl4.proxcell.power.BatteryDecision
import com.nibbl4.proxcell.power.BatteryPolicy
import com.nibbl4.proxcell.power.IdleDecision
import com.nibbl4.proxcell.power.IdleShutdownWatcher
import com.nibbl4.proxcell.power.PowerSettings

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

    /**
     * `BatteryExemption` ve `BatteryPolicy` için tutuluyor; `applicationContext`, yani
     * Activity sızdırmıyor ve motor ondan uzun yaşıyor.
     */
    private val appContext = context.applicationContext

    /** Grubun adı ve parolası — kalıcı, sahibi native taraf (bkz. [GroupSettings]). */
    private val settings = GroupSettings(context)

    /** Boşta kapanma ve pil eşikleri — kullanıcının ayarı (Aşama 4 / Adım 3). */
    private val power = PowerSettings(context)

    /** "Tünel ayakta olmalı" bayrağı — ölüm tespitinin tek kaynağı (§7 katman 3). */
    private val ledger = RunLedger(context)

    private val idleWatcher = IdleShutdownWatcher()

    private val battery = BatteryPolicy(context)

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
     * Hücresel ağ isteği dosyalandı mı.
     *
     * `false` olması "hücresel yok" demek değil — **isteğin hiç kaydedilemediği** (izin
     * ya da kota) hal. Sağlık kontrolü yalnız o halde yeniden deniyor; `isReady`'ye
     * bakıp her dakika `start()` çağırmak, uçak modunda gereksiz bir döngü olurdu.
     */
    @Volatile
    private var cellularFiled = false

    /** Sağlık kontrolünün kaç kez dinleyiciyi onardığı — `[health]` satırında `repair=`. */
    private var repairs = 0

    /** Son basılan `[health]` satırı; değişmediyse susuluyor (`[stats]` kalıbı). */
    private var lastHealthLine: String? = null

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
        // Bayrak soketlerden ÖNCE kalkıyor: arada öldürülürsek bile "çalışıyordum"
        // kaydı diskte duruyor ve ölüm tespit edilebiliyor.
        ledger.markRunning()
        // Politikalar sıfırdan: önceki oturumdan kalan sessizlik süresi ya da pil trendi
        // yeni oturumun ilk dakikasında tüneli kapatabilirdi.
        idleWatcher.reset(SystemClock.elapsedRealtime())
        battery.reset()
        repairs = 0
        lastHealthLine = null
        // Paralel tetikleniyor: radyo boştaysa hücresel ayağa kalkma saniyeler sürebiliyor,
        // ~345 ms'lik grup kurulumuyla eşzamanlı koşturmak o gecikmeyi tamamen gizler.
        cellularFiled = binder.start(::onCellularChanged)
        if (!cellularFiled) {
            Log.e(TAG, "hücresel ağ isteği dosyalanamadı — dış bağlantılar çalışmayacak")
        }
        p2p.start()
    }

    override fun stop() = shutdown(notice = null, exit = RunExit.USER)

    /**
     * Politika kapanması — grubu kaldırır **ve ekrandaki açıklamayı bırakır.**
     *
     * Boşta kapanma ile pil eşiğinin tek çıkış yolu. [abandon] kullanılamıyor: o grubu
     * kaldırmıyor ("hiç kurulmadı" varsayımı) ve burada grup **ayakta** — kaldırılmazsa
     * §7'nin en etkili optimizasyon kalemi hiç uygulanmamış olurdu.
     *
     * **`onSelfStop` bilerek çağrılmıyor.** Bu yolun tek çağıranı servisin tick'i, yani
     * servis zaten kendini kapatacağını biliyor; buradan geri çağırmak aynı işi iki
     * yerden tetiklemek ve tick'in yeniden kurulma yarışını açmak olurdu.
     */
    fun shutdownQuiet(notice: ShutdownNotice) = shutdown(
        notice = notice,
        exit = when (notice.code) {
            Channels.CloseCode.IDLE_SHUTDOWN -> RunExit.IDLE
            Channels.CloseCode.BATTERY_LOW -> RunExit.BATTERY
            else -> RunExit.USER
        },
    )

    /**
     * @param notice kapanmanın kullanıcıya gösterilecek gerekçesi; kullanıcı durdurduysa
     *   null. **`p2p.stop()`'a veriliyor, buradan yayınlanmıyor:** `removeGroup` asenkron
     *   ve `Idle`'ı kendi callback'inden basıyor, yani buradaki bir yayın saniyeler sonra
     *   sessizce ezilirdi.
     * @param exit [RunLedger]'a yazılan teşhis etiketi.
     */
    private fun shutdown(notice: ShutdownNotice?, exit: String) {
        // Zaten duruyorsa yalnız durumu tazele: ikinci bir p2p.stop() removeGroup'u
        // tekrar çağırıp sahte bir BUSY hatası basardı (bkz. [running]).
        if (!running) {
            publishCurrent()
            return
        }
        running = false
        // Bayrak iniyor: bundan sonraki açılışta "temiz durdum" okunacak. Ölüm tespiti
        // tam olarak bu satırın koşmamasıyla tanımlı.
        ledger.markStopped(exit)
        // Boştayken hücresel isteği tutulmuyor: §7, boşta bir requestNetwork(CELLULAR)
        // modemin uyumasını engelliyor.
        shutdownProxy()
        // Kalıcı sayaç diske: dakikada bir commit ediliyor, durdurmada son fark da yazılsın.
        usage.flush()
        p2p.stop(notice)
        binder.stop()
        cellularFiled = false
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

        // Pil **örneklenmiyor, okunuyor.** Örnekleme yalnız [tick]'te: histerezis ve
        // trend penceresi durum taşıyor, ekranın 2 saniyelik nabzından beslemek o
        // pencereyi anlamsız kılar ve uyarıyı dakikalar önce tetikletirdi.
        put(Channels.StateKey.BATTERY_LEVEL, battery.level)
        put(Channels.StateKey.BATTERY_CHARGING, battery.charging)
        put(Channels.StateKey.BATTERY_WARNING, battery.note(power.batteryWarnPercent))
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
        ledger.markStopped(RunExit.WIFI_TIMEOUT)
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
     * Servisin dakikalık tick'inin tek giriş noktası — Aşama 4 / Adım 2 ve 3'ün kalbi.
     *
     * Dört iş: kalıcı sayacı besle, ölüm tespitinin nabzını at, kendini denetle
     * (§7 savunma katmanı 4), ve güç politikalarını uygula.
     *
     * **Karar burada, eylem serviste.** Kapanma kararı döndürülüyor, uygulanmıyor:
     * bildirimin sahibi servis ve tick'in **yeniden kurulup kurulmayacağı** da orada
     * belirleniyor. Motor burada `shutdownQuiet` çağırsaydı servisin `run()` gövdesi
     * kapanmadan sonra tick'i yine kurar ve ölü servise bir tur daha atardı — Adım 0'da
     * cihazda yakalanan "çift durdurma" hatasının aynı sınıfı.
     *
     * **Zaman `elapsedRealtime`.** Tick `postDelayed` ile kuruluyor ve o `uptimeMillis`
     * tabanlı, yani derin uykuda geciyor: tick saymak yanlış ölçü. Fark almak eşiğin
     * **erken** ateşlemesini imkânsız kılıyor; geç ateşliyor ve muhasebe doğru kalıyor.
     */
    fun tick(): TickOutcome {
        pollUsage()
        ledger.heartbeat()
        if (!running) return TickOutcome()

        healthCheck()

        val warnPercent = power.batteryWarnPercent
        val idleMinutes = power.idleShutdownMinutes
        val batteryDecision = battery.sample(warnPercent, power.batteryStopPercent)
        val idleDecision =
            idleWatcher.sample(sessionBytes(), SystemClock.elapsedRealtime(), idleMinutes)
        logHealth(idleMinutes)

        // **Pil kapanması boşta kapanmasının önünde:** telefonun ölmesi, boşa yayın
        // yapan bir AP'den daha acil ve geri dönüşü yok.
        (batteryDecision as? BatteryDecision.Shutdown)?.let {
            val suffix = if (it.charging) " (şarjda ama pil düşüyor)" else ""
            Log.i(TAG, "[power] pil %${it.level} — kapanma eşiği, tünel kapatılıyor$suffix")
            return TickOutcome(
                notice = TickNotice(
                    "Proxcell — pil düşük",
                    "Pil %${it.level}'a düştü, tünel kapatıldı$suffix. " +
                        "Şarja takıp yeniden başlatabilirsin.",
                ),
                shutdown = ShutdownNotice(
                    "Pil %${it.level}'a düştüğü için kapandı.",
                    Channels.CloseCode.BATTERY_LOW,
                ),
            )
        }

        (idleDecision as? IdleDecision.Shutdown)?.let {
            Log.i(TAG, "[idle] ${it.thresholdMinutes} dk trafik yok — tünel kapatılıyor")
            return TickOutcome(
                notice = TickNotice(
                    "Proxcell — boşta kapandı",
                    "${it.thresholdMinutes} dakika trafik olmadığı için erişim noktası " +
                        "kapatıldı. Yeniden açmak için Başlat.",
                ),
                shutdown = ShutdownNotice(
                    "Boşta kaldığı için kapandı (${it.thresholdMinutes} dk trafik yok).",
                    Channels.CloseCode.IDLE_SHUTDOWN,
                ),
            )
        }

        // Kalıcı bildirime eklenecek satırlar; ikisi de normalde null, bildirim dar kalıyor.
        val notes = listOfNotNull(
            battery.note(warnPercent),
            idleWatcher.pendingNote(idleMinutes),
        )

        // Uyarı bildirimi (4603). Pil önce: ikisi aynı anda tetiklenirse daha acil olan
        // görünsün — tek id olduğu için ikincisi birincisini silerdi.
        val notice = when {
            batteryDecision is BatteryDecision.Warn -> TickNotice(
                "Proxcell — pil %${batteryDecision.level}",
                "Pil azalıyor. %${power.batteryStopPercent} seviyesinde tünel " +
                    "kendiliğinden kapanacak.",
            ).also { Log.i(TAG, "[power] pil uyarısı %${batteryDecision.level}") }

            idleDecision is IdleDecision.Warn -> TickNotice(
                "Proxcell — boşta kapanıyor",
                "Trafik yok. ${idleDecision.minutes} dakika içinde erişim noktası " +
                    "kapanacak; dizüstünde bir sayfa açmak bunu iptal eder.",
            ).also { Log.i(TAG, "[idle] kapanma uyarısı (quiet=${idleWatcher.quietMs / 1000}s)") }

            else -> null
        }

        // Bekleyen uyarı artık geçersiz: trafik geri geldi ya da pil eşiğin üstüne çıktı.
        // Kaldırılmazsa "2 dakika içinde kapanacak" bildirimi yanlış bilgi olarak asılı
        // kalırdı — teşhisin tersi.
        val cleared = notice == null &&
            (batteryDecision is BatteryDecision.Cleared || idleDecision is IdleDecision.Cleared)

        return TickOutcome(notes = notes, notice = notice, clearNotice = cleared)
    }

    /**
     * Kendini izleme — §7 savunma katmanı 4.
     *
     * Dört kontrol, biri onarımlı. Üçü motorun private işbirlikçilerine bakıyor; bunları
     * servise açmak kapsülü kırardı, o yüzden kontrol burada ve servis tek satır çağırıyor
     * (`ProxyForegroundService`'in "burada mantık yok, sahiplik var" sözleşmesi).
     *
     * **Grup:** `refreshGroupInfo()` sisteme gerçekten soruyor. Üst üste iki boş cevap
     * `Failed(CHANNEL_LOST)` yayınlıyor — o dal eskiden **hiçbir şey yayınlamıyordu** ve
     * grup altımızdan kalktığında ekran "Tünel hazır" demeye devam ediyordu.
     *
     * **Dinleyici:** tek gerçek onarım. [onProxyState] `Failed`'de `proxy`'yi null'lıyor
     * ve yeniden kurulum yalnız bir sonraki P2P olayına bağlı kalıyor — istemci girip
     * çıkmazsa o olay hiç gelmiyor, yani dinleyici kalıcı olarak ölü, grup ayakta,
     * kendi kendine düzelmiyor. Onarım ucuz ve yerel: süreç içi, yeni izin yok, yeni
     * thread yok, grubu yeniden kurmuyor. Reddedilen "yarım dirilme" ile aynı kategoride
     * değil — orada grup yoktu, burada grup **ayakta.**
     */
    private fun healthCheck() {
        val p2pState = p2p.currentState()
        if (p2pState is P2pState.Active) p2p.refreshGroupInfo()

        val address = (p2pState as? P2pState.Active)?.ownerAddress
        // Kurulum yarışına karşı: taze kurulmuş proxy'nin dinleyicisi birkaç yüz ms
        // gecikebiliyor ve o anda `proxyState` henüz Stopped — o hal onarım sebebi değil.
        // Onarılan iki hal: nesne hiç yok (Failed'de null'landı), ya da durum "açık"
        // diyor ama soket kapalı.
        val needsRepair = proxy == null ||
            proxyState is ProxyState.Failed ||
            (proxyState is ProxyState.Listening && !isProxyListening())
        if (address != null && needsRepair) {
            repairs++
            Log.i(TAG, "[health] onarım: proxy yeniden kuruluyor ($address) repair=$repairs")
            // Ölü nesneyi bırak: ensureProxy aynı adres için erken dönüyor, yani
            // temizlenmeden çağrılırsa onarım sessizce hiç olmazdı.
            shutdownProxy()
            ensureProxy(address)
        }

        // İsteğin hiç dosyalanamadığı hal (izin/kota) yeniden deneniyor. `isReady`'ye
        // bakmıyor: uçak modunda istek dosyalı ama ağ yok, o normal bir hal.
        if (!cellularFiled) {
            cellularFiled = binder.start(::onCellularChanged)
            if (cellularFiled) Log.i(TAG, "[health] hücresel ağ isteği yeniden dosyalandı")
        }
    }

    private fun isProxyListening(): Boolean = proxy?.isListening == true

    /**
     * `[health]` satırı — `[stats]` kalıbında: **değer değişmediyse susuyor.**
     *
     * Boşta logcat kirletmek Adım 4'ün 2 saatlik ölçümünün kendisini bozar (tampon dolar
     * ve geçmiş kaybolur). Karar satırları (`[idle]`, `[power]`, `onarım:`) bunun dışında,
     * onlar her zaman basılıyor.
     */
    private fun logHealth(idleMinutes: Int) {
        val p2pState = p2p.currentState()
        val group = p2pState.toMap()[Channels.StateKey.STATUS]
        val devices = (p2pState as? P2pState.Active)?.deviceCount ?: 0
        val quiet = if (idleMinutes <= 0) "off" else "${idleWatcher.quietMs / 1000}s"
        val line = "[health] group=$group dev=$devices" +
            " listener=${if (isProxyListening()) "ok" else "DOWN"}" +
            " cell=${binder.describe()}" +
            " exempt=${if (BatteryExemption.isExempt(appContext)) "yes" else "no"}" +
            " quiet=$quiet batt=${battery.describe()}"
        if (line == lastHealthLine) return
        lastHealthLine = line
        Log.i(TAG, line)
    }

    /**
     * Bu oturumda taşınan toplam bayt — bildirimin ikinci bilgisi.
     *
     * [currentState] yerine bunun olması, bildirimin tazelenmesi için durum haritası
     * kurulmasın diye: tazeleme dakikada bir **ve** her durum yayınında çalışıyor.
     */
    fun sessionBytes(): Long = usage.sessionUp + usage.sessionDown

    override fun settings(): Map<String, Any?> = settings.toMap()

    override fun powerSettings(): Map<String, Any?> = power.toMap()

    /**
     * Güç ayarlarını kaydeder — **grubu yeniden kurmuyor.**
     *
     * [saveSettings]'in tersi: orada yeni SSID ancak `createGroup` ile geçerli oluyor,
     * burada eşikler bir sonraki tikte okunuyor. Watcher'lar sıfırlanıyor çünkü eşik
     * değişti: 30 dakikadan 10'a inen kullanıcı, birikmiş 20 dakikalık sessizlikle
     * tünelin anında kapanmasını beklemez.
     */
    override fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int) {
        power.update(idleMinutes, warnPercent, stopPercent)
        idleWatcher.reset(SystemClock.elapsedRealtime())
        battery.reset()
        Log.i(
            TAG,
            "güç ayarı: boşta=${power.idleShutdownMinutes}dk " +
                "uyarı=%${power.batteryWarnPercent} kapanma=%${power.batteryStopPercent}",
        )
        publishCurrent()
    }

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
        ledger.markStopped(RunExit.DISPOSED)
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

/**
 * [ProxcellEngine.tick]'in cevabı — **karar, eylem değil.**
 *
 * Servis bunu okuyup bildirimi çiziyor ve gerekiyorsa kapanmayı uyguluyor. Eylemin
 * serviste olmasının sebebi [ProxcellEngine.tick] kdoc'unda: tick'in yeniden kurulup
 * kurulmayacağı orada belirleniyor.
 *
 * @param notes kalıcı bildirime eklenecek satırlar; normalde boş.
 * @param notice haber bildirimi (4603) — uyarı ya da kapanma açıklaması.
 * @param clearNotice bekleyen haber geçersizleşti, kaldırılmalı.
 * @param shutdown null değilse tünel kapatılacak; metin kullanıcıya gösterilecek.
 */
data class TickOutcome(
    val notes: List<String> = emptyList(),
    val notice: TickNotice? = null,
    val clearNotice: Boolean = false,
    val shutdown: ShutdownNotice? = null,
)

/** Haber bildiriminin başlığı ve gövdesi. */
data class TickNotice(val title: String, val text: String)
