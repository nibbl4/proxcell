package com.nibbl4.proxcell.net

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * The RFC 1928 handshake - **only the handshake**, and **non-blocking.**
 *
 * It opens no socket, does not know [CellularBinder], knows no relay, sees no channel: its only
 * input is a [ByteBuffer], its only output a [Step].
 *
 * **Why incremental (Stage 3 / Step 1).** In Stage 2 the body blocked with
 * `DataInputStream.readFully()` and there was a thread per connection. Blocking in the selector
 * loop is forbidden: a single thread serves all connections, a greeting a client sent halfway
 * would lock them all up. The handshake is tiny and fixed-format (ARCHITECTURE.md section 2:
 * "4 short binary messages") - when bytes are missing, returning [ProxyHandshake.Step.NeedMore]
 * and leaving the buffer as it is is enough. Stage 3 / Step 3's HTTP CONNECT needs the same shape.
 *
 * **Kotlin `Byte` is signed.** NMETHODS, the domain length byte and the two port bytes all want
 * `and 0xFF`. Most of the expected handshake bugs live here.
 *
 * Call contract: the buffer given to [feed] must be in **drain mode** (flipped). The parser
 * advances as much as it consumed; on an incomplete message it rewinds `position` to the start of
 * the message, so the caller can keep filling the buffer with `compact()`.
 */
class Socks5Handshake : ProxyHandshake {

    private enum class State { GREET, REQUEST, DONE }

    private var state = State.GREET


    /** If there is a quirk that is not rejected but worth noting, it goes here. */
    override var lastWarning: String? = null
        private set

    override val bufferSize get() = BUFFER_SIZE

    /**
     * 16 bytes is enough and this is no coincidence: the worst case is the method reply (2) + REP (10)
     * = 12 bytes. Since the relay buffer (16 KiB) is allocated only once the tunnel is established, a
     * rejected connection does not hold 16 KiB of heap - in the 170-parallel-connection reject
     * measurement (Step 4b) this difference was 2.7 MB.
     */
    override val controlBufferSize get() = 16

    /**
     * Consumes the bytes in the buffer.
     *
     * Each message is read **either completely** or not at all: if insufficient `position` goes
     * back to the start of the message. The buffer capacity must be enough to carry one message (the
     * largest request is 4 + 1 + 255 + 2 = 262 bytes, the largest greeting 2 + 255 = 257).
     */
    override fun feed(buffer: ByteBuffer): ProxyHandshake.Step = when (state) {
        State.GREET -> greet(buffer)
        State.REQUEST -> request(buffer)
        // Not called after Ready or Reject; stay silent anyway -
        // the "do not try to parse again" state lives in one place.
        State.DONE -> ProxyHandshake.Step.NeedMore
    }

    /**
     * A fixed 10-byte reply: `05 | REP | 00 | 01 | 0.0.0.0 | 0`.
     *
     * Clients ignore `BND.*` for CONNECT; a fixed `ATYP=0x01` also removes the question of whether
     * the cellular local address is IPv6.
     *
     * **Never close without a reply.** curl's "proxy closed in the middle of the handshake"
     * diagnosis is useless; an explicit REP code names the error. In the selector this rule goes one
     * step further: the reply is put in the buffer and **the socket is not closed until the buffer
     * drains** (see `NioProxyServer.closeAfterFlush`).
     */
    override fun reply(rep: Int): ByteArray = byteArrayOf(
        VERSION, rep.toByte(), 0x00, ATYP_IPV4,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00,
    )

    override fun replySuccess(): ByteArray = reply(Rep.SUCCESS)

    /** `VER | NMETHODS | METHODS...` -> `05 00` (no-auth) or `05 FF` + reject. */
    private fun greet(buffer: ByteBuffer): ProxyHandshake.Step {
        val start = buffer.position()
        if (buffer.remaining() < 2) return ProxyHandshake.Step.NeedMore

        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION_INT) return ProxyHandshake.Step.Reject(Rep.SILENT, diagnose(version))

        val count = buffer.get().toInt() and 0xFF
        if (count == 0) return ProxyHandshake.Step.Reject(Rep.SILENT, "NMETHODS=0, malformed greeting")
        if (buffer.remaining() < count) {
            buffer.position(start)
            return ProxyHandshake.Step.NeedMore
        }
        val methods = ByteArray(count)
        buffer.get(methods)

        // Section 10 turned authentication off - the boundary is the network passphrase. Only 0x00 is accepted.
        if (methods.none { it == METHOD_NO_AUTH }) {
            state = State.DONE
            return ProxyHandshake.Step.Reject(
                Rep.SILENT,
                "no-auth not offered (methods: ${methods.joinToString { hex(it) }})",
                preface = byteArrayOf(VERSION, METHOD_NONE_ACCEPTABLE),
            )
        }
        state = State.REQUEST
        return ProxyHandshake.Step.Write(byteArrayOf(VERSION, METHOD_NO_AUTH))
    }

    /** `VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT` */
    private fun request(buffer: ByteBuffer): ProxyHandshake.Step {
        val start = buffer.position()
        if (buffer.remaining() < 4) return ProxyHandshake.Step.NeedMore

        val version = buffer.get().toInt() and 0xFF
        if (version != VERSION_INT) return ProxyHandshake.Step.Reject(Rep.SILENT, "VER=${hex(version)} in the request")

        val cmd = buffer.get().toInt() and 0xFF
        val rsv = buffer.get().toInt() and 0xFF
        val atyp = buffer.get().toInt() and 0xFF

        // Log RSV, do not reject it - client compatibility is cheap.
        if (rsv != 0x00) lastWarning = "RSV=${hex(rsv)} (should be 0x00)"

        // CMD 0x02 BIND / 0x03 UDP ASSOCIATE: section 5 ruled UDP out. No need to parse the
        // address - we write the reply and close, the buffer staying in sync does not matter.
        if (cmd != CMD_CONNECT) {
            state = State.DONE
            return ProxyHandshake.Step.Reject(Rep.COMMAND_NOT_SUPPORTED, "CMD=${hex(cmd)} not supported")
        }

        // Address + port are requested as a single piece: if insufficient we go back to the
        // start and leave it for the next round. Parsing halfway and keeping state is not
        // worth the bug risk it carries for a message this small.
        val addressLength = when (atyp) {
            ATYP_IPV4_INT -> 4
            ATYP_IPV6_INT -> 16
            ATYP_DOMAIN_INT -> {
                if (buffer.remaining() < 1) {
                    buffer.position(start)
                    return ProxyHandshake.Step.NeedMore
                }
                val length = buffer.get(buffer.position()).toInt() and 0xFF
                if (length == 0) {
                    state = State.DONE
                    return ProxyHandshake.Step.Reject(Rep.GENERAL_FAILURE, "domain length 0")
                }
                length + 1
            }
            else -> {
                state = State.DONE
                return ProxyHandshake.Step.Reject(Rep.ADDRESS_NOT_SUPPORTED, "unknown ATYP=${hex(atyp)}")
            }
        }
        if (buffer.remaining() < addressLength + 2) {
            buffer.position(start)
            return ProxyHandshake.Step.NeedMore
        }

        var host: String? = null
        var literal: InetAddress? = null
        when (atyp) {
            // getByAddress builds from raw bytes, it does not go to DNS.
            ATYP_IPV4_INT -> literal = InetAddress.getByAddress(read(buffer, 4))
            ATYP_IPV6_INT -> literal = InetAddress.getByAddress(read(buffer, 16))
            else -> {
                val length = buffer.get().toInt() and 0xFF
                // No null termination. The client punycodes IDNs.
                host = String(read(buffer, length), Charsets.US_ASCII)
            }
        }

        val hi = buffer.get().toInt() and 0xFF
        val lo = buffer.get().toInt() and 0xFF
        val port = (hi shl 8) or lo
        // If `and 0xFF` is forgotten a negative port comes out and the error shows up deep inside
        // InetSocketAddress as an IllegalArgumentException.
        if (port == 0) {
            state = State.DONE
            return ProxyHandshake.Step.Reject(Rep.GENERAL_FAILURE, "port 0")
        }

        state = State.DONE
        return ProxyHandshake.Step.Ready(ProxyTarget(host, literal, port))
    }

    private fun read(buffer: ByteBuffer, count: Int): ByteArray {
        val bytes = ByteArray(count)
        buffer.get(bytes)
        return bytes
    }

    /**
     * A cheap diagnosis of the first byte. Every line saves a debugging session.
     */
    private fun diagnose(first: Int): String = when (first) {
        0x04 -> "SOCKS4 client (VER=0x04), not supported"
        // This is exactly what happens when the HTTP proxy field is filled in on the Mac instead of SOCKS.
        'C'.code, 'G'.code, 'P'.code, 'H'.code, 'D'.code, 'O'.code ->
            "HTTP client came to the SOCKS port ('${first.toChar()}') - the HTTP proxy port is $HTTP_PORT_HINT"
        0x16 -> "TLS ClientHello arrived - the client takes the proxy for the destination"
        else -> "unknown protocol, first byte ${hex(first)}"
    }

    private fun hex(value: Int) = "0x%02X".format(value)
    private fun hex(value: Byte) = hex(value.toInt() and 0xFF)

    companion object {
        /**
         * The handshake buffer. The largest request is 262 bytes (4 + 1 + 255 domain + 2 port),
         * the largest greeting 257; 512 carries both as the whole of one message and is also
         * enough when greeting + request arrive in the same segment (curl).
         */
        const val BUFFER_SIZE = 512

        /** The port written in the diagnostic line; points the way when an HTTP client comes to the wrong port. */
        private const val HTTP_PORT_HINT = 8080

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
