package com.nibbl4.proxcell.net

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One client device as the proxy sees it - **keyed by IP** (ARCHITECTURE.md section 4.3: the P2P
 * layer only knows MAC addresses, the proxy is the real source of "who is using how much").
 *
 * The byte counters are written by [ConnectionRelay] on the selector thread and read by the
 * bridge on another thread, hence atomics.
 */
class PeerStats(val ip: String, now: Long) {
    val bytesUp = AtomicLong(0)
    val bytesDown = AtomicLong(0)

    /** Connections from this IP that are accepted and not yet closed. */
    val live = AtomicInteger(0)

    val firstSeen: Long = now

    /** Whether it has ever connected to the proxy; false for a device only a scan has seen. */
    @Volatile
    var opened = false

    /** The last moment it answered a scan of the network; null if it never did. */
    @Volatile
    var lastSeen: Long? = null

    /** A proxy client that has moved bytes - not merely fetched the setup page. */
    val usesProxy: Boolean get() = bytesUp.get() > 0 || bytesDown.get() > 0

    /** The last moment a connection opened or a byte moved. */
    @Volatile
    var lastActive: Long = now
}

/**
 * The session's client devices, plus the block list.
 *
 * **Owned by the engine, not by [NioProxyServer].** The proxy object is rebuilt whenever the group
 * address changes or the health check repairs it; a block that vanished with it would let a
 * blocked laptop straight back in. The table is cleared only when a new session starts.
 *
 * **Blocks are per session on purpose.** The group's DHCP does not promise the same address next
 * time, so a remembered IP could block the wrong device. Removing a device for good is done by
 * changing the network password - the P2P API has no way to kick a single client.
 *
 * @param onDevicesChanged called (from the selector thread) with the device's IP when the number
 *   of connected devices may have gone up - a new IP, or one coming back after it went quiet. The engine turns it into
 *   a state publish so the notification and the tile follow without polling.
 */
class PeerTable(private val onDevicesChanged: (String) -> Unit = {}) {

    private val peers = ConcurrentHashMap<String, PeerStats>()
    private val blocked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** A connection from [ip] passed the group filter. */
    fun opened(ip: String, now: Long = monotonicMs()): PeerStats {
        var fresh = false
        var wasConnected = false
        // Inside `compute`, so [forget] cannot drop the entry between lookup and `live++`.
        val peer = peers.compute(ip) { _, existing ->
            val p = existing ?: PeerStats(ip, now).also { fresh = true }
            wasConnected = isProxyActive(p, now)
            p.opened = true
            p.live.incrementAndGet()
            p.lastActive = now
            p
        }!!
        if (fresh || !wasConnected) onDevicesChanged(ip)
        return peer
    }

    /** The only place [PeerStats.live] goes down - called from `NioProxyServer.closeConn`. */
    fun closed(peer: PeerStats, now: Long = monotonicMs()) {
        peer.live.decrementAndGet()
        peer.lastActive = now
    }

    /** A scan of the network got an answer from [ip], whether or not it uses the proxy. */
    fun seenOnLan(ip: String, now: Long = monotonicMs()) {
        peers.compute(ip) { _, existing ->
            (existing ?: PeerStats(ip, now)).also { it.lastSeen = now }
        }
    }

    fun isBlocked(ip: String): Boolean = ip in blocked

    /** @return true if the IP was not blocked before. */
    fun block(ip: String): Boolean = blocked.add(ip)

    fun unblock(ip: String): Boolean = blocked.remove(ip)

    /**
     * Removes a device that has left from the list (the Devices tab's "Remove from list").
     * A device with an open connection is kept - it is still here - and so is a blocked one,
     * whose row is the only way to unblock it.
     *
     * @return true if it was removed.
     */
    fun forget(ip: String, now: Long = monotonicMs()): Boolean {
        var removed = false
        peers.computeIfPresent(ip) { _, p ->
            if (ip in blocked || isConnected(p, now)) p else null.also { removed = true }
        }
        return removed
    }

    /** A new session: forget every device and every block. */
    fun clear() {
        peers.clear()
        blocked.clear()
    }

    /**
     * Devices that count as "connected": an open connection, or traffic in the last
     * [RECENT_MS]. Browsers drop idle keep-alives, so "has an open socket" alone would make the
     * number flicker between 1 and 0 while someone is reading a page. Blocked devices do not count.
     */
    fun connectedCount(now: Long = monotonicMs()): Int =
        peers.values.count { it.ip !in blocked && isProxyActive(it, now) }

    /** For the bridge - newest activity first. Blocked devices are always listed. */
    fun snapshot(now: Long = monotonicMs()): List<Map<String, Any?>> =
        peers.values
            .sortedByDescending { lastHeardOf(it) }
            .map { peer ->
                mapOf(
                    KEY_IP to peer.ip,
                    KEY_UP to peer.bytesUp.get(),
                    KEY_DOWN to peer.bytesDown.get(),
                    KEY_LIVE to peer.live.get(),
                    KEY_FIRST_SEEN to toWallClock(peer.firstSeen, now),
                    KEY_LAST_ACTIVE to toWallClock(lastHeardOf(peer), now),
                    KEY_USES_PROXY to peer.usesProxy,
                    KEY_CONNECTED to isConnected(peer, now),
                    KEY_BLOCKED to (peer.ip in blocked),
                )
            }

    /** The screen shows these as "left 3 min ago", so they leave here as wall-clock time. */
    private fun toWallClock(moment: Long, now: Long): Long =
        System.currentTimeMillis() - (now - moment)

    /** Still here: recent proxy traffic, or an answer to a recent scan. */
    private fun isConnected(peer: PeerStats, now: Long): Boolean =
        isProxyActive(peer, now) || peer.lastSeen.let { it != null && now - it < LAN_RECENT_MS }

    private fun isProxyActive(peer: PeerStats, now: Long): Boolean =
        peer.opened && (peer.live.get() > 0 || now - peer.lastActive < RECENT_MS)

    private fun lastHeardOf(peer: PeerStats): Long {
        val seen = peer.lastSeen ?: return peer.lastActive
        return if (peer.opened) maxOf(peer.lastActive, seen) else seen
    }

    companion object {
        /** How long a device with no open connection still counts as connected. */
        const val RECENT_MS = 5 * 60_000L

        /** How long a scan answer keeps a device "connected"; scans run every ten seconds. */
        const val LAN_RECENT_MS = 35_000L

        const val KEY_IP = "ip"
        const val KEY_UP = "bytesUp"
        const val KEY_DOWN = "bytesDown"
        const val KEY_LIVE = "connections"
        const val KEY_FIRST_SEEN = "firstSeen"
        const val KEY_LAST_ACTIVE = "lastActive"
        const val KEY_CONNECTED = "connected"
        const val KEY_BLOCKED = "blocked"
        const val KEY_USES_PROXY = "usesProxy"
    }
}
