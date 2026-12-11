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
 * The solution is the minute samples we already have: the last [BatteryRule.WINDOW] samples are kept, and if
 * "charging **and** has not dropped across the window" the rules are suspended. If it is
 * dropping they work normally and the message says so.
 */
class BatteryPolicy(context: Context) {

    private val appContext = context.applicationContext

    private val manager =
        appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    /**
     * The decision itself - pure, so it is unit tested without a device (DESIGN-DECISIONS
     * section 12). This class only reads the battery and hands the reading over.
     */
    private val rule = BatteryRule()

    val level: Int get() = rule.level

    val charging: Boolean get() = rule.charging

    val suspended: Boolean get() = rule.suspended

    fun reset() = rule.reset()

    fun sample(warnPercent: Int, stopPercent: Int): BatteryDecision =
        rule.decide(readLevel(), readCharging(), warnPercent, stopPercent)

    /**
     * The line to add to the notification - **only when below the threshold**.
     *
     * Normally returns null and the notification stays narrow; the same logic as the HTTP port
     * line (`NotificationFactory.readyLine`). The policy produces the text because this is the
     * side that knows the threshold and the suspend rule.
     */
    fun note(warnPercent: Int): String? {
        if (level == BatteryRule.UNKNOWN || warnPercent <= 0 || level > warnPercent) return null
        return when {
            suspended -> "Battery %$level - charging, rule suspended"
            charging -> "Battery %$level - charging but dropping"
            else -> "Battery %$level"
        }
    }

    /** The `batt=` field of the `[health]` line. */
    fun describe(): String {
        if (level == BatteryRule.UNKNOWN) return "?"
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
        }.getOrNull() ?: return BatteryRule.UNKNOWN
        val raw = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (raw < 0 || scale <= 0) return BatteryRule.UNKNOWN
        return raw * 100 / scale
    }

    private fun readCharging(): Boolean {
        manager?.isCharging?.let { return it }
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        return sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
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
