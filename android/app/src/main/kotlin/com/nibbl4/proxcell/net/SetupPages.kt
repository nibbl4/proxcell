package com.nibbl4.proxcell.net

/**
 * The two fixed replies the HTTP port (8080) serves itself: **the PAC file** and **the setup page.**
 *
 * **Why.** Entering the proxy setting by hand ("HTTP proxy: 192.168.49.1:8080") cuts off the
 * internet when returning to the home network; the user has to turn the setting on and off every
 * time. A PAC address, on the other hand, is unreachable outside the phone's network and macOS and
 * Windows then **fall back to a direct connection**: the setting is entered once and forgotten.
 * This is the model used by the closed-source app this project replaces (ARCHITECTURE.md section 10).
 * No program is installed on the laptop.
 *
 * **Limit.** Only apps that read the system proxy setting inherit the PAC. Node-based
 * tools do not read it; for them the page provides the `HTTPS_PROXY` line.
 *
 * Pure Kotlin, no Android API. The address and ports come from the engine, the replies are
 * produced once and stored: no allocation per request.
 */
class SetupPages(val host: String, val httpPort: Int, private val socksPort: Int) {

    val pacUrl: String get() = "http://$host:$httpPort/$PAC_PATH"

    /** The short form to type into the setting box: the root gives the PAC to a non-browser request. */
    val shortPacUrl: String get() = "http://$host:$httpPort"

    /**
     * `dnsResolve` and `isInNet` are **deliberately absent**: there is no DNS in the group, both would
     * hang until timeout on every request. The decision looks only at the text of the host name.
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
     * The ready HTTP reply for a path; null if it is not one of these two.
     *
     * @param head a HEAD request: headers only.
     * @param wantsHtml the request accepts `text/html` (a browser). At the root this is the only
     *   thing that chooses between the page and the PAC.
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
            // So that an old PAC does not stay stuck if the phone's address or port changes.
            append("Cache-Control: no-cache\r\n")
            // The root gives two replies; the cache must not mix them up.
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
        |<html lang="en"><head><meta charset="utf-8">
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
        |<p class="sub">Enter this address once in your computer's proxy settings. Nothing needs to be turned off when you return to your home network.</p>
        |<div class="row"><code id="pac">$shortPacUrl</code><button data-copy="pac">Copy</button></div>
        |
        |<h2>macOS</h2>
        |<ol><li>System Settings › Wi-Fi › <b>Details</b> next to this network</li>
        |<li>Turn on <b>Proxies</b> › <b>Automatic proxy configuration</b>, paste the address</li></ol>
        |
        |<h2>Windows</h2>
        |<ol><li>Settings › Network &amp; Internet › <b>Proxy</b></li>
        |<li><b>Use setup script</b> › Set up, paste the address, Save</li></ol>
        |
        |<h2>Linux</h2>
        |<ol><li>Settings › Network › <b>Network Proxy</b> › <b>Automatic</b></li>
        |<li>Paste the address into the Configuration URL</li></ol>
        |
        |<h2>Manual setup</h2>
        |<p><small>If the automatic address does not work or an app does not read the system setting:</small></p>
        |<div class="row"><code id="http">$host:$httpPort</code><button data-copy="http">Copy</button></div>
        |<p><small>HTTP proxy. For apps that want SOCKS5:</small></p>
        |<div class="row"><code id="socks">$host:$socksPort</code><button data-copy="socks">Copy</button></div>
        |
        |<h2>Command line</h2>
        |<p><small>Terminal tools do not read the system setting. Paste into the terminal; it applies for that window:</small></p>
        |<div class="row"><code id="sh">export HTTPS_PROXY=$proxy HTTP_PROXY=$proxy</code><button data-copy="sh">Copy</button></div>
        |<p><small>Windows PowerShell:</small></p>
        |<div class="row"><code id="ps">${'$'}env:HTTPS_PROXY="$proxy"; ${'$'}env:HTTP_PROXY="$proxy"</code><button data-copy="ps">Copy</button></div>
        |
        |<script>
        |document.querySelectorAll("button[data-copy]").forEach(function(b){b.onclick=function(){
        |var r=document.createRange();r.selectNodeContents(document.getElementById(b.dataset.copy));
        |var s=getSelection();s.removeAllRanges();s.addRange(r);
        |try{document.execCommand("copy");b.textContent="Copied"}catch(e){}
        |setTimeout(function(){b.textContent="Copy"},1500)}})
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
