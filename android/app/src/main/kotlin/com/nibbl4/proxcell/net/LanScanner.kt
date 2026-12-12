package com.nibbl4.proxcell.net

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Who is on the group's subnet, including devices that never use the proxy.
 *
 * The P2P API does not list ordinary Wi-Fi clients with their addresses and an app may not read the
 * ARP table, so the devices are asked: one ICMP echo to each address of the /24, over an
 * unprivileged ping socket. A device that drops pings (Windows' firewall by default) stays unseen.
 */
object LanScanner {

    /** Every address of [owner]'s /24 except the owner itself. */
    fun hostsOf(owner: String): List<String> {
        val prefix = owner.substringBeforeLast('.', "")
        if (prefix.isEmpty()) return emptyList()
        return (1..254).map { "$prefix.$it" }.filter { it != owner }
    }

    /** Blocks for about [WAIT_MS]; returns the addresses that answered. */
    fun scan(owner: String): Set<String> {
        val hosts = hostsOf(owner)
        val found = HashSet<String>()
        try {
            val socket = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
            try {
                // Echo request; the kernel fills in the identifier and the checksum.
                val echo = byteArrayOf(8, 0, 0, 0, 0, 0, 0, 1)
                // Twice: the first packet to an address can be lost while ARP resolves.
                repeat(2) {
                    hosts.forEach { host ->
                        // An unreachable address is the normal case here, not an error.
                        runCatching {
                            Os.sendto(socket, echo, 0, echo.size, 0, InetAddress.getByName(host), 0)
                        }
                    }
                    collect(socket, found)
                }
            } finally {
                Os.close(socket)
            }
        } catch (e: ErrnoException) {
            Log.w("Proxcell", "device scan failed: ${e.message}")
        } catch (e: IOException) {
            Log.w("Proxcell", "device scan failed: ${e.message}")
        }
        return found
    }

    private fun collect(socket: java.io.FileDescriptor, found: MutableSet<String>) {
        val until = monotonicMs() + WAIT_MS / 2
        val buffer = ByteArray(64)
        val poll = StructPollfd().apply {
            fd = socket
            events = OsConstants.POLLIN.toShort()
        }
        while (true) {
            val left = (until - monotonicMs()).toInt()
            if (left <= 0 || Os.poll(arrayOf(poll), left) <= 0) return
            val from = InetSocketAddress(0)
            Os.recvfrom(socket, buffer, 0, buffer.size, 0, from)
            from.address?.hostAddress?.let { found.add(it) }
        }
    }

    private const val WAIT_MS = 2_000L
}
