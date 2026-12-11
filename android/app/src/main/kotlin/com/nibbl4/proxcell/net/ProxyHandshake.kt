package com.nibbl4.proxcell.net

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * The destination the client wants to connect to.
 *
 * Exactly one of [host] and [literal] is set: if a name arrived it is [host] (resolution is the
 * job of the resolver bound to the cellular network - [CellularBinder.resolve]), if an IP
 * literal arrived it is [literal] (built from raw bytes or numeric text, DNS was never consulted).
 *
 * Until Stage 3 / Step 3 it was named `Socks5Target`; now two protocols produce it.
 */
data class ProxyTarget(
    val host: String?,
    val literal: InetAddress?,
    val port: Int,
) {
    val label: String get() = "${host ?: literal?.hostAddress}:$port"
}

/**
 * The server's **internal error language** - RFC 1928's REP codes.
 *
 * `NioProxyServer` talks about errors with these codes (`rejectUpstream` maps exceptions to them)
 * and does not know the wire format at all: each handshake translates the code into its own
 * language - a 10-byte reply in SOCKS5, a status line in HTTP. That the codes come from SOCKS is
 * historical, but sufficient as a vocabulary: "no network", "host unreachable", "refused",
 * "command not supported" mean the same thing in both.
 */
object Rep {
    const val SUCCESS = 0x00
    const val GENERAL_FAILURE = 0x01
    const val NETWORK_UNREACHABLE = 0x03
    const val HOST_UNREACHABLE = 0x04
    const val CONNECTION_REFUSED = 0x05
    const val COMMAND_NOT_SUPPORTED = 0x07
    const val ADDRESS_NOT_SUPPORTED = 0x08

    /** Not a real REP: "write no reply, close silently". */
    const val SILENT = -1
}

/**
 * The contract of a client handshake - **non-blocking, without seeing a socket.**
 *
 * Its only input is a [ByteBuffer], its only output a [Step]. It opens no socket, does not know
 * [CellularBinder], knows no relay. Blocking in the selector loop is forbidden: a single thread
 * serves all connections, a greeting a client sent halfway would lock them all up - when bytes are
 * missing [Step.NeedMore] is returned and the buffer is left as it is.
 *
 * There are two implementations and `NioProxyServer` drives both the same way:
 * [Socks5Handshake] (port 1080) and [HttpProxyHandshake] (port 8080).
 *
 * Call contract: the buffer given to [feed] must be in **drain mode** (flipped). The parser
 * advances as much as it consumed; on an incomplete message it rewinds `position` to the start of
 * the message, so the caller can keep filling the buffer with `compact()`.
 */
interface ProxyHandshake {

    /** The result [feed] gives in one round. */
    sealed interface Step {
        /** The message arrived incomplete; the buffer was not touched. Read more bytes, call again. */
        data object NeedMore : Step

        /**
         * An intermediate reply to write to the client. [feed] must be called again after writing:
         * the client can send several messages in the same TCP segment (in SOCKS5 greeting +
         * request; curl does exactly this).
         */
        class Write(val bytes: ByteArray) : Step

        /** The handshake is complete; upstream is next. */
        class Ready(val target: ProxyTarget) : Step

        /**
         * Rejected.
         *
         * @param rep the [Rep] code to write to the client; if [Rep.SILENT] no reply is written.
         * @param preface raw bytes to write before the REP (in SOCKS5 the method rejection `05 FF`).
         */
        class Reject(val rep: Int, val message: String, val preface: ByteArray? = null) : Step

        /**
         * The request is for the proxy itself: write the ready reply and close. No upstream is opened.
         * Only on the HTTP port, for [SetupPages]'s two paths.
         */
        class Serve(val bytes: ByteArray, val message: String) : Step
    }

    /**
     * The size of the handshake buffer - varies by protocol.
     *
     * SOCKS5's largest message is 262 bytes, HTTP's header block can run to kilobytes.
     * `NioProxyServer` allocates the buffer with this value, so a connection filling the cap on
     * SOCKS does not pay for HTTP's buffer.
     */
    val bufferSize: Int

    /**
     * The buffer for **control** bytes to write to the client (intermediate reply + reject).
     *
     * **Learned on device (Step 3a).** This value was fixed at 16 bytes for SOCKS5's worst case
     * (method reply 2 + REP 10). HTTP's reject reply is a status line + headers + body, i.e.
     * hundreds of bytes: the first plain HTTP request killed **the whole process** with a
     * `BufferOverflowException`. The size is now something the protocol itself knows.
     */
    val controlBufferSize: Int

    /** If there is a quirk that is not rejected but worth noting, it goes here. */
    val lastWarning: String? get() = null

    /** Consumes the bytes in the buffer. Each message is either read completely or not at all. */
    fun feed(buffer: ByteBuffer): Step

    /** Translates a [Rep] code to the protocol's wire format. */
    fun reply(rep: Int): ByteArray

    /**
     * The reply to write to the **client** once the tunnel is established.
     *
     * `REP 0x00` in SOCKS5, `200 Connection Established` in HTTP CONNECT. **Empty** in plain
     * HTTP: the reply is written not by us but by the destination server.
     */
    fun replySuccess(): ByteArray

    /**
     * The data to write to **upstream**, before the bytes left over from the client, once the tunnel is established.
     *
     * Filled only in plain HTTP: the absolute-form request line is converted to origin-form and
     * the headers are rewritten, and the result comes out of here. Empty in SOCKS5 and CONNECT -
     * both are blind relays.
     */
    fun upstreamPrefix(): ByteArray = EMPTY

    companion object {
        val EMPTY = ByteArray(0)
    }
}
