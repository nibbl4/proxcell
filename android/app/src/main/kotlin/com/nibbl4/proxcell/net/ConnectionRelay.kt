package com.nibbl4.proxcell.net

import android.util.Log
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Counters that live for the server's lifetime.
 *
 * They are **pulled** with `getState`, not pushed: they change thousands of times during a page
 * load and publishing per event would directly violate ARCHITECTURE.md section 7's
 * "infrequent UI updates" item.
 *
 * After moving to the selector (Stage 3 / Step 1) they are all written from a single thread but
 * they stay `Atomic*`: `getState` reads from the bridge's thread and the measurements of Step
 * 4b/Step 0 depend on the meaning of these counters.
 *
 * There is no separate name in section 8's file list; since [ConnectionRelay] is its only
 * collaborator it lives in the same file.
 */
class TrafficCounters {
    val bytesUp = AtomicLong(0)
    val bytesDown = AtomicLong(0)

    /**
     * Connections alive from **accept** to close - what the connection cap counts.
     *
     * [relaying] is not enough for this: if it does not count the handshake window *before* the
     * relay starts, hundreds of concurrent handshakes leak past the cap.
     */
    val live = AtomicInteger(0)

    /** The highest value [live] has seen. The cap (128) was derived from this measurement. */
    val peakLive = AtomicInteger(0)

    /**
     * Connections currently in the relay phase.
     *
     * `live - relaying` = waiting in the handshake / resolution / connecting. This difference
     * tells how many slots the preconnect sockets that browsers open and never talk on are eating.
     */
    val relaying = AtomicInteger(0)

    val total = AtomicLong(0)

    /** Rejected with `REP 0x01` because the cap was full. */
    val rejectedCap = AtomicLong(0)

    /** Closed without service because it came from outside the group subnet. */
    val rejectedForeign = AtomicLong(0)

    /**
     * Tunnels the sweeper closed because they were idle - the measurement item of Stage 3 / Step 0.
     *
     * Measured: 60 s after traffic ended 20 tunnels were still open, i.e. part of the cap was
     * occupied for the whole session. This counter is the proof that the accumulation is being collected.
     */
    val closedIdle = AtomicLong(0)
}

/**
 * Carries bytes in both directions between two channels. **A blind relay** - ARCHITECTURE.md section 2.
 *
 * It knows no protocol, does not terminate TLS, does not look at bytes. Encryption is set up
 * between the laptop and the destination site; the code here holds meaningless bytes and will keep doing so.
 *
 * **No threads (Stage 3 / Step 1).** In Stage 2 there were two threads per connection: 91 threads
 * were measured at 51 tunnels, and with a cap of 128 that meant a peak of 256+ threads (ARCHITECTURE.md
 * section 4.1 explicitly makes a small RAM footprint a goal). Now all connections live on
 * [NioProxyServer]'s single selector thread; this class is **the state of one connection's relay
 * phase**: two buffers, two EOF flags, counters.
 *
 * **Backpressure is this class's real job.** In a blocking relay the slow side braked naturally
 * (`write` blocks). In a selector a write completes partially: bytes that could not be written to
 * the target stay in the buffer and **the source side's `OP_READ` is turned off**
 * ([updateInterest]). Without this the buffer grows unbounded or bytes are silently lost.
 */
class ConnectionRelay(
    private val id: Long,
    /** "example.com:443" - for the log only. */
    val label: String,
    private val client: SocketChannel,
    private val clientKey: SelectionKey,
    private val upstream: SocketChannel,
    private val upstreamKey: SelectionKey,
    private val counters: TrafficCounters,
    /** The client device's own counters (the Devices tab); updated next to [counters]. */
    private val peer: PeerStats,
    /**
     * Bytes left over in the handshake buffer: the client sends the TLS ClientHello right after the
     * request (often in the same TCP segment). In the blocking version this was solved by passing
     * the same `InputStream` object to the relay; this is the counterpart of the same rule.
     * If skipped the bytes are silently lost and the handshake looks "working".
     */
    pending: ByteBuffer?,
    /**
     * The first bytes to write to **upstream** - before [pending].
     *
     * Filled only in plain HTTP (Step 3b): the absolute-form request header is converted to
     * origin-form and goes from here, and the body bytes left over from the client are lined up after it.
     * Empty in SOCKS5 and CONNECT, both are blind relays.
     *
     * No overflow risk: the header and [pending] both come out of the **same** handshake buffer
     * (at most 8 KiB), the rewrite grows it by a few tens of bytes; the relay buffer is 16 KiB.
     */
    upstreamPrefix: ByteArray,
    /**
     * The first bytes to write to the client: the control reply left over from the handshake if
     * any, then `REP 0x00`. Put into the relay buffer so that there is a single write path to the
     * client - a second queue would leave the door open to an ordering bug such as the REP being
     * written after relay data.
     */
    prefix: ByteArray,
) {

    /** client -> upstream. Kept in fill mode: `position` = data, `remaining` = room. */
    private val up: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)

    /** upstream -> client. Same contract. */
    private val down: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)

    private var clientEof = false
    private var upstreamEof = false
    private var clientOutputShut = false
    private var upstreamOutputShut = false

    private var upBytes = 0L
    private var downBytes = 0L

    private val startedAt = System.currentTimeMillis()

    /** The moment the last byte was carried - the idle sweeper's only input. */
    private var lastActivity = startedAt

    /** Both directions are finished: can be closed now. [NioProxyServer] checks this every round. */
    var finished = false
        private set

    private var closed = false

    init {
        counters.relaying.incrementAndGet()
        counters.total.incrementAndGet()
        down.put(prefix)
        if (upstreamPrefix.isNotEmpty()) up.put(upstreamPrefix)
        pending?.let { if (it.hasRemaining()) up.put(it) }
    }

    fun idleMs(now: Long): Long = now - lastActivity

    /**
     * Handles the ready direction. [key] is the key of one of the two channels.
     *
     * After reading it tries to write to the other side **immediately**: waiting for the next
     * `select` round would add a round of delay to every chunk.
     */
    @Throws(IOException::class)
    fun pump(key: SelectionKey) {
        if (key === clientKey) {
            if (key.isReadable) {
                read(client, up, clientSide = true)
                write(up, upstream, counters.bytesUp)
            }
            if (key.isValid && key.isWritable) write(down, client, counters.bytesDown)
        } else {
            if (key.isReadable) {
                read(upstream, down, clientSide = false)
                write(down, client, counters.bytesDown)
            }
            if (key.isValid && key.isWritable) write(up, upstream, counters.bytesUp)
        }
        settle()
        updateInterest()
    }

    /**
     * Which directions we want to be woken up for.
     *
     * A single rule: **read if there is room, write if there is data.** When the buffer fills the
     * source side's `OP_READ` is dropped - backpressure is exactly this line.
     */
    fun updateInterest() {
        var clientOps = 0
        if (!clientEof && up.hasRemaining()) clientOps = clientOps or SelectionKey.OP_READ
        if (down.position() > 0) clientOps = clientOps or SelectionKey.OP_WRITE

        var upstreamOps = 0
        if (!upstreamEof && down.hasRemaining()) upstreamOps = upstreamOps or SelectionKey.OP_READ
        if (up.position() > 0) upstreamOps = upstreamOps or SelectionKey.OP_WRITE

        if (clientKey.isValid) clientKey.interestOps(clientOps)
        if (upstreamKey.isValid) upstreamKey.interestOps(upstreamOps)
    }

    /**
     * Closes both channels and prints the closing line.
     *
     * @param reason the reason if the idle sweeper, `stop()` or a cellular loss closed it; null on
     *   a normal close. It appears in the line - "it closed" and "we closed it" are different things.
     * @param idle whether to count it in the counter as an idle close.
     */
    fun close(reason: String?, idle: Boolean) {
        if (closed) return
        closed = true
        if (idle) counters.closedIdle.incrementAndGet()
        if (reason != null) Log.i(TAG, "[c$id] $label $reason - closing")
        // Closing the channel cancels the key too; there is no need to call cancel separately.
        runCatching { client.close() }
        runCatching { upstream.close() }
        counters.relaying.decrementAndGet()
        val ms = System.currentTimeMillis() - startedAt
        // Two log lines per connection: open and close. Logging per chunk would itself become a
        // bottleneck at 5 GHz speeds and corrupt everything you measure.
        val why = reason?.let { " ($it)" } ?: ""
        Log.i(TAG, "[c$id] $label closed up=$upBytes down=$downBytes ms=$ms$why")
    }

    /** Reading in one direction. EOF only raises a flag - half close is [settle]'s job. */
    @Throws(IOException::class)
    private fun read(from: SocketChannel, into: ByteBuffer, clientSide: Boolean) {
        if (!into.hasRemaining()) return
        val n = from.read(into)
        if (n < 0) {
            if (clientSide) clientEof = true else upstreamEof = true
            return
        }
        if (n > 0) lastActivity = System.currentTimeMillis()
    }

    /** Writing in one direction. A partial write is normal: the rest waits in the buffer, backpressure kicks in. */
    @Throws(IOException::class)
    private fun write(from: ByteBuffer, to: SocketChannel, global: AtomicLong) {
        if (from.position() == 0) return
        from.flip()
        val n = try {
            to.write(from)
        } finally {
            // compact() moves the remainder to the start and returns the buffer to fill mode.
            from.compact()
        }
        if (n > 0) {
            global.addAndGet(n.toLong())
            if (to === upstream) {
                upBytes += n
                peer.bytesUp.addAndGet(n.toLong())
            } else {
                downBytes += n
                peer.bytesDown.addAndGet(n.toLong())
            }
            lastActivity = System.currentTimeMillis()
            peer.lastActive = lastActivity
        }
    }

    /**
     * Half close and finish.
     *
     * When one direction gives EOF **only that direction** stops: HTTP/1.1 `Connection: close`
     * replies mark the end of the body with a FIN, and without `shutdownOutput` the client would
     * wait forever for a body end that will never come ("pages load halfway"). The FIN is
     * passed on only after the buffer has drained, otherwise the last chunk is lost.
     */
    private fun settle() {
        if (clientEof && up.position() == 0 && !upstreamOutputShut) {
            upstreamOutputShut = true
            runCatching { upstream.shutdownOutput() }
        }
        if (upstreamEof && down.position() == 0 && !clientOutputShut) {
            clientOutputShut = true
            runCatching { client.shutdownOutput() }
        }
        // Both directions closed. If the other side never closes (a half-open tunnel) this is
        // never triggered; the idle sweeper collects those - a side gain of Step 0.
        if (upstreamOutputShut && clientOutputShut) finished = true
    }

    companion object {
        /**
         * 16 KiB per direction: ~11 full MSS segments, comfortably above a typical initial
         * congestion window. Unchanged since the blocking version.
         *
         * **They are not pooled and that is a decision (Step 2, by measurement).** `BufferPool`
         * was written, measured on device and removed: not a single GC was triggered by allocation
         * (6 GCs in both builds, all Flutter's `Explicit` calls), the peak Dalvik allocation did
         * not differ (8308k -> 8209k) and the pool held ~1.5 MB at rest. The reason is the shape of
         * the workload: buffer churn depends **not on the data rate but on the connection open
         * rate** and browser navigation opens ~1 connection per second. Detail in PROGRESS.md.
         */
        const val BUFFER_SIZE = 16 * 1024
        private const val TAG = "Proxcell"
    }
}
