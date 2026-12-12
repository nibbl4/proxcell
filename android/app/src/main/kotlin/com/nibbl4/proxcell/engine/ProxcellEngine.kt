package com.nibbl4.proxcell.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.net.CellularBinder
import com.nibbl4.proxcell.net.NioProxyServer
import com.nibbl4.proxcell.net.DeviceNameProbe
import com.nibbl4.proxcell.net.LanScanner
import com.nibbl4.proxcell.net.PeerTable
import com.nibbl4.proxcell.net.ProxyState
import com.nibbl4.proxcell.p2p.GroupSettings
import com.nibbl4.proxcell.p2p.P2pGroupManager
import com.nibbl4.proxcell.p2p.P2pState
import com.nibbl4.proxcell.p2p.ShutdownNotice
import com.nibbl4.proxcell.permission.BatteryExemption
import com.nibbl4.proxcell.power.BatteryDecision
import com.nibbl4.proxcell.power.BatteryPolicy
import com.nibbl4.proxcell.power.IdleDecision
import com.nibbl4.proxcell.power.IdleShutdownWatcher
import com.nibbl4.proxcell.power.PowerSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The engine's single owner and the single merge point of state.
 *
 * In Stage 2 there are two state sources - the P2P group and the proxy - but a single
 * `EventChannel` map on the bridge. If both publish directly the last writer wins:
 * `P2pState.Idle.toMap()` has no `ssid` key, so the proxy's publish would erase the SSID
 * from the screen. That is why [P2pGroupManager] no longer knows the bridge, it hands its
 * state here; the merge happens in [snapshot], in one place.
 *
 * **The rule that made Stage 4 cheap:** this package and `net/` import nothing from
 * `io.flutter` and from `bridge/` use only the Flutter-independent *ports*
 * ([GroupController], the key constants). `StateEventStreamer`,
 * `MethodChannel`, `EventChannel` do not enter here - state is handed out as `(Map) -> Unit`.
 *
 * **What happened in Stage 4 / Step 0:** the rule paid off, this class's body **did not move**.
 * The only change is the owner of the lifetime: the object now lives in `EngineHolder`,
 * `ProxyForegroundService` starts and stops it and the sink fans out through `StateRelay`
 * to both the notification and (if any) the Activity. The only novelty to enter this class is [pollUsage].
 */
class ProxcellEngine(
    context: Context,
    private val onState: (Map<String, Any?>) -> Unit,
) : GroupController {

    /**
     * Held for `BatteryExemption` and `BatteryPolicy`; the `applicationContext`, so it leaks
     * no Activity and the engine outlives it.
     */
    private val appContext = context.applicationContext

    /** The group's name and passphrase - persistent, owned by the native side (see [GroupSettings]). */
    private val settings = GroupSettings(context)

    /** Idle shutdown and battery thresholds - the user's setting (Stage 4 / Step 3). */
    private val power = PowerSettings(context)

    /** The "the tunnel should be up" flag - the single source of death detection (section 7 layer 3). */
    private val ledger = RunLedger(context)

    private val idleWatcher = IdleShutdownWatcher()

    private val battery = BatteryPolicy(context)

    /** The persistent total of carried bytes - outlives the proxy, the group and the process. */
    private val usage = UsageStore(context)

    private val p2p = P2pGroupManager(context, settings, ::onP2pState, ::abandon)

    private val binder = CellularBinder(context)

    /**
     * The session's client devices and block list (the notification's device count, the Devices
     * tab). Lives here, not in the proxy: the proxy object is rebuilt on address changes and
     * repairs, and a block must survive that. A new device triggers a publish so the
     * notification and the tile update without a timer.
     */
    private val peers = PeerTable(onDevicesChanged = ::onDeviceSeen)

    private var lastScan = 0L

    /** Only touched on the [nameProbe] thread. */
    private var lastFound: Set<String> = emptySet()

    private val clientNames = ClientNames(context)

    /**
     * Names the devices reported themselves (mDNS / NetBIOS, see [DeviceNameProbe]), per session.
     * A name the user typed still wins.
     */
    private val hostnames = ConcurrentHashMap<String, String>()

    /** When each IP was last asked - so a silent device is asked again at most every [NAME_RETRY_MS]. */
    private val nameAsked = ConcurrentHashMap<String, Long>()

    /** One thread for the name queries (blocking UDP); it dies after 30 s idle. */
    private val nameProbe = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { r -> Thread(r, "proxcell-names").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    /**
     * Loopback permission for the measurement path - only in `debuggable` builds.
     *
     * With `adb forward tcp:1080 tcp:1080` the MacBook can test the proxy without joining the
     * P2P group, staying on its own Wi-Fi (joining the group leaves the laptop without internet,
     * so long measurement windows cut the session on the laptop). Closed in release builds:
     * since the listener is bound to the wildcard, the peer filter must remain the only gate.
     *
     * `ApplicationInfo` instead of `BuildConfig`: no need to turn on the `buildConfig` feature
     * in the Flutter module.
     */
    private val allowLoopback =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    @Volatile
    private var proxy: NioProxyServer? = null

    @Volatile
    private var proxyState: ProxyState = ProxyState.Stopped

    @Volatile
    private var cellularReady = false

    /**
     * Whether the cellular network request was filed.
     *
     * `false` does not mean "no cellular" - it is the state in which **the request could never
     * be registered** (permission or quota). The health check retries only in that state;
     * looking at `isReady` and calling `start()` every minute would be a needless loop in airplane mode.
     */
    @Volatile
    private var cellularFiled = false

    /** How many times the health check repaired the listener - `repair=` in the `[health]` line. */
    private var repairs = 0

    /** The last `[health]` line printed; silent if unchanged (the `[stats]` pattern). */
    private var lastHealthLine: String? = null

    /**
     * Whether the engine is up - so that [stop] is truly idempotent.
     *
     * **Caught on device (Stage 4 / Step 0).** There are two ways to stop (the button in the
     * app and the action in the notification) and in both the service's `onDestroy` calls
     * `stop()` again as a safety net. The second call triggered `removeGroup` again and wrote
     * `removeGroup failed: BUSY` to logcat: a harmless but **misleading** error line, on every
     * stop at that. In this project logcat is the only source of diagnosis; a bogus error line
     * sends later sessions looking in the wrong place.
     *
     * The guard is deliberately here, not on the service side: "stopping twice must be harmless"
     * is the engine's contract, not something to leave to the caller's attention.
     */
    @Volatile
    private var running = false

    /**
     * So that the service also shuts down when the engine closes by itself.
     *
     * `ProxyForegroundService` sets it up when starting. Its only caller is [abandon]: the Stop
     * the user presses already passes through the service, this path only closes the
     * "service that stays up though nobody wanted it" state.
     */
    @Volatile
    var onSelfStop: (() -> Unit)? = null

    // ---------------------------------------------------------------- commands

    override fun start() = startInternal(newSession = true)

    /**
     * @param newSession whether the session data counter should reset. Yes when the user
     *   presses Start; **no** when the group is rebuilt because of a settings change - from
     *   the user's point of view that is a continuation of the same session.
     */
    private fun startInternal(newSession: Boolean) {
        running = true
        if (newSession) {
            usage.startSession()
            peers.clear()
            hostnames.clear()
            nameAsked.clear()
        }
        // The flag goes up BEFORE the sockets: even if we are killed in between, the
        // "I was running" record sits on disk and the death can be detected.
        ledger.markRunning()
        // Policies from scratch: the leftover quiet time or battery trend from the previous
        // session could close the tunnel in the new session's first minute.
        idleWatcher.reset(SystemClock.elapsedRealtime())
        battery.reset()
        repairs = 0
        lastHealthLine = null
        // Triggered in parallel: if the radio is idle, cellular can take seconds to come up,
        // and running it concurrently with the ~345 ms group setup hides that delay entirely.
        cellularFiled = binder.start(::onCellularChanged)
        if (!cellularFiled) {
            Log.e(TAG, "could not file the cellular network request - outbound connections will not work")
        }
        p2p.start()
    }

    override fun stop() = shutdown(notice = null, exit = RunExit.USER)

    /**
     * Policy shutdown - removes the group **and leaves the explanation on screen.**
     *
     * The single exit path of idle shutdown and the battery threshold. [abandon] cannot be used:
     * it does not remove the group (it assumes "never created") and here the group is **up** -
     * if it is not removed, section 7's most effective optimization item would never be applied.
     *
     * **`onSelfStop` is deliberately not called.** The only caller of this path is the service's
     * tick, i.e. the service already knows it will shut itself down; calling back from here would
     * trigger the same work from two places and open the tick's re-arm race.
     */
    fun shutdownQuiet(notice: ShutdownNotice) = shutdown(
        notice = notice,
        exit = when (notice.code) {
            Channels.CloseCode.IDLE_SHUTDOWN -> RunExit.IDLE
            Channels.CloseCode.BATTERY_LOW -> RunExit.BATTERY
            else -> RunExit.USER
        },
    )

    /**
     * @param notice the reason for the shutdown to show the user; null if the user stopped it.
     *   **It is given to `p2p.stop()`, not published from here:** `removeGroup` is asynchronous
     *   and publishes `Idle` from its own callback, so a publish here would be silently
     *   overwritten seconds later.
     * @param exit the diagnostic label written to [RunLedger].
     */
    private fun shutdown(notice: ShutdownNotice?, exit: String) {
        // If it is already stopped only refresh the state: a second p2p.stop() would call
        // removeGroup again and publish a bogus BUSY error (see [running]).
        if (!running) {
            // Stop must always work: if the screen still shows a live group for a stopped
            // engine, take it down instead of publishing the same state again.
            if (p2p.isStale) p2p.stop(notice)
            publishCurrent()
            return
        }
        running = false
        // The flag comes down: the next launch will read "stopped cleanly". Death detection
        // is defined exactly by this line not running.
        ledger.markStopped(exit)
        // While idle the cellular request is not held: section 7, a requestNetwork(CELLULAR)
        // while idle keeps the modem from sleeping.
        shutdownProxy()
        // The persistent counter to disk: committed once a minute, on stop the last difference is written too.
        usage.flush()
        p2p.stop(notice)
        binder.stop()
        cellularFiled = false
        cellularReady = false
        // `binder.stop()` removes the listener by nulling it, so onCellularChanged is never
        // called again: without this line the last publish would stay at `cellularReady: true`
        // and a stopped engine would look cellular-ready on screen.
        publishCurrent()
    }

    /**
     * The answer to `getState` - the **pulled** state: [snapshot] plus the counters.
     *
     * The counters are deliberately here, not on the [publish] path. They change thousands of
     * times during a page load; publishing per event would directly violate ARCHITECTURE.md
     * section 7's "infrequent UI updates" item. Throttled publishing needs a timer + coalescing
     * design and that is Stage 5's job.
     */
    override fun currentState(): Map<String, Any?> = buildMap {
        putAll(snapshot(p2p.currentState()))

        // With no proxy all three are zero: there is no "unknown" state, if there is no
        // listener there are no carried bytes either.
        val counters = proxy?.counters
        // `live` (accept to close), not `relaying`: this is the counter the cap counts and it
        // was verified independently (est=5 in /proc/net/tcp6 <-> live=5 at the same time).
        put(Channels.StateKey.ACTIVE_CONNECTIONS, counters?.live?.get() ?: 0)
        put(Channels.StateKey.BYTES_UP, counters?.bytesUp?.get() ?: 0L)
        put(Channels.StateKey.BYTES_DOWN, counters?.bytesDown?.get() ?: 0L)

        // This is the only place the persistent counter is fed: `getState` is already the
        // screen's one-second heartbeat, and opening a separate timer for it would violate
        // section 7's discipline of "not increasing the number of waking threads". With no
        // proxy the last known total is published.
        if (counters != null) usage.observe(counters.bytesUp.get(), counters.bytesDown.get())
        put(Channels.StateKey.SESSION_UP, usage.sessionUp)
        put(Channels.StateKey.SESSION_DOWN, usage.sessionDown)
        put(Channels.StateKey.TOTAL_UP, usage.totalUp)
        put(Channels.StateKey.TOTAL_DOWN, usage.totalDown)

        // The battery is **read, not sampled.** Sampling happens only in [tick]: the hysteresis
        // and the trend window carry state, and feeding them from the screen's 2-second heartbeat
        // would make that window meaningless and trigger the warning minutes early.
        put(Channels.StateKey.BATTERY_LEVEL, battery.level)
        put(Channels.StateKey.BATTERY_CHARGING, battery.charging)
        put(Channels.StateKey.BATTERY_WARNING, battery.note(power.batteryWarnPercent))

        // The Devices tab rides on the same heartbeat - no second timer. Only while running:
        // after Stop the list would describe a session that no longer exists.
        put(Channels.StateKey.CLIENTS, if (running) clientList() else emptyList<Any>())
    }

    private fun clientList(): List<Map<String, Any?>> = peers.snapshot().map { peer ->
        val ip = peer[PeerTable.KEY_IP] as String
        peer + mapOf(
            Channels.StateKey.CLIENT_NAME to clientNames.nameOf(ip),
            Channels.StateKey.CLIENT_HOSTNAME to hostnames[ip],
        )
    }

    /** A device appeared (or came back): update the count, and ask its name if not known yet. */
    private fun onDeviceSeen(ip: String) {
        publishCurrent()
        askName(ip)
    }

    /** Queues a name query unless the name is known or the IP was asked recently. */
    private fun askName(ip: String) {
        if (hostnames.containsKey(ip) || ip.startsWith("127.")) return
        val now = SystemClock.elapsedRealtime()
        val last = nameAsked[ip]
        if (last != null && now - last < NAME_RETRY_MS) return
        nameAsked[ip] = now
        nameProbe.execute {
            val name = DeviceNameProbe.lookup(ip)
            Log.i(TAG, "device name for $ip: ${name ?: "no answer"}")
            if (name != null) hostnames[ip] = name
        }
    }

    /**
     * Turns a device away for the rest of the session: new connections are refused at accept
     * time and its open tunnels are closed now (see [PeerTable] for why it is per session).
     */
    override fun blockClient(ip: String) {
        if (!peers.block(ip)) return
        Log.i(TAG, "client blocked: $ip")
        proxy?.disconnect(ip)
        publishCurrent()
    }

    override fun unblockClient(ip: String) {
        if (!peers.unblock(ip)) return
        Log.i(TAG, "client unblocked: $ip")
        publishCurrent()
    }

    override fun renameClient(ip: String, name: String) = clientNames.rename(ip, name)

    /**
     * Looks for devices on the group's network. Asked for by the Devices tab while it is on screen,
     * so nothing is sent when nobody is looking.
     */
    override fun scanDevices() {
        val owner = (p2p.currentState() as? P2pState.Active)?.ownerAddress ?: return
        val now = SystemClock.elapsedRealtime()
        if (!running || now - lastScan < SCAN_INTERVAL_MS) return
        lastScan = now
        nameProbe.execute {
            val found = LanScanner.scan(owner)
            if (!running) return@execute
            // Logged on change only: the sole way to tell "not there" from "does not answer".
            if (found != lastFound) {
                lastFound = found
                Log.i(TAG, "devices answering on the network: ${found.sorted()}")
            }
            found.forEach {
                peers.seenOnLan(it)
                askName(it)
            }
        }
    }

    override fun forgetClient(ip: String) {
        if (peers.forget(ip)) Log.i(TAG, "client removed from the list: $ip")
    }

    /**
     * The Wi-Fi wait timed out - close the engine, **leave the explanation on screen.**
     *
     * [stop] cannot be used: it calls `p2p.stop()` and publishes `Idle`, erasing the
     * "Wi-Fi did not turn on, start cancelled" message the user needs to see. Here the
     * group was never created anyway, so there is nothing to remove.
     */
    private fun abandon() {
        if (!running) return
        running = false
        ledger.markStopped(RunExit.WIFI_TIMEOUT)
        shutdownProxy()
        usage.flush()
        binder.stop()
        cellularReady = false
        publishCurrent()
        onSelfStop?.invoke()
    }

    /**
     * Feeds the persistent counter - **the only feeding path with the screen off.**
     *
     * In the session pulled forward from Stage 5, [UsageStore.observe] was called only from
     * [currentState], i.e. the screen's 2-second Dart timer. After the engine was cut loose
     * from the Activity that became insufficient: when the app is in the background the timer
     * stops, so even if the proxy carries data for hours the persistent total does not advance
     * and on process death the session is lost entirely. `ProxyForegroundService` calls this
     * once a minute - exactly the same interval as [UsageStore]'s disk commit cadence.
     *
     * The [currentState] path stays as it is: with the screen on the counter keeps refreshing
     * every 2 seconds. Both paths enter the same `@Synchronized observe`, the difference
     * computation cannot count twice.
     */
    fun pollUsage() {
        proxy?.counters?.let { usage.observe(it.bytesUp.get(), it.bytesDown.get()) }
    }

    /**
     * The single entry point of the service's minute tick - the heart of Stage 4 / Steps 2 and 3.
     *
     * Four jobs: feed the persistent counter, send the death detection's heartbeat, check itself
     * (section 7 defense layer 4), and apply the power policies.
     *
     * **The decision is here, the action is in the service.** The shutdown decision is returned,
     * not applied: the service owns the notification and whether the tick **will be re-armed**
     * is determined there too. If the engine called `shutdownQuiet` here the service's `run()`
     * body would re-arm the tick after the shutdown and throw one more round at a dead service -
     * the same class as the "double stop" bug caught on device in Step 0.
     *
     * **Time is `elapsedRealtime`.** The tick is armed with `postDelayed`, which is based on
     * `uptimeMillis` and so stalls in deep sleep: counting ticks is the wrong measure. Taking the
     * difference makes it impossible for the threshold to fire **early**; it fires late and the accounting stays correct.
     */
    fun tick(): TickOutcome {
        pollUsage()
        ledger.heartbeat()
        if (!running) return TickOutcome()

        healthCheck()
        // A device that did not answer when it joined (still booting its mDNS responder, say)
        // is asked again while it stays connected - rate-limited by [askName].
        peers.snapshot()
            .filter { it[PeerTable.KEY_CONNECTED] == true }
            .forEach { askName(it[PeerTable.KEY_IP] as String) }

        val warnPercent = power.batteryWarnPercent
        val idleMinutes = power.idleShutdownMinutes
        val batteryDecision = battery.sample(warnPercent, power.batteryStopPercent)
        val idleDecision =
            idleWatcher.sample(sessionBytes(), SystemClock.elapsedRealtime(), idleMinutes)
        logHealth(idleMinutes)

        // **Battery shutdown takes precedence over idle shutdown:** the phone dying is more
        // urgent than an AP broadcasting for nothing, and there is no coming back.
        (batteryDecision as? BatteryDecision.Shutdown)?.let {
            val suffix = if (it.charging) " (charging but the battery is dropping)" else ""
            Log.i(TAG, "[power] battery %${it.level} - shutdown threshold, closing the tunnel$suffix")
            return TickOutcome(
                notice = TickNotice(
                    "Proxcell - battery low",
                    "Battery dropped to %${it.level}, the tunnel was closed$suffix. " +
                        "Plug in and start again.",
                ),
                shutdown = ShutdownNotice(
                    "Closed because the battery dropped to %${it.level}.",
                    Channels.CloseCode.BATTERY_LOW,
                ),
            )
        }

        (idleDecision as? IdleDecision.Shutdown)?.let {
            Log.i(TAG, "[idle] no traffic for ${it.thresholdMinutes} min - closing the tunnel")
            return TickOutcome(
                notice = TickNotice(
                    "Proxcell - closed while idle",
                    "The access point was closed because there was no traffic for ${it.thresholdMinutes} " +
                        "minutes. Press Start to open it again.",
                ),
                shutdown = ShutdownNotice(
                    "Closed while idle (no traffic for ${it.thresholdMinutes} min).",
                    Channels.CloseCode.IDLE_SHUTDOWN,
                ),
            )
        }

        // Lines to add to the persistent notification; both are normally null, the notification stays narrow.
        val notes = listOfNotNull(
            battery.note(warnPercent),
            idleWatcher.pendingNote(idleMinutes),
        )

        // Warning notification (4603). Battery first: if both fire at once the more urgent one
        // should show - since there is a single id the second would erase the first.
        val notice = when {
            batteryDecision is BatteryDecision.Warn -> TickNotice(
                "Proxcell - battery %${batteryDecision.level}",
                "The battery is running low. The tunnel will close by itself at %${power.batteryStopPercent}.",
            ).also { Log.i(TAG, "[power] battery warning %${batteryDecision.level}") }

            idleDecision is IdleDecision.Warn -> TickNotice(
                "Proxcell - closing while idle",
                "No traffic. The access point will close within ${idleDecision.minutes} minutes; " +
                    "using the internet on a connected device cancels this.",
            ).also { Log.i(TAG, "[idle] shutdown warning (quiet=${idleWatcher.quietMs / 1000}s)") }

            else -> null
        }

        // The pending warning is no longer valid: traffic came back or the battery rose above
        // the threshold. If it were not removed the "will close within 2 minutes" notification
        // would hang around as false information - the opposite of diagnosis.
        val cleared = notice == null &&
            (batteryDecision is BatteryDecision.Cleared || idleDecision is IdleDecision.Cleared)

        return TickOutcome(notes = notes, notice = notice, clearNotice = cleared)
    }

    /**
     * Self monitoring - section 7 defense layer 4.
     *
     * Four checks, one with repair. Three look at the engine's private collaborators; exposing
     * them to the service would break encapsulation, so the check is here and the service makes
     * a single call (`ProxyForegroundService`'s "no logic here, only ownership" contract).
     *
     * **Group:** `refreshGroupInfo()` really asks the system. Two empty answers in a row publish
     * `Failed(CHANNEL_LOST)` - that branch used to **publish nothing** and when the group was
     * pulled out from under us the screen kept saying "Tunnel ready".
     *
     * **Listener:** the one real repair. [onProxyState] nulls `proxy` on `Failed` and the rebuild
     * depends only on the next P2P event - if no client comes or goes that event never arrives,
     * i.e. the listener is permanently dead, the group is up, and it does not heal itself. The
     * repair is cheap and local: in-process, no new permission, no new thread, does not rebuild
     * the group. It is not in the same category as the rejected "half revival" - there the group
     * did not exist, here the group is **up.**
     */
    private fun healthCheck() {
        val p2pState = p2p.currentState()
        if (p2pState is P2pState.Active) p2p.refreshGroupInfo()

        val address = (p2pState as? P2pState.Active)?.ownerAddress
        // Against the setup race: the listener of a freshly built proxy can lag a few hundred ms
        // and at that moment `proxyState` is still Stopped - that state is not a reason to repair.
        // The two repaired states: the object does not exist at all (nulled on Failed), or the
        // state says "open" but the socket is closed.
        val needsRepair = proxy == null ||
            proxyState is ProxyState.Failed ||
            (proxyState is ProxyState.Listening && !isProxyListening())
        if (address != null && needsRepair) {
            repairs++
            Log.i(TAG, "[health] repair: rebuilding the proxy ($address) repair=$repairs")
            // Drop the dead object: ensureProxy returns early for the same address, so if
            // called without clearing, the repair would silently never happen.
            shutdownProxy()
            ensureProxy(address)
        }

        // The state where the request could never be filed (permission/quota) is retried. It does not
        // look at `isReady`: in airplane mode the request is filed but there is no network, which is normal.
        if (!cellularFiled) {
            cellularFiled = binder.start(::onCellularChanged)
            if (cellularFiled) Log.i(TAG, "[health] cellular network request re-filed")
        }
    }

    private fun isProxyListening(): Boolean = proxy?.isListening == true

    /**
     * The `[health]` line - in the `[stats]` pattern: **silent if the value did not change.**
     *
     * Polluting logcat while idle would corrupt Step 4's 2-hour measurement itself (the buffer
     * fills and history is lost). Decision lines (`[idle]`, `[power]`, `repair:`) are outside
     * this, they are always printed.
     */
    private fun logHealth(idleMinutes: Int) {
        val p2pState = p2p.currentState()
        val group = p2pState.toMap()[Channels.StateKey.STATUS]
        val devices = (p2pState as? P2pState.Active)?.deviceCount ?: 0
        val quiet = if (idleMinutes <= 0) "off" else "${idleWatcher.quietMs / 1000}s"
        val line = "[health] group=$group dev=$devices" +
            " listener=${if (isProxyListening()) "ok" else "DOWN"}" +
            " cell=${binder.describe()}" +
            " exempt=${if (BatteryExemption.isExempt(appContext)) "yes" else "no"}" +
            " quiet=$quiet batt=${battery.describe()}"
        if (line == lastHealthLine) return
        lastHealthLine = line
        Log.i(TAG, line)
    }

    /**
     * The total bytes carried in this session - the notification's second piece of information.
     *
     * Having this instead of [currentState] is so that a state map need not be built to refresh
     * the notification: the refresh runs once a minute **and** on every state publish.
     */
    fun sessionBytes(): Long = usage.sessionUp + usage.sessionDown

    /** Devices using the proxy right now - see [PeerTable.connectedCount]. */
    fun connectedDevices(): Int = if (running) peers.connectedCount() else 0

    override fun settings(): Map<String, Any?> = settings.toMap()

    override fun powerSettings(): Map<String, Any?> = power.toMap()

    /**
     * Saves the power settings - **does not rebuild the group.**
     *
     * The opposite of [saveSettings]: there a new SSID only takes effect through `createGroup`,
     * here the thresholds are read on the next tick. The watchers are reset because the
     * threshold changed: a user going from 30 minutes down to 10 does not expect the tunnel to
     * close instantly with 20 minutes of accumulated silence.
     */
    override fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int) {
        power.update(idleMinutes, warnPercent, stopPercent)
        idleWatcher.reset(SystemClock.elapsedRealtime())
        battery.reset()
        Log.i(
            TAG,
            "power settings: idle=${power.idleShutdownMinutes}min " +
                "warn=%${power.batteryWarnPercent} stop=%${power.batteryStopPercent}",
        )
        publishCurrent()
    }

    /**
     * Saves the name/passphrase and rebuilds the group if needed.
     *
     * The new values only take effect through `createGroup` - the SSID or passphrase of a live
     * group cannot be changed. The rebuild goes through [P2pGroupManager.start]'s known path:
     * `clearStaleGroup` removes the old group, the new one comes up without getting BUSY
     * (measured in Stage 1 / Step 3).
     */
    override fun saveSettings(groupName: String, passphrase: String, band: String?) {
        settings.update(groupName, passphrase, band)
        val live = p2p.currentState()
        if (live is P2pState.Active || live is P2pState.Starting) {
            Log.i(TAG, "settings changed - rebuilding the group (${settings.networkName})")
            startInternal(newSession = false)
        } else {
            // With no group, saving is enough; the new values take effect on the next Start.
            publishCurrent()
        }
    }

    override fun resetUsage() {
        // The open proxy's counters are not reset (the `[stats]` line and all the measurements
        // depend on them); what resets is the persistent total. Then the baseline is taken
        // again so that bytes carried so far are not added a second time.
        usage.reset()
        proxy?.counters?.let { usage.observe(it.bytesUp.get(), it.bytesDown.get()) }
        publishCurrent()
    }

    override fun usageHistory(): List<Map<String, Any?>> {
        // Fold in what the proxy carried since the last tick, so today's bar matches the counter.
        pollUsage()
        return usage.history()
    }

    override fun clearUsageHistory() = usage.clearHistory()

    override fun dispose() {
        running = false
        ledger.markStopped(RunExit.DISPOSED)
        shutdownProxy()
        usage.flush()
        p2p.dispose()
        binder.stop()
        // No publish: the Activity is going and there is no sink listening. The field should stay correct anyway.
        cellularReady = false
    }

    // ------------------------------------------------------------------ state

    private fun onP2pState(next: P2pState) {
        when (next) {
            // The group is up and the address configured: bring the proxy up.
            // ownerAddress can be null - after the group is created the connection info
            // lags a few hundred ms; it is not bound while null.
            is P2pState.Active -> next.ownerAddress?.let(::ensureProxy)
            is P2pState.Idle, is P2pState.Failed -> shutdownProxy()
            else -> Unit
        }
        publish(next)
    }

    /**
     * Idempotence is mandatory: `refreshGroupInfo()` runs on **every**
     * `WIFI_P2P_CONNECTION_CHANGED_ACTION` - that is, whenever a client comes or goes.
     * [P2pState.Active] arrives again and again, with a changing `deviceCount`.
     */
    private fun ensureProxy(address: String) {
        if (proxy?.boundAddress == address) return
        shutdownProxy()
        // The new server counts the counters from zero: if the baseline is not reset the
        // difference would go negative and the persistent total would run backwards.
        usage.onProxyReplaced()
        val next = NioProxyServer(
            boundAddress = address,
            socksPort = NioProxyServer.SOCKS_PORT,
            httpPort = NioProxyServer.HTTP_PORT,
            binder = binder,
            maxConnections = NioProxyServer.MAX_CONNECTIONS,
            idleTimeoutMs = NioProxyServer.IDLE_TIMEOUT_MS,
            allowLoopback = allowLoopback,
            peerTable = peers,
            onState = ::onProxyState,
        )
        proxy = next
        next.start()
    }

    private fun shutdownProxy() {
        // The counters go with the proxy object: the last difference is taken before closing.
        proxy?.let { usage.observe(it.counters.bytesUp.get(), it.counters.bytesDown.get()) }
        proxy?.stop()
        proxy = null
    }

    private fun onProxyState(next: ProxyState) {
        proxyState = next
        Log.i(TAG, "proxy state: $next")
        // Drop the dead proxy, or it is never rebuilt: [ensureProxy] returns early for the same
        // address (`proxy?.boundAddress == address`), so if the listener could not bind and fell
        // to Failed, EVERY following P2P event was a no-op and the proxy stayed permanently dead
        // until the group was rebuilt. The group is up, the screen shows an error, it does not
        // heal itself - section 7's silent failure.
        if (next is ProxyState.Failed) proxy = null
        publishCurrent()
    }

    /**
     * Cellular network arrived/left. **Called from ConnectivityService's thread**, not the main
     * looper - which is why [P2pGroupManager.currentState] reads `@Volatile` and
     * `StateEventStreamer.emit` already posts to the main looper.
     */
    private fun onCellularChanged(ready: Boolean) {
        cellularReady = ready
        Log.i(TAG, "cellular ready: $ready (${binder.describe()})")
        // Closing open tunnels moved from `CellularBinder` to the proxy in Stage 3 / Step 1:
        // in the selector a single thread owns the sockets, and this callback comes from
        // ConnectivityService's thread. The proxy takes the job into its own queue.
        // Closing is mandatory - a socket bound to a torn-down Network gets no RST and hangs
        // until the kernel TCP timeout (the T1 measurement).
        if (!ready) proxy?.onCellularLost()
        publishCurrent()
    }

    /**
     * Publish without a P2P state change - the path of proxy and cellular changes.
     *
     * Until Step 6 `publish()` was only called from [onP2pState], so `cellularReady` **never
     * reached the screen**: a drop of the cellular network does not produce a P2P event. This is
     * the path that Step 5's criterion "airplane mode mid-download -> the screen says cellular
     * is not ready" depends on.
     */
    private fun publishCurrent() = publish(p2p.currentState())

    private fun publish(p2pState: P2pState) {
        onState(snapshot(p2pState))
    }

    /**
     * Folds the P2P + proxy + cellular state into a single map - the **pushed** state.
     *
     * The map is a **full state**, not a patch: every publish must be complete. That is why
     * even `ProxyState.Stopped` writes the `proxyStatus` key, otherwise the previous publish's
     * "listening" value would survive on the Dart side.
     *
     * All the keys here are event driven and rare: start, stop, network flap.
     * The counters are **not** here - the reasoning is in [currentState].
     */
    private fun snapshot(p2pState: P2pState): Map<String, Any?> = buildMap {
        putAll(p2pState.toMap())
        putAll(proxyState.toMap())
        put(Channels.StateKey.CELLULAR_READY, cellularReady)
        put(Channels.StateKey.CELLULAR_IFACE, binder.interfaceName)
        put(Channels.StateKey.CLIENT_COUNT, if (running) peers.connectedCount() else 0)
    }

    private companion object {
        const val TAG = "Proxcell"

        /** A device that did not answer is asked again after this long, when it shows up again. */
        const val SCAN_INTERVAL_MS = 10_000L

        const val NAME_RETRY_MS = 2 * 60_000L
    }
}

/**
 * The answer of [ProxcellEngine.tick] - **a decision, not an action.**
 *
 * The service reads it, draws the notification and applies the shutdown if needed. Why the
 * action is in the service is in [ProxcellEngine.tick]'s kdoc: whether the tick is re-armed
 * is determined there.
 *
 * @param notes lines to add to the persistent notification; normally empty.
 * @param notice news notification (4603) - a warning or a shutdown explanation.
 * @param clearNotice the pending news became invalid, it must be removed.
 * @param shutdown if not null the tunnel is to be closed; the text is shown to the user.
 */
data class TickOutcome(
    val notes: List<String> = emptyList(),
    val notice: TickNotice? = null,
    val clearNotice: Boolean = false,
    val shutdown: ShutdownNotice? = null,
)

/** The title and body of the news notification. */
data class TickNotice(val title: String, val text: String)
