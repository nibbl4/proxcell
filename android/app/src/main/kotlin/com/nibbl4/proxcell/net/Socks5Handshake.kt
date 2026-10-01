package com.nibbl4.proxcell.net

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress

/**
 * El sıkışma reddedildi.
 *
 * [rep] istemciye yazılacak SOCKS5 REP kodu; **negatifse cevap yazılmaz** — protokolü
 * bilmediğimiz bir istemciye SOCKS5 cevabı göndermek onu daha da şaşırtır.
 */
class Socks5Exception(val rep: Int, message: String) : IOException(message)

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
 * RFC 1928 el sıkışması — **sadece el sıkışma.**
 *
 * Soket açmaz, [CellularBinder]'ı tanımaz, röle bilmez. Stream'lerin sahibi çağıran:
 * Adım 3'te [ConnectionRelay] **aynı** [input] nesnesini alacak. Röle `Socket`'ten
 * stream'i yeniden türetirse istemcinin pipeline'ladığı baytlar atılan tamponda kalır
 * ve sessizce kaybolur.
 *
 * **Kotlin `Byte` işaretli.** NMETHODS, domain uzunluk baytı ve iki port baytı — hepsi
 * `and 0xFF` ister. Beklenen el sıkışma hatalarının çoğu burada yaşıyor.
 */
class Socks5Handshake(
    private val input: DataInputStream,
    private val output: OutputStream,
) {

    /**
     * Selamlaşma + yöntem seçimi + istek. Dönüşte istemci cevabı bekliyor olur.
     *
     * @throws Socks5Exception istek reddedildiyse; [Socks5Exception.rep] yazılacak kodu taşır.
     */
    @Throws(IOException::class)
    fun negotiate(): Socks5Target {
        greet()
        return readRequest()
    }

    /** Adım 2b'de çağrılmıyor — tünel Adım 3'te geliyor. */
    fun replySuccess() = reply(REP_SUCCESS)

    /**
     * Sabit 10 baytlık cevap: `05 | REP | 00 | 01 | 0.0.0.0 | 0`.
     *
     * İstemciler CONNECT için `BND.*`'ı yok sayar; sabit `ATYP=0x01` hücresel yerel
     * adresin IPv6 olma sorusunu da ortadan kaldırıyor.
     *
     * **Cevap vermeden asla kapatma.** curl'ün "proxy el sıkışma ortasında kapattı"
     * teşhisi işe yaramaz; açık bir REP kodu hatanın adını verir.
     */
    fun reply(rep: Int) {
        output.write(
            byteArrayOf(
                VERSION, rep.toByte(), 0x00, ATYP_IPV4,
                0x00, 0x00, 0x00, 0x00,
                0x00, 0x00,
            )
        )
        // Tampon arkasında flush'sız yazılan cevap soket kapanınca kaybolur.
        output.flush()
    }

    /** `VER | NMETHODS | METHODS…` → `05 00` (no-auth) veya `05 FF` + ret. */
    private fun greet() {
        val version = input.readByte().toInt() and 0xFF
        if (version != VERSION_INT) throw Socks5Exception(REP_SILENT, diagnose(version))

        val count = input.readByte().toInt() and 0xFF
        if (count == 0) throw Socks5Exception(REP_SILENT, "NMETHODS=0, bozuk selam")
        val methods = ByteArray(count)
        input.readFully(methods)

        // §10 kimlik doğrulamayı kapattı — sınır ağ parolası. Sadece 0x00 kabul.
        if (methods.none { it == METHOD_NO_AUTH }) {
            output.write(byteArrayOf(VERSION, METHOD_NONE_ACCEPTABLE))
            output.flush()
            throw Socks5Exception(REP_SILENT, "no-auth sunulmadı (yöntemler: ${methods.joinToString { hex(it) }})")
        }
        output.write(byteArrayOf(VERSION, METHOD_NO_AUTH))
        output.flush()
    }

    /** `VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT` */
    private fun readRequest(): Socks5Target {
        val version = input.readByte().toInt() and 0xFF
        if (version != VERSION_INT) throw Socks5Exception(REP_SILENT, "istekte VER=${hex(version)}")

        val cmd = input.readByte().toInt() and 0xFF
        val rsv = input.readByte().toInt() and 0xFF
        val atyp = input.readByte().toInt() and 0xFF

        // RSV'yi logla, reddetme — istemci uyumluluğu ucuz.
        if (rsv != 0x00) lastWarning = "RSV=${hex(rsv)} (0x00 olmalı)"

        // CMD 0x02 BIND / 0x03 UDP ASSOCIATE: §5 UDP'yi kapattı. Adresi ayrıştırmaya
        // gerek yok — cevabı yazıp kapatıyoruz, stream'in senkron kalması önemsiz.
        if (cmd != CMD_CONNECT) {
            throw Socks5Exception(REP_COMMAND_NOT_SUPPORTED, "CMD=${hex(cmd)} desteklenmiyor")
        }

        var host: String? = null
        var literal: InetAddress? = null
        when (atyp) {
            // getByAddress ham baytlardan kurar, DNS'e gitmez.
            ATYP_IPV4_INT -> literal = InetAddress.getByAddress(readBytes(4))
            ATYP_IPV6_INT -> literal = InetAddress.getByAddress(readBytes(16))
            ATYP_DOMAIN_INT -> {
                val length = input.readByte().toInt() and 0xFF
                if (length == 0) throw Socks5Exception(REP_GENERAL_FAILURE, "domain uzunluğu 0")
                // Null sonlandırma yok. IDN'leri istemci punycode'luyor.
                host = String(readBytes(length), Charsets.US_ASCII)
            }
            else -> throw Socks5Exception(REP_ADDRESS_NOT_SUPPORTED, "ATYP=${hex(atyp)} bilinmiyor")
        }

        val hi = input.readByte().toInt() and 0xFF
        val lo = input.readByte().toInt() and 0xFF
        val port = (hi shl 8) or lo
        // `and 0xFF` unutulursa negatif port çıkar ve hata InetSocketAddress'in
        // derinlerinde IllegalArgumentException olarak görünür.
        if (port == 0) throw Socks5Exception(REP_GENERAL_FAILURE, "port 0")

        atypLabel = when (atyp) {
            ATYP_IPV4_INT -> "0x01"
            ATYP_DOMAIN_INT -> "0x03"
            else -> "0x04"
        }
        return Socks5Target(host, literal, port)
    }

    /** Son el sıkışmanın ATYP'si — log satırı için; uzak DNS kanıtı bu değerde. */
    var atypLabel: String? = null
        private set

    /** Reddedilmeyen ama kayda değer bir tuhaflık varsa burada. */
    var lastWarning: String? = null
        private set

    private fun readBytes(count: Int): ByteArray {
        val buffer = ByteArray(count)
        input.readFully(buffer)
        return buffer
    }

    /**
     * İlk baytın ucuz teşhisi. Her satır bir hata ayıklama oturumu kurtarıyor.
     */
    private fun diagnose(first: Int): String = when (first) {
        0x04 -> "SOCKS4 istemci (VER=0x04), desteklenmiyor"
        // Mac'te yanlışlıkla SOCKS yerine HTTP proxy alanı doldurulduğunda tam olarak bu olur.
        'C'.code, 'G'.code, 'P'.code, 'H'.code, 'D'.code, 'O'.code ->
            "HTTP istemci SOCKS portuna geldi ('${first.toChar()}') — HTTP CONNECT Aşama 3"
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
