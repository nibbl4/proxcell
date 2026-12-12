package com.nibbl4.proxcell.net

import android.net.InetAddresses
import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * The HTTP proxy handshake - the second port's (8080) protocol.
 *
 * **Why SOCKS5 was not enough (ARCHITECTURE.md sections 6, 10).** Windows' SOCKS support is weak
 * and the closed-source app this replaces also went the PAC way; Firefox does not seem to inherit
 * macOS's system SOCKS setting. What both inherit reliably is the system **HTTP proxy** setting.
 * The project could never try one of its two target clients (Windows); this port opens that door.
 *
 * **Two forms, one parser.** When the system HTTP proxy is set the client talks in two different ways:
 *
 * | Request | Form | Our job |
 * | --- | --- | --- |
 * | `https://...` | `CONNECT host:443 HTTP/1.1` | Blind tunnel - TLS is not touched (section 5) |
 * | `http://...` | `GET http://host/path HTTP/1.1` (absolute-form) | The header is rewritten (Step 3b) |
 *
 * **The hard part of plain HTTP was keep-alive.** A proxy connection can carry requests to
 * *different* hosts back to back; a blindly relaying proxy would send the second request to the
 * wrong server - a silent and nasty bug. The real fix is parsing the response
 * (`Content-Length`/chunked), i.e. writing a full HTTP proxy; section 10 leaves that out of
 * scope. It also turned out not to be needed: when the request header is rewritten **`Connection: close`**
 * is added. The server gives the reply and closes, the reply's own `Connection: close` passes to
 * the client as is, the client opens a new connection for the next request - one connection,
 * one request, one host. The cost is a TCP handshake per request; plain HTTP is rare anyway and
 * has no TLS cost. **The reply is never touched.**
 *
 * The same contract as `Socks5Handshake`: does not block, sees no socket, on missing bytes
 * returns [ProxyHandshake.Step.NeedMore] and leaves the buffer as it is.
 */
class HttpProxyHandshake(
    /** The PAC and setup page to serve when the request comes to the proxy itself. */
    private val pages: SetupPages? = null,
) : ProxyHandshake {

    private var done = false

    override val bufferSize get() = BUFFER_SIZE

    /**
     * The reject reply is a status line + headers + a readable body: the longest case is ~300 bytes.
     * 1 KiB is comfortably enough and it is held only for the duration of the handshake.
     */
    override val controlBufferSize get() = 1024

    override var lastWarning: String? = null
        private set

    /** CONNECT or absolute-form - this determines the shape of the reply. */
    private var tunnelMode = true

    /** The rewritten header to go to upstream in plain HTTP. */
    private var rewritten: ByteArray = ProxyHandshake.EMPTY

    override fun feed(buffer: ByteBuffer): ProxyHandshake.Step {
        if (done) return ProxyHandshake.Step.NeedMore

        val start = buffer.position()
        val headEnd = findHeadEnd(buffer)
        if (headEnd < 0) {
            // The header block has not ended. Keep filling the buffer - but not forever.
            if (buffer.remaining() >= MAX_HEAD) {
                done = true
                return ProxyHandshake.Step.Reject(
                    Rep.GENERAL_FAILURE,
                    "header block exceeded $MAX_HEAD bytes",
                )
            }
            return ProxyHandshake.Step.NeedMore
        }

        // We have the whole header: we consume it, the remainder (a TLS ClientHello or a POST
        // body) stays in the buffer and will be handed to the relay.
        val head = ByteArray(headEnd - start)
        buffer.get(head)
        done = true

        // ISO-8859-1: every byte maps one-to-one to a single character, so nothing is corrupted
        // when converting the header back to bytes in 3b. HTTP headers are ASCII anyway.
        val text = String(head, Charsets.ISO_8859_1)
        val lines = text.split("\r\n")
        val requestLine = lines.firstOrNull().orEmpty()
        if (requestLine.length > MAX_REQUEST_LINE) {
            return ProxyHandshake.Step.Reject(Rep.GENERAL_FAILURE, "request line too long")
        }

        val parts = requestLine.split(' ')
        if (parts.size < 3) {
            return ProxyHandshake.Step.Reject(
                Rep.GENERAL_FAILURE,
                "malformed request line: ${requestLine.take(80)}",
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
     * `GET http://host/path HTTP/1.1` - a plain HTTP request that arrived at the proxy.
     *
     * The request line is converted to origin-form, hop-by-hop headers are dropped and
     * `Connection: close` is added. The result leaves through [upstreamPrefix] to upstream,
     * before the body bytes left over from the client.
     */
    private fun absoluteForm(
        method: String,
        uri: String,
        version: String,
        lines: List<String>,
    ): ProxyHandshake.Step {
        if (!uri.startsWith(SCHEME, ignoreCase = true)) {
            // Origin-form (`GET /path`): the request is for the proxy itself. The PAC and the setup
            // page come out of here - the operating system fetches the PAC directly, without a proxy.
            serveSelf(method, uri, lines)?.let { return it }
            // Some other path or `OPTIONS *`: the client takes us for the destination, not a proxy.
            // The message will be visible in the browser.
            return ProxyHandshake.Step.Reject(
                Rep.COMMAND_NOT_SUPPORTED,
                "not a proxy request ($method ${uri.take(60)})",
            )
        }

        var authority = uri.substring(SCHEME.length)
        val slash = authority.indexOf('/')
        val path = if (slash < 0) "/" else authority.substring(slash)
        if (slash >= 0) authority = authority.substring(0, slash)
        // `user:pass@host` - the credentials are not carried to upstream.
        authority.lastIndexOf('@').let { if (it >= 0) authority = authority.substring(it + 1) }

        val (host, port) = splitHostPort(authority)
            ?: return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "could not parse the destination: ${uri.take(80)}",
            )
        val realPort = port ?: DEFAULT_HTTP_PORT
        if (realPort !in 1..65535) {
            return ProxyHandshake.Step.Reject(Rep.ADDRESS_NOT_SUPPORTED, "invalid port: $realPort")
        }

        // If a browser with a manually set proxy opens the setup page the request reaches us as
        // absolute-form. Serve it instead of trying to connect to ourselves over cellular.
        if (pages != null && host == pages.host && realPort == pages.httpPort) {
            serveSelf(method, path, lines)?.let { return it }
        }

        rewritten = rewriteHead("$method $path $version", authority, lines.drop(1))
        return ProxyHandshake.Step.Ready(target(host, realPort))
    }

    /**
     * Rewrites the header: origin-form request line + headers without hop-by-hop +
     * `Connection: close`.
     *
     * The dropped headers belong to the connection, not the message (RFC 7230 section 6.1) and
     * carrying them to upstream would be wrong. `Transfer-Encoding` is **not dropped**: the body is
     * framed with it and we pass the body through as is.
     */
    private fun rewriteHead(requestLine: String, authority: String, headerLines: List<String>): ByteArray {
        val out = StringBuilder(requestLine).append(CRLF)
        // `Host` comes from the destination we connect to, not from what the client sent
        // (RFC 9112 section 3.2.2): the two disagreeing would reach the wrong virtual host.
        out.append("Host: ").append(authority).append(CRLF)
        for (line in headerLines) {
            if (line.isEmpty()) continue
            val name = line.substringBefore(':').trim().lowercase()
            if (name == "host" || name in HOP_BY_HOP) continue
            out.append(line).append(CRLF)
        }
        // This connection will carry a single request - the whole keep-alive ambiguity ends here.
        out.append("Connection: close").append(CRLF).append(CRLF)
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * A ready reply if it is one of [SetupPages]'s paths; null otherwise.
     *
     * Whether `Accept` contains `text/html` chooses between the page and the PAC at the root (`/`):
     * browser navigation always asks for `text/html`, the system's PAC fetcher (macOS CFNetwork,
     * Windows WinHTTP) does not. So typing `192.168.49.1:8080` into the setting box is enough.
     */
    private fun serveSelf(method: String, path: String, lines: List<String>): ProxyHandshake.Step? {
        if (pages == null) return null
        val head = method.equals("HEAD", ignoreCase = true)
        if (!head && !method.equals("GET", ignoreCase = true)) return null
        val wantsHtml = lines.any {
            it.startsWith("accept:", ignoreCase = true) && it.contains("text/html", ignoreCase = true)
        }
        val bytes = pages.respond(path, head, wantsHtml) ?: return null
        return ProxyHandshake.Step.Serve(bytes, "served: $method ${path.take(60)}")
    }

    /** `CONNECT host:port HTTP/1.1` - authority-form, the port is mandatory. */
    private fun connect(spec: String): ProxyHandshake.Step {
        val (host, port) = splitHostPort(spec)
            ?: return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "could not parse the CONNECT target: ${spec.take(80)}",
            )
        if (port == null) {
            return ProxyHandshake.Step.Reject(
                Rep.ADDRESS_NOT_SUPPORTED,
                "the port is mandatory in CONNECT: ${spec.take(80)}",
            )
        }
        if (port !in 1..65535) {
            return ProxyHandshake.Step.Reject(Rep.ADDRESS_NOT_SUPPORTED, "invalid port: $port")
        }
        return ProxyHandshake.Step.Ready(target(host, port))
    }

    /**
     * We separate a numeric address without putting it through DNS.
     *
     * In SOCKS5 the ATYP flag said this; in HTTP the target is text, so we have to make the
     * distinction. `InetAddresses.isNumericAddress` (API 29+, minSdk 33) decides without doing name
     * resolution - not the same as `getByName`, which asks DNS for a name.
     */
    private fun target(host: String, port: Int): ProxyTarget =
        if (InetAddresses.isNumericAddress(host)) {
            ProxyTarget(null, InetAddress.getByName(host), port)
        } else {
            ProxyTarget(host, null, port)
        }

    /** `host:port`, `host`, `[v6]:port`, `[v6]` -> (host, port?) */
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
     * The index **after** `\r\n\r\n`, or -1 if absent. The buffer is not advanced.
     *
     * Only CRLF is accepted: HTTP/1.1 requires it and browsers and curl send it this way without
     * exception. Accepting a bare `\n\n` would mean an intervening proxy could see the header
     * boundary differently from us.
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
        // No body, no headers: what comes after this line is between the client and the destination.
        "HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    } else {
        // In plain HTTP the server writes the reply (Step 3b).
        ProxyHandshake.EMPTY
    }

    /**
     * Translates a [Rep] code to an HTTP status line.
     *
     * A one-line explanation goes into the body: so that the browser shows the **reason**
     * instead of "this site can't be reached". Section 7 defines the app's job as preventing silent
     * failure; the proxy's error page is part of that job too.
     */
    override fun upstreamPrefix(): ByteArray = rewritten

    override fun reply(rep: Int): ByteArray {
        val (code, reason, detail) = when (rep) {
            Rep.NETWORK_UNREACHABLE ->
                Triple(502, "Bad Gateway", "The phone has no cellular network - the outbound connection could not be opened.")
            Rep.HOST_UNREACHABLE ->
                Triple(502, "Bad Gateway", "The destination was unreachable or its name could not be resolved.")
            Rep.CONNECTION_REFUSED ->
                Triple(502, "Bad Gateway", "The destination refused the connection.")
            Rep.COMMAND_NOT_SUPPORTED ->
                Triple(405, "Method Not Allowed", "This port expects a proxy request.")
            Rep.ADDRESS_NOT_SUPPORTED ->
                Triple(400, "Bad Request", "The destination address could not be parsed.")
            else ->
                Triple(502, "Bad Gateway", "The request could not be fulfilled.")
        }
        val body = "Proxcell: $detail\n"
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            // This connection is finished: the client should not try to reuse it.
            append("Connection: close\r\n\r\n")
        }
        return head.toByteArray(Charsets.ISO_8859_1) + bytes
    }

    companion object {
        /**
         * The handshake buffer - 8 KiB instead of SOCKS5's 512.
         *
         * A browser sends 300-900 bytes of header on a CONNECT (User-Agent, no cookies), but in an
         * absolute-form request it can reach kilobytes with cookies. Since the buffer is allocated
         * only for connections on the HTTP port, the SOCKS side does not pay this cost (see
         * [ProxyHandshake.bufferSize]).
         */
        const val BUFFER_SIZE = 8 * 1024

        /** We accumulate headers up to this size; beyond it, an explicit reject. */
        private const val MAX_HEAD = BUFFER_SIZE - 512

        private const val MAX_REQUEST_LINE = 4 * 1024

        private const val CR: Byte = 0x0D
        private const val LF: Byte = 0x0A
        private const val CRLF = "\r\n"
        private const val SCHEME = "http://"
        private const val DEFAULT_HTTP_PORT = 80

        /**
         * Belongs to the connection, not the message (RFC 7230 section 6.1) - not carried to upstream.
         *
         * `Transfer-Encoding` is deliberately **not** in the list: it is the header that frames the
         * body and the body is passed through as is.
         */
        private val HOP_BY_HOP = setOf(
            "proxy-connection",
            "proxy-authorization",
            "connection",
            "keep-alive",
        )
    }
}
