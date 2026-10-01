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
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * Aşama 2'nin SOCKS5 sunucusu: **bloklayan IO, bağlantı başına thread.**
 *
 * ARCHITECTURE.md §8 bu dosyayı `NioProxyServer.kt` diye listeliyor ama §9 selector döngüsünü
 * açıkça Aşama 3'e koyuyor; bloklayan bir sunucuya o adı vermek içeriğiyle çelişen bir
 * dosya adı bırakırdı. Aşama 3 `NioProxyServer.kt`'yi getirip bunu silecek.
 *
 * **Adım 2b kapsamı:** dinle + SOCKS5 el sıkış + hedefi logla, sonra her isteği
 * reddet. Tünel ([ConnectionRelay]) Adım 3'te, accept döngüsünün bağlantı başına
 * thread açması Adım 4'te geliyor.
 */
class BlockingSocksServer(
    /** Grubun sahibi adres — `P2pState.Active.ownerAddress`'ten gelir, hardcode değil. */
    val boundAddress: String,
    private val port: Int,
    private val binder: CellularBinder,
    private val onState: (ProxyState) -> Unit,
) {

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var running = false

    private val nextId = AtomicLong(0)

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
        Log.i(TAG, "SOCKS5 dinliyor: $boundAddress:$port")
        onState(ProxyState.Listening(boundAddress, port))

        while (running) {
            val client = try {
                listener.accept()
            } catch (e: IOException) {
                // stop() soketi kapattıysa beklenen çıkış.
                if (running) Log.w(TAG, "accept hatası: ${e.message}")
                break
            }
            handle(client)
        }

        runCatching { listener.close() }
        Log.i(TAG, "dinleyici kapandı")
    }

    /**
     * Adım 2b: el sıkış, hedefi logla, **kasten** hata cevabı dön.
     *
     * Tünel Adım 3'ün işi. Bu ara adımın bütün değeri logcat satırında: istemcinin
     * istediği host + port burada görünüyorsa uzak DNS çalışıyor demektir — ve bu
     * kanıt röle yazılmadan alındığı için, Adım 3'te bir şey patlarsa parser'ın temiz
     * olduğunu biliyorsun.
     *
     * **El sıkışma accept döngüsünün kendi thread'inde çalışıyor.** Bağlantı başına
     * thread Adım 3/4'ün kalemi (§9: "havuzları boşver"). Tek laptop hedefi için
     * yeterli, ve 10 sn'lik el sıkışma zaman aşımını gözle görülür kılıyor.
     */
    private fun handle(client: Socket) {
        val id = nextId.incrementAndGet()
        val peer = "${client.inetAddress?.hostAddress}:${client.port}"

        // Wildcard dinlendiği için (bkz. bindWithRetry) grup dışından gelen bağlantılar
        // da kabul edilebiliyor. Hizmet yalnızca P2P alt ağına verilir.
        if (!isGroupClient(client.inetAddress)) {
            Log.w(TAG, "[c$id] $peer grup dışından — reddedildi")
            runCatching { client.close() }
            return
        }
        Log.i(TAG, "[c$id] $peer bağlandı")

        // Bağlanıp hiçbir şey söylemeyen bir istemci olmasa thread'i süresiz tutardı.
        // Gerçek zaman aşımı yönetimi Aşama 3'ün; bu tek satır test oturumunu ayakta
        // tutan iskele. Adım 3 röleden önce bunu 0'layacak.
        runCatching { client.soTimeout = HANDSHAKE_TIMEOUT_MS }

        // Stream'ler burada, tek yerde kuruluyor: Adım 3'te ConnectionRelay AYNI
        // nesneleri alacak. Röle Socket'ten yeniden türetirse istemcinin pipeline'ladığı
        // baytlar atılan tamponda kalır ve sessizce kaybolur.
        val input = DataInputStream(BufferedInputStream(client.getInputStream(), STREAM_BUFFER))
        val output = BufferedOutputStream(client.getOutputStream(), STREAM_BUFFER)
        val handshake = Socks5Handshake(input, output)

        try {
            val target = handshake.negotiate()
            handshake.lastWarning?.let { Log.w(TAG, "[c$id] $it") }
            Log.i(
                TAG,
                "[c$id] ATYP=${handshake.atypLabel} ${target.label} istendi — " +
                    "Adım 2b: tünel yok, REP 0x01",
            )
            handshake.reply(Socks5Handshake.REP_GENERAL_FAILURE)
        } catch (e: Socks5Exception) {
            if (e.rep >= 0) {
                runCatching { handshake.reply(e.rep) }
                // Not: format() mesajdan SONRA uygulanmıyor — e.message içinde bir '%'
                // olursa patlardı. REP ayrı ayrı biçimlendiriliyor.
                val rep = "0x%02X".format(e.rep)
                Log.w(TAG, "[c$id] reddedildi (REP $rep): ${e.message}")
            } else {
                // Protokolü bilmiyoruz; SOCKS5 cevabı yazmak istemciyi daha da şaşırtır.
                Log.w(TAG, "[c$id] cevapsız kapatıldı: ${e.message}")
            }
        } catch (e: SocketTimeoutException) {
            // Ne istediğini bilmiyoruz; yazacak anlamlı bir REP yok.
            Log.w(TAG, "[c$id] el sıkışma zaman aşımı (${HANDSHAKE_TIMEOUT_MS} ms)")
        } catch (e: EOFException) {
            Log.w(TAG, "[c$id] istemci el sıkışma ortasında kapattı")
        } catch (e: IOException) {
            Log.w(TAG, "[c$id] el sıkışma hatası: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { client.close() }
        }
    }

    /**
     * İstemci P2P grubunun alt ağından mı geliyor.
     *
     * Android'in P2P DHCP'si her zaman [boundAddress]'in /24'ünden dağıtıyor
     * (ölçüldü: sahip `192.168.49.1`, istemci `192.168.49.201`).
     */
    private fun isGroupClient(peer: InetAddress?): Boolean {
        if (peer !is Inet4Address) return false
        val owner = runCatching { InetAddress.getByName(boundAddress) }.getOrNull() ?: return false
        if (owner !is Inet4Address) return false
        val a = peer.address
        val b = owner.address
        return a[0] == b[0] && a[1] == b[1] && a[2] == b[2]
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

        private const val STREAM_BUFFER = 8192
        private const val TAG = "Proxcell"
        private const val BACKLOG = 64
        private const val BIND_ATTEMPTS = 5
        private const val BIND_RETRY_MS = 300L
    }
}
