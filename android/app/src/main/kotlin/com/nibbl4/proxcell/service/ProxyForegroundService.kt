package com.nibbl4.proxcell.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.nibbl4.proxcell.engine.EngineHolder
import com.nibbl4.proxcell.engine.StateListener

/**
 * The owner of the engine's lifetime - the reason Stage 4 exists.
 *
 * **The symptom it solves.** Until Stage 3 the engine was created inside `MainActivity`: when the
 * app is not open on screen Android 16 freezes the process, `accept()` stops and the laptop
 * **silently** loses its internet. Ping passes, the listener looks open in `/proc/net/tcp6`,
 * logcat is completely silent - the signature PROGRESS met three times. A foreground service
 * removes this class entirely.
 *
 * **Service type `connectedDevice`** (ARCHITECTURE.md section 7): the type that stays outside
 * Android 15+'s foreground service timeouts. Android 14+ asks for one of several permissions as a
 * precondition for this type; `CHANGE_NETWORK_STATE` and `CHANGE_WIFI_STATE` are already in the manifest (section 8).
 *
 * **No logic here, ownership.** The engine's body stayed in `ProxcellEngine` - thanks to section
 * 8's rule "`engine/` and `net/` do not know `io.flutter`" there was no need to move it. This
 * class has three jobs: go to the foreground, start and stop the engine, keep the notification fresh.
 */
class ProxyForegroundService : Service() {

    private val notifications by lazy { NotificationFactory(this) }

    /** Main looper: the service already runs there, opening a separate thread is unnecessary. */
    private val ticker = Handler(Looper.getMainLooper())

    @Volatile
    private var foregrounded = false

    /**
     * The notification lines last produced by the policy layers (battery level, approaching
     * idle shutdown).
     *
     * **It has to be kept in a field.** The notification is refreshed in two ways: the minute
     * tick (the path that produces the notes) and the state publish ([stateListener], the path that
     * does not know the notes). Without the field a network event would silently erase the "will
     * close within 2 minutes" line - the user would see the warning, then it would vanish, then the tunnel would close.
     */
    @Volatile
    private var notes: List<String> = emptyList()


    /**
     * The relay subscription is **kept in a field.**
     *
     * `StateRelay.remove` works by equality and `::method` produces a new reference every time it
     * is written - if passed inline the subscription is never dropped and state keeps being
     * pushed to a dead service.
     */
    private val stateListener: StateListener = { state ->
        // Publishes are event driven and rare (start, stop, network flap, client join/leave):
        // section 7's "infrequent UI updates" item holds here too. The counters do not come
        // through this path, they come from the tick.
        if (foregrounded) refreshNotification(state)
    }

    /**
     * Once a minute: feed the persistent counter, send the heartbeat, check itself, apply the power policy.
     *
     * **The counter side is mandatory.** `UsageStore.observe` was fed from the screen's 2-second
     * `getState` heartbeat; while the app is in the background that timer stops, so without this
     * tick even if the proxy carried data for hours the persistent total would not advance and
     * the session would be lost on process death. The interval is the same as `UsageStore`'s disk commit cadence.
     *
     * **No wakelock is taken** (section 7's trap): `postDelayed` is `uptimeMillis` based, so the
     * tick is delayed if the device enters deep sleep. Acceptable - no traffic flows while it
     * sleeps, and on the `stop()` path `flush()` writes the last difference.
     *
     * **The three jobs added in Steps 2-3 are inside the engine** (`ProxcellEngine.tick`): the death
     * detection's heartbeat, the health check and the idle/battery decision. Here there is only
     * the **application** of the decision - the notification and whether the tick is re-armed. A
     * delay affects all three and that is why the thresholds are measured with an `elapsedRealtime`
     * difference: they fire late, never early.
     */
    private val tick = object : Runnable {
        override fun run() {
            val engine = EngineHolder.peek()
            if (engine == null) {
                ticker.postDelayed(this, TICK_MS)
                return
            }
            val outcome = engine.tick()

            // **Shutdown decision: the tick is NOT RE-ARMED.**
            //
            // The `return` here is not a micro-optimization, it is a correctness requirement. The old
            // body ended with an unconditional `postDelayed`: on the shutdown path `stopEngine()`
            // cancels the tick, but the same `run()` would re-arm it at once and throw one more
            // round at a dead service. The same class as the "double stop -> bogus BUSY" bug caught
            // on device in Step 0; it would show up in measurement, not while writing.
            val shutdown = outcome.shutdown
            if (shutdown != null) {
                // The news notification comes BEFORE the shutdown: the user is not on screen and the
                // notification is the only surface that says why the tunnel closed.
                outcome.notice?.let { notifications.notice(it.title, it.text) }
                engine.shutdownQuiet(shutdown)
                stopEngine(keepNotice = true)
                return
            }

            if (outcome.clearNotice) notifications.cancelNotice()
            outcome.notice?.let { notifications.notice(it.title, it.text) }
            notes = outcome.notes
            refreshNotification(EngineHolder.relay.last)
            ticker.postDelayed(this, TICK_MS)
        }
    }

    /** No binding: commands arrive as Intents, queries go through `EngineHolder`. */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.ensureChannels()
        // Clear the flag but **do not post a notification:** saying "the tunnel dropped" the moment
        // the user presses Start would be noise. If it is not cleared an old death would be
        // reported in the middle of the new session. The real notification path is MainActivity and DeathWatchReceiver.
        DeathWatch.reportIfDied(this, notify = false)
        EngineHolder.relay.add(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startEngine()
            ACTION_STOP -> stopEngine()
            ACTION_NOTIFICATION_DISMISSED -> restoreNotification()
            else -> {
                // Since it is START_NOT_STICKY we normally do not get here. If we do, assume
                // nothing: a start with an unknown action is no reason to create the group.
                Log.w(TAG, "unknown service action: ${intent?.action}")
                if (!foregrounded) stopSelf()
            }
        }
        // START_NOT_STICKY: if the system kills the service, a sticky restart arrives with a `null`
        // intent and by then both the P2P group and the sockets are gone - PROGRESS's "I was
        // reborn but my state is lost" state. Reviving belongs to section 7's death detection
        // item (Stage 4 / Step 2); a half revival would be the silent failure itself.
        return START_NOT_STICKY
    }

    /**
     * **The order is critical: foreground first, then the engine.**
     *
     * In the reverse order the process can still be frozen while the sockets are being opened - the
     * very same bug we want to fix, just in a narrower window.
     */
    private fun startEngine() {
        goForeground()
        // A new session starts clean: if the previous shutdown's "closed while idle" news stayed
        // on screen the user would think the tunnel they just opened is off.
        notifications.cancelNotice()
        notifications.cancelAlert()
        notes = emptyList()
        // The death watch is on only while the tunnel should be up (section 7, battery discipline).
        DeathWatch.setReceiverEnabled(this, true)
        val engine = EngineHolder.of(this)
        // If the engine closes by itself (Wi-Fi wait timeout) the service should close too:
        // otherwise the "Wi-Fi is off" notification stayed up until the user pressed Stop.
        engine.onSelfStop = { stopEngine() }
        engine.start()
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, TICK_MS)
        ProxyTileService.refresh(this)
        Log.i(TAG, "foreground service started (connectedDevice)")
    }

    /**
     * @param keepNotice whether the news notification (4603) is kept. In an idle/battery shutdown
     *   **yes** - it is the only surface that says why the tunnel closed. When the user presses
     *   Stop no: the pending "will close within 2 minutes" warning is now false information.
     */
    private fun stopEngine(keepNotice: Boolean = false) {
        ticker.removeCallbacks(tick)
        if (!keepNotice) notifications.cancelNotice()
        notes = emptyList()
        DeathWatch.setReceiverEnabled(this, false)
        // The engine stops first: the group comes down, the last difference is written to disk,
        // Idle is published. Leaving the foreground comes after that - stopping in the reverse
        // order would make it depend on the service's lifecycle.
        EngineHolder.peek()?.stop()
        foregrounded = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        ProxyTileService.refresh(this)
        Log.i(TAG, "foreground service stopped")
    }

    /**
     * The user swiped the notification - it is put back at once.
     *
     * Since Android 13 the foreground service notification can be dismissed and `setOngoing` does
     * not prevent it; **forbidding dismissal is not possible**, what can be done is to repost it
     * the moment it is dismissed. The reasoning is section 7: the notification is the only
     * diagnostic surface while the app is closed, when it is deleted the fact that the tunnel is
     * open is forgotten and battery and data flow silently.
     *
     * **The `foregrounded` condition is required.** Programmatic removal with
     * `stopForeground(STOP_FOREGROUND_REMOVE)` does not trigger `deleteIntent`, but an event
     * arriving at a moment when stop and swipe race must not resurrect the notification: a
     * notification coming back after stopping would be the mirror image of the bug being fixed.
     */
    private fun restoreNotification() {
        if (!foregrounded) return
        Log.i(TAG, "notification swiped - put back (the only way to stop is Stop)")
        refreshNotification(EngineHolder.relay.last)
    }

    private fun goForeground() {
        val notification = notifications.build(EngineHolder.relay.last, sessionBytes(), notes)
        // minSdk 33: the typed three-argument overload can be called directly, no dependency on the androidx version.
        startForeground(
            NotificationFactory.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        foregrounded = true
    }

    private fun refreshNotification(state: Map<String, Any?>?) {
        if (!foregrounded) return
        runCatching { notifications.notify(notifications.build(state, sessionBytes(), notes)) }
            .onFailure { Log.w(TAG, "could not refresh the notification: ${it.message}") }
    }

    /** The session total - the notification's second piece of information. If there is no engine no line is written. */
    private fun sessionBytes(): Long? = EngineHolder.peek()?.let {
        // Fold in what the proxy carried since the last tick: a device-count publish arrives
        // between ticks, and without this the line said "1 device · 0 B used" while the screen
        // already showed megabytes.
        it.pollUsage()
        it.sessionBytes()
    }

    /**
     * The user swiped the app away from recents.
     *
     * In the manifest `stopWithTask="false"`, so the service keeps living and the tunnel does not
     * drop - the behavior this step wanted. The line is only to leave a trace in logcat: it must be
     * possible to tell afterwards the "task removed but traffic continues" state.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "task removed from recents - the service and the tunnel are alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        ticker.removeCallbacks(tick)
        EngineHolder.relay.remove(stateListener)
        // Safety net: if the service was stopped properly by the system (not a kill), leaving the
        // engine up would mean a proxy without foreground protection - i.e. the fixed bug coming
        // back. If it has already stopped the engine handles it itself (ProxcellEngine.running) -
        // a repeated call produces no bogus error line.
        EngineHolder.peek()?.stop()
        // If the service is going the tunnel is gone too: there is no point in the watchdog waking us.
        // stopEngine() may have already closed it - idempotent.
        DeathWatch.setReceiverEnabled(this, false)
        foregrounded = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Proxcell"
        private const val ACTION_START = "com.nibbl4.proxcell.action.START"
        private const val ACTION_STOP = "com.nibbl4.proxcell.action.STOP"
        private const val ACTION_NOTIFICATION_DISMISSED =
            "com.nibbl4.proxcell.action.NOTIFICATION_DISMISSED"

        /** The refresh interval of the notification and the persistent counter. */
        private const val TICK_MS = 60_000L

        fun startIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java).setAction(ACTION_START)

        /** The target of the "Stop" action on the notification and of the bridge's stop path. */
        fun stopIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java).setAction(ACTION_STOP)

        /** The notification's `deleteIntent` - where the swipe event arrives. */
        fun dismissIntent(context: Context): Intent =
            Intent(context, ProxyForegroundService::class.java)
                .setAction(ACTION_NOTIFICATION_DISMISSED)
    }
}
