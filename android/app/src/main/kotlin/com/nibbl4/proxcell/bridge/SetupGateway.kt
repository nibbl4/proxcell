package com.nibbl4.proxcell.bridge

/**
 * Battery exemption - ARCHITECTURE.md section 7 defense layer 2.
 *
 * Same pattern as [PermissionGateway]: *opening* the system screen is tied to the Activity,
 * the flow lives in Flutter. [ControlChannelHandler] sees no Android API.
 *
 * **The presentation changed.** There used to be a full-screen setup page that the app
 * opened to; it was rejected in review (other VPN apps feel more modern and easier). The
 * layer stays, the welcome screen is gone: the exemption is now asked **after the first
 * successful start** with a one-button bottom sheet. [Key.BATTERY_PROMPT_SHOWN] records
 * that the sheet was shown once - so as not to bother the user a second time.
 *
 * Samsung's app sleep list also stayed but is **secondary**: it has no public API, so its
 * state cannot be read, and making the user tick an "I did it" checkbox was nothing but
 * busywork. It is now just a link that opens the screen.
 */
interface SetupGateway {

    /** The latest state of the exemption, under the [Key] keys. */
    fun status(): Map<String, Any?>

    /**
     * Opens the battery optimization exemption dialog (one tap on "Allow").
     *
     * If the dialog cannot be found we fall back to the system's exemption list - the user
     * finds the app there. Silently doing nothing is not an option.
     */
    fun openBatteryExemption()

    /**
     * Opens Samsung's app sleep / battery care screen.
     *
     * @return `true` if Samsung's own screen opened; `false` if it does not exist on this
     *   device and we fell back to the app detail settings - the screen has to tell the user
     *   which one it fell on, otherwise it reads as "the wrong screen opened".
     */
    fun openAppSleepSettings(): Boolean

    /** The sheet was shown: it does not open by itself again. */
    fun markBatteryPromptShown()

    object Key {
        /** The **real** state read from the system. */
        const val BATTERY_EXEMPT = "batteryExempt"

        /** Whether the sheet was shown before. */
        const val BATTERY_PROMPT_SHOWN = "batteryPromptShown"

        /** Whether Samsung's care screen can be opened on this device - the link is drawn accordingly. */
        const val SLEEP_SCREEN_AVAILABLE = "sleepScreenAvailable"
    }
}
