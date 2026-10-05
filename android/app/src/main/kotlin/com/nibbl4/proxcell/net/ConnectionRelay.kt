package com.nibbl4.proxcell.net

import android.util.Log
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Sunucu ömrü boyunca yaşayan sayaçlar.
 *
 * `getState` ile **çekiliyor**, basılmıyor: bir sayfa yüklemede binlerce kez değişiyorlar,
 * olay başına yayın ARCHITECTURE.md §7'nin "seyrek arayüz güncellemesi" maddesini doğrudan
 * ihlal ederdi.
 *
 * Selector'a geçtikten sonra (Aşama 3 / Adım 1) hepsi tek thread'den yazılıyor ama
 * `Atomic*` kalıyorlar: `getState` köprünün thread'inden okuyor ve Adım 4b/Adım 0
 * ölçümleri bu sayaçların anlamına dayanıyor.
 *
 * §8'in dosya listesinde ayrı bir ad yok; [ConnectionRelay]'in tek işbirlikçisi olduğu
 * için aynı dosyada duruyor.
 */
class TrafficCounters {
    val bytesUp = AtomicLong(0)
    val bytesDown = AtomicLong(0)

    /**
     * **Kabul**ten kapanışa kadar canlı bağlantı — bağlantı tavanının saydığı şey.
     *
     * [relaying] bu işe yetmez: röle *başlamadan* önceki el sıkışma penceresini saymazsa
     * eşzamanlı yüzlerce el sıkışma tavandan sızar.
     */
    val live = AtomicInteger(0)

    /** [live]'ın gördüğü en yüksek değer. Tavan (128) bu ölçümden türedi. */
    val peakLive = AtomicInteger(0)

    /**
     * Şu an röle fazında olan bağlantı.
     *
     * `live - relaying` = el sıkışmada / çözümlemede / bağlanmada bekleyen. Tarayıcıların
     * açıp konuşmadığı preconnect soketlerinin kaç slot yediğini bu fark söylüyor.
     */
    val relaying = AtomicInteger(0)

    val total = AtomicLong(0)

    /** Tavan dolu olduğu için `REP 0x01` ile reddedilen. */
    val rejectedCap = AtomicLong(0)

    /** Grup alt ağı dışından geldiği için hizmet almadan kapatılan. */
    val rejectedForeign = AtomicLong(0)

    /**
     * Boşta kaldığı için süpürücünün kapattığı tünel — Aşama 3 / Adım 0'ın ölçüm kalemi.
     *
     * Ölçüldü: trafik bittikten 60 sn sonra 20 tünel hâlâ açıktı, yani tavanın bir kısmı
     * oturum boyunca doluydu. Bu sayaç o birikmenin toplandığının kanıtı.
     */
    val closedIdle = AtomicLong(0)
}

/**
 * İki kanal arasında çift yönlü bayt taşır. **Kör röle** — ARCHITECTURE.md §2.
 *
 * Protokol bilmez, TLS'i sonlandırmaz, baytlara bakmaz. Şifreleme laptop ile hedef site
 * arasında kuruluyor; buradaki kodun elinde anlamsız baytlar var ve öyle kalacak.
 *
 * **Thread yok (Aşama 3 / Adım 1).** Aşama 2'de bağlantı başına iki thread vardı: 51
 * tünelde 91 thread ölçüldü, tavan 128 olduğu için tepe 256+ thread demekti (ARCHITECTURE.md
 * §4.1 küçük RAM ayak izini açıkça hedef koyuyor). Artık bütün bağlantılar
 * [NioProxyServer]'ın tek selector thread'inde yaşıyor; bu sınıf **bir bağlantının röle
 * fazının durumu**: iki tampon, iki EOF bayrağı, sayaçlar.
 *
 * **Geri baskı (backpressure) bu sınıfın asıl işi.** Bloklayan rölede yavaş taraf
 * doğal olarak frenliyordu (`write` bloklar). Selector'da yazma kısmi tamamlanıyor:
 * hedefe yazılamayan baytlar tamponda kalır ve **kaynak tarafın `OP_READ`'i kapatılır**
 * ([updateInterest]). Bu yapılmazsa tampon sınırsız büyür ya da baytlar sessizce
 * kaybolur.
 */
class ConnectionRelay(
    private val id: Long,
    /** "example.com:443" — sadece log için. */
    val label: String,
    private val client: SocketChannel,
    private val clientKey: SelectionKey,
    private val upstream: SocketChannel,
    private val upstreamKey: SelectionKey,
    private val counters: TrafficCounters,
    /**
     * El sıkışma tamponunda artan baytlar: istemci isteğin hemen ardından (sıklıkla aynı
     * TCP segmentinde) TLS ClientHello'yu gönderiyor. Bloklayan sürümde aynı `InputStream`
     * nesnesinin röleye geçirilmesiyle çözülüyordu; burada aynı kuralın karşılığı bu.
     * Atlanırsa baytlar sessizce kaybolur ve el sıkışma "çalışıyor" görünür.
     */
    pending: ByteBuffer?,
    /**
     * **Upstream'e** yazılacak ilk baytlar — [pending]'den önce.
     *
     * Yalnız düz HTTP'de dolu (Adım 3b): absolute-form istek başlığı origin-form'a
     * çevrilip buradan gidiyor, istemciden artan gövde baytları onun ardına diziliyor.
     * SOCKS5 ve CONNECT'te boş, ikisi de kör röle.
     *
     * Taşma riski yok: başlık da [pending] de **aynı** el sıkışma tamponundan çıkıyor
     * (en çok 8 KiB), yeniden yazma onu birkaç on bayt büyütüyor; röle tamponu 16 KiB.
     */
    upstreamPrefix: ByteArray,
    /**
     * İstemciye yazılacak ilk baytlar: varsa el sıkışmadan kalan kontrol cevabı, ardından
     * `REP 0x00`. Röle tamponuna konuyor ki istemciye giden tek bir yazma yolu olsun —
     * ikinci bir kuyruk REP'in röle verisinden sonra yazılması gibi bir sıra hatasına
     * açık kapı bırakırdı.
     */
    prefix: ByteArray,
) {

    /** client → upstream. Doldurma modunda tutuluyor: `position` = veri, `remaining` = yer. */
    private val up: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)

    /** upstream → client. Aynı sözleşme. */
    private val down: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)

    private var clientEof = false
    private var upstreamEof = false
    private var clientOutputShut = false
    private var upstreamOutputShut = false

    private var upBytes = 0L
    private var downBytes = 0L

    private val startedAt = System.currentTimeMillis()

    /** Son baytın taşındığı an — boşta süpürücüsünün tek girdisi. */
    private var lastActivity = startedAt

    /** İki yön de bitti: artık kapatılabilir. [NioProxyServer] her turda buna bakıyor. */
    var finished = false
        private set

    private var closed = false

    init {
        counters.relaying.incrementAndGet()
        counters.total.incrementAndGet()
        down.put(prefix)
        if (upstreamPrefix.isNotEmpty()) up.put(upstreamPrefix)
        pending?.let { if (it.hasRemaining()) up.put(it) }
    }

    fun idleMs(now: Long): Long = now - lastActivity

    /**
     * Hazır olan yönü işler. [key] iki kanaldan birinin anahtarı.
     *
     * Okuduktan sonra **hemen** karşı tarafa yazmayı deniyor: bir sonraki `select` turunu
     * beklemek her parçaya bir tur gecikme eklerdi.
     */
    @Throws(IOException::class)
    fun pump(key: SelectionKey) {
        if (key === clientKey) {
            if (key.isReadable) {
                read(client, up, clientSide = true)
                write(up, upstream, counters.bytesUp)
            }
            if (key.isValid && key.isWritable) write(down, client, counters.bytesDown)
        } else {
            if (key.isReadable) {
                read(upstream, down, clientSide = false)
                write(down, client, counters.bytesDown)
            }
            if (key.isValid && key.isWritable) write(up, upstream, counters.bytesUp)
        }
        settle()
        updateInterest()
    }

    /**
     * Hangi yönler için uyandırılmak istiyoruz.
     *
     * Tek kural: **yer varsa oku, veri varsa yaz.** Tampon dolduğunda kaynak tarafın
     * `OP_READ`'i düşüyor — geri baskı tam olarak bu satır.
     */
    fun updateInterest() {
        var clientOps = 0
        if (!clientEof && up.hasRemaining()) clientOps = clientOps or SelectionKey.OP_READ
        if (down.position() > 0) clientOps = clientOps or SelectionKey.OP_WRITE

        var upstreamOps = 0
        if (!upstreamEof && down.hasRemaining()) upstreamOps = upstreamOps or SelectionKey.OP_READ
        if (up.position() > 0) upstreamOps = upstreamOps or SelectionKey.OP_WRITE

        if (clientKey.isValid) clientKey.interestOps(clientOps)
        if (upstreamKey.isValid) upstreamKey.interestOps(upstreamOps)
    }

    /**
     * İki kanalı kapatır ve kapanış satırını basar.
     *
     * @param reason boşta süpürücüsü, `stop()` ya da hücresel kayıp kapattıysa sebebi;
     *   normal kapanışta null. Satırda görünüyor — "kapandı" ile "kapattık" ayrı şeyler.
     * @param idle sayaca boşta kapatma olarak yazılsın mı.
     */
    fun close(reason: String?, idle: Boolean) {
        if (closed) return
        closed = true
        if (idle) counters.closedIdle.incrementAndGet()
        if (reason != null) Log.i(TAG, "[c$id] $label $reason — kapatılıyor")
        // Kanalı kapatmak anahtarı da iptal ediyor; ayrıca cancel çağırmak gerekmiyor.
        runCatching { client.close() }
        runCatching { upstream.close() }
        counters.relaying.decrementAndGet()
        val ms = System.currentTimeMillis() - startedAt
        // Bağlantı başına iki log satırı: açılış ve kapanış. Parça başına loglamak
        // 5 GHz hızlarında kendisi darboğaz olur ve ölçtüğün her şeyi bozar.
        val why = reason?.let { " ($it)" } ?: ""
        Log.i(TAG, "[c$id] $label kapandı up=$upBytes down=$downBytes ms=$ms$why")
    }

    /** Tek yön okuma. EOF yalnızca bayrak kaldırıyor — yarı kapanma [settle]'ın işi. */
    @Throws(IOException::class)
    private fun read(from: SocketChannel, into: ByteBuffer, clientSide: Boolean) {
        if (!into.hasRemaining()) return
        val n = from.read(into)
        if (n < 0) {
            if (clientSide) clientEof = true else upstreamEof = true
            return
        }
        if (n > 0) lastActivity = System.currentTimeMillis()
    }

    /** Tek yön yazma. Kısmi yazma normaldir: kalan tamponda bekler, geri baskı devreye girer. */
    @Throws(IOException::class)
    private fun write(from: ByteBuffer, to: SocketChannel, global: AtomicLong) {
        if (from.position() == 0) return
        from.flip()
        val n = try {
            to.write(from)
        } finally {
            // compact() kalanı başa alıp tamponu yine doldurma moduna getiriyor.
            from.compact()
        }
        if (n > 0) {
            global.addAndGet(n.toLong())
            if (to === upstream) upBytes += n else downBytes += n
            lastActivity = System.currentTimeMillis()
        }
    }

    /**
     * Yarı kapanma ve bitiş.
     *
     * Bir yön EOF verdiğinde **sadece o yön** durur: HTTP/1.1 `Connection: close`
     * cevapları gövde sonunu FIN ile işaretliyor, `shutdownOutput` olmadan istemci hiç
     * gelmeyecek bir gövde sonunu sonsuza kadar bekler ("sayfalar yarı yükleniyor").
     * FIN ancak tampon boşaldıktan sonra iletiliyor, yoksa son parça kaybolur.
     */
    private fun settle() {
        if (clientEof && up.position() == 0 && !upstreamOutputShut) {
            upstreamOutputShut = true
            runCatching { upstream.shutdownOutput() }
        }
        if (upstreamEof && down.position() == 0 && !clientOutputShut) {
            clientOutputShut = true
            runCatching { client.shutdownOutput() }
        }
        // İki yön de kapandı. Karşı taraf hiç kapatmazsa (yarı açık tünel) burası hiç
        // tetiklenmiyor; onları boşta süpürücüsü topluyor — Adım 0'ın yan kazancı.
        if (upstreamOutputShut && clientOutputShut) finished = true
    }

    companion object {
        /**
         * Yön başına 16 KiB: ~11 tam MSS segmenti, tipik başlangıç congestion window'unun
         * rahat üstünde. Bloklayan sürümden beri değişmedi.
         *
         * **Havuzlanmıyorlar ve bu bir karar (Adım 2, ölçümle).** `BufferPool` yazıldı,
         * cihazda ölçüldü ve çıkarıldı: tahsisten tetiklenen tek bir GC yok (iki
         * derlemede de 6 GC, hepsi Flutter'ın `Explicit` çağrısı), tepe Dalvik tahsisi
         * fark etmedi (8308k → 8209k) ve havuz dinlenmede ~1.5 MB tutuyordu. Sebep iş
         * yükünün şeklinde: tampon churn'ü **veri hızına değil bağlantı açılma hızına**
         * bağlı ve tarayıcı gezinmesi saniyede ~1 bağlantı açıyor. Ayrıntı PROGRESS.md.
         */
        const val BUFFER_SIZE = 16 * 1024
        private const val TAG = "Proxcell"
    }
}
