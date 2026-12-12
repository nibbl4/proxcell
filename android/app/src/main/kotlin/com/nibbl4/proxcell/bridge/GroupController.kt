package com.nibbl4.proxcell.bridge

/**
 * The only thing the bridge expects from the engine.
 *
 * [ControlChannelHandler] is written against this interface and does not know who stands
 * behind it: a fake controller in Stage 1, `ProxcellEngine` directly in Stages 2-3,
 * `ProxyServiceClient` since Stage 4 (commands to the service, queries to the engine).
 * State does not return through this interface - it flows up via [StateEventStreamer] (section 3).
 */
interface GroupController {

    /** Start creating the group. Takes a while; the result arrives via the state stream. */
    fun start()

    /** Tear the group down. */
    fun stop()

    /** The answer to "what state are we in" when Flutter has just opened. */
    fun currentState(): Map<String, Any?>

    /** The saved network name, passphrase and the limits the screen needs for validation. */
    fun settings(): Map<String, Any?>

    /**
     * Saves the settings. If the group is up it is **recreated** with the new name/passphrase -
     * the connected laptop drops, the screen says so in advance.
     *
     * @throws IllegalArgumentException on a validation error; its message is shown on screen.
     */
    fun saveSettings(groupName: String, passphrase: String, band: String?)

    /** The idle shutdown duration, battery thresholds and the limits the screen needs. */
    fun powerSettings(): Map<String, Any?>

    /**
     * Saves the power settings. Unlike [saveSettings] it **does not recreate the group**:
     * the thresholds are read on the next service tick, the connected laptop does not drop.
     *
     * @throws IllegalArgumentException on a validation error; its message is shown on screen.
     */
    fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int)

    /** Resets the persistent data counter. */
    fun resetUsage()

    /** Bytes per day, oldest first: `[{day: "2026-12-12", up, down}]`. */
    fun usageHistory(): List<Map<String, Any?>>

    fun clearUsageHistory()

    /** Refuses a client device (by IP) for the rest of the session and closes its tunnels. */
    fun blockClient(ip: String)

    fun unblockClient(ip: String)

    /** Gives a client device a name; a blank name removes it. */
    fun renameClient(ip: String, name: String)

    /** Removes a device that has left from the Devices list. */
    fun forgetClient(ip: String)

    fun scanDevices()

    /**
     * Called when the Activity dies.
     *
     * **Does not tear the engine down since Stage 4 / Step 0.** The engine's lifetime belongs
     * to the foreground service; the Activity dying does not affect the group, the listener or
     * the open tunnels. This is why the proxy keeps serving while the app is off screen.
     */
    fun dispose()
}
