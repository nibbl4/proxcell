package com.nibbl4.proxcell.p2p

import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.nibbl4.proxcell.bridge.Channels

/**
 * Creates and removes the autonomous Wi-Fi Direct group (ARCHITECTURE.md section 3).
 *
 * "Autonomous" = no peer discovery. The phone becomes the group owner directly, we decide the
 * network name and passphrase ourselves; the laptop sees an ordinary Wi-Fi network.
 *
 * This class does not connect to a network or open sockets - it only manages the group.
 * `engine/ProxcellEngine` coordinates the proxy and the cellular binding.
 *
 * It hands state upward through [onState] and does not know the bridge: in Stage 2 there is a
 * second state source (the proxy) and they share a single `EventChannel` map. If the two
 * sources publish directly the last writer wins - `P2pState.Idle.toMap()` has no `ssid` key,
 * so the proxy's publish would erase the SSID from the screen. The merge is in the engine, in one place.
 */
class P2pGroupManager(
    private val context: Context,
    /**
     * The group's name and passphrase - the values the user saved.
     *
     * Both used to be constants in this class (`NETWORK_NAME`) and the passphrase was regenerated
     * on every `start()`. The owner of the settings is now [GroupSettings]; this class only
     * carries them into `WifiP2pConfig`.
     */
    private val settings: GroupSettings,
    private val onState: (P2pState) -> Unit,
    /**
     * The Wi-Fi wait timed out: the engine should close too.
     *
     * Without it **the foreground service stayed up forever**: when Start was pressed with Wi-Fi
     * off the service started, the group could not be created, and the "Wi-Fi is off"
     * notification stayed until the user pressed Stop. The user rightly read this as "it keeps
     * retrying in the background". There is no retry loop (a single system broadcast is the
     * trigger) but a waiting service really did exist.
     */
    private val onGiveUp: () -> Unit = {},
) {

    /** The give-up timer. Main looper: all of this class's state transitions happen there. */
    private val handler = Handler(Looper.getMainLooper())

    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    /**
     * Only to read whether the radio is on (`ACCESS_WIFI_STATE`, in the manifest).
     *
     * `setWifiEnabled` **will not be called**: a no-op for apps since Android 10. The user
     * turns the radio on, the app only leads to the right screen.
     */
    private val wifi: WifiManager? = context.getSystemService(WifiManager::class.java)

    private var channel: WifiP2pManager.Channel? = null
    private var receiver: P2pBroadcastReceiver? = null

    /**
     * The last published state.
     *
     * `@Volatile`: the writer is the main looper (P2P broadcasts), but since Stage 2 / Step 6
     * `ProxcellEngine` also reads it from `CellularBinder`'s callback - that call comes from
     * ConnectivityService's own thread.
     */
    @Volatile
    private var state: P2pState = P2pState.Idle()

    /** Whether the user wants the group. Broadcasts behave according to it. */
    private var wanted = false

    /**
     * Bumped by every start and stop, so a system callback that was asked for in an earlier
     * round can tell that it is late.
     *
     * The P2P queries are asynchronous and nested. A health check's `requestGroupInfo` issued
     * just before an idle shutdown used to answer **after** `removeGroup` had published `Idle`,
     * and published `Active` again: the screen offered Stop for an engine that was not running,
     * and only restarting the app cleared it.
     */
    private var generation = 0

    /** A `removeGroup` is in flight: the state still says `Active`, and that is expected. */
    private var removing = false

    /**
     * The state shows a group although nobody wants one and no removal is pending. Should not
     * happen; [stop] can be called again to clear it, so that Stop always works.
     */
    val isStale: Boolean
        get() = !wanted && !removing && (state is P2pState.Active || state is P2pState.Starting)

    /**
     * How many times in a row `requestGroupInfo` said "no group" - the threshold for publishing group loss.
     *
     * **Why a counter (Stage 4 / Step 2).** If the group is pulled out from under us the screen
     * must say so; [refreshGroupInfo] used to **publish nothing** in that branch and the screen
     * kept saying "Tunnel ready" - section 7's silent failure, in its concrete form in the repo.
     * But trusting a single null is not right either: a transient null right after `createGroup`
     * is a known state (the `ownerAddress` delay was measured in Stage 1).
     *
     * Two guards together: the counter only increases while the state is [P2pState.Active] (i.e.
     * the group was truly created once; the transient null at setup time is never counted) and
     * publishing requires two consecutive losses.
     */
    private var groupMisses = 0

    /**
     * When `start()` was last requested (`SystemClock.elapsedRealtime`).
     *
     * With Wi-Fi off the start is rejected but **the request is remembered**: when the radio
     * turns on the group is created by itself. The window is limited by [RETRY_WINDOW_MS] - without
     * a limit a start rejected in the morning would open a group unexpectedly when Wi-Fi turns on
     * in the evening. A user decision: automatic retry, but within a limited window.
     */
    private var startRequestedAt = 0L

    /**
     * Ends the wait when the window fills.
     *
     * Section 7's discipline: a foreground service sitting idle burns battery and looks to the
     * user like "it's running". The end of the wait is stated openly, not dropped silently.
     */
    private val giveUp = Runnable {
        if (!awaitingWifi) return@Runnable
        awaitingWifi = false
        wanted = false
        startRequestedAt = 0L
        unregisterReceiver()
        publish(
            P2pState.Failed(
                "Wi-Fi did not turn on, start cancelled. Turn Wi-Fi on and try again.",
                Channels.ErrorCode.WIFI_OFF,
            ),
        )
        onGiveUp()
    }

    /**
     * Whether Wi-Fi is awaited to turn on - the **only** trigger condition for a retry.
     *
     * The flag is mandatory, the window check is not enough: on some versions
     * `WIFI_P2P_STATE_CHANGED_ACTION` drops with the current state (`enabled=true`) the moment the
     * receiver is registered. If that event triggers a retry directly, [beginStart] runs a second
     * time with the broadcast of its own registration, i.e. **two `createGroup`** calls are made
     * and the second gets BUSY - the very symptom we are trying to fix. The flag comes down only in [publishWifiOff].
     */
    private var awaitingWifi = false

    /** Which band the group was created with - for measurement (section 7). */
    private var band = BAND_5GHZ

    /**
     * The passphrase used while creating the group - read from [GroupSettings].
     *
     * Read once at `start()` time: if the user changes the setting while the group is up, the
     * live group's passphrase and the saved value must not diverge (the save path already
     * recreates the group).
     */
    private var passphrase = ""

    // ---------------------------------------------------------------- commands

    fun start() {
        startRequestedAt = SystemClock.elapsedRealtime()
        beginStart()
    }

    /**
     * The body of start - **does not touch** [startRequestedAt].
     *
     * The split is for the automatic retry: [maybeRetryAfterWifiOn] calls this and the original
     * request's timestamp is preserved. Calling `start()` again would restart the window on every
     * attempt, so the "2 minutes" limit would stretch on forever each time Wi-Fi toggled.
     */
    private fun beginStart() {
        if (manager == null) {
            publish(
                P2pState.Failed(
                    "This device does not support Wi-Fi Direct",
                    Channels.ErrorCode.UNSUPPORTED,
                ),
            )
            return
        }
        val channel = ensureChannel() ?: run {
            publish(P2pState.Failed("Could not open the P2P channel", Channels.ErrorCode.CHANNEL_LOST))
            return
        }

        wanted = true
        generation++
        awaitingWifi = false
        handler.removeCallbacks(giveUp)
        passphrase = settings.passphrase

        // The receiver comes **before** the precheck: it is what hears Wi-Fi turn on. Even if we
        // return early because Wi-Fi is off, the news must arrive when the radio comes on.
        registerReceiver()

        // With Wi-Fi off createGroup is never entered.
        //
        // The old behavior misled the user: the call dropped with BUSY, the 5 GHz->AUTO
        // fallback dropped too and the screen said "Could not create the group: BUSY". This trap
        // was already written in PROGRESS's checklist ("symptom is misleading... fix
        // `svc wifi enable`") - i.e. a known problem that was never shown to the user.
        if (wifi?.isWifiEnabled == false) {
            publishWifiOff()
            return
        }

        publish(P2pState.Starting)

        // If a group is left over from a previous session createGroup returns BUSY.
        val round = generation
        clearStaleGroup(channel) {
            // Stop may have been pressed while the old group was being removed.
            if (round == generation) createGroup(channel, WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
        }
    }

    /**
     * Removes the group and publishes [P2pState.Idle].
     *
     * @param notice the explanation of an automatic shutdown (idle, battery); null when the user
     *   pressed Stop.
     *
     * **The notice has to pass through here.** `removeGroup` is asynchronous: `Idle` is published
     * from three separate callback branches. Having the engine say `publish(Idle(notice))` would
     * be **silently overwritten** by the `Idle()` publish of a callback arriving seconds later -
     * the user would never see on screen why the tunnel closed.
     */
    fun stop(notice: ShutdownNotice? = null) {
        wanted = false
        generation++
        groupMisses = 0
        // Pending start cancelled: after the user presses Stop, the group must not come up by
        // itself when Wi-Fi turns on.
        startRequestedAt = 0L
        awaitingWifi = false
        handler.removeCallbacks(giveUp)
        val channel = channel
        if (channel == null) {
            publish(P2pState.Idle(notice))
            return
        }
        try {
            removing = true
            manager?.removeGroup(
                channel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        removing = false
                        Log.i(TAG, "group removed")
                        publish(P2pState.Idle(notice))
                    }

                    override fun onFailure(reason: Int) {
                        // If there is no group to remove the destination is the same anyway.
                        removing = false
                        Log.w(TAG, "removeGroup failed: ${reasonName(reason)}")
                        publish(P2pState.Idle(notice))
                    }
                },
            )
        } catch (e: SecurityException) {
            removing = false
            publish(P2pState.Idle(notice))
        }
    }

    fun currentState(): P2pState = state

    fun dispose() {
        handler.removeCallbacks(giveUp)
        unregisterReceiver()
        channel?.close()
        channel = null
    }

    // ------------------------------------------------------------- creating the group

    /**
     * 5 GHz is section 7's preference: high instantaneous consumption but low per byte.
     * Not every device supports it; on failure it is tried once with AUTO and
     * which one succeeded is written to the state.
     */
    private fun createGroup(channel: WifiP2pManager.Channel, operatingBand: Int) {
        val config = WifiP2pConfig.Builder()
            .setNetworkName(settings.networkName) // the "DIRECT-" prefix is mandatory
            .setPassphrase(passphrase)
            .enablePersistentMode(false) // leave no persistent group record
            .setGroupOperatingBand(operatingBand)
            .build()
        val round = generation

        try {
            manager?.createGroup(
                channel,
                config,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (round != generation) {
                            // Stopped while the group was being created: it must not stay up.
                            if (!wanted) removeLateGroup(channel)
                            return
                        }
                        band = bandLabel(operatingBand)
                        Log.i(TAG, "group created (band: $band)")
                        // SSID/passphrase and the owner address come from separate queries.
                        refreshGroupInfo()
                    }

                    override fun onFailure(reason: Int) {
                        if (round != generation) return
                        if (operatingBand == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) {
                            Log.w(TAG, "5 GHz failed (${reasonName(reason)}), trying AUTO")
                            createGroup(channel, WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                        } else {
                            publishCreateFailure(reason)
                        }
                    }
                },
            )
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    /**
     * `createGroup` failed on both bands - say the **reason in the user's language.**
     *
     * Wi-Fi may have turned off in the meantime (the user can turn it off in the middle of an
     * attempt, or it may have turned off between the precheck and the call): then the right
     * message is "Wi-Fi is off" and not BUSY, and the automatic retry kicks in too.
     */
    private fun publishCreateFailure(reason: Int) {
        if (wifi?.isWifiEnabled == false) {
            publishWifiOff()
            return
        }
        val name = reasonName(reason)
        if (reason == WifiP2pManager.BUSY) {
            publish(
                P2pState.Failed(
                    "Wi-Fi is busy ($name) - turning Wi-Fi off and on usually fixes it.",
                    Channels.ErrorCode.BUSY,
                ),
            )
        } else {
            // The raw reason stays in the sentence: it has to be readable without throwing away the diagnosis.
            publish(P2pState.Failed("Could not create the group ($name)"))
        }
    }

    /**
     * The Wi-Fi radio is off - one message, two entry points.
     *
     * Both the precheck before Start and Wi-Fi turning off mid-session arrive here. The latter
     * used to say "Wi-Fi Direct is off": correct but without a fix, and from the user's side it
     * could not be connected to Wi-Fi itself.
     */
    private fun publishWifiOff() {
        awaitingWifi = true
        // One-shot: when the window fills the wait ends and the engine closes. No loop.
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, RETRY_WINDOW_MS)
        publish(
            P2pState.Failed(
                "Wi-Fi is off. The access point will start by itself once you turn it on.",
                Channels.ErrorCode.WIFI_OFF,
            ),
        )
    }

    /**
     * Wi-Fi (and thus P2P) turned on - if a start is pending the group is created now.
     *
     * Outside the window nothing is done: the user may have forgotten the rejected start, and
     * an access point that opens by itself hours later is the most unwanted thing in this
     * project (section 7 - an unnoticed open tunnel burns battery and data).
     */
    private fun maybeRetryAfterWifiOn() {
        if (!awaitingWifi) return
        val requestedAt = startRequestedAt
        if (!wanted || requestedAt == 0L) return
        val waited = SystemClock.elapsedRealtime() - requestedAt
        if (waited > RETRY_WINDOW_MS) {
            Log.i(TAG, "Wi-Fi turned on but the start request is old (${waited / 1000} s) - waiting")
            return
        }
        Log.i(TAG, "Wi-Fi turned on - resuming the pending start")
        // beginStart() lowers the flag itself: a single retry, not a chain.
        beginStart()
    }

    private fun removeLateGroup(channel: WifiP2pManager.Channel) {
        try {
            manager?.removeGroup(channel, null)
        } catch (e: SecurityException) {
            Log.w(TAG, "could not remove the late group: ${e.message}")
        }
    }

    /** Removes the old group and calls [then]; if there is no group, calls [then] directly. */
    private fun clearStaleGroup(channel: WifiP2pManager.Channel, then: () -> Unit) {
        try {
            manager?.requestGroupInfo(channel) { group ->
                if (group == null) {
                    then()
                    return@requestGroupInfo
                }
                Log.i(TAG, "found a previous group (${group.networkName}), removing it")
                manager?.removeGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() = then()
                        override fun onFailure(reason: Int) = then()
                    },
                )
            } ?: then()
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    /**
     * Reads the group's real information from the system.
     *
     * The SSID and passphrase are read back from the system - there is no guarantee we got
     * what we asked for. The owner address also comes from `WifiP2pInfo`, `192.168.49.1` is not
     * assumed (section 2): in Stage 2 the proxy will bind to this address.
     */
    fun refreshGroupInfo() {
        val channel = channel ?: return
        if (!wanted) return
        val round = generation
        try {
            manager?.requestGroupInfo(channel) { group ->
                // A late answer: [stop] already published (or is about to publish) `Idle`.
                if (round != generation || !wanted) return@requestGroupInfo
                if (group == null) {
                    // We want a group but the system says "none". To avoid counting the transient
                    // null at setup time it is only counted while Active (see groupMisses).
                    if (state !is P2pState.Active) return@requestGroupInfo
                    groupMisses++
                    if (groupMisses < GROUP_MISS_LIMIT) {
                        Log.w(TAG, "group info came back empty ($groupMisses/$GROUP_MISS_LIMIT)")
                        return@requestGroupInfo
                    }
                    // Nothing was published here before: the group is gone, the screen says
                    // "Tunnel ready", it does not heal itself (section 7).
                    publish(
                        P2pState.Failed(
                            "The access point dropped. It needs to be restarted.",
                            Channels.ErrorCode.CHANNEL_LOST,
                        ),
                    )
                    return@requestGroupInfo
                }
                groupMisses = 0
                manager?.requestConnectionInfo(channel) { info ->
                    if (round != generation || !wanted) return@requestConnectionInfo
                    publish(
                        P2pState.Active(
                            ssid = group.networkName ?: settings.networkName,
                            passphrase = group.passphrase ?: passphrase,
                            ownerAddress = info?.groupOwnerAddress?.hostAddress,
                            deviceCount = group.clientList?.size ?: 0,
                            band = band,
                        ),
                    )
                }
            }
        } catch (e: SecurityException) {
            publish(P2pState.Failed(PERMISSION_MISSING, Channels.ErrorCode.PERMISSION))
        }
    }

    // ---------------------------------------------------------------- infrastructure

    private fun ensureChannel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        channel = manager?.initialize(context, context.mainLooper) {
            Log.w(TAG, "P2P channel lost")
            channel = null
            if (wanted) {
                publish(P2pState.Failed("P2P channel lost", Channels.ErrorCode.CHANNEL_LOST))
            }
        }
        return channel
    }

    private fun registerReceiver() {
        if (receiver != null) return
        val r = P2pBroadcastReceiver(
            onConnectionChanged = { if (wanted) refreshGroupInfo() },
            onP2pEnabledChanged = { enabled ->
                // P2P availability follows the Wi-Fi radio, so the radio turning on and off
                // comes from this broadcast - there is no need to add a separate
                // WIFI_STATE_CHANGED receiver.
                when {
                    enabled -> maybeRetryAfterWifiOn()
                    wanted -> publishWifiOff()
                }
            },
        )
        // Only system broadcasts are listened to; there is no need to expose it to the outside.
        context.registerReceiver(r, P2pBroadcastReceiver.filter(), Context.RECEIVER_NOT_EXPORTED)
        receiver = r
    }

    private fun unregisterReceiver() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    private fun publish(next: P2pState) {
        // The error is **always** logged: in this project logcat is the only source of diagnosis
        // (section 7) and what was written on screen must be readable afterwards. In Step 1b this
        // line did not exist and the answer to "what did you see on screen" lived only in the user's memory.
        if (next is P2pState.Failed) Log.w(TAG, "error [${next.code}]: ${next.reason}")
        state = next
        onState(next)
    }

    private companion object {
        const val TAG = "Proxcell"
        const val BAND_5GHZ = "5GHz"
        const val PERMISSION_MISSING = "NEARBY_WIFI_DEVICES permission was not granted"

        /** How long a start rejected while Wi-Fi is off is remembered (a user decision). */
        const val RETRY_WINDOW_MS = 2 * 60 * 1000L

        /**
         * How many consecutive empty `requestGroupInfo` answers count as "the group dropped".
         *
         * Two: one may be transient, two in a row cannot be. Since the health check asks once a
         * minute, a real loss reaches the screen in at most two minutes.
         */
        const val GROUP_MISS_LIMIT = 2

        fun bandLabel(operatingBand: Int): String =
            if (operatingBand == WifiP2pConfig.GROUP_OWNER_BAND_5GHZ) BAND_5GHZ else "auto"

        fun reasonName(reason: Int): String = when (reason) {
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
            WifiP2pManager.ERROR -> "ERROR"
            else -> "reason=$reason"
        }
    }
}
