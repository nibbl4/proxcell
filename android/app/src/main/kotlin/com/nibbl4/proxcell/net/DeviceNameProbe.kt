package com.nibbl4.proxcell.net

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Asks a client device for its own name - **the way home routers label devices.**
 *
 * Android gives an app no client names: the P2P client list has an empty name for a device that
 * joined as an ordinary Wi-Fi client, and the DHCP leases (where routers read the host name)
 * are closed to apps. What is left is asking the device itself, on the group's own subnet:
 *
 * 1. **mDNS reverse lookup** - a unicast PTR query for `<ip>.in-addr.arpa` sent to the device's
 *    port 5353. macOS, iOS/iPadOS and most Linux desktops answer with `Name.local`. Measured
 *    from the Mac itself: `Taner-MacBook-Air.local.`
 * 2. **NetBIOS node status** (UDP 137) - Windows answers with its computer name.
 *
 * Each query is a single UDP datagram to a device already in the group, with a short timeout;
 * nothing leaves the group and nothing is sent to the cellular side. **Blocking** - call it off
 * the selector thread. A device that answers neither is shown by its IP (or the name the user
 * gave it).
 */
object DeviceNameProbe {

    private const val TIMEOUT_MS = 1_200

    fun lookup(ip: String): String? {
        val address = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return null
        return runCatching { mdns(address) }.getOrNull()
            ?: runCatching { netbios(address) }.getOrNull()
    }

    // ------------------------------------------------------------------ mDNS

    private fun mdns(address: InetAddress): String? {
        val octets = address.address.map { it.toInt() and 0xFF }
        if (octets.size != 4) return null
        val qname = "${octets[3]}.${octets[2]}.${octets[1]}.${octets[0]}.in-addr.arpa"
        val id = Random.nextInt(1, 0xFFFF)
        val reply = exchange(address, 5353, ptrQuery(id, qname)) ?: return null
        return parsePtrAnswer(reply, id)?.let(::cleanMdnsName)
    }

    /** A standard DNS query (one question, PTR/IN). Sent from an ephemeral port, the responder answers unicast. */
    internal fun ptrQuery(id: Int, qname: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xFF)
        out.write(0); out.write(0) // flags: standard query
        out.write(0); out.write(1) // QDCOUNT
        repeat(6) { out.write(0) } // AN, NS, AR
        for (label in qname.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size); out.write(bytes)
        }
        out.write(0)
        out.write(0); out.write(12) // TYPE PTR
        out.write(0); out.write(1) // CLASS IN
        return out.toByteArray()
    }

    /** The first PTR answer's target name, or null. Follows name compression. */
    internal fun parsePtrAnswer(msg: ByteArray, id: Int): String? {
        if (msg.size < 12) return null
        if (u16(msg, 0) != id && u16(msg, 0) != 0) return null
        if (msg[2].toInt() and 0x80 == 0) return null // not a response
        val qd = u16(msg, 4)
        val an = u16(msg, 6)
        var pos = 12
        repeat(qd) { pos = skipName(msg, pos) + 4 }
        repeat(an) {
            pos = skipName(msg, pos)
            if (pos + 10 > msg.size) return null
            val type = u16(msg, pos)
            val rdLength = u16(msg, pos + 8)
            val rdata = pos + 10
            if (type == 12) return readName(msg, rdata)
            pos = rdata + rdLength
        }
        return null
    }

    /** `Taner-MacBook-Air.local.` -> `Taner-MacBook-Air`. */
    internal fun cleanMdnsName(name: String): String? =
        name.trimEnd('.').removeSuffix(".local").trim().takeIf { it.isNotEmpty() }

    private fun skipName(msg: ByteArray, start: Int): Int {
        var pos = start
        while (pos < msg.size) {
            val len = msg[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if (len and 0xC0 == 0xC0) return pos + 2
            pos += len + 1
        }
        return msg.size
    }

    private fun readName(msg: ByteArray, start: Int): String? {
        val labels = mutableListOf<String>()
        var pos = start
        var jumps = 0
        while (pos < msg.size) {
            val len = msg[pos].toInt() and 0xFF
            when {
                len == 0 -> return labels.joinToString(".")
                len and 0xC0 == 0xC0 -> {
                    if (pos + 1 >= msg.size || ++jumps > 16) return null
                    pos = ((len and 0x3F) shl 8) or (msg[pos + 1].toInt() and 0xFF)
                }
                else -> {
                    if (pos + 1 + len > msg.size) return null
                    labels += String(msg, pos + 1, len, Charsets.UTF_8)
                    pos += len + 1
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ NetBIOS

    private fun netbios(address: InetAddress): String? {
        val id = Random.nextInt(1, 0xFFFF)
        val reply = exchange(address, 137, nodeStatusQuery(id)) ?: return null
        return parseNodeStatus(reply)
    }

    /** NBSTAT query for the wildcard name `*` (RFC 1002 4.2.17). */
    internal fun nodeStatusQuery(id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xFF)
        out.write(0); out.write(0)
        out.write(0); out.write(1)
        repeat(6) { out.write(0) }
        out.write(0x20)
        val raw = ByteArray(16).also { it[0] = '*'.code.toByte() }
        for (b in raw) {
            val v = b.toInt() and 0xFF
            out.write('A'.code + (v shr 4)); out.write('A'.code + (v and 0x0F))
        }
        out.write(0)
        out.write(0); out.write(0x21) // NBSTAT
        out.write(0); out.write(1) // IN
        return out.toByteArray()
    }

    /** The first unique workstation name (suffix 0x00, not a group name). */
    internal fun parseNodeStatus(msg: ByteArray): String? {
        if (msg.size < 12 || msg[2].toInt() and 0x80 == 0) return null
        var pos = skipName(msg, 12) + 10 // TYPE, CLASS, TTL, RDLENGTH
        if (pos >= msg.size) return null
        val count = msg[pos].toInt() and 0xFF
        pos++
        repeat(count) {
            if (pos + 18 > msg.size) return null
            val name = String(msg, pos, 15, Charsets.US_ASCII).trim()
            val suffix = msg[pos + 15].toInt() and 0xFF
            val group = msg[pos + 16].toInt() and 0x80 != 0
            if (suffix == 0x00 && !group && name.isNotEmpty()) return name
            pos += 18
        }
        return null
    }

    // ------------------------------------------------------------------ helpers

    private fun exchange(address: InetAddress, port: Int, query: ByteArray): ByteArray? =
        DatagramSocket().use { socket ->
            socket.soTimeout = TIMEOUT_MS
            socket.send(DatagramPacket(query, query.size, InetSocketAddress(address, port)))
            val buffer = ByteArray(1500)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                return null
            }
            buffer.copyOf(packet.length)
        }

    private fun u16(msg: ByteArray, at: Int): Int =
        ((msg[at].toInt() and 0xFF) shl 8) or (msg[at + 1].toInt() and 0xFF)
}
