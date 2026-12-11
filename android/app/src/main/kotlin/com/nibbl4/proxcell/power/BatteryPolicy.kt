package com.nibbl4.proxcell.power

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Battery thresholds - section 7's "warning at 20%, automatic shutdown at 10%" item.
 *
 * **Reading is `getIntProperty`, not a receiver.** The `ACTION_BATTERY_CHANGED` broadcast also
 * fires without a percent change (voltage, temperature) - several times a minute, each one a
 * callback on the service's looper. That violates section 7's discipline of "not increasing
 * the number of waking threads/calls" and gains nothing: under this load the battery spends
 * ~4-5 minutes per percent, so the service's existing 60-second tick is more than sharp enough
 * for a threshold decision. No new wake source is added.
 *
 * **Not "suspend while charging" but "suspend if the battery is not dropping".** It avoids two mistakes:
 *
 * 1. Shutting down at 10% while charging is **wrong**: a phone at 8% will be at 30% half an
 *    hour later. Besides, section 7's own conclusion is *"an app to be used while charging"* -
 *    a rule that fires in the primary use case is a bug.
 * 2. But "plugged in = safe" is also wrong and in this project concretely so: with the phone
 *    plugged into the laptop over USB the 5G + AP mode load can exceed the charge current, so
 *    the battery **drops** while `isCharging == true`. A pure "suspend if charging" removes the
 *    rule entirely in that state and the phone goes down to zero.
 *
 * The solution is the minute samples we already have: the last [WINDOW] samples are kept, and if
 * "charging **and** has not dropped across the window" the rules are suspended. If it is
 * dropping they work normally and the message says so.
 */
class BatteryPolicy(context: Context) {

    private val appContext = context.applicationContext

    private val manager =
        appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    /** The last read percent; **-1 = could not be read**. */
    var level: Int = UNKNOWN
        private set

    var charging: Boolean = false
        private set

    /** Whether the rules are suspended (charging and the battery is not dropping) - the `[health]` line writes this. */
    var suspended: Boolean = false
        private set

    /**
     * The last [WINDOW] samples. The whole trend check is this: the start is compared with the end.
     */
    private val samples = ArrayDeque<Int>()

    /** Whether the warning was given - for hysteresis (see [HYSTERESIS]). */
    private var warned = false

    fun reset() {
        samples.clear()
        warned = false
        suspended = false
    }

    /**
     * Reads the battery and makes the decision.
     *
     * @param warnPercent the warning threshold; **0 means off**.
     * @param stopPercent the shutdown threshold; **0 means off**.
     */
    fun sample(warnPercent: Int, stopPercent: Int): BatteryDecision {
        val read = readLevel()
        val plugged = readCharging()
        charging = plugged
        if (read == UNKNOWN) {
            // If the level cannot be read no decision is made: closing the tunnel on a guess
            // would be an even worse form of the silent failure we are trying to solve.
            level = UNKNOWN
            suspended = false
            return BatteryDecision.None
        }
        level = read

        samples.addLast(read)
        while (samples.size > WINDOW) samples.removeFirst()

        // **The charger is not doubted until the window fills.** The first draft did the
        // opposite (`samples.size < WINDOW` -> counted as "dropping") and that turned out to be a
        // time-limited form of the very mistake we wanted to avoid: with the phone plugged in at
        // 9% the rule would fire for the first ten minutes, i.e. the tunnel would close on a
        // device the user just plugged in. By plugging in the user states their intent clearly;
        // the right thing is to apply the rule only when there is **evidence of a drop**.
        val draining = samples.size >= WINDOW && read < samples.first()
        suspended = plugged && !draining
        if (suspended) {
            val hadWarned = warned
            warned = false
            return if (hadWarned) BatteryDecision.Cleared else BatteryDecision.None
        }

        if (stopPercent > 0 && read <= stopPercent) {
            return BatteryDecision.Shutdown(read, plugged)
        }

        if (warnPercent > 0 && read <= warnPercent) {
            if (warned) return BatteryDecision.None
            warned = true
            return BatteryDecision.Warn(read, plugged)
        }

        // Hysteresis: the warning resets only once the level rises clearly above the threshold.
        // Resetting exactly at the threshold would hammer the notification on a 20% <-> 21% oscillation.
        if (warned && warnPercent > 0 && read >= warnPercent + HYSTERESIS) {
            warned = false
            return BatteryDecision.Cleared
        }
        return BatteryDecision.None
    }

    /**
     * The line to add to the notification - **only when below the threshold**.
     *
     * Normally returns null and the notification stays narrow; the same logic as the HTTP port
     * line (`NotificationFactory.readyLine`). The policy produces the text because this is the
     * side that knows the threshold and the suspend rule.
     */
    fun note(warnPercent: Int): String? {
        if (level == UNKNOWN || warnPercent <= 0 || level > warnPercent) return null
        return when {
            suspended -> "Battery %$level - charging, rule suspended"
            charging -> "Battery %$level - charging but dropping"
            else -> "Battery %$level"
        }
    }

    /** The `batt=` field of the `[health]` line. */
    fun describe(): String {
        if (level == UNKNOWN) return "?"
        val suffix = when {
            suspended -> "/charging"
            charging -> "/charging-draining"
            else -> ""
        }
        return "$level$suffix"
    }

    private fun readLevel(): Int {
        val fromManager = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (fromManager != null && fromManager in 0..100) return fromManager
        // Fallback: reading the sticky intent **without registering a receiver** - a single
        // synchronous call, no callback, so section 7's wake discipline is not broken.
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return UNKNOWN
        val raw = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (raw < 0 || scale <= 0) return UNKNOWN
        return raw * 100 / scale
    }

    private fun readCharging(): Boolean {
        manager?.isCharging?.let { return it }
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        return sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private companion object {
        const val UNKNOWN = -1

        /**
         * The trend window - the number of samples, i.e. minutes (tick is 60 s).
         *
         * Ten minutes: under the 5G + AP load the battery spends ~4-5 minutes per percent, so the
         * window is long enough to catch a real drop and short enough not to delay the decision.
         * **Whether the window is the right size has not been measured** - Step 4's round will show that too.
         */
        const val WINDOW = 10

        /** How many points above the threshold the level must rise for the warning to re-arm. */
        const val HYSTERESIS = 3
    }
}

/** The result of [BatteryPolicy.sample]. */
sealed interface BatteryDecision {

    data object None : BatteryDecision

    /** The level rose above the threshold or the rule was suspended: the pending warning must be removed. */
    data object Cleared : BatteryDecision

    data class Warn(val level: Int, val charging: Boolean) : BatteryDecision

    data class Shutdown(val level: Int, val charging: Boolean) : BatteryDecision
}
