package com.nibbl4.proxcell.net

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.BindException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Aşama 2'nin SOCKS5 sunucusu: **bloklayan IO, bağlantı başına thread.**
 *
 * ARCHITECTURE.md §8 bu dosyayı `NioProxyServer.kt` diye listeliyor ama §9 selector döngüsünü
 * açıkça Aşama 3'e koyuyor; bloklayan bir sunucuya o adı vermek içeriğiyle çelişen bir
 * dosya adı bırakırdı. Aşama 3 `NioProxyServer.kt`'yi getirip bunu silecek.
 *
 * **Adım 3 kapsamı:** dinle + SOCKS5 el sıkış + hücresele mühürlü upstream aç +
 * [ConnectionRelay] ile çift yönlü bayt taşı. Bağlantı tavanı ve sayaçların arayüze
 * taşınması Adım 4 ve 6'nın kalemi.
 */
class BlockingSocksServer(
    /** Grubun sahibi adres — `P2pState.Active.ownerAddress`'ten gelir, hardcode değil. */
    val boundAddress: String,
    private val port: Int,
    private val binder: CellularBinder,
    /**
     * Eşzamanlı canlı bağlantı tavanı — companion sabiti değil, **parametre**.
     *
     * Adım 4 iki turda koşuyor: 4a'da ateş etmeyecek kadar yüksek bir değerle gerçek tepe
     * ölçülüyor, 4b'de tavan o ölçümden türetiliyor. Sabit olsaydı ret yolunu denemek için
     * ikinci bir kod yolu gerekirdi.
     */
    private val maxConnections: Int,
    /**
     * Sessiz bir tünelin kapatılmadan önce beklediği süre. **Parametre**, `maxConnections`
     * kalıbında: değerin kendisi ölçülecek, sabitle gelen bir tahmin değil.
     * Varsayılan ve gerekçe: [IDLE_TIMEOUT_MS].
     */
    private val idleTimeoutMs: Long,
    /**
     * Loopback'ten (`127.0.0.1`) gelen bağlantıya da hizmet verilsin mi.
     *
     * Yalnızca `debuggable` derlemelerde açılıyor ([com.nibbl4.proxcell.engine.ProxcellEngine]
     * `FLAG_DEBUGGABLE`'a bakıyor). Sebebi ölçüm yolu: `adb forward tcp:1080 tcp:1080` ile
     * MacBook kendi Wi-Fi'ında kalarak proxy'yi USB üzerinden test edebiliyor — gruba
     * katılmak laptop'u (ve coding oturumunu) internetsiz bırakıyor. Yayın
     * derlemesinde kapalı: eş filtresi tek geçit olarak kalıyor.
     */
    private val allowLoopback: Boolean,
    private val onState: (ProxyState) -> Unit,
) {

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var running = false

    private val nextId = AtomicLong(0)

    /**
     * Açık tüneller, id → röle.
     *
     * İki şey için gerekiyor: boşta süpürücüsü ([sweepIdle]) ve [stop]. İkisi de "dışarıdan
     * kapat" işi, yani röleye erişim şart; bloklayan bir `read()`'i uyandırmanın tek yolu
     * soketini kapatmak.
     */
    private val relays = ConcurrentHashMap<Long, ConnectionRelay>()

    /**
     * [boundAddress]'in /24 öneki, ctor'da bir kez.
     *
     * Eskiden her kabulde `InetAddress.getByName(boundAddress)` çağrılıyordu; tarayıcı
     * hızlarında (bir sayfa ~50 bağlantı) gereksiz iş. null ise eş filtresi hiçbir
     * bağlantıya geçit vermez — fail-closed, çünkü dinleyici wildcard'a bind ediliyor
     * (bkz. [bindWithRetry]) ve filtreyi açık bırakmak hücresel arayüzde açık proxy demek.
     */
    private val groupPrefix: ByteArray? =
        runCatching { InetAddress.getByName(boundAddress) }.getOrNull()
            ?.let { if (it is Inet4Address) it.address.copyOf(3) else null }

    init {
        if (groupPrefix == null) {
            Log.e(TAG, "eş filtresi kurulamadı ($boundAddress) — hiçbir bağlantı hizmet almayacak")
        }
    }

    /** Adım 6'da `getState` ile çekilecek; şimdilik kapanış log satırını besliyor. */
    val counters = TrafficCounters()

    fun start() {
        if (running) return
        running = true
        Thread(::acceptLoop, "proxcell-accept").start()
    }

    fun stop() {
        running = false
        // accept() bloklayan bir çağrı; uyandırmanın tek yolu soketi kapatmak.
        runCatching { server?.close() }
        server = null

        // Dinleyiciyi kapatmak açık tünellere dokunmuyor: her biri kendi thread'inde
        // bloklayan read()'te duruyor. Eskiden burada kapatılmıyorlardı ve durdurulmuş bir
        // proxy'nin tünelleri yaşamaya devam ediyordu — `Engine.stop()` yolunda yalnızca
        // `CellularBinder.stop()`un closeAllUpstream()'i tesadüfen temizliyordu, ama
        // `ensureProxy()` grup adresi değiştiği için yeniden kurduğunda o yol hiç
        // çalışmıyor: eski tüneller sızıyordu.
        val doomed = relays.values.toList()
        relays.clear()
        if (doomed.isNotEmpty()) Log.i(TAG, "${doomed.size} tünel kapatılıyor (proxy durduruldu)")
        doomed.forEach { runCatching { it.abort("proxy durduruldu", idle = false) } }

        onState(ProxyState.Stopped)
    }

    private fun acceptLoop() {
        val listener = try {
            bindWithRetry()
        } catch (e: IOException) {
            Log.e(TAG, "dinleyici açılamadı: ${e.javaClass.simpleName}: ${e.message}")
            running = false
            onState(ProxyState.Failed(e.message ?: "dinleyici açılamadı"))
            return
        }

        server = listener
        Log.i(
            TAG,
            "SOCKS5 dinliyor: $boundAddress:$port (tavan $maxConnections," +
                " boşta ${idleTimeoutMs / 1000}s${if (allowLoopback) ", loopback açık" else ""})",
        )
        onState(ProxyState.Listening(boundAddress, port))
        Thread(::statsLoop, "proxcell-stats").start()

        var failures = 0
        while (running) {
            val client = try {
                listener.accept()
            } catch (e: IOException) {
                // stop() soketi kapattıysa beklenen çıkış.
                if (!running || listener.isClosed) break

                // Geçici hata — dinleyici hâlâ sağlam. Eskiden her IOException döngüyü
                // kırıyordu: kaynak tükenmesi (EMFILE → "Too many open files"), yani tam
                // olarak tavanın karşılamaya çalıştığı durum, proxy'yi kalıcı ve sessizce
                // öldürüyordu. ARCHITECTURE.md §7'nin "sessiz başarısızlık"ı birebir.
                failures++
                Log.w(TAG, "accept hatası ($failures/$ACCEPT_FAIL_LIMIT): ${e.javaClass.simpleName}: ${e.message}")
                if (failures >= ACCEPT_FAIL_LIMIT) {
                    running = false
                    onState(ProxyState.Failed("accept üst üste $ACCEPT_FAIL_LIMIT kez başarısız: ${e.message}"))
                    break
                }
                // Tight loop'a dönmesin: kaynak boşalması zaman alıyor.
                runCatching { Thread.sleep(ACCEPT_BACKOFF_MS) }
                continue
            }
            failures = 0
            handle(client)
        }

        runCatching { listener.close() }
        Log.i(TAG, "dinleyici kapandı")
    }

    /**
     * Accept döngüsünü boşaltır: her bağlantı kendi thread'inde servis edilir.
     *
     * Adım 2b'de el sıkışma accept döngüsünde çalışıyordu; tünel bloklayan ve uzun ömürlü
     * olduğu için artık mümkün değil. Thread isimleri `adb shell ps -T` ve logcat'in
     * thread kolonunda görünüyor: `proxcell-accept`, `proxcell-c17`, `proxcell-c17-down`.
     *
     * **Bağlantı tavanı burada**, thread açılmadan önce. Adım 2b ölçümü gösterdi ki macOS
     * sistem SOCKS'ı açıldığında makinenin *tüm* TCP trafiği buraya geliyor (12 saniyede 54
     * bağlantı). Tavansız tek hatalı istemci thread bombası demek: teşhis edilebilir bir
     * ret yerine OOM.
     */
    private fun handle(client: Socket) {
        val id = nextId.incrementAndGet()
        val peer = "${client.inetAddress?.hostAddress}:${client.port}"

        // Wildcard dinlendiği için (bkz. bindWithRetry) grup dışından gelen bağlantılar
        // da kabul edilebiliyor. Hizmet yalnızca P2P alt ağına verilir.
        if (!isGroupClient(client.inetAddress)) {
            counters.rejectedForeign.incrementAndGet()
            Log.w(TAG, "[c$id] $peer grup dışından — reddedildi")
            runCatching { client.close() }
            return
        }

        // Sayılan şey "röle yapan" değil "kabul edilmiş ve henüz kapanmamış": el sıkışma
        // penceresi de tavana dahil, yoksa eşzamanlı yüzlerce el sıkışma tavandan sızar.
        val live = counters.live.incrementAndGet()
        counters.peakLive.updateAndGet { max(it, live) }
        if (live > maxConnections) {
            Thread({ rejectOverCap(id, peer, client) }, "proxcell-c$id-reject").start()
            return
        }

        Thread({ serve(id, peer, client) }, "proxcell-c$id").start()
    }

    /**
     * Tavan dolu: istemciye **açık bir REP kodu** yazılır, sonra kapatılır.
     *
     * Sessizce kapatmak daha ucuz olurdu ama Adım 2b'nin kuralı ("cevap vermeden asla
     * kapatma") tam burada en değerli: tavanın ateş ettiği an, teşhise en çok ihtiyaç
     * duyulan andır. curl'ün "proxy el sıkışma ortasında kapattı" teşhisi hiçbir şey
     * söylemez; `REP 0x01` hatanın adını verir.
     *
     * Cevap yazmak el sıkışmayı okumayı gerektiriyor — yani bloklayan IO, yani kendi
     * thread'i. Accept döngüsünde senkron yapılamaz: konuşmayan bir flooder dinleyiciyi
     * kitlerdi. Zaman aşımı normalin beşte biri; bu thread röle açmayacak, uzun yaşamasının
     * sebebi yok.
     */
    private fun rejectOverCap(id: Long, peer: String, client: Socket) {
        counters.rejectedCap.incrementAndGet()
        try {
            runCatching { client.soTimeout = REJECT_TIMEOUT_MS }
            val input = DataInputStream(BufferedInputStream(client.getInputStream(), STREAM_BUFFER))
            val output = BufferedOutputStream(client.getOutputStream(), STREAM_BUFFER)
            val handshake = Socks5Handshake(input, output)
            handshake.negotiate()
            handshake.reply(Socks5Handshake.REP_GENERAL_FAILURE)
            Log.w(TAG, "[c$id] $peer tavan dolu ($maxConnections) — REP 0x01")
        } catch (e: IOException) {
            // El sıkışma tamamlanmadı. Zaten reddediyoruz; tek satır yeter.
            Log.w(TAG, "[c$id] $peer tavan dolu ($maxConnections), el sıkışma başarısız: ${e.javaClass.simpleName}")
        } finally {
            runCatching { client.close() }
            counters.live.decrementAndGet()
        }
    }

    /** El sıkışma → upstream → röle. Dönerken soketler kapalıdır. */
    private fun serve(id: Long, peer: String, client: Socket) {
        // Bağlanıp hiçbir şey söylemeyen bir istemci olmasa thread'i süresiz tutardı.
        // Gerçek zaman aşımı yönetimi Aşama 3'ün geri kalanının; bu iskele.
        runCatching { client.soTimeout = HANDSHAKE_TIMEOUT_MS }
        runCatching { client.tcpNoDelay = true }

        // Stream'ler tek yerde kuruluyor ve AYNI nesneler röleye geçiyor. ConnectionRelay
        // Socket'ten yeniden türetseydi istemcinin pipeline'ladığı baytlar atılan tamponda
        // kalır ve sessizce kaybolurdu.
        val input = DataInputStream(BufferedInputStream(client.getInputStream(), STREAM_BUFFER))
        val output = BufferedOutputStream(client.getOutputStream(), STREAM_BUFFER)
        val handshake = Socks5Handshake(input, output)
        var upstream: Socket? = null

        try {
            val target = handshake.negotiate()
            handshake.lastWarning?.let { Log.w(TAG, "[c$id] $it") }

            val socket = connectUpstream(target)
            upstream = socket
            handshake.replySuccess()

            // Röleden önce zaman aşımı kalkar: tünelde sessiz kalmak normaldir.
            // Bir tarafın ölümünü soketin kapanması haber veriyor, timer değil.
            client.soTimeout = 0
            Log.i(TAG, "[c$id] $peer → ${target.label} açıldı (${binder.interfaceName ?: "?"})")

            // Kayıt röleden ÖNCE: süpürücü ve stop() ancak kayıtlı tüneli kapatabiliyor.
            val relay = ConnectionRelay(id, target.label, client, input, output, socket, counters)
            relays[id] = relay
            try {
                relay.run()
            } finally {
                relays.remove(id)
            }
        } catch (e: Socks5Exception) {
            if (e.rep >= 0) {
                runCatching { handshake.reply(e.rep) }
                val rep = "0x%02X".format(e.rep)
                Log.w(TAG, "[c$id] reddedildi (REP $rep): ${e.message}")
            } else {
                // Protokolü bilmiyoruz; SOCKS5 cevabı yazmak istemciyi daha da şaşırtır.
                Log.w(TAG, "[c$id] cevapsız kapatıldı: ${e.message}")
            }
        } catch (e: SocketTimeoutException) {
            // El sıkışma zaman aşımı: ne istediğini bilmiyoruz, yazacak anlamlı REP yok.
            Log.w(TAG, "[c$id] el sıkışma zaman aşımı ($HANDSHAKE_TIMEOUT_MS ms)")
        } catch (e: EOFException) {
            Log.w(TAG, "[c$id] istemci el sıkışma ortasında kapattı")
        } catch (e: IOException) {
            Log.w(TAG, "[c$id] el sıkışma hatası: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            // Röle kendi soketlerini kapatıyor; buradakiler hata yollarının temizliği.
            runCatching { client.close() }
            upstream?.let {
                runCatching { it.close() }
                // Kayıttan düşmezse CellularBinder.onLost kapalı soketi kapatmaya çalışır:
                // zararsız ama sızıntı.
                binder.release(it)
            }
            // Tavanın saydığı sayaç burada düşüyor — her çıkış yolunda, tek yerde.
            counters.live.decrementAndGet()
        }
    }

    /**
     * Hedefe **hücresel ağa mühürlü** yeni bir soket açar — projenin bütün sebebi
     * (ARCHITECTURE.md §4.4). Hata dallarını SOCKS5 REP kodlarına çevirir.
     *
     * Domain geldiyse çözümleme de hücresel resolver'da: `InetAddress.getByName`
     * varsayılan ağın resolver'ını kullanırdı ve P2P grubu ayaktayken ya asılır ya
     * `UnknownHostException` atardı.
     */
    private fun connectUpstream(target: Socks5Target): Socket {
        val addresses = try {
            target.literal?.let { arrayOf(it) } ?: binder.resolve(target.host!!)
        } catch (e: NoCellularException) {
            throw Socks5Exception(Socks5Handshake.REP_NETWORK_UNREACHABLE, "hücresel ağ yok (DNS)")
        } catch (e: UnknownHostException) {
            // Ölçüldü (Adım 5): hücresel yeni geldiğinde `network` dolu ama DNS henüz
            // çalışmıyor — `svc data disable` sonrası sistem 1-3 sn'de yeni PDN kaldırıyor
            // ve o pencerede her hostname `UnknownHostException` alıyor. "Çözümlenemedi"
            // demek dürüst ama yanlış teşhis: hedef değil ağ henüz hazır değil.
            if (binder.readyForMs() < DNS_WARMUP_MS) {
                throw Socks5Exception(
                    Socks5Handshake.REP_NETWORK_UNREACHABLE,
                    "hücresel yeni geldi, DNS henüz hazır değil (${binder.readyForMs()} ms)",
                )
            }
            // RFC 1928'de "DNS başarısız" diye bir REP yok; host unreachable en yakını.
            throw Socks5Exception(Socks5Handshake.REP_HOST_UNREACHABLE, "çözümlenemedi: ${target.host}")
        } catch (e: IOException) {
            throw Socks5Exception(Socks5Handshake.REP_GENERAL_FAILURE, "DNS hatası: ${e.message}")
        }

        return try {
            binder.openSocket(addresses, target.port, CONNECT_TIMEOUT_MS)
        } catch (e: NoCellularException) {
            throw Socks5Exception(Socks5Handshake.REP_NETWORK_UNREACHABLE, "hücresel ağ yok")
        } catch (e: ConnectException) {
            throw Socks5Exception(Socks5Handshake.REP_CONNECTION_REFUSED, "reddedildi: ${target.label}")
        } catch (e: NoRouteToHostException) {
            throw Socks5Exception(Socks5Handshake.REP_NETWORK_UNREACHABLE, "rota yok: ${target.label}")
        } catch (e: SocketTimeoutException) {
            // REP 0x06 (TTL expired) YANLIŞ — bağlantı zaman aşımı TTL'le ilgili değil.
            throw Socks5Exception(Socks5Handshake.REP_HOST_UNREACHABLE, "connect zaman aşımı: ${target.label}")
        } catch (e: IOException) {
            throw Socks5Exception(Socks5Handshake.REP_GENERAL_FAILURE, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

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
     * - `192.168.49.1:1080`'e gelen TCP SYN'i hiç `accept()` tetiklemiyordu; istemci
     *   zaman aşımına uğruyordu.
     * - Aynı anda, aynı arayüzde, sistem/shell UID'siyle açılmış dinleyiciler
     *   (`192.168.49.1:53`, `:9999` AF_INET ve `*:9997` çift yığınlı) **cevap veriyordu** —
     *   yani sorun ne IP ailesi ne de arayüz filtresiydi.
     * - Aynı uygulama wildcard'a bind edilince **çalıştı**.
     *
     * Kalan tek fark uygulama UID'si: app soketleri Android'in ağ başına `fwmark`'ıyla
     * işaretleniyor ve belirli bir adrese bind edilmiş app soketinin cevabı P2P arayüzü
     * yerine uygulamanın varsayılan ağına çıkıyor. §4.4'ün aynadaki görüntüsü.
     *
     * **Güvenlik:** wildcard hücresel arayüzde de dinlemek demek. Ölçüldü: hücresel
     * IPv4 CGNAT arkasında, dışarıdan `203.0.113.62:1080` zaman aşımına uğruyor.
     * IPv6 kesin olarak elenemedi (test ortamında global IPv6 yoktu). Bu yüzden
     * [isGroupClient] ile accept anında eş filtresi var: grup dışından gelen bağlantı
     * hizmet almadan kapatılıyor. Açık iş — Aşama 3'te `Os.socket` + P2P ağına
     * `Network.bindSocket(FileDescriptor)` ile belirli adrese dönülebilir.
     *
     * Ayrıca: `WifiP2pInfo.groupOwnerAddress`, adres `p2p-wlan0-0` üzerinde gerçekten
     * yapılandırılmadan önce raporlanabiliyor; o aralıkta bind
     * `BindException: Cannot assign requested address` ile düşer — retry bunun için.
     */
    @Throws(IOException::class)
    private fun bindWithRetry(): ServerSocket {
        var last: IOException? = null
        repeat(BIND_ATTEMPTS) { attempt ->
            val socket = ServerSocket()
            try {
                // Grubu yeniden kurmak eski dinleyicinin portunu TIME_WAIT'te bırakıyor;
                // bu olmadan ikinci başlatma "Address already in use" ile düşer.
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port), BACKLOG)
                return socket
            } catch (e: BindException) {
                last = e
                runCatching { socket.close() }
                Log.w(TAG, "bind denemesi ${attempt + 1}/$BIND_ATTEMPTS: ${e.message}")
                Thread.sleep(BIND_RETRY_MS)
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
        }
        throw last ?: IOException("bind başarısız")
    }

    /**
     * Ölçüm enstrümanı — **Adım 4'ün asıl işi.**
     *
     * Sayaçlar Adım 6'da `getState` ile arayüze çıkacak, ama tavan sayısı *şimdi* ölçülmek
     * zorunda ve `getState` adb'den tetiklenemiyor. Değer değişmediyse susuyor: boşta
     * logcat kirletmek ölçümün kendisini bozar (ARCHITECTURE.md §7, "seyrek arayüz güncellemesi"
     * ile aynı sebep).
     *
     * Aynı zamanda Aşama 4'ün §7.4 "kendini izleme" maddesinin ilk örneği — ama sadece
     * gözlem: bu thread hiçbir şeye karar vermiyor, hiçbir şeyi onarmıyor.
     */
    private fun statsLoop() {
        var previous: String? = null
        while (running) {
            runCatching { Thread.sleep(STATS_INTERVAL_MS) }
            if (!running) break
            // Süpürme burada, kendi thread'inde değil: 5 sn'lik tik zaten dönüyor ve boşta
            // tünel için saniye hassasiyeti anlamsız. §7'nin CPU disiplini — uyanan thread
            // sayısını artırmamak.
            sweepIdle()
            val line = "[stats] live=${counters.live.get()} peak=${counters.peakLive.get()}" +
                " relaying=${counters.relaying.get()} total=${counters.total.get()}" +
                " up=${counters.bytesUp.get()} down=${counters.bytesDown.get()}" +
                " redCap=${counters.rejectedCap.get()} redForeign=${counters.rejectedForeign.get()}" +
                " closedIdle=${counters.closedIdle.get()}"
            if (line != previous) {
                Log.i(TAG, line)
                previous = line
            }
        }
        // Son satır her zaman basılır: oturumun tepe değeri betiğin özetinin kaynağı.
        Log.i(
            TAG,
            "[stats] bitti: peak=${counters.peakLive.get()} total=${counters.total.get()}" +
                " live=${counters.live.get()} redCap=${counters.rejectedCap.get()}" +
                " closedIdle=${counters.closedIdle.get()}",
        )
    }

    /**
     * Boşta kalan tünelleri toplar — **Aşama 3 / Adım 0.**
     *
     * Ölçülen borç: trafik bittikten 60 sn sonra 20 tünel hâlâ açıktı. Tarayıcı keep-alive
     * bağlantısını dakikalarca tutuyor ve rölede `soTimeout = 0` (tünelde sessizlik normal,
     * bir tarafın ölümünü soketin kapanması haber veriyor). Sonuç: tavanın bir kısmı oturum
     * boyunca dolu ve §7'nin "boşta soket temizliği" kalemi hiç çalışmıyor.
     *
     * Yarı kapanmış tüneller de buradan toplanıyor: bir yön FIN alıp `shutdownOutput`
     * yaptıktan sonra karşı taraf hiç kapatmazsa `remaining` 1'de kalıyor ve tünel süresiz
     * yaşıyordu — bunu kapatan başka bir şey yok.
     *
     * `ConcurrentHashMap.values` zayıf tutarlı: süpürme sırasında eklenen/çıkarılan tünel
     * sorun değil, bir sonraki tikte görülür.
     */
    private fun sweepIdle() {
        if (relays.isEmpty()) return
        val now = System.currentTimeMillis()
        for (relay in relays.values) {
            val idle = relay.idleMs(now)
            if (idle >= idleTimeoutMs) relay.abort("boşta ${idle / 1000}s", idle = true)
        }
    }

    companion object {
        /**
         * IANA'nın SOCKS portu: macOS ayarları, curl ve Firefox dokümanları bunu varsayar.
         * 1024'ün üstünde (root gerekmez), ephemeral aralığın (32768+) altında.
         * HTTP CONNECT Aşama 3'te ikinci porta gidecek (§10 "çift port").
         */
        const val SOCKS_PORT = 1080

        /**
         * El sıkışmanın tamamı için üst sınır. Adım 3'te röleden hemen önce
         * `soTimeout = 0` yapılacak: tünelde sessiz kalmak normaldir.
         */
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        /**
         * Dış bağlantı için üst sınır. Blackhole bir hedefte (TEST-NET 192.0.2.1) istemci
         * bu kadar bekleyip `REP 0x04` alıyor — sonsuza kadar asılmıyor.
         */
        private const val CONNECT_TIMEOUT_MS = 10_000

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
         * 51 × 2 = 102, ikinin kuvvetine yuvarlanınca 128. Çarpan keyfi değil: ölçüm tek
         * bir gezinme profili ve tek laptop; ikinci bir istemci ya da daha ağır bir site
         * tepeyi ikiye katlayabilir. Tavan **istemciyi bozmamak** için var, trafiği
         * şekillendirmek için değil.
         *
         * Ayrıca ölçüldü: boşta 60 saniye sonra ~20 tünel hâlâ açık kalıyor (tarayıcı
         * keep-alive'ı). Yani tavanın bir kısmı oturum boyunca sürekli dolu. Boşta zaman
         * aşımı Aşama 3'ün kalemi (§9); Adım 4'ün cevabı tavanı birikmeyi karşılayacak
         * kadar yüksek koymak.
         */
        const val MAX_CONNECTIONS = 128

        /**
         * Sessiz bir tünel kaç ms sonra toplanır — **5 dakika.**
         *
         * Alt sınırı ölçüm veriyor: trafik bittikten 60 sn sonra 20 tünel hâlâ açıktı
         * (tarayıcı keep-alive'ı), yani 60 sn'nin altına inmeyen bir eşik bu birikmeyi
         * toplar. Üst sınırı amaç veriyor: tavanın bir kısmının oturum boyunca dolu
         * kalmaması ve §7'nin "boşta soket temizliği" kaleminin gerçekten çalışması.
         *
         * **Daha agresif olmamasının sebebi:** tünelde sessizlik normaldir. SSH, IMAP IDLE,
         * websocket dakikalarca tek bayt taşımadan açık durur ve §6 "TCP kullanan her şey
         * geçer" diyor. 30 sn'lik bir eşik tarayıcıyı hiç rahatsız etmezken SSH oturumunu
         * sessizce düşürürdü — tam olarak bu projenin önlemeye çalıştığı arıza sınıfı.
         * Daha kısası ancak ölçümle savunulabilir.
         *
         * Not: bu tünel başına boşta zaman aşımı, §7'nin "boşta otomatik kapanma"sı (10-15
         * dk trafiksizlikte grubu kapatmak) değil — o Aşama 4'ün `IdleShutdownWatcher`'ı.
         */
        const val IDLE_TIMEOUT_MS = 300_000L

        /**
         * Tavan reddi için el sıkışma zaman aşımı — normalin ($HANDSHAKE_TIMEOUT_MS ms)
         * beşte biri. Bu thread röle açmayacak; konuşmayan bir istemci için slot tutmanın
         * anlamı yok.
         */
        private const val REJECT_TIMEOUT_MS = 2_000

        /** Üst üste bu kadar `accept()` hatasından sonra dinleyici ölü sayılır. */
        private const val ACCEPT_FAIL_LIMIT = 10

        /** Geçici accept hatasında bekleme: kaynak boşalması zaman alıyor. */
        private const val ACCEPT_BACKOFF_MS = 100L

        private const val STATS_INTERVAL_MS = 5_000L

        /**
         * Hücresel ağ bu süreden daha yeni geldiyse DNS hatası ağın hazır olmamasına
         * yazılır. Ölçülen pencere 1-3 sn (netId 123→124 arası 3.4 sn, 124→125 arası 1.2 sn).
         */
        private const val DNS_WARMUP_MS = 3_000L

        private const val STREAM_BUFFER = 8192
        private const val TAG = "Proxcell"
        private const val BACKLOG = 64
        private const val BIND_ATTEMPTS = 5
        private const val BIND_RETRY_MS = 300L
    }
}
