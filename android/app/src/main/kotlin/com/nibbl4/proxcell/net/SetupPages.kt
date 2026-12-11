package com.nibbl4.proxcell.net

/**
 * HTTP portunun (8080) kendi sunduğu iki sabit cevap: **PAC dosyası** ve **kurulum sayfası.**
 *
 * **Niçin.** Proxy ayarını elle girmek ("HTTP proxy: 192.168.49.1:8080") ev ağına dönünce
 * interneti kesiyor; kullanıcı her seferinde ayarı açıp kapatmak zorunda kalıyor. PAC
 * adresi ise telefon ağı dışında erişilemiyor ve macOS ile Windows o durumda **doğrudan
 * bağlantıya düşüyor**: ayar bir kez girilir ve unutulur. Bu NetShare'in modeli (§10).
 * Dizüstüne hiçbir program kurulmuyor.
 *
 * **Sınır.** PAC'i yalnız sistem proxy ayarını okuyan uygulamalar devralıyor. Node
 * (the coding assistant) okumuyor; sayfa onun için `HTTPS_PROXY` satırını veriyor.
 *
 * Saf Kotlin, Android API'si yok. Adres ve portlar motordan geliyor, cevaplar bir kez
 * üretilip saklanıyor: istek başına tahsis yok.
 */
class SetupPages(val host: String, val httpPort: Int, private val socksPort: Int) {

    val pacUrl: String get() = "http://$host:$httpPort/$PAC_PATH"

    /** Ayar kutusuna yazılacak kısa biçim: kök, tarayıcı olmayan isteğe PAC veriyor. */
    val shortPacUrl: String get() = "http://$host:$httpPort"

    /**
     * `dnsResolve` ve `isInNet` **bilerek yok**: grupta DNS yok, ikisi de her istekte
     * zaman aşımına kadar takılır. Karar yalnız host adının metnine bakıyor.
     */
    val pac: String = """
        |function FindProxyForURL(url, host) {
        |  if (isPlainHostName(host) ||
        |      shExpMatch(host, "localhost") ||
        |      shExpMatch(host, "*.local") ||
        |      shExpMatch(host, "127.*") ||
        |      shExpMatch(host, "10.*") ||
        |      shExpMatch(host, "169.254.*") ||
        |      shExpMatch(host, "192.168.*")) {
        |    return "DIRECT";
        |  }
        |  return "PROXY $host:$httpPort; SOCKS5 $host:$socksPort";
        |}
        |""".trimMargin()

    val index: String = buildIndex()

    private val pacResponse = response("application/x-ns-proxy-autoconfig", pac)
    private val indexResponse = response("text/html; charset=utf-8", index)

    /**
     * Yol için hazır HTTP cevabı; bu iki yoldan biri değilse null.
     *
     * @param head HEAD isteği: yalnız başlık.
     * @param wantsHtml istek `text/html` kabul ediyor (tarayıcı). Kökte sayfa ile PAC
     *   arasında seçen tek şey bu.
     */
    fun respond(path: String, head: Boolean, wantsHtml: Boolean = true): ByteArray? {
        val full = when (path.substringBefore('?')) {
            "/" -> if (wantsHtml) indexResponse else pacResponse
            "/index.html" -> indexResponse
            "/$PAC_PATH", "/wpad.dat" -> pacResponse
            else -> return null
        }
        return if (head) full.copyOf(full.headEnd()) else full
    }

    private fun response(contentType: String, body: String): ByteArray {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            // Telefon adresi ya da portu değişirse eski PAC takılı kalmasın.
            append("Cache-Control: no-cache\r\n")
            // Kök iki cevap veriyor; ara bellek ikisini karıştırmasın.
            append("Vary: Accept\r\n")
            append("Connection: close\r\n\r\n")
        }
        return headers.toByteArray(Charsets.ISO_8859_1) + bytes
    }

    private fun ByteArray.headEnd(): Int {
        for (i in 0 until size - 3) {
            if (this[i] == CR && this[i + 1] == LF && this[i + 2] == CR && this[i + 3] == LF) return i + 4
        }
        return size
    }

    private fun buildIndex(): String {
        val proxy = "http://$host:$httpPort"
        return """
        |<!DOCTYPE html>
        |<html lang="tr"><head><meta charset="utf-8">
        |<meta name="viewport" content="width=device-width,initial-scale=1">
        |<title>Proxcell</title>
        |<style>
        |body{font:16px/1.5 -apple-system,"Segoe UI",sans-serif;max-width:560px;margin:40px auto;padding:0 20px;color:#1b1b1f}
        |h1{font-size:22px;margin:0 0 4px}p.sub{color:#5f5f66;margin:0 0 28px}
        |h2{font-size:16px;margin:24px 0 6px}
        |.row{display:flex;gap:8px;align-items:center}
        |code{flex:1;background:#f2f2f5;border-radius:8px;padding:10px 12px;font:14px ui-monospace,Menlo,Consolas,monospace;user-select:all;overflow-wrap:anywhere}
        |button{border:0;border-radius:8px;padding:10px 14px;background:#2d5bd7;color:#fff;font:inherit;cursor:pointer}
        |ol{margin:6px 0 0;padding-left:20px;color:#3a3a40}small{color:#5f5f66}
        |@media(prefers-color-scheme:dark){body{background:#141416;color:#ececf0}code{background:#26262b}ol,p.sub,small{color:#a8a8b0}}
        |</style></head><body>
        |<h1>Proxcell</h1>
        |<p class="sub">Bu adresi bilgisayarının proxy ayarına bir kez gir. Ev ağına dönünce bir şey kapatman gerekmez.</p>
        |<div class="row"><code id="pac">$shortPacUrl</code><button data-copy="pac">Kopyala</button></div>
        |
        |<h2>macOS</h2>
        |<ol><li>Sistem Ayarları › Wi-Fi › bu ağın yanındaki <b>Ayrıntılar</b></li>
        |<li><b>Proxy'ler</b> › <b>Otomatik proxy yapılandırması</b>'nı aç, adresi yapıştır</li></ol>
        |
        |<h2>Windows</h2>
        |<ol><li>Ayarlar › Ağ ve İnternet › <b>Proxy</b></li>
        |<li><b>Kurulum betiği kullan</b> › Ayarla, adresi yapıştır, Kaydet</li></ol>
        |
        |<h2>Linux</h2>
        |<ol><li>Ayarlar › Ağ › <b>Ağ Vekil Sunucusu</b> › <b>Otomatik</b></li>
        |<li>Yapılandırma URL'sine adresi yapıştır</li></ol>
        |
        |<h2>Elle kurulum</h2>
        |<p><small>Otomatik adres çalışmazsa ya da bir uygulama sistem ayarını okumuyorsa:</small></p>
        |<div class="row"><code id="http">$host:$httpPort</code><button data-copy="http">Kopyala</button></div>
        |<p><small>HTTP proxy. SOCKS5 isteyen uygulamalar için:</small></p>
        |<div class="row"><code id="socks">$host:$socksPort</code><button data-copy="socks">Kopyala</button></div>
        |
        |<h2>Komut satırı</h2>
        |<p><small>Terminal araçları sistem ayarını okumaz. Terminale yapıştır, o pencere boyunca geçerli:</small></p>
        |<div class="row"><code id="sh">export HTTPS_PROXY=$proxy HTTP_PROXY=$proxy</code><button data-copy="sh">Kopyala</button></div>
        |<p><small>Windows PowerShell:</small></p>
        |<div class="row"><code id="ps">${'$'}env:HTTPS_PROXY="$proxy"; ${'$'}env:HTTP_PROXY="$proxy"</code><button data-copy="ps">Kopyala</button></div>
        |
        |<script>
        |document.querySelectorAll("button[data-copy]").forEach(function(b){b.onclick=function(){
        |var r=document.createRange();r.selectNodeContents(document.getElementById(b.dataset.copy));
        |var s=getSelection();s.removeAllRanges();s.addRange(r);
        |try{document.execCommand("copy");b.textContent="Kopyalandı"}catch(e){}
        |setTimeout(function(){b.textContent="Kopyala"},1500)}})
        |</script>
        |</body></html>
        |""".trimMargin()
    }

    companion object {
        const val PAC_PATH = "proxy.pac"
        private const val CR: Byte = 0x0D
        private const val LF: Byte = 0x0A
    }
}
