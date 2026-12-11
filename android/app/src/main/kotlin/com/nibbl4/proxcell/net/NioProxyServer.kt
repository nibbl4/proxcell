package com.nibbl4.proxcell.net

import android.util.Log
import java.io.IOException
import java.net.BindException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Aşama 3'ün SOCKS5 sunucusu: **tek selector thread'i, bağlantı başına sıfır thread.**
 *
 * Yerine geçtiği şey: Aşama 2'nin `BlockingSocksServer`'ı bağlantı başına iki thread
 * açıyordu (yukarı ve aşağı yön). Ölçüldü (Adım 4a): 51 tünelde **91 thread**, ve tavan
 * 128 olduğu için tepe 256+ thread demekti. ARCHITECTURE.md §4.1 bu projeyi küçük RAM ayak izi
 * üzerine kuruyor — Android bellek sıkıştığında büyük süreci önce öldürüyor ve bu
 * mimaride uygulamanın ölmesi diğer bütün hatalardan yıkıcı (§7).
 *
 * **Tek kural: bu dosyada hiçbir çağrı bloklamaz.** Tek istisna DNS; `Network.getAllByName`
 * bloklayan bir API ve bu yüzden küçük bir havuzda ([dns]) koşuyor, sonucu görev kuyruğuna
 * bırakıyor. Selector thread'inde bloklamak bütün bağlantıları aynı anda durdurur.
 *
 * Sorumluluklar (hepsi Aşama 2'den taşındı, davranışları ölçülmüş):
 * - dinle + eş filtresi + bağlantı tavanı
 * - SOCKS5 el sıkışması ([Socks5Handshake], artık artımlı)
 * - hücresele mühürlü upstream ([CellularBinder.bindChannel]) + REP eşlemesi
 * - röle ([ConnectionRelay]) + geri baskı
 * - zaman aşımları: el sıkışma, çözümleme, connect, boşta
 * - sayaçlar ve `[stats]` satırı
 */
class NioProxyServer(
    /** Grubun sahibi adres — `P2pState.Active.ownerAddress`'ten gelir, hardcode değil. */
    val boundAddress: String,
    private val socksPort: Int,
    /**
     * HTTP proxy portu (Adım 3). SOCKS5'ten ayrı tutuluyor (§10'un "çift port" kararı):
     * logcat hangi protokolün konuştuğunu portla söylüyor ve istemci tarafında iki ayrı
     * alan dolduruluyor.
     */
    private val httpPort: Int,
    private val binder: CellularBinder,
    /**
     * Eşzamanlı canlı bağlantı tavanı — companion sabiti değil, **parametre**: Adım 4
     * ateş etmeyen yüksek bir değerle gerçek tepeyi ölçüp tavanı o ölçümden türetmişti.
     */
    private val maxConnections: Int,
    /** Sessiz bir tünelin toplanma eşiği. Gerekçe: [IDLE_TIMEOUT_MS]. */
    private val idleTimeoutMs: Long,
    /**
     * Loopback'ten (`127.0.0.1`) gelen bağlantıya da hizmet verilsin mi.
     *
     * Yalnızca `debuggable` derlemelerde açık. Sebebi ölçüm yolu: `adb forward tcp:1080
     * tcp:1080` ile MacBook kendi Wi-Fi'ında kalarak proxy'yi USB üzerinden test
     * edebiliyor — gruba katılmak laptop'u (ve coding oturumunu) internetsiz
     * bırakıyor. **Bu dal silinirse depodaki bütün ölçüm betikleri ölür.**
     */
    private val allowLoopback: Boolean,
    private val onState: (ProxyState) -> Unit,
) {

    /** 8080'in kendi sunduğu PAC ve kurulum sayfası; bir kez üretiliyor. */
    private val pages = SetupPages(boundAddress, httpPort, socksPort)

    /** Bir bağlantının ömrü. Faz değişimi her zaman selector thread'inde oluyor. */
    private enum class Phase { HANDSHAKE, RESOLVING, CONNECTING, RELAY, FLUSHING }

    /**
     * Hangi dinleyiciden geldi.
     *
     * Dinleyici anahtarının *attachment*'ı bu enum; bağlantı anahtarlarınınki [Conn].
     * Selector döngüsü ikisini tipe bakarak ayırıyor, yani iki port tek thread'den
     * sürülüyor — tavan, sayaçlar ve eş filtresi tek yerde kalıyor.
     */
    private enum class Protocol(val label: String) {
        SOCKS5("SOCKS5"),
        HTTP("HTTP"),
        ;

        fun newHandshake(pages: SetupPages): ProxyHandshake =
            if (this == SOCKS5) Socks5Handshake() else HttpProxyHandshake(pages)
    }

    /**
     * Tek istemci bağlantısının tüm durumu.
     *
     * Bloklayan sürümde bu durum bir thread'in çağrı yığınındaydı (`serve()`in yerel
     * değişkenleri). Selector'da yığın yok: aynı bilgi açıkça burada duruyor.
     */
    private class Conn(
        val id: Long,
        val peer: String,
        val client: SocketChannel,
        /** Tavan doluyken kabul edildi: el sıkışma okunup `REP 0x01` yazılacak. */
        val overCap: Boolean,
        /** El sıkışma için verilen süre — log satırında bu değer yazıyor. */
        val handshakeTimeoutMs: Int,
        /** Bağlantının geldiği dinleyicinin protokolü. */
        val handshake: ProxyHandshake,
    ) {
        /**
         * İstemciden okunan el sıkışma baytları. **Doldurma modunda.**
         *
         * Boyut protokolden geliyor: SOCKS5'te 512, HTTP'de 8 KiB. Tavan dolu bir SOCKS
         * bağlantısı HTTP'nin tamponunu ödemiyor.
         */
        private var inBufRef: ByteBuffer? = ByteBuffer.allocate(handshake.bufferSize)

        /**
         * İstemciye yazılacak kontrol baytları (ara cevap, ret). **Doldurma modunda.**
         *
         * Boyut protokolden geliyor ([ProxyHandshake.controlBufferSize]): SOCKS5'te 16
         * bayt, HTTP'de 1 KiB. Sabit 16 bayt, HTTP'nin ret cevabında taşıp süreci
         * öldürmüştü (Adım 3a, cihazda).
         */
        private var outBufRef: ByteBuffer? = ByteBuffer.allocate(handshake.controlBufferSize)

        val inBuf: ByteBuffer get() = inBufRef ?: released("inBuf")
        val outBuf: ByteBuffer get() = outBufRef ?: released("outBuf")

        /**
         * El sıkışma tamponlarını bırakır — **röle fazına girerken ve kapanışta.**
         *
         * Röle fazında bu iki tampona bir daha dokunulmuyor: `handle` yalnız
         * `relay.pump()` çağırıyor, artan baytlar rölenin tamponuna kopyalanmış ve kontrol
         * baytları da alınmış oluyor. Buna rağmen Adım 2'ye kadar bağlantı kapanana kadar
         * yaşıyorlardı, yani röle fazındaki her HTTP bağlantısı 32 KiB rölenin **üstüne**
         * 9 KiB ölü yük taşıyordu.
         *
         * **Ölçüldü (Adım 2, cihazda):** 120 eşzamanlı CONNECT tünelinde tepe Dalvik
         * tahsisi **8940 kB → 7848 kB**. Aradaki 1092 kB, aritmetiğin söylediği sayının
         * kendisi: 120 × 9 KiB = 1080 kB. SOCKS yolunda fark yok ve olmamalı — oradaki
         * el sıkışma tamponu 512 bayt.
         *
         * İki kez çağrılması zararsız: referanslar null'lanıyor. Bırakıldıktan sonra
         * [inBuf]/[outBuf]'a erişmek sessizce bozulmak yerine bağırıyor.
         */
        /**
         * Kontrol tamponunu hazır bir cevapla değiştirir ([ProxyHandshake.Step.Serve]).
         * Kurulum sayfası HTTP'nin 1 KiB kontrol tamponuna sığmıyor; büyütmek her
         * bağlantıya bedel yükler, bu yüzden yalnız bu bağlantı cevabın kendi baytını taşıyor.
         */
        fun replaceOut(bytes: ByteArray) {
            outBufRef = ByteBuffer.wrap(bytes).apply { position(limit()) }
        }

        fun releaseBuffers() {
            inBufRef = null
            outBufRef = null
        }

        /**
         * Bırakılmış tampona erişim — **sessizce bozulmak yerine bağırmak.**
         *
         * `IllegalStateException` selector thread'inde serbest kalmıyor: `handle`'ın
         * `RuntimeException` dalı yığın izini basıp **yalnız o bağlantıyı** kapatıyor
         * (§7 sertleştirmesi, Adım 3a).
         */
        private fun released(which: String): Nothing =
            error("[c$id] el sıkışma tamponu ($which) bırakıldıktan sonra kullanıldı (faz=$phase)")

        var phase = Phase.HANDSHAKE
        var deadline = 0L
        var target: ProxyTarget? = null
        var addresses: Array<InetAddress> = emptyArray()
        var addressIndex = 0
        var upstream: SocketChannel? = null
        var upstreamKey: SelectionKey? = null
        var relay: ConnectionRelay? = null
        var lastError: IOException? = null
        var closed = false

        lateinit var clientKey: SelectionKey
    }

    @Volatile
    private var running = false

    @Volatile
    private var selector: Selector? = null

    @Volatile
    private var socksListener: ServerSocketChannel? = null

    /** null olabilir: HTTP portu açılamazsa SOCKS5 ile devam ediliyor (bkz. [loop]). */
    @Volatile
    private var httpListener: ServerSocketChannel? = null

    private var thread: Thread? = null

    private val nextId = AtomicLong(0)

    /**
     * Açık bağlantılar, id → durum. **Yalnız selector thread'inden** dokunuluyor, o yüzden
     * düz `HashMap`. Aşama 2'de `ConcurrentHashMap` gerekiyordu çünkü süpürücü ayrı bir
     * thread'deydi; artık süpürme de bu thread'de.
     */
    private val conns = LinkedHashMap<Long, Conn>()

    /**
     * Dışarıdan gelen işler: DNS sonuçları, hücresel kayıp, durdurma.
     *
     * **Başka hiçbir thread kanala dokunmuyor.** Kayıtlı bir kanalı başka thread'den
     * kapatmak anahtarı iptal ediyor ve selector döngüsünde `CancelledKeyException`
     * yarışları üretiyor; görev kuyruğu o sınıf hataların kaynağını tamamen kapatıyor.
     */
    private val tasks = ConcurrentLinkedQueue<() -> Unit>()

    /**
     * DNS havuzu — **bu dosyadaki tek bloklayan iş.**
     *
     * `Network.getAllByName` bloklar ve asenkron karşılığı yok (`android.net.DnsResolver`
     * API 29'dan beri var ama ek yüzey ve yeni tuzak getiriyor; [CellularBinder.resolve]
     * zaten ölçülmüş kod). Dört thread'e kadar paralel çözümleme: bir sayfa onlarca
     * host'a gidiyor ve seri çözümleme gezinmeyi gözle görülür yavaşlatır.
     *
     * `allowCoreThreadTimeOut`: boşta thread'ler 30 sn'de ölüyor, yani boşta oturumda
     * havuz sıfır thread tutuyor (§7, uyanan thread sayısını artırmamak).
     */
    private val dns = ThreadPoolExecutor(
        DNS_THREADS, DNS_THREADS, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { runnable -> Thread(runnable, "proxcell-dns") }
        .apply { allowCoreThreadTimeOut(true) }

    /**
     * [boundAddress]'in /24 öneki, ctor'da bir kez.
     *
     * null ise eş filtresi hiçbir bağlantıya geçit vermez — fail-closed, çünkü dinleyici
     * wildcard'a bind ediliyor (bkz. [bind]) ve filtreyi açık bırakmak hücresel arayüzde
     * açık proxy demek.
     */
    private val groupPrefix: ByteArray? =
        runCatching { InetAddress.getByName(boundAddress) }.getOrNull()
            ?.let { if (it is Inet4Address) it.address.copyOf(3) else null }

    init {
        if (groupPrefix == null) {
            Log.e(TAG, "eş filtresi kurulamadı ($boundAddress) — hiçbir bağlantı hizmet almayacak")
        }
    }

    /** `getState` ile çekiliyor; `[stats]` satırını da besliyor. */
    val counters = TrafficCounters()

    /**
     * Dinleyici gerçekten açık mı — **sağlık kontrolünün üçüncü ayağı**
     * (ARCHITECTURE.md §7 savunma katmanı 4).
     *
     * `ProxyState.Listening` yayını "açıldı" diyor, "hâlâ açık" demiyor: yayın bir olay,
     * bu ise o anki gerçek. İkisinin ayrılabildiği somut bir hal var —
     * `ProxcellEngine.onProxyState` `Failed`'de `proxy` alanını null'lıyor ve yeniden
     * kurulum yalnız bir sonraki P2P olayına bağlı kalıyor; istemci girip çıkmazsa
     * dinleyici kalıcı olarak ölü, grup ayakta ve kendi kendine düzelmiyor. Sağlık
     * kontrolü bu soruyu dakikada bir sorup onarıyor.
     *
     * Yalnız SOCKS portuna bakıyor: HTTP portu tanım gereği opsiyonel (açılamazsa proxy
     * SOCKS5 ile çalışmaya devam ediyor), yani onun yokluğu bir arıza değil.
     * `ServerSocketChannel.isOpen` alan okuması, ücretsiz.
     */
    val isListening: Boolean get() = running && socksListener?.isOpen == true

    // ------------------------------------------------------------------ yaşam döngüsü

    fun start() {
        if (running) return
        running = true
        // Selector döngü thread'inden ÖNCE açılıyor: `stop()` ve `post()` başka
        // thread'lerden `wakeup()` çağırabilsin.
        selector = Selector.open()
        thread = Thread(::loop, "proxcell-net").also { it.start() }
    }

    /**
     * Durdurur. Dinleyici **senkron** kapanıyor, tüneller selector thread'inde.
     *
     * Dinleyicinin senkron kapanması şart: `ensureProxy()` grup adresi değiştiğinde hemen
     * yeni bir sunucu kuruyor ve aynı portta dinleyen iki soket `SO_REUSEADDR`'a rağmen
     * `EADDRINUSE` demek. Tünellerin kapanması için kısa bir `join` var ki kapanış
     * satırları (ve `[stats] bitti`) motor devam etmeden önce düşsün — ölçüm betikleri
     * bu satırları okuyor.
     */
    fun stop() {
        if (!running) return
        running = false
        runCatching { socksListener?.close() }
        runCatching { httpListener?.close() }
        socksListener = null
        httpListener = null
        selector?.wakeup()
        runCatching { thread?.join(STOP_JOIN_MS) }
        thread = null
        onState(ProxyState.Stopped)
    }

    /**
     * Hücresel ağ kayboldu: açık tünellerin hepsi kapatılıyor.
     *
     * **Neden proxy'nin işi (Aşama 3 / Adım 1'de taşındı).** Aşama 2'de bu işi
     * `CellularBinder.onLost` yapıyordu: açık `Socket`'leri kendi kaydından kapatıyordu.
     * Selector'da soketlerin sahibi tek thread; `ConnectivityService`'in thread'inden
     * kanal kapatmak iptal edilmiş anahtar yarışları üretir. Bu yüzden iş kuyruğa
     * konuyor, sahibi kendi turunda kapatıyor.
     *
     * Niye kapatmak zorundayız: yıkılan bir [android.net.Network]'e bağlı soket RST
     * almıyor, kernel TCP timeout'una kadar asılı kalıyor. Laptop'ta sonsuz spinner —
     * §7'nin "sessiz başarısızlık"ı birebir. T1 ölçümünde röle 3 ms'de kapanmıştı.
     */
    fun onCellularLost() {
        post {
            val doomed = conns.values.filter { it.upstream != null }
            if (doomed.isEmpty()) return@post
            Log.i(TAG, "${doomed.size} tünel kapatılıyor (hücresel ağ kayboldu)")
            doomed.forEach { closeConn(it, "hücresel ağ kayboldu") }
        }
    }

    private fun post(task: () -> Unit) {
        tasks.add(task)
        selector?.wakeup()
    }

    // ------------------------------------------------------------------ selector döngüsü

    private fun loop() {
        val selector = this.selector ?: return
        val socks = try {
            bind(selector, socksPort, Protocol.SOCKS5)
        } catch (e: IOException) {
            Log.e(TAG, "dinleyici açılamadı: ${e.javaClass.simpleName}: ${e.message}")
            running = false
            onState(ProxyState.Failed(e.message ?: "dinleyici açılamadı"))
            runCatching { selector.close() }
            dns.shutdownNow()
            return
        }
        socksListener = socks

        // HTTP portu **ölümcül değil.** 8080'i tutan yabancı bir uygulama yüzünden
        // çalışan SOCKS5 tünelini öldürmek yanlış olurdu; ama sessizce yarım çalışmak da
        // §7'ye aykırı — durum ekrana ve bildirime çıkıyor (httpPort null).
        val http = try {
            bind(selector, httpPort, Protocol.HTTP)
        } catch (e: IOException) {
            Log.w(TAG, "HTTP portu açılamadı ($httpPort): ${e.message} — SOCKS5 ile devam")
            null
        }
        httpListener = http

        Log.i(
            TAG,
            "dinliyor: SOCKS5 $boundAddress:$socksPort" +
                (if (http != null) " + HTTP $boundAddress:$httpPort" else " (HTTP portu yok)") +
                " (tavan $maxConnections," +
                " boşta ${idleTimeoutMs / 1000}s${if (allowLoopback) ", loopback açık" else ""})",
        )
        onState(ProxyState.Listening(boundAddress, socksPort, http?.let { httpPort }))

        var lastTick = System.currentTimeMillis()
        var acceptFailures = 0
        var statsLine: String? = null

        while (running) {
            try {
                selector.select(TICK_MS)
            } catch (e: IOException) {
                Log.e(TAG, "select hatası: ${e.javaClass.simpleName}: ${e.message}")
                break
            }
            if (!running) break

            // Kuyruk anahtarlardan ÖNCE: hücresel kaybında bu turda kapanacak bir
            // bağlantıya veri taşımaya çalışmanın anlamı yok.
            drainTasks()

            val keys = selector.selectedKeys().iterator()
            while (keys.hasNext()) {
                val key = keys.next()
                keys.remove()
                if (!key.isValid) continue
                val attachment = key.attachment()
                if (attachment is Conn) {
                    handle(key, attachment)
                } else {
                    // Dinleyici anahtarı; attachment hangi protokol olduğunu söylüyor.
                    acceptFailures = acceptReady(
                        key.channel() as ServerSocketChannel,
                        attachment as Protocol,
                        acceptFailures,
                    )
                    if (!running) break
                }
            }

            val now = System.currentTimeMillis()
            if (now - lastTick >= TICK_MS) {
                lastTick = now
                // Süpürme ve istatistik aynı tikte: ayrı bir thread (Aşama 2'nin
                // `proxcell-stats`'ı) artık yok. Boşta tünel için saniye hassasiyeti
                // anlamsız, uyanan thread sayısını artırmamak ise §7'nin pil disiplini.
                sweep(now)
                statsLine = logStats(statsLine)
            }
        }

        teardown(selector)
    }

    private fun drainTasks() {
        while (true) {
            val task = tasks.poll() ?: return
            runCatching { task() }
                .onFailure { Log.e(TAG, "kuyruk görevi patladı: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    /**
     * Kabul edilebilecek her bağlantıyı alır.
     *
     * Hata toleransı Aşama 2'den taşındı ve gerekçesi aynı: her `IOException`'da döngüyü
     * kırmak, kaynak tükenmesinde (EMFILE → "Too many open files" — yani tam olarak
     * tavanın karşılamaya çalıştığı durum) proxy'yi kalıcı ve sessizce öldürüyordu.
     * §7'nin "sessiz başarısızlık"ı birebir.
     */
    private fun acceptReady(
        server: ServerSocketChannel,
        protocol: Protocol,
        failures: Int,
    ): Int {
        var count = failures
        while (true) {
            val channel = try {
                server.accept() ?: return 0
            } catch (e: IOException) {
                if (!running || !server.isOpen) return count
                count++
                Log.w(TAG, "accept hatası ($count/$ACCEPT_FAIL_LIMIT): ${e.javaClass.simpleName}: ${e.message}")
                if (count >= ACCEPT_FAIL_LIMIT) {
                    running = false
                    onState(ProxyState.Failed("accept üst üste $ACCEPT_FAIL_LIMIT kez başarısız: ${e.message}"))
                    return count
                }
                // Tight loop'a dönmesin: kaynak boşalması zaman alıyor. Döngünün tek
                // bloklayan satırı ve yalnız bu patolojik yolda.
                runCatching { Thread.sleep(ACCEPT_BACKOFF_MS) }
                return count
            }
            setup(channel, protocol)
        }
    }

    /**
     * Yeni bağlantıyı kaydeder. **Eş filtresi ve tavan burada**, tek yerde.
     *
     * Sayılan şey "röle yapan" değil "kabul edilmiş ve henüz kapanmamış": el sıkışma
     * penceresi de tavana dahil, yoksa eşzamanlı yüzlerce el sıkışma tavandan sızar.
     */
    private fun setup(channel: SocketChannel, protocol: Protocol) {
        val id = nextId.incrementAndGet()
        val address = runCatching { channel.socket().inetAddress }.getOrNull()
        val peer = "${address?.hostAddress}:${runCatching { channel.socket().port }.getOrDefault(0)}"

        // Wildcard dinlendiği için (bkz. bind) grup dışından gelen bağlantılar da kabul
        // edilebiliyor. Hizmet yalnızca P2P alt ağına verilir.
        if (!isGroupClient(address)) {
            counters.rejectedForeign.incrementAndGet()
            Log.w(TAG, "[c$id] $peer grup dışından — reddedildi")
            runCatching { channel.close() }
            return
        }

        val live = counters.live.incrementAndGet()
        counters.peakLive.updateAndGet { max(it, live) }
        val overCap = live > maxConnections
        if (overCap) counters.rejectedCap.incrementAndGet()

        // Tavan dolu bağlantı röle açmayacak; konuşmayan bir istemci için slot tutmanın
        // anlamı yok, o yüzden süre normalin beşte biri.
        val timeout = if (overCap) REJECT_TIMEOUT_MS else HANDSHAKE_TIMEOUT_MS
        val conn = Conn(id, peer, channel, overCap, timeout, protocol.newHandshake(pages))
        conn.deadline = System.currentTimeMillis() + timeout
        conns[id] = conn

        try {
            channel.configureBlocking(false)
            runCatching { channel.socket().tcpNoDelay = true }
            conn.clientKey = channel.register(selector, SelectionKey.OP_READ, conn)
        } catch (e: IOException) {
            closeConn(conn, "kayıt başarısız: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun handle(key: SelectionKey, conn: Conn) {
        if (conn.closed) return
        try {
            when (conn.phase) {
                Phase.RELAY -> {
                    val relay = conn.relay ?: return
                    relay.pump(key)
                    if (relay.finished) closeConn(conn)
                }

                Phase.HANDSHAKE -> {
                    if (key.isWritable) flush(conn)
                    if (key.isValid && key.isReadable) readHandshake(conn)
                    if (!conn.closed && conn.phase == Phase.HANDSHAKE) interest(conn)
                }

                Phase.CONNECTING -> if (key === conn.upstreamKey && key.isConnectable) {
                    finishConnect(conn)
                }

                // Çözümleme sürerken istemciden okumuyoruz: el sıkışma tamponunun
                // kapasitesini aşacak kadar pipeline'lanmış bayt gelebilir ve sayacak
                // yerimiz yok. Kalan kontrol baytı varsa yalnız onu yazıyoruz.
                Phase.RESOLVING -> if (key.isWritable) flush(conn)

                Phase.FLUSHING -> if (key.isWritable && flush(conn)) closeConn(conn)
            }
        } catch (e: IOException) {
            closeConn(conn, "IO hatası: ${e.javaClass.simpleName}: ${e.message}")
        } catch (e: CancelledKeyException) {
            closeConn(conn)
        } catch (e: RuntimeException) {
            // §7: "uygulamanın ölmesi diğer bütün hatalardan yıkıcı." Selector thread'inde
            // yakalanmamış bir istisna **bütün süreci** öldürüyor, yani tek bozuk
            // bağlantı bağlı dizüstünün internetini kesiyor. Adım 3a'da tam olarak bu
            // oldu (16 baytlık kontrol tamponu HTTP ret cevabında taştı).
            //
            // Hata yutulmuyor: tam yığın izi basılıyor ve yalnız o bağlantı kapanıyor.
            Log.e(TAG, "[c${conn.id}] beklenmedik hata — bağlantı kapatılıyor", e)
            closeConn(conn, "beklenmedik hata: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ el sıkışma

    @Throws(IOException::class)
    private fun readHandshake(conn: Conn) {
        val n = conn.client.read(conn.inBuf)
        if (n < 0) {
            // Aşama 2'nin `EOFException` dalı. Adım 2b'de bedavaya doğrulanmıştı:
            // `curl -x socks5://` (h yok) proxy'ye bağlanıp yerel çözümlemede patlıyor.
            Log.w(TAG, "[c${conn.id}] istemci el sıkışma ortasında kapattı")
            closeConn(conn)
            return
        }
        if (n == 0) return
        parse(conn)
    }

    private fun parse(conn: Conn) {
        conn.inBuf.flip()
        try {
            loop@ while (true) {
                when (val step = conn.handshake.feed(conn.inBuf)) {
                    is ProxyHandshake.Step.NeedMore -> break@loop

                    // Yöntem cevabı yazılıp ayrıştırmaya devam: istemci selamı ve isteği
                    // aynı TCP segmentinde gönderebiliyor (curl tam bunu yapıyor).
                    is ProxyHandshake.Step.Write -> queue(conn, step.bytes)

                    is ProxyHandshake.Step.Reject -> {
                        if (step.rep >= 0) {
                            Log.w(TAG, "[c${conn.id}] reddedildi (REP ${hex(step.rep)}): ${step.message}")
                        } else {
                            // Protokolü bilmiyoruz; SOCKS5 cevabı yazmak istemciyi daha
                            // da şaşırtır.
                            Log.w(TAG, "[c${conn.id}] cevapsız kapatıldı: ${step.message}")
                        }
                        reject(conn, step.rep, step.preface)
                        break@loop
                    }

                    is ProxyHandshake.Step.Serve -> {
                        Log.i(TAG, "[c${conn.id}] ${step.message}")
                        conn.replaceOut(step.bytes)
                        flushThenClose(conn)
                        break@loop
                    }

                    is ProxyHandshake.Step.Ready -> {
                        onTarget(conn, step.target)
                        break@loop
                    }
                }
            }
        } finally {
            // Artan baytlar (pipeline'lanmış TLS ClientHello) tamponda kalıyor; tünel
            // kurulunca röleye devredilecek.
            if (!conn.closed) conn.inBuf.compact()
        }
    }

    private fun onTarget(conn: Conn, target: ProxyTarget) {
        conn.target = target
        conn.handshake.lastWarning?.let { Log.w(TAG, "[c${conn.id}] $it") }

        if (conn.overCap) {
            // Sessizce kapatmak daha ucuz olurdu ama tavanın ateş ettiği an, teşhise en
            // çok ihtiyaç duyulan andır: curl'ün "proxy el sıkışma ortasında kapattı"
            // teşhisi hiçbir şey söylemez, `REP 0x01` hatanın adını verir.
            Log.w(TAG, "[c${conn.id}] ${conn.peer} tavan dolu ($maxConnections) — REP 0x01")
            reject(conn, Rep.GENERAL_FAILURE, null)
            return
        }

        val literal = target.literal
        if (literal != null) {
            // IP literal: DNS'e hiç gitmiyoruz.
            connect(conn, arrayOf(literal))
            return
        }

        conn.phase = Phase.RESOLVING
        conn.deadline = System.currentTimeMillis() + DNS_TIMEOUT_MS
        interest(conn)
        val host = target.host!!
        val submitted = runCatching {
            dns.execute {
                // Domain geldiyse çözümleme de hücresel resolver'da: `InetAddress.getByName`
                // varsayılan ağın resolver'ını kullanırdı ve P2P grubu ayaktayken ya asılır
                // ya `UnknownHostException` atardı.
                val result = runCatching { binder.resolve(host) }
                post { if (!conn.closed && conn.phase == Phase.RESOLVING) resolved(conn, result) }
            }
        }.isSuccess
        if (!submitted) {
            Log.w(TAG, "[c${conn.id}] reddedildi (REP 0x01): DNS havuzu kapalı")
            reject(conn, Rep.GENERAL_FAILURE, null)
        }
    }

    private fun resolved(conn: Conn, result: Result<Array<InetAddress>>) {
        result.fold(
            onSuccess = { connect(conn, it) },
            onFailure = { error ->
                val (rep, message) = when (error) {
                    is NoCellularException ->
                        Rep.NETWORK_UNREACHABLE to "hücresel ağ yok (DNS)"

                    is UnknownHostException ->
                        // Ölçüldü (Aşama 2 / Adım 5): hücresel yeni geldiğinde `network`
                        // dolu ama DNS henüz çalışmıyor — `svc data disable` sonrası
                        // sistem 1-3 sn'de yeni PDN kaldırıyor ve o pencerede her hostname
                        // `UnknownHostException` alıyor. "Çözümlenemedi" demek dürüst ama
                        // yanlış teşhis: hedef değil ağ henüz hazır değil.
                        if (binder.readyForMs() < DNS_WARMUP_MS) {
                            Rep.NETWORK_UNREACHABLE to
                                "hücresel yeni geldi, DNS henüz hazır değil (${binder.readyForMs()} ms)"
                        } else {
                            // RFC 1928'de "DNS başarısız" diye bir REP yok; host
                            // unreachable en yakını.
                            Rep.HOST_UNREACHABLE to
                                "çözümlenemedi: ${conn.target?.host}"
                        }

                    else ->
                        Rep.GENERAL_FAILURE to "DNS hatası: ${error.message}"
                }
                Log.w(TAG, "[c${conn.id}] reddedildi (REP ${hex(rep)}): $message")
                reject(conn, rep, null)
            },
        )
    }

    // ------------------------------------------------------------------ upstream

    private fun connect(conn: Conn, addresses: Array<InetAddress>) {
        conn.addresses = addresses
        conn.addressIndex = 0
        conn.phase = Phase.CONNECTING
        interest(conn)
        tryNextAddress(conn)
    }

    /**
     * Sıradaki adrese **hücresel ağa mühürlü** bir kanal açar — projenin bütün sebebi
     * (ARCHITECTURE.md §4.4).
     *
     * Adreslerin hepsi sırayla denenir: hücresel sıklıkla IPv6-only (464XLAT), sadece ilk
     * adrese bağlanmak bazı hedeflerde aralıklı hata verir ve proxy hatası gibi görünür.
     *
     * Sıra her zaman **bind → connect**: `Network.bindSocket` soketin bağlanmamış olmasını
     * şart koşuyor.
     */
    private fun tryNextAddress(conn: Conn) {
        val target = conn.target ?: return
        while (conn.addressIndex < conn.addresses.size) {
            val address = conn.addresses[conn.addressIndex++]
            var channel: SocketChannel? = null
            try {
                val ch = SocketChannel.open()
                channel = ch
                ch.configureBlocking(false)
                binder.bindChannel(ch)
                runCatching { ch.socket().tcpNoDelay = true }
                conn.upstream = ch
                conn.deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS
                if (ch.connect(InetSocketAddress(address, target.port))) {
                    // Hemen tamamlandı (yerel/önbellekli yol). `OP_CONNECT`'in bu durumda
                    // haber verileceği garanti değil; tünel kurulumunu kuyruğa koyuyoruz
                    // ki ayrıştırıcının içinden yeniden girilmesin.
                    conn.upstreamKey = ch.register(selector, 0, conn)
                    post { if (!conn.closed) connected(conn) }
                } else {
                    conn.upstreamKey = ch.register(selector, SelectionKey.OP_CONNECT, conn)
                }
                return
            } catch (e: IOException) {
                channel?.let { runCatching { it.close() } }
                conn.upstream = null
                conn.upstreamKey = null
                conn.lastError = e
            }
        }
        rejectUpstream(conn, conn.lastError)
    }

    private fun finishConnect(conn: Conn) {
        val channel = conn.upstream ?: return
        try {
            if (!channel.finishConnect()) return
        } catch (e: IOException) {
            runCatching { channel.close() }
            conn.upstream = null
            conn.upstreamKey = null
            conn.lastError = e
            tryNextAddress(conn)
            return
        }
        connected(conn)
    }

    private fun connected(conn: Conn) {
        val channel = conn.upstream ?: return
        val upstreamKey = conn.upstreamKey ?: return
        val target = conn.target ?: return

        // Henüz yazılmamış kontrol baytı (yöntem cevabı) varsa REP'ten ÖNCE gidiyor:
        // ikisi de tek tampondan çıkınca sıra garantili.
        conn.outBuf.flip()
        val control = ByteArray(conn.outBuf.remaining())
        conn.outBuf.get(control)
        conn.outBuf.clear()

        conn.inBuf.flip()
        val relay = ConnectionRelay(
            id = conn.id,
            label = target.label,
            client = conn.client,
            clientKey = conn.clientKey,
            upstream = channel,
            upstreamKey = upstreamKey,
            counters = counters,
            pending = conn.inBuf,
            // Düz HTTP'de yeniden yazılmış istek başlığı upstream'e, artan baytlardan
            // (gövde) ÖNCE gitmeli. SOCKS5 ve CONNECT'te boş.
            upstreamPrefix = conn.handshake.upstreamPrefix(),
            prefix = control + conn.handshake.replySuccess(),
        )
        conn.relay = relay
        conn.phase = Phase.RELAY
        // El sıkışma tamponları artık ölü yük: artan baytlar yukarıda rölenin tamponuna
        // kopyalandı, kontrol baytları `control`a alındı. Röle fazında ikisine de
        // dokunulmuyor, o yüzden kapanış beklenmeden bırakılıyorlar (Adım 2).
        conn.releaseBuffers()
        Log.i(TAG, "[c${conn.id}] ${conn.peer} → ${target.label} açıldı (${binder.interfaceName ?: "?"})")
        relay.updateInterest()
    }

    private fun rejectUpstream(conn: Conn, error: IOException?) {
        val label = conn.target?.label ?: "?"
        val (rep, message) = when (error) {
            is NoCellularException -> Rep.NETWORK_UNREACHABLE to "hücresel ağ yok"
            is ConnectException -> Rep.CONNECTION_REFUSED to "reddedildi: $label"
            is NoRouteToHostException -> Rep.NETWORK_UNREACHABLE to "rota yok: $label"
            null -> Rep.GENERAL_FAILURE to "bağlanılacak adres yok: $label"
            else -> Rep.GENERAL_FAILURE to "${error.javaClass.simpleName}: ${error.message}"
        }
        Log.w(TAG, "[c${conn.id}] reddedildi (REP ${hex(rep)}): $message")
        reject(conn, rep, null)
    }

    // ------------------------------------------------------------------ yazma / ret

    /** Kontrol baytlarını kuyruğa koyar ve hemen yazmayı dener. */
    private fun queue(conn: Conn, bytes: ByteArray) {
        conn.outBuf.put(bytes)
        runCatching { flush(conn) }
    }

    /** @return tampon tamamen boşaldıysa true. */
    @Throws(IOException::class)
    private fun flush(conn: Conn): Boolean {
        if (conn.outBuf.position() == 0) return true
        conn.outBuf.flip()
        try {
            conn.client.write(conn.outBuf)
        } finally {
            conn.outBuf.compact()
        }
        return conn.outBuf.position() == 0
    }

    /**
     * Reddi yazar ve **tampon boşaldıktan sonra** kapatır.
     *
     * Adım 2b'nin kuralı: "cevap vermeden asla kapatma." Selector'da bu kural bir adım
     * daha ileri gidiyor — yazma kısmi tamamlanabildiği için kapanış da ertelenmek
     * zorunda, yoksa REP kodu soketle birlikte kaybolur.
     */
    private fun reject(conn: Conn, rep: Int, preface: ByteArray?) {
        preface?.let { queue(conn, it) }
        if (rep >= 0) queue(conn, conn.handshake.reply(rep))
        flushThenClose(conn)
    }

    private fun flushThenClose(conn: Conn) {
        conn.phase = Phase.FLUSHING
        conn.deadline = System.currentTimeMillis() + FLUSH_TIMEOUT_MS
        val drained = runCatching { flush(conn) }.getOrDefault(true)
        if (drained) closeConn(conn) else interest(conn)
    }

    /** Röle dışı fazlarda ilgi maskesi. Röle fazında [ConnectionRelay.updateInterest]. */
    private fun interest(conn: Conn) {
        val key = conn.clientKey
        if (!key.isValid) return
        var ops = 0
        if (conn.outBuf.position() > 0) ops = ops or SelectionKey.OP_WRITE
        if (conn.phase == Phase.HANDSHAKE) ops = ops or SelectionKey.OP_READ
        runCatching { key.interestOps(ops) }
    }

    // ------------------------------------------------------------------ kapanış / tik

    /**
     * Bağlantıyı kapatır — **`live` sayacının düştüğü tek yer.**
     *
     * @param reason log satırına yazılacak sebep; çağıran zaten logladıysa null.
     */
    private fun closeConn(conn: Conn, reason: String? = null, idle: Boolean = false) {
        if (conn.closed) return
        conn.closed = true
        conns.remove(conn.id)
        val relay = conn.relay
        if (relay != null) {
            relay.close(reason, idle)
        } else {
            if (reason != null) Log.w(TAG, "[c${conn.id}] $reason")
            runCatching { conn.client.close() }
            conn.upstream?.let { runCatching { it.close() } }
        }
        // Röle fazına hiç girmemiş bağlantının (el sıkışma, çözümleme, FLUSHING)
        // tamponları hâlâ elinde. Röle fazına girenlerde bu çağrı zararsız.
        conn.releaseBuffers()
        counters.live.decrementAndGet()
    }

    /**
     * Zaman aşımları ve boşta süpürücüsü — 5 sn'lik tikte.
     *
     * Granülasyon Adım 0'da ölçülüp kabul edildi ("eşik + 0-5 sn"). Bloklayan sürümde el
     * sıkışma zaman aşımı `soTimeout` ile **okuma başına** 10 sn idi, yani damla damla
     * gönderen bir istemci slotu süresiz tutabilirdi; burada süre **el sıkışmanın tamamı**
     * için ve tikin çözünürlüğü kadar sapıyor (ölçülen 10 007 ms yerine 10-15 sn).
     */
    private fun sweep(now: Long) {
        if (conns.isEmpty()) return
        for (conn in conns.values.toList()) {
            if (conn.closed) continue
            when (conn.phase) {
                Phase.RELAY -> {
                    val idle = conn.relay?.idleMs(now) ?: 0
                    if (idle >= idleTimeoutMs) closeConn(conn, "boşta ${idle / 1000}s", idle = true)
                }

                Phase.HANDSHAKE -> if (now > conn.deadline) {
                    // Ne istediğini bilmiyoruz, yazacak anlamlı REP yok.
                    Log.w(TAG, "[c${conn.id}] el sıkışma zaman aşımı (${conn.handshakeTimeoutMs} ms)")
                    closeConn(conn)
                }

                Phase.RESOLVING -> if (now > conn.deadline) {
                    Log.w(TAG, "[c${conn.id}] reddedildi (REP 0x04): çözümleme zaman aşımı: ${conn.target?.host}")
                    reject(conn, Rep.HOST_UNREACHABLE, null)
                }

                Phase.CONNECTING -> if (now > conn.deadline) {
                    // REP 0x06 (TTL expired) YANLIŞ — bağlantı zaman aşımı TTL'le ilgili değil.
                    Log.w(TAG, "[c${conn.id}] reddedildi (REP 0x04): connect zaman aşımı: ${conn.target?.label}")
                    reject(conn, Rep.HOST_UNREACHABLE, null)
                }

                Phase.FLUSHING -> if (now > conn.deadline) closeConn(conn)
            }
        }
    }

    /** Değer değişmediyse susuyor: boşta logcat kirletmek ölçümün kendisini bozar. */
    private fun logStats(previous: String?): String? {
        val line = "[stats] live=${counters.live.get()} peak=${counters.peakLive.get()}" +
            " relaying=${counters.relaying.get()} total=${counters.total.get()}" +
            " up=${counters.bytesUp.get()} down=${counters.bytesDown.get()}" +
            " redCap=${counters.rejectedCap.get()} redForeign=${counters.rejectedForeign.get()}" +
            " closedIdle=${counters.closedIdle.get()}"
        if (line == previous) return previous
        Log.i(TAG, line)
        return line
    }

    private fun teardown(selector: Selector) {
        val doomed = conns.values.toList()
        conns.clear()
        val tunnels = doomed.count { it.phase == Phase.RELAY }
        if (tunnels > 0) Log.i(TAG, "$tunnels tünel kapatılıyor (proxy durduruldu)")
        // Haritadaki bağlantılar tanım gereği açık (closeConn kapatırken siliyor).
        doomed.forEach { conn ->
            closeConn(conn, if (conn.phase == Phase.RELAY) "proxy durduruldu" else null)
        }
        runCatching { socksListener?.close() }
        runCatching { httpListener?.close() }
        runCatching { selector.close() }
        dns.shutdownNow()
        // Son satır her zaman basılır: oturumun tepe değeri betiğin özetinin kaynağı.
        Log.i(
            TAG,
            "[stats] bitti: peak=${counters.peakLive.get()} total=${counters.total.get()}" +
                " live=${counters.live.get()} redCap=${counters.rejectedCap.get()}" +
                " closedIdle=${counters.closedIdle.get()}",
        )
        Log.i(TAG, "dinleyici kapandı")
    }

    // ------------------------------------------------------------------ yardımcılar

    /**
     * İstemci P2P grubunun alt ağından mı geliyor.
     *
     * Android'in P2P DHCP'si her zaman [boundAddress]'in /24'ünden dağıtıyor
     * (ölçüldü: sahip `192.168.49.1`, istemci `192.168.49.201`).
     */
    private fun isGroupClient(peer: InetAddress?): Boolean {
        if (peer == null) return false
        // Ölçüm yolu (yalnız debuggable): adb forward ile gelen bağlantı telefonun kendi
        // loopback'inden görünüyor. Dışarıdan erişilemez — adb'si olan biri zaten cihazda.
        if (allowLoopback && peer.isLoopbackAddress) return true
        val prefix = groupPrefix ?: return false
        if (peer !is Inet4Address) return false
        val a = peer.address
        return a[0] == prefix[0] && a[1] == prefix[1] && a[2] == prefix[2]
    }

    /**
     * **Neden wildcard'a bind ediliyor — ölçüme dayalı, stil tercihi değil.**
     *
     * İlk tasarım [boundAddress]'e (`192.168.49.1`) açıkça bind ediyordu; niyet,
     * dinleyicinin hücresel arayüzde görünmemesiydi. Cihazda çalışmadı
     * (01.10, test device / Android 16):
     *
     * - Mac gruba bağlıyken ping 4/4 geçiyordu (ort. 18 ms), yani L3 yolu sağlamdı.
     * - `192.168.49.1:1080`'e gelen TCP SYN'i hiç `accept()` tetiklemiyordu.
     * - Aynı anda, aynı arayüzde, sistem/shell UID'siyle açılmış dinleyiciler
     *   (`192.168.49.1:53`, `:9999` AF_INET ve `*:9997` çift yığınlı) **cevap veriyordu**.
     * - Aynı uygulama wildcard'a bind edilince **çalıştı**.
     *
     * Kalan tek fark uygulama UID'si: app soketleri Android'in ağ başına `fwmark`'ıyla
     * işaretleniyor ve belirli bir adrese bind edilmiş app soketinin cevabı P2P arayüzü
     * yerine uygulamanın varsayılan ağına çıkıyor. §4.4'ün aynadaki görüntüsü.
     *
     * **Güvenlik:** wildcard hücresel arayüzde de dinlemek demek. Ölçüldü: hücresel IPv4
     * CGNAT arkasında, dışarıdan zaman aşımına uğruyor. Bu yüzden [isGroupClient] ile
     * accept anında eş filtresi var.
     *
     * Ayrıca: `WifiP2pInfo.groupOwnerAddress`, adres `p2p-wlan0-0` üzerinde gerçekten
     * yapılandırılmadan önce raporlanabiliyor; o aralıkta bind `BindException: Cannot
     * assign requested address` ile düşer — retry bunun için.
     */
    @Throws(IOException::class)
    private fun bind(selector: Selector, port: Int, protocol: Protocol): ServerSocketChannel {
        var last: IOException? = null
        repeat(BIND_ATTEMPTS) { attempt ->
            val channel = ServerSocketChannel.open()
            try {
                channel.configureBlocking(false)
                // Grubu yeniden kurmak eski dinleyicinin portunu TIME_WAIT'te bırakıyor;
                // bu olmadan ikinci başlatma "Address already in use" ile düşer.
                channel.socket().reuseAddress = true
                channel.socket().bind(InetSocketAddress(port), BACKLOG)
                // Attachment = protokol: accept turunda hangi el sıkışmanın kurulacağını
                // bu söylüyor.
                channel.register(selector, SelectionKey.OP_ACCEPT, protocol)
                return channel
            } catch (e: BindException) {
                last = e
                runCatching { channel.close() }
                Log.w(TAG, "${protocol.label} bind denemesi ${attempt + 1}/$BIND_ATTEMPTS: ${e.message}")
                runCatching { Thread.sleep(BIND_RETRY_MS) }
            } catch (e: IOException) {
                runCatching { channel.close() }
                throw e
            }
        }
        throw last ?: IOException("bind başarısız")
    }

    private fun hex(value: Int) = "0x%02X".format(value)

    companion object {
        /**
         * IANA'nın SOCKS portu: macOS ayarları, curl ve Firefox dokümanları bunu varsayar.
         * 1024'ün üstünde (root gerekmez), ephemeral aralığın (32768+) altında.
         * HTTP CONNECT Adım 3'te ikinci porta gidecek (§10 "çift port").
         */
        const val SOCKS_PORT = 1080

        /**
         * HTTP proxy portu (Adım 3).
         *
         * 8080 seçildi: HTTP proxy'lerin yaygın portu, 1024 üstü (ayrıcalık istemiyor) ve
         * NetShare'in 8282'siyle çakışmıyor — eski kurulumu duran bir istemci yanlışlıkla
         * bize düşmesin.
         */
        const val HTTP_PORT = 8080

        /**
         * Eşzamanlı bağlantı tavanı — **ölçülen tepeden türetildi, tahminden değil.**
         *
         * Plan 64 öneriyordu ("bir sayfa ~50 soket") ama o sayı *12 saniyeye yayılmış
         * toplam* bir ölçümden geliyordu; tavanın umursadığı şey eşzamanlı sayı. Adım 4a
         * ateş etmeyen bir tavanla (256) gerçek tepeyi ölçtü: MacBook'ta sistem SOCKS'ı
         * açık, Safari + Chrome + YouTube + arka plan uygulamaları → **tepe 51 eşzamanlı**
         * (189 bağlantı, 15 MB). Yalnız arka plan gürültüsü bile 46'ya çıkıyordu, yani 64
         * bir sayfalık pay bırakmazdı.
         *
         * 51 × 2 = 102, ikinin kuvvetine yuvarlanınca 128. Tavan **istemciyi bozmamak**
         * için var, trafiği şekillendirmek için değil.
         */
        const val MAX_CONNECTIONS = 128

        /**
         * Sessiz bir tünel kaç ms sonra toplanır — **5 dakika.**
         *
         * Alt sınırı ölçüm veriyor: trafik bittikten 60 sn sonra 20 tünel hâlâ açıktı
         * (tarayıcı keep-alive'ı). Üst sınırı amaç veriyor: tavanın bir kısmının oturum
         * boyunca dolu kalmaması.
         *
         * **Daha agresif olmamasının sebebi:** tünelde sessizlik normaldir. SSH, IMAP IDLE,
         * websocket dakikalarca tek bayt taşımadan açık durur ve §6 "TCP kullanan her şey
         * geçer" diyor. 30 sn'lik bir eşik tarayıcıyı hiç rahatsız etmezken SSH oturumunu
         * sessizce düşürürdü. Ölçüldü (Adım 0): 300 sn eşikte erken toplama yok.
         *
         * Not: bu tünel başına boşta zaman aşımı, §7'nin "boşta otomatik kapanma"sı
         * (10-15 dk trafiksizlikte grubu kapatmak) değil — o Aşama 4'ün işi.
         */
        const val IDLE_TIMEOUT_MS = 300_000L

        /** El sıkışmanın tamamı için üst sınır. */
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        /** Dış bağlantı için üst sınır. */
        private const val CONNECT_TIMEOUT_MS = 10_000

        /** Çözümleme için üst sınır: slot süresiz tutulmasın. */
        private const val DNS_TIMEOUT_MS = 10_000

        /** Tavan reddi için el sıkışma süresi — normalin beşte biri. */
        private const val REJECT_TIMEOUT_MS = 2_000

        /** REP yazıldıktan sonra tamponun boşalması için verilen süre. */
        private const val FLUSH_TIMEOUT_MS = 2_000

        /** Üst üste bu kadar `accept()` hatasından sonra dinleyici ölü sayılır. */
        private const val ACCEPT_FAIL_LIMIT = 10

        /** Geçici accept hatasında bekleme: kaynak boşalması zaman alıyor. */
        private const val ACCEPT_BACKOFF_MS = 100L

        /**
         * Hücresel ağ bu süreden daha yeni geldiyse DNS hatası ağın hazır olmamasına
         * yazılır. Ölçülen pencere 1-3 sn.
         */
        private const val DNS_WARMUP_MS = 3_000L

        /** `select` tiki: süpürme + istatistik bu aralıkta koşuyor. */
        private const val TICK_MS = 5_000L

        /** `stop()`'un kapanış satırlarını bekleme süresi. */
        private const val STOP_JOIN_MS = 500L

        private const val DNS_THREADS = 4
        private const val TAG = "Proxcell"
        private const val BACKLOG = 64
        private const val BIND_ATTEMPTS = 5
        private const val BIND_RETRY_MS = 300L
    }
}
