package com.nibbl4.proxcell.net

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * İstemcinin bağlanmak istediği hedef.
 *
 * [host] ve [literal]'den tam olarak biri dolu: domain geldiyse [host] (çözümleme
 * hücresel ağa mühürlü resolver'ın işi — [CellularBinder.resolve]), IP literal geldiyse
 * [literal] (ham baytlardan kuruldu, DNS'e hiç gidilmedi).
 */
data class Socks5Target(
    val host: String?,
    val literal: InetAddress?,
    val port: Int,
) {
    val label: String get() = "${host ?: literal?.hostAddress}:$port"
}

/**
 * RFC 1928 el sıkışması — **sadece el sıkışma**, ve **bloklamadan.**
 *
 * Soket açmaz, [CellularBinder]'ı tanımaz, röle bilmez, kanal görmez: tek girdisi bir
 * [ByteBuffer], tek çıktısı bir [Step].
 *
 * **Neden artımlı (Aşama 3 / Adım 1).** Aşama 2'de gövde `DataInputStream.readFully()`
 * ile bloklayordu ve bağlantı başına bir thread vardı. Selector döngüsünde bloklamak
 * yasak: tek thread bütün bağlantılara hizmet veriyor, bir istemcinin yarım gönderdiği
 * selam hepsini kitlerdi. El sıkışma ise minik ve sabit formatlı (ARCHITECTURE.md §2: "4 kısa
 * ikili mesaj") — eksik bayt gelince [Step.NeedMore] dönüp tamponu olduğu gibi bırakmak
 * yeterli. Aşama 3 / Adım 3'ün HTTP CONNECT'i de aynı şekle ihtiyaç duyacak.
 *
 * **Kotlin `Byte` işaretli.** NMETHODS, domain uzunluk baytı ve iki port baytı — hepsi
 * `and 0xFF` ister. Beklenen el sıkışma hatalarının çoğu burada yaşıyor.
 *
 * Çağrı sözleşmesi: [feed]'e verilen tampon **drain modunda** (flip'lenmiş) olmalı.
 * Ayrıştırıcı tükettiği kadarını ilerletir; yetmeyen bir mesajda `position`'ı mesajın
 * başına geri alır, yani çağıran tamponu `compact()` ile doldurmaya devam edebilir.
 */
class Socks5Handshake {

    /** [feed]'in tek turda verdiği sonuç. */
    sealed interface Step {
        /** Mesaj yarım geldi; tampon dokunulmadı. Daha fazla bayt oku, tekrar çağır. */
        data object NeedMore : Step

        /**
         * İstemciye yazılacak ara cevap (yöntem seçimi). Yazıldıktan sonra [feed] yine
         * çağrılmalı: istemci selamı ve isteği aynı TCP segmentinde gönderebiliyor
         * (curl tam bunu yapıyor).
         */
        class Write(val bytes: ByteArray) : Step

        /** El sıkışma tamam; sırada upstream var. */
        class Ready(val target: Socks5Target) : Step

        /**
         * Reddedildi.
         *
         * @param rep istemciye yazılacak REP kodu; [REP_SILENT] ise cevap yazılmaz.
         * @param preface REP'ten önce yazılacak ham bayt (yöntem reddi `05 FF`).
         */
        class Reject(val rep: Int, val message: String, val preface: ByteArray? = null) : Step
    }

    private enum class State { GREET, REQUEST, DONE }

    private var state = State.GREET

    /** Son el sıkışmanın ATYP'si — log satırı için; uzak DNS kanıtı bu değerde. */
    var atypLabel: String? = null
        private set

    /** Reddedilmeyen ama kayda değer bir tuhaflık varsa burada. */
    var lastWarning: String? = null
        private set

    /**
     * Tampondaki baytları tüketir.
     *
     * Her mesaj **ya tamamen** okunur ya da hiç: yetmezse `position` mesajın başına
     * döner. Tampon kapasitesi bir mesajı taşıyacak kadar olmalı (en büyük istek
     * 4 + 1 + 255 + 2 = 262 bayt, en büyük selam 2 + 255 = 257).
     */
    fun feed(buffer: ByteBuffer): Step = when (state) {
        State.GREET -> greet(buffer)
        State.REQUEST -> request(buffer)
        // Ready ya da Reject döndükten sonra çağrılmaz; yine de sessiz kalsın —
        // "bir daha ayrıştırmaya çalışma" durumu tek yerde.
        State.DONE -> Step.NeedMore
    }

    /**
     * Sabit 10 baytlık cevap: `05 | REP | 00 | 01 | 0.0.0.0 | 0`.
     *
     * İstemciler CONNECT için `BND.*`'ı yok sayar; sabit `ATYP=0x01` hücresel yerel
     * adresin IPv6 olma sorusunu da ortadan kaldırıyor.
     *
     * **Cevap vermeden asla kapatma.** curl'ün "proxy el sıkışma ortasında kapattı"
     * teşhisi işe yaramaz; açık bir REP kodu hatanın adını verir. Selector'da bu kural
     * bir adım daha ileri gidiyor: cevap tampona konur ve **tampon boşalmadan soket
     * kapatılmaz** (bkz. `NioProxyServer.closeAfterFlush`).
     */
    fun reply(rep: Int): ByteArray = byteArrayOf(
        VERSION, rep.toByte(), 0x00, ATYP_IPV4,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00,
    )

    fun replySuccess(): ByteArray = reply(REP_SUCCESS)

    /** `VER | NMETHODS | METHODS…` → `05 00` (no-auth) veya `05 FF` + ret. */
    private fun greet(buffer: ByteBuffer): Step {
        val start = buffer.position()
        if (buffer.remaining() < 2) return Step.NeedMore

        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION_INT) return Step.Reject(REP_SILENT, diagnose(version))

        val count = buffer.get().toInt() and 0xFF
        if (count == 0) return Step.Reject(REP_SILENT, "NMETHODS=0, bozuk selam")
        if (buffer.remaining() < count) {
            buffer.position(start)
            return Step.NeedMore
        }
        val methods = ByteArray(count)
        buffer.get(methods)

        // §10 kimlik doğrulamayı kapattı — sınır ağ parolası. Sadece 0x00 kabul.
        if (methods.none { it == METHOD_NO_AUTH }) {
            state = State.DONE
            return Step.Reject(
                REP_SILENT,
                "no-auth sunulmadı (yöntemler: ${methods.joinToString { hex(it) }})",
                preface = byteArrayOf(VERSION, METHOD_NONE_ACCEPTABLE),
            )
        }
        state = State.REQUEST
        return Step.Write(byteArrayOf(VERSION, METHOD_NO_AUTH))
    }

    /** `VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT` */
    private fun request(buffer: ByteBuffer): Step {
        val start = buffer.position()
        if (buffer.remaining() < 4) return Step.NeedMore

        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION_INT) return Step.Reject(REP_SILENT, "istekte VER=${hex(version)}")

        val cmd = buffer.get().toInt() and 0xFF
        val rsv = buffer.get().toInt() and 0xFF
        val atyp = buffer.get().toInt() and 0xFF

        // RSV'yi logla, reddetme — istemci uyumluluğu ucuz.
        if (rsv != 0x00) lastWarning = "RSV=${hex(rsv)} (0x00 olmalı)"

        // CMD 0x02 BIND / 0x03 UDP ASSOCIATE: §5 UDP'yi kapattı. Adresi ayrıştırmaya
        // gerek yok — cevabı yazıp kapatıyoruz, tamponun senkron kalması önemsiz.
        if (cmd != CMD_CONNECT) {
            state = State.DONE
            return Step.Reject(REP_COMMAND_NOT_SUPPORTED, "CMD=${hex(cmd)} desteklenmiyor")
        }

        // Adres + port tek parça olarak isteniyor: yetmezse başa dönüp bir dahaki tura
        // bırakıyoruz. Yarım ayrıştırıp durum saklamak, bu kadar küçük bir mesaj için
        // taşıdığı hata riskine değmez.
        val addressLength = when (atyp) {
            ATYP_IPV4_INT -> 4
            ATYP_IPV6_INT -> 16
            ATYP_DOMAIN_INT -> {
                if (buffer.remaining() < 1) {
                    buffer.position(start)
                    return Step.NeedMore
                }
                val length = buffer.get(buffer.position()).toInt() and 0xFF
                if (length == 0) {
                    state = State.DONE
                    return Step.Reject(REP_GENERAL_FAILURE, "domain uzunluğu 0")
                }
                length + 1
            }
            else -> {
                state = State.DONE
                return Step.Reject(REP_ADDRESS_NOT_SUPPORTED, "ATYP=${hex(atyp)} bilinmiyor")
            }
        }
        if (buffer.remaining() < addressLength + 2) {
            buffer.position(start)
            return Step.NeedMore
        }

        var host: String? = null
        var literal: InetAddress? = null
        when (atyp) {
            // getByAddress ham baytlardan kurar, DNS'e gitmez.
            ATYP_IPV4_INT -> literal = InetAddress.getByAddress(read(buffer, 4))
            ATYP_IPV6_INT -> literal = InetAddress.getByAddress(read(buffer, 16))
            else -> {
                val length = buffer.get().toInt() and 0xFF
                // Null sonlandırma yok. IDN'leri istemci punycode'luyor.
                host = String(read(buffer, length), Charsets.US_ASCII)
            }
        }

        val hi = buffer.get().toInt() and 0xFF
        val lo = buffer.get().toInt() and 0xFF
        val port = (hi shl 8) or lo
        // `and 0xFF` unutulursa negatif port çıkar ve hata InetSocketAddress'in
        // derinlerinde IllegalArgumentException olarak görünür.
        if (port == 0) {
            state = State.DONE
            return Step.Reject(REP_GENERAL_FAILURE, "port 0")
        }

        atypLabel = when (atyp) {
            ATYP_IPV4_INT -> "0x01"
            ATYP_DOMAIN_INT -> "0x03"
            else -> "0x04"
        }
        state = State.DONE
        return Step.Ready(Socks5Target(host, literal, port))
    }

    private fun read(buffer: ByteBuffer, count: Int): ByteArray {
        val bytes = ByteArray(count)
        buffer.get(bytes)
        return bytes
    }

    /**
     * İlk baytın ucuz teşhisi. Her satır bir hata ayıklama oturumu kurtarıyor.
     */
    private fun diagnose(first: Int): String = when (first) {
        0x04 -> "SOCKS4 istemci (VER=0x04), desteklenmiyor"
        // Mac'te yanlışlıkla SOCKS yerine HTTP proxy alanı doldurulduğunda tam olarak bu olur.
        'C'.code, 'G'.code, 'P'.code, 'H'.code, 'D'.code, 'O'.code ->
            "HTTP istemci SOCKS portuna geldi ('${first.toChar()}') — HTTP CONNECT Adım 3"
        0x16 -> "TLS ClientHello geldi — istemci proxy'yi hedef sanıyor"
        else -> "bilinmeyen protokol, ilk bayt ${hex(first)}"
    }

    private fun hex(value: Int) = "0x%02X".format(value)
    private fun hex(value: Byte) = hex(value.toInt() and 0xFF)

    companion object {
        const val REP_SUCCESS = 0x00
        const val REP_GENERAL_FAILURE = 0x01
        const val REP_NETWORK_UNREACHABLE = 0x03
        const val REP_HOST_UNREACHABLE = 0x04
        const val REP_CONNECTION_REFUSED = 0x05
        const val REP_COMMAND_NOT_SUPPORTED = 0x07
        const val REP_ADDRESS_NOT_SUPPORTED = 0x08

        /** Gerçek bir REP değil: "cevap yazma, sessizce kapat". */
        const val REP_SILENT = -1

        /**
         * El sıkışma tamponu. En büyük istek 262 bayt (4 + 1 + 255 domain + 2 port),
         * en büyük selam 257; 512 ikisini de bir mesajın tamamı olarak taşıyor ve
         * selam + istek aynı segmentte geldiğinde (curl) de yetiyor.
         */
        const val BUFFER_SIZE = 512

        private const val VERSION: Byte = 0x05
        private const val VERSION_INT = 0x05
        private const val CMD_CONNECT = 0x01
        private const val ATYP_IPV4: Byte = 0x01
        private const val ATYP_IPV4_INT = 0x01
        private const val ATYP_DOMAIN_INT = 0x03
        private const val ATYP_IPV6_INT = 0x04
        private const val METHOD_NO_AUTH: Byte = 0x00
        private const val METHOD_NONE_ACCEPTABLE: Byte = 0xFF.toByte()
    }
}
