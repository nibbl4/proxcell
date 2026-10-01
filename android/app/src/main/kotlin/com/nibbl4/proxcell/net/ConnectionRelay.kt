package com.nibbl4.proxcell.net

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Sunucu ömrü boyunca yaşayan sayaçlar.
 *
 * Aşama 2 / Adım 6'da `getState` ile **çekilecek** (basılmayacak): bir sayfa yüklemede
 * binlerce kez değişiyorlar, olay başına yayın ARCHITECTURE.md §7'nin "seyrek arayüz
 * güncellemesi" maddesini doğrudan ihlal ederdi.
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

    /**
     * [live]'ın gördüğü en yüksek değer. **Adım 4'ün var oluş sebebi:** tavan sayısı
     * tahminden değil bu ölçümden türeyecek.
     */
    val peakLive = AtomicInteger(0)

    /**
     * Şu an [ConnectionRelay] içinde olan bağlantı.
     *
     * `live - relaying` = el sıkışmada bekleyen. Tarayıcıların açıp konuşmadığı
     * preconnect soketlerinin kaç slot yediğini bu fark söylüyor.
     */
    val relaying = AtomicInteger(0)

    val total = AtomicLong(0)

    /** Tavan dolu olduğu için `REP 0x01` ile reddedilen. */
    val rejectedCap = AtomicLong(0)

    /** Grup alt ağı dışından geldiği için hizmet almadan kapatılan. */
    val rejectedForeign = AtomicLong(0)
}

/**
 * İki soket arasında çift yönlü bayt taşır. **Kör röle** — ARCHITECTURE.md §2.
 *
 * Protokol bilmez, TLS'i sonlandırmaz, baytlara bakmaz. Şifreleme laptop ile hedef site
 * arasında kuruluyor; buradaki kodun elinde anlamsız baytlar var ve öyle kalacak.
 *
 * **Bağlantı başına iki thread, üç değil.** Çağıran thread (`proxcell-c17`) el sıkışmayı
 * yapıp upstream'i açtı; [run] onu yukarı yön (client → upstream) için kullanıyor ve
 * aşağı yön (upstream → client) için *bir* thread daha açıyor.
 */
class ConnectionRelay(
    private val id: Long,
    /** "example.com:443" — sadece log için. */
    private val label: String,
    private val client: Socket,
    /** El sıkışmada kullanılan **aynı** stream. Yeniden türetilirse pipeline'lanan baytlar kaybolur. */
    private val clientIn: InputStream,
    private val clientOut: OutputStream,
    private val upstream: Socket,
    private val counters: TrafficCounters,
) {

    /** 0'a ulaşan taraf iki soketi de kapatır. */
    private val remaining = AtomicInteger(2)

    private val up = AtomicLong(0)
    private val down = AtomicLong(0)

    /** Çağıran thread'de çalışır; dönerken iki soket de kapalıdır. */
    fun run() {
        val startedAt = System.currentTimeMillis()
        counters.relaying.incrementAndGet()
        counters.total.incrementAndGet()

        val downThread = Thread({
            pump(upstream.getInputStream(), clientOut, client, down, counters.bytesDown)
        }, "proxcell-c$id-down")
        downThread.start()

        pump(clientIn, upstream.getOutputStream(), upstream, up, counters.bytesUp)

        // Bloklayan soket IO'su interrupt edilemiyor; aşağı yön ya kendi EOF'unu gördü
        // ya da pump'ın kapattığı soketten uyandı.
        runCatching { downThread.join() }

        counters.relaying.decrementAndGet()
        val ms = System.currentTimeMillis() - startedAt
        // Bağlantı başına iki log satırı: açılış ve kapanış. Parça başına loglamak
        // 5 GHz hızlarında kendisi darboğaz olur ve ölçtüğün her şeyi bozar.
        Log.i(TAG, "[c$id] $label kapandı up=${up.get()} down=${down.get()} ms=$ms")
    }

    /**
     * Tek yön. [dstSocket] yarı kapanma için gerekiyor — [dst] stream'inin kendisi
     * `shutdownOutput` bilmiyor.
     */
    private fun pump(
        src: InputStream,
        dst: OutputStream,
        dstSocket: Socket,
        local: AtomicLong,
        global: AtomicLong,
    ) {
        // Yön başına bir 16 KiB tampon: ~11 tam MSS segmenti, tipik başlangıç congestion
        // window'unun rahat üstünde. 64 KiB HTTPS gezinmede hiçbir şey kazandırmıyor,
        // ayak izini dörtlüyor. BufferPool Aşama 3'ün değil Aşama 3 sonrasının kalemi.
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            while (true) {
                val n = src.read(buffer)
                if (n < 0) {
                    // Karşı taraf FIN gönderdi. İlet ve SADECE bu yönü durdur:
                    // HTTP/1.1 "Connection: close" cevapları gövde sonunu FIN ile
                    // işaretliyor, shutdownOutput olmadan istemci hiç gelmeyecek bir
                    // gövde sonunu sonsuza kadar bekler ("sayfalar yarı yükleniyor").
                    runCatching { dst.flush() }
                    runCatching { dstSocket.shutdownOutput() }
                    return
                }
                dst.write(buffer, 0, n)
                dst.flush()
                local.addAndGet(n.toLong())
                global.addAndGet(n.toLong())
            }
        } catch (e: IOException) {
            // SocketException("Socket closed") beklenen: diğer yön ya da CellularBinder.onLost
            // soketi kapattı. Soketi kapatmak bloklayan read()'i uyandırmanın tek yolu.
            closeBoth()
        } finally {
            if (remaining.decrementAndGet() == 0) closeBoth()
        }
    }

    private fun closeBoth() {
        runCatching { client.close() }
        runCatching { upstream.close() }
    }

    companion object {
        const val BUFFER_SIZE = 16 * 1024
        private const val TAG = "Proxcell"
    }
}
