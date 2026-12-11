package com.nibbl4.proxcell.net

import android.net.InetAddresses
import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * HTTP proxy el sıkışması — ikinci portun (8080) protokolü.
 *
 * **Niçin SOCKS5 yetmedi (ARCHITECTURE.md §6, §10).** Windows'un SOCKS desteği zayıf ve NetShare
 * de PAC yoluna gitmiş; Firefox ise macOS'un sistem SOCKS ayarını devralmıyor görünüyor.
 * İkisinin de sağlam devraldığı şey sistem **HTTP proxy** ayarı. Proje iki hedef
 * istemciden birini (Windows) hiç deneyemedi; bu port o kapıyı açıyor.
 *
 * **İki biçim, tek ayrıştırıcı.** Sistem HTTP proxy ayarlandığında istemci iki farklı
 * şekilde konuşuyor:
 *
 * | İstek | Biçim | Bizim işimiz |
 * | --- | --- | --- |
 * | `https://…` | `CONNECT host:443 HTTP/1.1` | Kör tünel — TLS'e dokunulmuyor (§5) |
 * | `http://…` | `GET http://host/yol HTTP/1.1` (absolute-form) | Başlık yeniden yazılıyor (Adım 3b) |
 *
 * **Düz HTTP'nin zor kısmı keep-alive'dı.** Bir proxy bağlantısı arka arkaya *farklı*
 * host'lara istek taşıyabiliyor; körü körüne röle yapan bir proxy ikinci isteği yanlış
 * sunucuya gönderir — sessiz ve kötü bir hata. Gerçek çözümü cevabı ayrıştırmak
 * (`Content-Length`/chunked), yani tam bir HTTP proxy yazmak; §10 onu kapsam dışı
 * bırakıyor. Gerek de kalmadı: istek başlığı yeniden yazılırken **`Connection: close`**
 * konuyor. Sunucu cevabı verip kapatıyor, cevabın kendi `Connection: close`'u istemciye
 * olduğu gibi geçiyor, istemci sonraki istek için yeni bağlantı açıyor — tek bağlantı,
 * tek istek, tek host. Bedeli istek başına bir TCP el sıkışması; düz HTTP zaten seyrek ve
 * TLS maliyeti yok. **Cevaba hiç dokunulmuyor.**
 *
 * `Socks5Handshake` ile aynı sözleşme: bloklamıyor, soket görmüyor, eksik baytta
 * [ProxyHandshake.Step.NeedMore] dönüp tamponu olduğu gibi bırakıyor.
 */
class HttpProxyHandshake(
    /** İstek proxy'nin kendisine geldiğinde sunulacak PAC ve kurulum sayfası. */
    private val pages: SetupPages? = null,
) : ProxyHandshake {

    private var done = false

    override val bufferSize get() = BUFFER_SIZE

    /**
     * Ret cevabı durum satırı + başlık + okunabilir gövde: en uzun hal ~300 bayt.
     * 1 KiB rahat yetiyor ve yalnız el sıkışma süresince duruyor.
     */
    override val controlBufferSize get() = 1024

    override var lastWarning: String? = null
        private set

    /** CONNECT mi absolute-form mu — cevabın şeklini bu belirliyor. */
    private var tunnelMode = true

    /** Düz HTTP'de upstream'e gidecek yeniden yazılmış başlık. */
    private var rewritten: ByteArray = ProxyHandshake.EMPTY

    override fun feed(buffer: ByteBuffer): ProxyHandshake.Step {
        if (done) return ProxyHandshake.Step.NeedMore

        val start = buffer.position()
        val headEnd = findHeadEnd(buffer)
        if (headEnd < 0) {
            // Başlık bloğu bitmemiş. Tamponu doldurmaya devam — ama sonsuza kadar değil.
            if (buffer.remaining() >= MAX_HEAD) {
                done = true
                return ProxyHandshake.Step.Reject(
                    Rep.GENERAL_FAILURE,
                    "başlık bloğu $MAX_HEAD baytı aştı",
                )
            }
            return ProxyHandshake.Step.NeedMore
        }

        // Başlığın tamamı elimizde: tüketiyoruz, artanlar (TLS ClientHello ya da POST
        // gövdesi) tamponda kalıyor ve röleye devredilecek.
        val head = ByteArray(headEnd - start)
        buffer.get(head)
        done = true

        // ISO-8859-1: her bayt tek karaktere birebir eşleniyor, yani 3b'de başlığı geri
        // bayta çevirirken hiçbir şey bozulmuyor. HTTP başlıkları zaten ASCII.
        val text = String(head, Charsets.ISO_8859_1)
        val lines = text.split("\r\n")
        val requestLine = lines.firstOrNull().orEmpty()
        if (requestLine.length > MAX_REQUEST_LINE) {
            return ProxyHandshake.Step.Reject(Rep.GENERAL_FAILURE, "istek satırı çok uzun")
        }

        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            return ProxyHandshake.Step.Reject(
                Rep.GENERAL_FAILURE,
                "bozuk istek satırı: ${requestLine.take(80)}",
            )
        }
        val method = parts[0]
        val targetSpec = parts[1]

        return if (method.equals("CONNECT", ignoreCase = true)) {
            tunnelMode = true
            connect(targetSpec)
        } else {
            tunnelMode = false
            absoluteForm(method, targetSpec, parts[2], lines)
        }
    }

    /**
     * `GET http://host/yol HTTP/1.1` — proxy'ye gelen düz HTTP isteği.
     *
     * İstek satırı origin-form'a çevriliyor, hop-by-hop başlıklar atılıyor ve
     * `Connection: close` ekleniyor. Sonuç [upstreamPrefix]'ten çıkıp upstream'e,
     * istemciden artan gövde baytlarından önce gidiyor.
     */
    private fun absoluteForm(
        method: String,
        uri: String,
        version: String,
        lines: List<String>,
    ): ProxyHandshake.Step {
        if (!uri.startsWith(SCHEME, ignoreCase = true)) {
            // Origin-form (`GET /yol`): istek proxy'nin kendisine. PAC ve kurulum sayfası
            // buradan çıkıyor — işletim sistemi PAC'i doğrudan, proxy'siz çekiyor.
            serveSelf(method, uri, lines)?.let { return it }
            // Başka bir yol ya da `OPTIONS *`: istemci bizi proxy değil hedef sanıyor.
            // Mesaj tarayıcıda görünecek.
            return ProxyHandshake.Step.Reject(
                Rep.COMMAND_NOT_SUPPORTED,
                "proxy isteği değil ($method ${uri.take(60)})",
            )
        }

        var authority = uri.substring(SCHEME.length)
        val slash = authority.indexOf('/')
        val path = if (slash < 0) "/" else authority.substring(slash)
        if (slash >= 0) authority = authority.substring(0, slash)
        // `user:pass@host` — kimlik bilgisi upstream'e taşınmıyor.
        authority.lastIndexOf('@').let { if (it >= 0) authority = authority.substring(it + 1) }

        val (host, port) = splitHostPort(authority)
            ?: return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "hedef ayrıştırılamadı: ${uri.take(80)}",
            )
        val realPort = port ?: DEFAULT_HTTP_PORT
        if (realPort !in 1..65535) {
            return ProxyHandshake.Step.Reject(Rep.ADDRESS_NOT_SUPPORTED, "geçersiz port: $realPort")
        }

        // Proxy'si elle ayarlı bir tarayıcı kurulum sayfasını açarsa istek bize
        // absolute-form geliyor. Hücresel ağdan kendimize bağlanmaya çalışmak yerine sun.
        if (pages != null && host == pages.host && realPort == pages.httpPort) {
            serveSelf(method, path, lines)?.let { return it }
        }

        rewritten = rewriteHead("$method $path $version", lines.drop(1))
        return ProxyHandshake.Step.Ready(target(host, realPort))
    }

    /**
     * Başlığı yeniden yazar: origin-form istek satırı + hop-by-hop'suz başlıklar +
     * `Connection: close`.
     *
     * Atılan başlıklar bağlantıya aittir, mesaja değil (RFC 7230 §6.1) ve upstream'e
     * taşınmaları yanlış olur. `Transfer-Encoding` **atılmıyor**: gövde onunla
     * çerçeveleniyor ve biz gövdeyi olduğu gibi aktarıyoruz.
     */
    private fun rewriteHead(requestLine: String, headerLines: List<String>): ByteArray {
        val out = StringBuilder(requestLine).append(CRLF)
        for (line in headerLines) {
            if (line.isEmpty()) continue
            val name = line.substringBefore(':').trim().lowercase()
            if (name in HOP_BY_HOP) continue
            out.append(line).append(CRLF)
        }
        // Bu bağlantı tek istek taşıyacak — keep-alive belirsizliğinin tamamı burada bitiyor.
        out.append("Connection: close").append(CRLF).append(CRLF)
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * [SetupPages]'in yollarından biriyse hazır cevap; değilse null.
     *
     * `Accept`'te `text/html` olup olmadığı kökte (`/`) sayfa ile PAC arasında seçiyor:
     * tarayıcı gezinmesi her zaman `text/html` ister, sistemin PAC çekicisi (macOS
     * CFNetwork, Windows WinHTTP) istemez. Böylece ayar kutusuna `192.168.49.1:8080`
     * yazmak yetiyor.
     */
    private fun serveSelf(method: String, path: String, lines: List<String>): ProxyHandshake.Step? {
        if (pages == null) return null
        val head = method.equals("HEAD", ignoreCase = true)
        if (!head && !method.equals("GET", ignoreCase = true)) return null
        val wantsHtml = lines.any {
            it.startsWith("accept:", ignoreCase = true) && it.contains("text/html", ignoreCase = true)
        }
        val bytes = pages.respond(path, head, wantsHtml) ?: return null
        return ProxyHandshake.Step.Serve(bytes, "sunuldu: $method ${path.take(60)}")
    }

    /** `CONNECT host:port HTTP/1.1` — authority-form, port zorunlu. */
    private fun connect(spec: String): ProxyHandshake.Step {
        val (host, port) = splitHostPort(spec)
            ?: return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "CONNECT hedefi ayrıştırılamadı: ${spec.take(80)}",
            )
        if (port == null) {
            return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "CONNECT'te port zorunlu: ${spec.take(80)}",
            )
        }
        if (port !in 1..65535) {
            return ProxyHandshake.Step.Reject(Rep.ADDRESS_NOT_SUPPORTED, "geçersiz port: $port")
        }
        return ProxyHandshake.Step.Ready(target(host, port))
    }

    /**
     * Sayısal adresi DNS'e sokmadan ayırıyoruz.
     *
     * SOCKS5'te bunu ATYP bayrağı söylüyordu; HTTP'de hedef metin, yani ayrımı biz
     * yapmalıyız. `InetAddresses.isNumericAddress` (API 29+, minSdk 33) ad çözümlemesi
     * yapmadan karar veriyor — `getByName` ile aynı şey değil, o bir adı DNS'e sorar.
     */
    private fun target(host: String, port: Int): ProxyTarget =
        if (InetAddresses.isNumericAddress(host)) {
            ProxyTarget(null, InetAddress.getByName(host), port)
        } else {
            ProxyTarget(host, null, port)
        }

    /** `host:port`, `host`, `[v6]:port`, `[v6]` → (host, port?) */
    private fun splitHostPort(spec: String): Pair<String, Int?>? {
        if (spec.isEmpty()) return null
        if (spec.startsWith('[')) {
            val close = spec.indexOf(']')
            if (close < 0) return null
            val host = spec.substring(1, close)
            if (host.isEmpty()) return null
            val rest = spec.substring(close + 1)
            if (rest.isEmpty()) return host to null
            if (!rest.startsWith(':')) return null
            return host to rest.drop(1).toIntOrNull()
        }
        val colon = spec.lastIndexOf(':')
        if (colon < 0) return spec to null
        val host = spec.substring(0, colon)
        if (host.isEmpty()) return null
        return host to spec.substring(colon + 1).toIntOrNull()
    }

    /**
     * `\r\n\r\n`'in **sonrasındaki** indeks, yoksa -1. Tampon ilerletilmiyor.
     *
     * Yalnız CRLF kabul ediliyor: HTTP/1.1 bunu şart koşuyor ve tarayıcılarla curl
     * istisnasız böyle gönderiyor. Çıplak `\n\n` kabul etmek, araya giren bir vekilin
     * başlık sınırını bizden farklı görmesi anlamına gelir.
     */
    private fun findHeadEnd(buffer: ByteBuffer): Int {
        var i = buffer.position()
        val limit = buffer.limit() - 3
        while (i < limit) {
            if (buffer.get(i) == CR && buffer.get(i + 1) == LF &&
                buffer.get(i + 2) == CR && buffer.get(i + 3) == LF
            ) {
                return i + 4
            }
            i++
        }
        return -1
    }

    override fun replySuccess(): ByteArray = if (tunnelMode) {
        // Gövde yok, başlık yok: bu satırdan sonrası istemciyle hedef arasında.
        "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    } else {
        // Düz HTTP'de cevabı sunucu yazıyor (Adım 3b).
        ProxyHandshake.EMPTY
    }

    /**
     * [Rep] kodunu HTTP durum satırına çevirir.
     *
     * Gövdeye tek satır Türkçe açıklama konuyor: tarayıcıda "bu site açılamadı" yerine
     * **sebebi** görünsün. §7 uygulamanın işini sessiz başarısızlığı önlemek diye
     * tanımlıyor; proxy'nin hata sayfası da o işin parçası.
     */
    override fun upstreamPrefix(): ByteArray = rewritten

    override fun reply(rep: Int): ByteArray {
        val (code, reason, detail) = when (rep) {
            Rep.NETWORK_UNREACHABLE ->
                Triple(502, "Bad Gateway", "Telefonun hücresel ağı yok — dış bağlantı açılamadı.")
            Rep.HOST_UNREACHABLE ->
                Triple(502, "Bad Gateway", "Hedefe ulaşılamadı ya da adı çözümlenemedi.")
            Rep.CONNECTION_REFUSED ->
                Triple(502, "Bad Gateway", "Hedef bağlantıyı reddetti.")
            Rep.COMMAND_NOT_SUPPORTED ->
                Triple(405, "Method Not Allowed", "Bu porta proxy isteği bekleniyor.")
            Rep.ADDRESS_NOT_SUPPORTED ->
                Triple(400, "Bad Request", "Hedef adresi ayrıştırılamadı.")
            else ->
                Triple(502, "Bad Gateway", "İstek karşılanamadı.")
        }
        val body = "Proxcell: $detail\n"
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            // Bu bağlantı bitti: istemci yeniden kullanmaya çalışmasın.
            append("Connection: close\r\n\r\n")
        }
        return head.toByteArray(Charsets.ISO_8859_1) + bytes
    }

    companion object {
        /**
         * El sıkışma tamponu — SOCKS5'in 512'sinin yerine 8 KiB.
         *
         * Tarayıcı bir CONNECT'te 300-900 bayt başlık gönderiyor (User-Agent, çerez yok),
         * ama absolute-form istekte çerezlerle birlikte kilobaytlara çıkabiliyor. Tampon
         * yalnız HTTP portundaki bağlantılar için ayrıldığı için SOCKS tarafı bu bedeli
         * ödemiyor (bkz. [ProxyHandshake.bufferSize]).
         */
        const val BUFFER_SIZE = 8 * 1024

        /** Bu boyuta kadar başlık biriktiriyoruz; aşarsa açık ret. */
        private const val MAX_HEAD = BUFFER_SIZE - 512

        private const val MAX_REQUEST_LINE = 4 * 1024

        private const val CR: Byte = 0x0D
        private const val LF: Byte = 0x0A
        private const val CRLF = "\r\n"
        private const val SCHEME = "http://"
        private const val DEFAULT_HTTP_PORT = 80

        /**
         * Bağlantıya ait, mesaja değil (RFC 7230 §6.1) — upstream'e taşınmıyor.
         *
         * `Transfer-Encoding` bilerek listede **yok**: gövdeyi çerçeveleyen başlık o ve
         * gövde olduğu gibi aktarılıyor.
         */
        private val HOP_BY_HOP = setOf(
            "proxy-connection",
            "proxy-authorization",
            "connection",
            "keep-alive",
        )
    }
}
