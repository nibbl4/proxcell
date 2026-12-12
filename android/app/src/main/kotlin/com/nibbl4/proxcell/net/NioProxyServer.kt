package com.nibbl4.proxcell.net

import android.util.Log
import java.io.IOException
import java.net.BindException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Stage 3's proxy server: **a single selector thread, zero threads per connection.**
 *
 * What it replaces: Stage 2's `BlockingSocksServer` opened two threads per connection (up and
 * down). Measured (Step 4a): **91 threads** at 51 tunnels, and with a cap of 128 that meant a
 * peak of 256+ threads. ARCHITECTURE.md section 4.1 builds this project on a small RAM footprint -
 * Android kills big processes first under memory pressure and in this architecture the app dying
 * is more destructive than all other failures (section 7).
 *
 * **One rule: no call in this file blocks.** The only exception is DNS; `Network.getAllByName`
 * is a blocking API and so it runs in a small pool ([dns]) and leaves its result in the task
 * queue. Blocking on the selector thread stops all connections at once.
 *
 * Responsibilities (all moved from Stage 2, their behavior measured):
 * - listen + peer filter + connection cap
 * - the SOCKS5 handshake ([Socks5Handshake], now incremental)
 * - upstream bound to cellular ([CellularBinder.bindChannel]) + REP mapping
 * - relay ([ConnectionRelay]) + backpressure
 * - timeouts: handshake, resolution, connect, idle
 * - counters and the `[stats]` line
 */
class NioProxyServer(
    /** The group owner's address - comes from `P2pState.Active.ownerAddress`, not hardcoded. */
    val boundAddress: String,
    private val socksPort: Int,
    /**
     * The HTTP proxy port (Step 3). Kept separate from SOCKS5 (section 10's "two ports" decision):
     * logcat says which protocol is talking by the port and two separate fields are filled in on
     * the client side.
     */
    private val httpPort: Int,
    private val binder: CellularBinder,
    /**
     * The concurrent live connection cap - not a companion constant, a **parameter**: Step 4
     * measured the real peak with a high value that would not fire and derived the cap from that measurement.
     */
    private val maxConnections: Int,
    /** The threshold at which a quiet tunnel is collected. Reasoning: [IDLE_TIMEOUT_MS]. */
    private val idleTimeoutMs: Long,
    /**
     * Whether connections from loopback (`127.0.0.1`) are also served.
     *
     * On only in `debuggable` builds. The reason is the measurement path: with `adb forward tcp:1080
     * tcp:1080` the MacBook can test the proxy over USB while staying on its own Wi-Fi - joining the
     * group leaves the laptop (and the development session) without internet.
     * **If this branch is deleted every measurement script in the repo dies.**
     */
    private val allowLoopback: Boolean,
    /**
     * The session's devices and block list - owned by the engine so that it outlives this object
     * (the proxy is rebuilt on every address change and health-check repair).
     */
    private val peerTable: PeerTable,
    private val onState: (ProxyState) -> Unit,
) {

    /** The PAC and setup page that 8080 serves itself; produced once. */
    private val pages = SetupPages(boundAddress, httpPort, socksPort)

    /** A connection's lifetime. Phase changes always happen on the selector thread. */
    private enum class Phase { HANDSHAKE, RESOLVING, CONNECTING, RELAY, FLUSHING }

    /**
     * Which listener it came from.
     *
     * This enum is the *attachment* of the listener key; the connection keys' is [Conn]. The
     * selector loop tells the two apart by type, i.e. two ports are driven from a single thread -
     * the cap, counters and peer filter stay in one place.
     */
    private enum class Protocol(val label: String) {
        SOCKS5("SOCKS5"),
        HTTP("HTTP"),
        ;

        fun newHandshake(pages: SetupPages): ProxyHandshake =
            if (this == SOCKS5) Socks5Handshake() else HttpProxyHandshake(pages)
    }

    /**
     * The whole state of a single client connection.
     *
     * In the blocking version this state lived in a thread's call stack (`serve()`'s local
     * variables). There is no stack in the selector: the same information sits here explicitly.
     */
    private class Conn(
        val id: Long,
        val peer: String,
        /** The device this connection belongs to; its `live` count goes down in [closeConn]. */
        val device: PeerStats,
        val client: SocketChannel,
        /** Accepted while the cap was full: the handshake will be read and `REP 0x01` written. */
        val overCap: Boolean,
        /** The time given for the handshake - this value is written in the log line. */
        val handshakeTimeoutMs: Int,
        /** The protocol of the listener the connection came from. */
        val handshake: ProxyHandshake,
    ) {
        /**
         * The handshake bytes read from the client. **In fill mode.**
         *
         * The size comes from the protocol: 512 in SOCKS5, 8 KiB in HTTP. A SOCKS connection that
         * fills the cap does not pay for HTTP's buffer.
         */
        private var inBufRef: ByteBuffer? = ByteBuffer.allocate(handshake.bufferSize)

        /**
         * The control bytes to write to the client (intermediate reply, reject). **In fill mode.**
         *
         * The size comes from the protocol ([ProxyHandshake.controlBufferSize]): 16 bytes in SOCKS5,
         * 1 KiB in HTTP. A fixed 16 bytes had overflowed on HTTP's reject reply and
         * killed the process (Step 3a, on device).
         */
        private var outBufRef: ByteBuffer? = ByteBuffer.allocate(handshake.controlBufferSize)

        val inBuf: ByteBuffer get() = inBufRef ?: released("inBuf")
        val outBuf: ByteBuffer get() = outBufRef ?: released("outBuf")

        /**
         * Releases the handshake buffers - **when entering the relay phase and on close.**
         *
         * In the relay phase these two buffers are never touched again: `handle` only calls
         * `relay.pump()`, the leftover bytes were copied into the relay's buffer and the control
         * bytes were taken. Even so, until Step 2 they lived until the connection closed, i.e.
         * every HTTP connection in the relay phase carried 9 KiB of dead weight **on top of** the
         * 32 KiB relay.
         *
         * **Measured (Step 2, on device):** with 120 concurrent CONNECT tunnels the peak Dalvik
         * allocation **8940 kB -> 7848 kB**. The 1092 kB difference is the very number the
         * arithmetic predicts: 120 x 9 KiB = 1080 kB. There is no difference on the SOCKS path and
         * there should not be - the handshake buffer there is 512 bytes.
         *
         * Calling it twice is harmless: the references are nulled. Accessing [inBuf]/[outBuf] after
         * release shouts instead of silently corrupting.
         */
        /**
         * Replaces the control buffer with a ready reply ([ProxyHandshake.Step.Serve]).
         * The setup page does not fit HTTP's 1 KiB control buffer; enlarging it would load a cost
         * onto every connection, so only this connection carries the reply's own bytes.
         */
        fun replaceOut(bytes: ByteArray) {
            outBufRef = ByteBuffer.wrap(bytes).apply { position(limit()) }
        }

        fun releaseBuffers() {
            inBufRef = null
            outBufRef = null
        }

        /**
         * Access to a released buffer - **shouting instead of silently corrupting.**
         *
         * An `IllegalStateException` does not go free on the selector thread: `handle`'s
         * `RuntimeException` branch prints the stack trace and closes **only that connection**
         * (section 7 hardening, Step 3a).
         */
        private fun released(which: String): Nothing =
            error("[c$id] handshake buffer ($which) was used after release (phase=$phase)")

        var phase = Phase.HANDSHAKE
        var deadline = 0L
        var target: ProxyTarget? = null
        var addresses: Array<InetAddress> = emptyArray()
        var addressIndex = 0
        var upstream: SocketChannel? = null
        var upstreamKey: SelectionKey? = null
        var relay: ConnectionRelay? = null
        var lastError: IOException? = null
        /** Also read by the DNS pool, to skip work nobody waits for. */
        @Volatile
        var closed = false

        lateinit var clientKey: SelectionKey
    }

    @Volatile
    private var running = false

    @Volatile
    private var selector: Selector? = null

    @Volatile
    private var socksListener: ServerSocketChannel? = null

    /** Can be null: if the HTTP port cannot be opened we continue with SOCKS5 (see [loop]). */
    @Volatile
    private var httpListener: ServerSocketChannel? = null

    private var thread: Thread? = null

    private val nextId = AtomicLong(0)

    /**
     * Open connections, id -> state. Touched **only from the selector thread**, hence a plain
     * `HashMap`. In Stage 2 a `ConcurrentHashMap` was needed because the sweeper was on a separate
     * thread; now the sweeping is on this thread too.
     */
    private val conns = LinkedHashMap<Long, Conn>()

    /**
     * Jobs from outside: DNS results, cellular loss, stop.
     *
     * **No other thread touches a channel.** Closing a registered channel from another thread
     * cancels the key and produces `CancelledKeyException` races in the selector loop; the task
     * queue closes the source of that class of bugs entirely.
     */
    private val tasks = ConcurrentLinkedQueue<() -> Unit>()

    /**
     * The DNS pool - **the only blocking job in this file.**
     *
     * `Network.getAllByName` blocks and has no asynchronous counterpart (`android.net.DnsResolver`
     * has existed since API 29 but brings extra surface and new traps; [CellularBinder.resolve] is
     * already measured code). Up to four threads resolve in parallel: a page goes to dozens of
     * hosts and serial resolution would visibly slow browsing.
     *
     * `allowCoreThreadTimeOut`: idle threads die in 30 s, so in an idle session the pool holds
     * zero threads (section 7, not increasing the number of waking threads).
     */
    private val dns = ThreadPoolExecutor(
        DNS_THREADS, DNS_THREADS, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(maxConnections),
    ) { runnable -> Thread(runnable, "proxcell-dns") }
        .apply { allowCoreThreadTimeOut(true) }

    /**
     * The /24 prefix of [boundAddress], once in the ctor.
     *
     * If null the peer filter lets no connection through - fail-closed, because the listener is
     * bound to the wildcard (see [bind]) and leaving the filter open would mean an open proxy on
     * the cellular interface.
     */
    private val groupPrefix: ByteArray? =
        runCatching { InetAddress.getByName(boundAddress) }.getOrNull()
            ?.let { if (it is Inet4Address) it.address.copyOf(3) else null }

    init {
        if (groupPrefix == null) {
            Log.e(TAG, "could not set up the peer filter ($boundAddress) - no connection will be served")
        }
    }

    /** Pulled with `getState`; also feeds the `[stats]` line. */
    val counters = TrafficCounters()

    /**
     * Whether the listener is really open - **the third leg of the health check**
     * (ARCHITECTURE.md section 7 defense layer 4).
     *
     * The `ProxyState.Listening` publish says "it opened", not "it is still open": the publish is an
     * event, this is the actual present. There is a concrete state in which the two can diverge -
     * `ProxcellEngine.onProxyState` nulls the `proxy` field on `Failed` and the rebuild depends
     * only on the next P2P event; if no client comes or goes the listener is permanently dead, the
     * group is up and it does not heal itself. The health check asks this question once a minute
     * and repairs.
     *
     * It looks only at the SOCKS port: the HTTP port is optional by definition (if it cannot be
     * opened the proxy keeps working with SOCKS5), so its absence is not a fault.
     * `ServerSocketChannel.isOpen` is a field read, free.
     */
    val isListening: Boolean get() = running && socksListener?.isOpen == true

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        if (running) return
        running = true
        // Opened BEFORE the selector loop thread: so that `stop()` and `post()` can call
        // `wakeup()` from other threads.
        selector = Selector.open()
        thread = Thread(::loop, "proxcell-net").also { it.start() }
    }

    /**
     * Stops. The listener closes **synchronously**, the tunnels on the selector thread.
     *
     * The listener closing synchronously is mandatory: `ensureProxy()` builds a new server right
     * away when the group address changes and two sockets listening on the same port say
     * `EADDRINUSE` despite `SO_REUSEADDR`. There is a short `join` for the tunnels to close so that
     * the closing lines (and `[stats] done`) drop before the engine continues - the measurement
     * scripts read those lines.
     */
    fun stop() {
        if (!running) return
        running = false
        runCatching { socksListener?.close() }
        runCatching { httpListener?.close() }
        socksListener = null
        httpListener = null
        selector?.wakeup()
        runCatching { thread?.join(STOP_JOIN_MS) }
        thread = null
        onState(ProxyState.Stopped)
    }

    /**
     * The cellular network was lost: all open tunnels are closed.
     *
     * **Why it is the proxy's job (moved in Stage 3 / Step 1).** In Stage 2 `CellularBinder.onLost`
     * did this: it closed open `Socket`s from its own registry. In the selector a single thread
     * owns the sockets; closing a channel from `ConnectivityService`'s thread produces
     * cancelled-key races. So the job is put on the queue and the owner closes in its own round.
     *
     * Why we have to close: a socket bound to a torn-down [android.net.Network] gets no RST and
     * hangs until the kernel TCP timeout. An endless spinner on the laptop - section 7's "silent
     * failure" exactly. In the T1 measurement the relay closed in 3 ms.
     */
    fun onCellularLost() {
        post {
            val doomed = conns.values.filter { it.upstream != null }
            if (doomed.isEmpty()) return@post
            Log.i(TAG, "${doomed.size} tunnels are being closed (cellular network lost)")
            doomed.forEach { closeConn(it, "cellular network lost") }
        }
    }

    /**
     * A device was blocked from the Devices tab: its open tunnels are closed now, not when they
     * next go idle. Same queue as [onCellularLost] - only the selector thread touches channels.
     * New connections are already turned away in [setup] by [PeerTable.isBlocked].
     */
    fun disconnect(ip: String) {
        post {
            val doomed = conns.values.filter { it.device.ip == ip }
            if (doomed.isEmpty()) return@post
            Log.i(TAG, "${doomed.size} connections of $ip are being closed (blocked)")
            doomed.forEach { closeConn(it, "blocked") }
        }
    }

    private fun post(task: () -> Unit) {
        tasks.add(task)
        selector?.wakeup()
    }

    // ------------------------------------------------------------------ selector loop

    private fun loop() {
        val selector = this.selector ?: return
        val socks = try {
            bind(selector, socksPort, Protocol.SOCKS5)
        } catch (e: IOException) {
            Log.e(TAG, "could not open the listener: ${e.javaClass.simpleName}: ${e.message}")
            running = false
            onState(ProxyState.Failed(e.message ?: "could not open the listener"))
            runCatching { selector.close() }
            dns.shutdownNow()
            return
        }
        socksListener = socks

        // The HTTP port is **not fatal.** Killing a working SOCKS5 tunnel because a foreign app
        // holds 8080 would be wrong; but silently working halfway is against section 7 too - the
        // state goes to the screen and the notification (httpPort null).
        val http = try {
            bind(selector, httpPort, Protocol.HTTP)
        } catch (e: IOException) {
            Log.w(TAG, "could not open the HTTP port ($httpPort): ${e.message} - continuing with SOCKS5")
            null
        }
        httpListener = http

        Log.i(
            TAG,
            "listening: SOCKS5 $boundAddress:$socksPort" +
                (if (http != null) " + HTTP $boundAddress:$httpPort" else " (no HTTP port)") +
                " (cap $maxConnections," +
                " idle ${idleTimeoutMs / 1000}s${if (allowLoopback) ", loopback on" else ""})",
        )
        onState(ProxyState.Listening(boundAddress, socksPort, http?.let { httpPort }))

        var lastTick = monotonicMs()
        var acceptFailures = 0
        var statsLine: String? = null

        while (running) {
            try {
                selector.select(TICK_MS)
            } catch (e: IOException) {
                Log.e(TAG, "select error: ${e.javaClass.simpleName}: ${e.message}")
                break
            }
            if (!running) break

            // The queue BEFORE the keys: on a cellular loss there is no point in trying to carry
            // data on a connection that will be closed in this round.
            drainTasks()

            val keys = selector.selectedKeys().iterator()
            while (keys.hasNext()) {
                val key = keys.next()
                keys.remove()
                if (!key.isValid) continue
                val attachment = key.attachment()
                if (attachment is Conn) {
                    handle(key, attachment)
                } else {
                    // The listener key; the attachment says which protocol it is.
                    acceptFailures = acceptReady(
                        key.channel() as ServerSocketChannel,
                        attachment as Protocol,
                        acceptFailures,
                    )
                    if (!running) break
                }
            }

            val now = monotonicMs()
            if (now - lastTick >= TICK_MS) {
                lastTick = now
                // Sweeping and statistics on the same tick: there is no separate thread any more
                // (Stage 2's `proxcell-stats`). Second precision is meaningless for an idle tunnel,
                // and not increasing the number of waking threads is section 7's battery discipline.
                sweep(now)
                statsLine = logStats(statsLine)
            }
        }

        teardown(selector)
    }

    private fun drainTasks() {
        while (true) {
            val task = tasks.poll() ?: return
            runCatching { task() }
                .onFailure { Log.e(TAG, "queue task blew up: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    /**
     * Takes every connection that can be accepted.
     *
     * The error tolerance was moved from Stage 2 and the reasoning is the same: breaking the loop
     * on every `IOException` killed the proxy permanently and silently on resource exhaustion
     * (EMFILE -> "Too many open files" - exactly the state the cap is meant to handle).
     * Section 7's "silent failure" exactly.
     */
    private fun acceptReady(
        server: ServerSocketChannel,
        protocol: Protocol,
        failures: Int,
    ): Int {
        var count = failures
        while (true) {
            val channel = try {
                server.accept() ?: return 0
            } catch (e: IOException) {
                if (!running || !server.isOpen) return count
                count++
                Log.w(TAG, "accept error ($count/$ACCEPT_FAIL_LIMIT): ${e.javaClass.simpleName}: ${e.message}")
                if (count >= ACCEPT_FAIL_LIMIT) {
                    running = false
                    onState(ProxyState.Failed("accept failed $ACCEPT_FAIL_LIMIT times in a row: ${e.message}"))
                    return count
                }
                // Do not return to a tight loop: freeing resources takes time. The loop's only
                // blocking line, and only on this pathological path.
                runCatching { Thread.sleep(ACCEPT_BACKOFF_MS) }
                return count
            }
            setup(channel, protocol)
        }
    }

    /**
     * Registers the new connection. **The peer filter and the cap are here**, in one place.
     *
     * What is counted is not "relaying" but "accepted and not yet closed": the handshake window is
     * included in the cap too, otherwise hundreds of concurrent handshakes leak past the cap.
     */
    private fun setup(channel: SocketChannel, protocol: Protocol) {
        val id = nextId.incrementAndGet()
        val address = runCatching { channel.socket().inetAddress }.getOrNull()
        val peer = "${address?.hostAddress}:${runCatching { channel.socket().port }.getOrDefault(0)}"

        // Since the listener is on the wildcard (see bind) connections from outside the group can
        // also be accepted. Service is given only to the P2P subnet.
        if (!isGroupClient(address)) {
            counters.rejectedForeign.incrementAndGet()
            Log.w(TAG, "[c$id] $peer from outside the group - rejected")
            runCatching { channel.close() }
            return
        }

        val ip = address?.hostAddress ?: "?"
        // Blocked from the Devices tab: closed without a reply, like a foreign peer. A blocked
        // laptop sees connections fail at once instead of hanging.
        if (peerTable.isBlocked(ip)) {
            Log.i(TAG, "[c$id] $peer is blocked - rejected")
            runCatching { channel.close() }
            return
        }
        // A hard ceiling: over-cap connections are held briefly so they can be told why, but
        // that courtesy must not let the number of open sockets grow without limit.
        if (counters.live.get() >= maxConnections * HARD_CAP_FACTOR) {
            counters.rejectedCap.incrementAndGet()
            runCatching { channel.close() }
            return
        }

        val device = peerTable.opened(ip)
        val live = counters.live.incrementAndGet()
        counters.peakLive.updateAndGet { max(it, live) }
        val overCap = live > maxConnections
        if (overCap) counters.rejectedCap.incrementAndGet()

        // A cap-full connection will not open a relay; there is no point holding a slot for a
        // client that does not talk, so the time is a fifth of normal.
        val timeout = if (overCap) REJECT_TIMEOUT_MS else HANDSHAKE_TIMEOUT_MS
        val conn = Conn(id, peer, device, channel, overCap, timeout, protocol.newHandshake(pages))
        conn.deadline = monotonicMs() + timeout
        conns[id] = conn

        try {
            channel.configureBlocking(false)
            runCatching { channel.socket().tcpNoDelay = true }
            conn.clientKey = channel.register(selector, SelectionKey.OP_READ, conn)
        } catch (e: IOException) {
            closeConn(conn, "registration failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun handle(key: SelectionKey, conn: Conn) {
        if (conn.closed) return
        try {
            when (conn.phase) {
                Phase.RELAY -> {
                    val relay = conn.relay ?: return
                    relay.pump(key)
                    if (relay.finished) closeConn(conn)
                }

                Phase.HANDSHAKE -> {
                    if (key.isWritable) flush(conn)
                    if (key.isValid && key.isReadable) readHandshake(conn)
                    if (!conn.closed && conn.phase == Phase.HANDSHAKE) interest(conn)
                }

                Phase.CONNECTING -> if (key === conn.upstreamKey && key.isConnectable) {
                    finishConnect(conn)
                }

                // While resolution is in progress we do not read from the client: pipelined bytes
                // exceeding the handshake buffer's capacity can arrive and we have nowhere to
                // count them. If there are leftover control bytes we write only those.
                Phase.RESOLVING -> if (key.isWritable) flush(conn)

                Phase.FLUSHING -> if (key.isWritable && flush(conn)) closeConn(conn)
            }
        } catch (e: IOException) {
            closeConn(conn, "IO error: ${e.javaClass.simpleName}: ${e.message}")
        } catch (e: CancelledKeyException) {
            closeConn(conn)
        } catch (e: RuntimeException) {
            // Section 7: "the app dying is more destructive than all other failures." An uncaught
            // exception on the selector thread kills **the whole process**, i.e. a single bad
            // connection cuts off the connected laptop's internet. In Step 3a exactly this
            // happened (the 16-byte control buffer overflowed on an HTTP reject reply).
            //
            // The error is not swallowed: the full stack trace is printed and only that connection closes.
            Log.e(TAG, "[c${conn.id}] unexpected error - closing the connection", e)
            closeConn(conn, "unexpected error: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ handshake

    @Throws(IOException::class)
    private fun readHandshake(conn: Conn) {
        val n = conn.client.read(conn.inBuf)
        if (n < 0) {
            // Stage 2's `EOFException` branch. Verified for free in Step 2b:
            // `curl -x socks5://` (no h) connects to the proxy and blows up on local resolution.
            Log.w(TAG, "[c${conn.id}] the client closed in the middle of the handshake")
            closeConn(conn)
            return
        }
        if (n == 0) return
        parse(conn)
    }

    private fun parse(conn: Conn) {
        conn.inBuf.flip()
        try {
            loop@ while (true) {
                when (val step = conn.handshake.feed(conn.inBuf)) {
                    is ProxyHandshake.Step.NeedMore -> break@loop

                    // Write the method reply and keep parsing: the client can send the greeting
                    // and the request in the same TCP segment (curl does exactly this).
                    is ProxyHandshake.Step.Write -> queue(conn, step.bytes)

                    is ProxyHandshake.Step.Reject -> {
                        if (step.rep >= 0) {
                            Log.w(TAG, "[c${conn.id}] rejected (REP ${hex(step.rep)}): ${step.message}")
                        } else {
                            // We do not know the protocol; writing a SOCKS5 reply would confuse the client even more.
                            Log.w(TAG, "[c${conn.id}] closed without reply: ${step.message}")
                        }
                        reject(conn, step.rep, step.preface)
                        break@loop
                    }

                    is ProxyHandshake.Step.Serve -> {
                        Log.i(TAG, "[c${conn.id}] ${step.message}")
                        conn.replaceOut(step.bytes)
                        flushThenClose(conn)
                        break@loop
                    }

                    is ProxyHandshake.Step.Ready -> {
                        onTarget(conn, step.target)
                        break@loop
                    }
                }
            }
        } finally {
            // The leftover bytes (a pipelined TLS ClientHello) stay in the buffer; they will be
            // handed to the relay once the tunnel is established.
            if (!conn.closed) conn.inBuf.compact()
        }
    }

    private fun onTarget(conn: Conn, target: ProxyTarget) {
        conn.target = target
        conn.handshake.lastWarning?.let { Log.w(TAG, "[c${conn.id}] $it") }

        if (conn.overCap) {
            // Closing silently would be cheaper, but the moment the cap fires is the moment
            // diagnosis is needed most: curl's "proxy closed in the middle of the handshake"
            // diagnosis says nothing, `REP 0x01` names the error.
            Log.w(TAG, "[c${conn.id}] ${conn.peer} cap full ($maxConnections) - REP 0x01")
            reject(conn, Rep.GENERAL_FAILURE, null)
            return
        }

        val literal = target.literal
        if (literal != null) {
            // IP literal: we never go to DNS.
            connect(conn, arrayOf(literal))
            return
        }

        conn.phase = Phase.RESOLVING
        conn.deadline = monotonicMs() + DNS_TIMEOUT_MS
        interest(conn)
        val host = target.host!!
        val submitted = runCatching {
            dns.execute {
                // Timed out or dropped while queued: nothing is waiting for the answer.
                if (conn.closed) return@execute
                // If a domain arrived resolution is on the cellular resolver too: `InetAddress.getByName`
                // would use the default network's resolver and while the P2P group is up it would
                // either hang or throw `UnknownHostException`.
                val result = runCatching { binder.resolve(host) }
                post { if (!conn.closed && conn.phase == Phase.RESOLVING) resolved(conn, result) }
            }
        }.isSuccess
        if (!submitted) {
            Log.w(TAG, "[c${conn.id}] rejected (REP 0x01): DNS queue is full or closed")
            reject(conn, Rep.GENERAL_FAILURE, null)
        }
    }

    private fun resolved(conn: Conn, result: Result<Array<InetAddress>>) {
        result.fold(
            onSuccess = { connect(conn, it) },
            onFailure = { error ->
                val (rep, message) = when (error) {
                    is NoCellularException ->
                        Rep.NETWORK_UNREACHABLE to "no cellular network (DNS)"

                    is UnknownHostException ->
                        // Measured (Stage 2 / Step 5): when cellular has just arrived `network`
                        // is set but DNS does not work yet - after `svc data disable` the system
                        // brings up a new PDN in 1-3 s and in that window every hostname gets an
                        // `UnknownHostException`. Saying "could not resolve" is an honest but
                        // wrong diagnosis: it is not the destination, the network is not ready yet.
                        if (binder.readyForMs() < DNS_WARMUP_MS) {
                            Rep.NETWORK_UNREACHABLE to
                                "cellular just arrived, DNS not ready yet (${binder.readyForMs()} ms)"
                        } else {
                            // RFC 1928 has no REP called "DNS failed"; host
                            // unreachable is the closest.
                            Rep.HOST_UNREACHABLE to
                                "could not resolve: ${conn.target?.host}"
                        }

                    else ->
                        Rep.GENERAL_FAILURE to "DNS error: ${error.message}"
                }
                Log.w(TAG, "[c${conn.id}] rejected (REP ${hex(rep)}): $message")
                reject(conn, rep, null)
            },
        )
    }

    // ------------------------------------------------------------------ upstream

    private fun connect(conn: Conn, addresses: Array<InetAddress>) {
        conn.addresses = addresses
        conn.addressIndex = 0
        conn.phase = Phase.CONNECTING
        interest(conn)
        tryNextAddress(conn)
    }

    /**
     * Opens a channel **bound to the cellular network** for the next address - the whole reason
     * for the project (ARCHITECTURE.md section 4.4).
     *
     * All addresses are tried in turn: cellular is often IPv6-only (464XLAT), and connecting only
     * to the first address gives intermittent errors on some destinations that look like a proxy bug.
     *
     * The order is always **bind -> connect**: `Network.bindSocket` requires the socket to be unconnected.
     */
    private fun tryNextAddress(conn: Conn) {
        val target = conn.target ?: return
        while (conn.addressIndex < conn.addresses.size) {
            val address = conn.addresses[conn.addressIndex++]
            var channel: SocketChannel? = null
            try {
                val ch = SocketChannel.open()
                channel = ch
                ch.configureBlocking(false)
                binder.bindChannel(ch)
                runCatching { ch.socket().tcpNoDelay = true }
                conn.upstream = ch
                conn.deadline = monotonicMs() + CONNECT_TIMEOUT_MS
                if (ch.connect(InetSocketAddress(address, target.port))) {
                    // Completed immediately (a local/cached path). It is not guaranteed that
                    // `OP_CONNECT` will be reported in this case; we put the tunnel setup on the
                    // queue so that it is not re-entered from inside the parser.
                    conn.upstreamKey = ch.register(selector, 0, conn)
                    post { if (!conn.closed) connected(conn) }
                } else {
                    conn.upstreamKey = ch.register(selector, SelectionKey.OP_CONNECT, conn)
                }
                return
            } catch (e: IOException) {
                channel?.let { runCatching { it.close() } }
                conn.upstream = null
                conn.upstreamKey = null
                conn.lastError = e
            }
        }
        rejectUpstream(conn, conn.lastError)
    }

    private fun finishConnect(conn: Conn) {
        val channel = conn.upstream ?: return
        try {
            if (!channel.finishConnect()) return
        } catch (e: IOException) {
            runCatching { channel.close() }
            conn.upstream = null
            conn.upstreamKey = null
            conn.lastError = e
            tryNextAddress(conn)
            return
        }
        connected(conn)
    }

    private fun connected(conn: Conn) {
        val channel = conn.upstream ?: return
        val upstreamKey = conn.upstreamKey ?: return
        val target = conn.target ?: return

        // If there are control bytes not yet written (the method reply) they go BEFORE the REP:
        // the order is guaranteed because both come out of a single buffer.
        conn.outBuf.flip()
        val control = ByteArray(conn.outBuf.remaining())
        conn.outBuf.get(control)
        conn.outBuf.clear()

        conn.inBuf.flip()
        val relay = ConnectionRelay(
            id = conn.id,
            label = target.label,
            client = conn.client,
            clientKey = conn.clientKey,
            upstream = channel,
            upstreamKey = upstreamKey,
            counters = counters,
            peer = conn.device,
            pending = conn.inBuf,
            // In plain HTTP the rewritten request header must go to upstream BEFORE the leftover
            // bytes (the body). Empty in SOCKS5 and CONNECT.
            upstreamPrefix = conn.handshake.upstreamPrefix(),
            prefix = control + conn.handshake.replySuccess(),
        )
        conn.relay = relay
        conn.phase = Phase.RELAY
        // The handshake buffers are now dead weight: the leftover bytes were copied into the
        // relay's buffer above, the control bytes were taken into `control`. Neither is touched
        // in the relay phase, so they are released without waiting for close (Step 2).
        conn.releaseBuffers()
        Log.i(TAG, "[c${conn.id}] ${conn.peer} -> ${target.label} opened (${binder.interfaceName ?: "?"})")
        relay.updateInterest()
    }

    private fun rejectUpstream(conn: Conn, error: IOException?) {
        val label = conn.target?.label ?: "?"
        val (rep, message) = when (error) {
            is NoCellularException -> Rep.NETWORK_UNREACHABLE to "no cellular network"
            is ConnectException -> Rep.CONNECTION_REFUSED to "refused: $label"
            is NoRouteToHostException -> Rep.NETWORK_UNREACHABLE to "no route: $label"
            null -> Rep.GENERAL_FAILURE to "no address to connect to: $label"
            else -> Rep.GENERAL_FAILURE to "${error.javaClass.simpleName}: ${error.message}"
        }
        Log.w(TAG, "[c${conn.id}] rejected (REP ${hex(rep)}): $message")
        reject(conn, rep, null)
    }

    // ------------------------------------------------------------------ write / reject

    /** Puts the control bytes on the queue and tries to write immediately. */
    private fun queue(conn: Conn, bytes: ByteArray) {
        conn.outBuf.put(bytes)
        runCatching { flush(conn) }
    }

    /** @return true if the buffer has drained completely. */
    @Throws(IOException::class)
    private fun flush(conn: Conn): Boolean {
        if (conn.outBuf.position() == 0) return true
        conn.outBuf.flip()
        try {
            conn.client.write(conn.outBuf)
        } finally {
            conn.outBuf.compact()
        }
        return conn.outBuf.position() == 0
    }

    /**
     * Writes the reject and closes **after the buffer has drained**.
     *
     * Step 2b's rule: "never close without replying." In the selector this rule goes one step
     * further - since a write can complete partially the close has to be deferred too, otherwise
     * the REP code is lost together with the socket.
     */
    private fun reject(conn: Conn, rep: Int, preface: ByteArray?) {
        preface?.let { queue(conn, it) }
        if (rep >= 0) queue(conn, conn.handshake.reply(rep))
        flushThenClose(conn)
    }

    private fun flushThenClose(conn: Conn) {
        conn.phase = Phase.FLUSHING
        conn.deadline = monotonicMs() + FLUSH_TIMEOUT_MS
        val drained = runCatching { flush(conn) }.getOrDefault(true)
        if (drained) closeConn(conn) else interest(conn)
    }

    /** The interest mask in non-relay phases. In the relay phase [ConnectionRelay.updateInterest]. */
    private fun interest(conn: Conn) {
        val key = conn.clientKey
        if (!key.isValid) return
        var ops = 0
        if (conn.outBuf.position() > 0) ops = ops or SelectionKey.OP_WRITE
        if (conn.phase == Phase.HANDSHAKE) ops = ops or SelectionKey.OP_READ
        runCatching { key.interestOps(ops) }
    }

    // ------------------------------------------------------------------ close / tick

    /**
     * Closes the connection - **the only place the `live` counter goes down.**
     *
     * @param reason the reason to write to the log line; null if the caller already logged.
     */
    private fun closeConn(conn: Conn, reason: String? = null, idle: Boolean = false) {
        if (conn.closed) return
        conn.closed = true
        conns.remove(conn.id)
        val relay = conn.relay
        if (relay != null) {
            relay.close(reason, idle)
        } else {
            if (reason != null) Log.w(TAG, "[c${conn.id}] $reason")
            runCatching { conn.client.close() }
            conn.upstream?.let { runCatching { it.close() } }
        }
        // A connection that never entered the relay phase (handshake, resolution, FLUSHING)
        // still holds its buffers. For those that entered the relay phase this call is harmless.
        conn.releaseBuffers()
        counters.live.decrementAndGet()
        peerTable.closed(conn.device)
    }

    /**
     * Timeouts and the idle sweeper - on the 5 s tick.
     *
     * The granularity was measured in Step 0 and accepted ("threshold + 0-5 s"). In the blocking
     * version the handshake timeout was 10 s **per read** via `soTimeout`, so a client sending
     * drop by drop could hold a slot indefinitely; here the time is for **the whole handshake** and
     * deviates by the tick's resolution (10-15 s instead of the measured 10 007 ms).
     */
    private fun sweep(now: Long) {
        if (conns.isEmpty()) return
        for (conn in conns.values.toList()) {
            if (conn.closed) continue
            when (conn.phase) {
                Phase.RELAY -> {
                    val idle = conn.relay?.idleMs(now) ?: 0
                    if (idle >= idleTimeoutMs) closeConn(conn, "idle ${idle / 1000}s", idle = true)
                }

                Phase.HANDSHAKE -> if (now > conn.deadline) {
                    // We do not know what it wants, there is no meaningful REP to write.
                    Log.w(TAG, "[c${conn.id}] handshake timeout (${conn.handshakeTimeoutMs} ms)")
                    closeConn(conn)
                }

                Phase.RESOLVING -> if (now > conn.deadline) {
                    Log.w(TAG, "[c${conn.id}] rejected (REP 0x04): resolution timeout: ${conn.target?.host}")
                    reject(conn, Rep.HOST_UNREACHABLE, null)
                }

                Phase.CONNECTING -> if (now > conn.deadline) {
                    // REP 0x06 (TTL expired) is WRONG - a connect timeout has nothing to do with TTL.
                    Log.w(TAG, "[c${conn.id}] rejected (REP 0x04): connect timeout: ${conn.target?.label}")
                    reject(conn, Rep.HOST_UNREACHABLE, null)
                }

                Phase.FLUSHING -> if (now > conn.deadline) closeConn(conn)
            }
        }
    }

    /** Silent if the value did not change: polluting logcat while idle corrupts the measurement itself. */
    private fun logStats(previous: String?): String? {
        val line = "[stats] live=${counters.live.get()} peak=${counters.peakLive.get()}" +
            " relaying=${counters.relaying.get()} total=${counters.total.get()}" +
            " up=${counters.bytesUp.get()} down=${counters.bytesDown.get()}" +
            " redCap=${counters.rejectedCap.get()} redForeign=${counters.rejectedForeign.get()}" +
            " closedIdle=${counters.closedIdle.get()}"
        if (line == previous) return previous
        Log.i(TAG, line)
        return line
    }

    private fun teardown(selector: Selector) {
        val doomed = conns.values.toList()
        conns.clear()
        val tunnels = doomed.count { it.phase == Phase.RELAY }
        if (tunnels > 0) Log.i(TAG, "$tunnels tunnels are being closed (proxy stopped)")
        // The connections in the map are open by definition (closeConn removes them as it closes).
        doomed.forEach { conn ->
            closeConn(conn, if (conn.phase == Phase.RELAY) "proxy stopped" else null)
        }
        runCatching { socksListener?.close() }
        runCatching { httpListener?.close() }
        runCatching { selector.close() }
        dns.shutdownNow()
        // The last line is always printed: the session's peak value is the source of the script's summary.
        Log.i(
            TAG,
            "[stats] bitti: peak=${counters.peakLive.get()} total=${counters.total.get()}" +
                " live=${counters.live.get()} redCap=${counters.rejectedCap.get()}" +
                " closedIdle=${counters.closedIdle.get()}",
        )
        Log.i(TAG, "listener closed")
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Whether the client comes from the P2P group's subnet.
     *
     * Android's P2P DHCP always hands out from [boundAddress]'s /24
     * (measured: owner `192.168.49.1`, client `192.168.49.201`).
     */
    private fun isGroupClient(peer: InetAddress?): Boolean {
        if (peer == null) return false
        // The measurement path (debuggable only): a connection arriving through adb forward is seen
        // from the phone's own loopback. Unreachable from outside - someone with adb is already on the device.
        if (allowLoopback && peer.isLoopbackAddress) return true
        val prefix = groupPrefix ?: return false
        if (peer !is Inet4Address) return false
        val a = peer.address
        return a[0] == prefix[0] && a[1] == prefix[1] && a[2] == prefix[2]
    }

    /**
     * **Why it binds to the wildcard - based on measurement, not a style preference.**
     *
     * The first design bound explicitly to [boundAddress] (`192.168.49.1`); the intent was that
     * the listener should not be visible on the cellular interface. It did not work on the device
     * (test device / Android 16):
     *
     * - With the Mac in the group ping passed 4/4 (avg 18 ms), so the L3 path was sound.
     * - A TCP SYN arriving at `192.168.49.1:1080` never triggered `accept()`.
     * - At the same time, on the same interface, listeners opened with system/shell UIDs
     *   (`192.168.49.1:53`, `:9999` AF_INET and `*:9997` dual stack) **answered**.
     * - When the same app was bound to the wildcard it **worked**.
     *
     * The only remaining difference is the app UID: app sockets are marked with Android's per-network
     * `fwmark` and the reply of an app socket bound to a specific address leaves via the app's
     * default network instead of the P2P interface. The mirror image of section 4.4.
     *
     * **Security:** the wildcard means also listening on the cellular interface. Measured: the
     * cellular IPv4 is behind CGNAT, it times out from outside. That is why there is a peer filter
     * at accept time with [isGroupClient].
     *
     * Also: `WifiP2pInfo.groupOwnerAddress` can be reported before the address is actually
     * configured on `p2p-wlan0-0`; in that interval the bind fails with `BindException: Cannot
     * assign requested address` - the retry is for that.
     */
    @Throws(IOException::class)
    private fun bind(selector: Selector, port: Int, protocol: Protocol): ServerSocketChannel {
        var last: IOException? = null
        repeat(BIND_ATTEMPTS) { attempt ->
            val channel = ServerSocketChannel.open()
            try {
                channel.configureBlocking(false)
                // Recreating the group leaves the old listener's port in TIME_WAIT;
                // without this the second start would fail with "Address already in use".
                channel.socket().reuseAddress = true
                channel.socket().bind(InetSocketAddress(port), BACKLOG)
                // Attachment = protocol: this says which handshake to set up in the accept round.
                channel.register(selector, SelectionKey.OP_ACCEPT, protocol)
                return channel
            } catch (e: BindException) {
                last = e
                runCatching { channel.close() }
                Log.w(TAG, "${protocol.label} bind attempt ${attempt + 1}/$BIND_ATTEMPTS: ${e.message}")
                runCatching { Thread.sleep(BIND_RETRY_MS) }
            } catch (e: IOException) {
                runCatching { channel.close() }
                throw e
            }
        }
        throw last ?: IOException("bind failed")
    }

    private fun hex(value: Int) = "0x%02X".format(value)

    companion object {
        /**
         * IANA's SOCKS port: the macOS settings, curl and Firefox docs assume it.
         * Above 1024 (no root needed), below the ephemeral range (32768+).
         * HTTP CONNECT went to the second port in Step 3 (section 10 "two ports").
         */
        const val SOCKS_PORT = 1080

        /**
         * The HTTP proxy port (Step 3).
         *
         * 8080 was chosen: the common port of HTTP proxies, above 1024 (needs no privilege) and
         * it does not collide with the 8282 used by the app this replaces - so that a client
         * with a leftover old setup does not land on us by accident.
         */
        const val HTTP_PORT = 8080

        /**
         * The concurrent connection cap - **derived from the measured peak, not from guesswork.**
         *
         * The plan suggested 64 ("a page is ~50 sockets") but that number came from a measurement of
         * a *total spread over 12 seconds*; what the cap cares about is the concurrent count. Step 4a
         * measured the real peak with a cap that would not fire (256): on the MacBook with system
         * SOCKS on, Safari + Chrome + YouTube + background apps -> **a peak of 51 concurrent**
         * (189 connections, 15 MB). Background noise alone reached 46, so 64 would have left no
         * headroom for a page.
         *
         * 51 x 2 = 102, rounded to a power of two 128. The cap exists **so as not to break the
         * client**, not to shape traffic.
         */
        const val MAX_CONNECTIONS = 128

        /**
         * After how many ms a quiet tunnel is collected - **5 minutes.**
         *
         * The lower bound is given by measurement: 60 s after traffic ended 20 tunnels were still open
         * (browser keep-alive). The upper bound is given by purpose: that part of the cap should not
         * stay full for the whole session.
         *
         * **Why it is not more aggressive:** silence in a tunnel is normal. SSH, IMAP IDLE,
         * websockets stay open for minutes without carrying a byte and section 6 says "everything
         * that uses TCP passes". A 30 s threshold would not bother a browser at all but would
         * silently drop an SSH session. Measured (Step 0): no premature collection at a 300 s threshold.
         *
         * Note: this per-tunnel idle timeout is not section 7's "idle auto shutdown" (closing
         * the group after 10-15 minutes without traffic) - that was Stage 4's job.
         */
        const val IDLE_TIMEOUT_MS = 300_000L

        /** The upper bound for the whole handshake. */
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        /** The upper bound for the outbound connection. */
        private const val CONNECT_TIMEOUT_MS = 10_000

        /** The upper bound for resolution: so that a slot is not held indefinitely. */
        private const val DNS_TIMEOUT_MS = 10_000

        /** The handshake time for a cap reject - a fifth of normal. */
        private const val REJECT_TIMEOUT_MS = 2_000

        /** The time given for the buffer to drain after the REP is written. */
        private const val FLUSH_TIMEOUT_MS = 2_000

        /** After this many `accept()` errors in a row the listener is considered dead. */
        private const val ACCEPT_FAIL_LIMIT = 10

        /** The wait on a transient accept error: freeing resources takes time. */
        private const val ACCEPT_BACKOFF_MS = 100L

        /**
         * If the cellular network arrived more recently than this, a DNS error is attributed to
         * the network not being ready. The measured window is 1-3 s.
         */
        private const val DNS_WARMUP_MS = 3_000L

        /** The `select` tick: sweeping + statistics run at this interval. */
        private const val TICK_MS = 5_000L

        /** How long `stop()` waits for the closing lines. */
        private const val STOP_JOIN_MS = 500L

        private const val DNS_THREADS = 4
        private const val TAG = "Proxcell"
        private const val BACKLOG = 64

        /** Open sockets never exceed this multiple of the connection cap. */
        private const val HARD_CAP_FACTOR = 2
        private const val BIND_ATTEMPTS = 5
        private const val BIND_RETRY_MS = 300L
    }
}
