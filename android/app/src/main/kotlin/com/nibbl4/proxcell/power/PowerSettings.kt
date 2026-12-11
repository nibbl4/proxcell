package com.nibbl4.proxcell.power

import android.content.Context

/** The power setting entered by the user cannot be accepted. Its message is shown directly on screen. */
class InvalidPowerSettings(message: String) : IllegalArgumentException(message)

/**
 * Idle shutdown and battery thresholds - **persistent**, in `SharedPreferences`.
 *
 * **Why separate from `GroupSettings`.** That class's identity is "what `WifiP2pConfig` wants"
 * and its owner is the `p2p/` package; the engine hands it directly to the P2P manager. The
 * consumers of this one are `power/` and the service. Moreover the **side effect of
 * `saveSettings` is recreating the group** - the SSID of a live group cannot be changed, so the
 * connected laptop drops. Changing a battery threshold should carry no such cost; that is why
 * there are two separate bridge methods. ARCHITECTURE.md section 8 already foresees the `power/` package.
 *
 * **Three settings, all can be turned off.** A user decision: the thresholds are not fixed.
 * The defaults come from section 7 ("10-15 minutes without traffic", "warning at 20%,
 * automatic shutdown at 10%").
 *
 * **There is deliberately no fourth knob.** "Suspend while charging" is not offered as a setting:
 * [BatteryPolicy] decides it itself by looking at whether the level is really dropping. It would
 * have meant loading the user with a decision they cannot measure.
 */
class PowerSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * After how many minutes without traffic the tunnel closes; **0 = off**.
     *
     * Section 7's most effective optimization item. The value has to be from the set - accepting a
     * free number would mean a text field instead of a `SegmentedButton` on screen and would open
     * the door to an unusable value like "3 minutes".
     */
    var idleShutdownMinutes: Int
        get() = prefs.getInt(KEY_IDLE, DEFAULT_IDLE).takeIf { it in IDLE_CHOICES }
            ?: DEFAULT_IDLE
        private set(value) = prefs.edit().putInt(KEY_IDLE, value).apply()

    /** At which battery percent the warning is given; **0 = off**. */
    var batteryWarnPercent: Int
        get() = prefs.getInt(KEY_WARN, DEFAULT_WARN)
        private set(value) = prefs.edit().putInt(KEY_WARN, value).apply()

    /** At which battery percent the tunnel closes by itself; **0 = off**. */
    var batteryStopPercent: Int
        get() = prefs.getInt(KEY_STOP, DEFAULT_STOP)
        private set(value) = prefs.edit().putInt(KEY_STOP, value).apply()

    /**
     * Validates and saves. Validation is **here**, not in Dart - the same reasoning as
     * `GroupSettings`: the side that enforces the rule is the source of truth.
     *
     * The thrown type is `IllegalArgumentException`: `ControlChannelHandler` already catches it
     * and turns it into the `invalidSettings` code, so no new error path is needed on the bridge
     * and the `InvalidSettingsException` on the Dart side works as is.
     *
     * @throws InvalidPowerSettings with a message to be shown to the user.
     */
    fun update(idleMinutes: Int, warnPercent: Int, stopPercent: Int) {
        if (idleMinutes !in IDLE_CHOICES) {
            throw InvalidPowerSettings("The idle duration must be one of: ${IDLE_CHOICES.joinToString()}")
        }
        if (warnPercent != 0 && warnPercent !in WARN_RANGE) {
            throw InvalidPowerSettings("The warning threshold must be between %${WARN_RANGE.first}-${WARN_RANGE.last}")
        }
        if (stopPercent != 0 && stopPercent !in STOP_RANGE) {
            throw InvalidPowerSettings("The shutdown threshold must be between %${STOP_RANGE.first}-${STOP_RANGE.last}")
        }
        // When both are on, the shutdown must be below the warning, otherwise the warning is never
        // seen: the tunnel would close before reaching the warning threshold.
        if (warnPercent != 0 && stopPercent != 0 && stopPercent >= warnPercent) {
            throw InvalidPowerSettings("The shutdown threshold must be below the warning threshold")
        }
        idleShutdownMinutes = idleMinutes
        batteryWarnPercent = warnPercent
        batteryStopPercent = stopPercent
    }

    fun toMap(): Map<String, Any?> = mapOf(
        KEY_IDLE to idleShutdownMinutes,
        KEY_WARN to batteryWarnPercent,
        KEY_STOP to batteryStopPercent,
        // The limits come from native: the screen keeps no copy of the rule.
        "idleChoices" to IDLE_CHOICES.toList(),
        "warnMin" to WARN_RANGE.first,
        "warnMax" to WARN_RANGE.last,
        "stopMin" to STOP_RANGE.first,
        "stopMax" to STOP_RANGE.last,
    )

    private companion object {
        /** The same file as `GroupSettings` and `UsageStore`. */
        const val PREFS = "proxcell"

        const val KEY_IDLE = "idleShutdownMinutes"
        const val KEY_WARN = "batteryWarnPercent"
        const val KEY_STOP = "batteryStopPercent"

        /** 0 = off. Section 7 says "10-15 minutes"; 30 is a user request for long sessions. */
        val IDLE_CHOICES = intArrayOf(0, 10, 15, 30)
        val WARN_RANGE = 5..50
        val STOP_RANGE = 3..30

        const val DEFAULT_IDLE = 15
        const val DEFAULT_WARN = 20
        const val DEFAULT_STOP = 10
    }
}
