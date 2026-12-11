package com.nibbl4.proxcell.power

/**
 * The battery thresholds as a pure rule: a reading goes in, a [BatteryDecision] comes out.
 *
 * Split out of [BatteryPolicy] (which only reads the battery) so the rule - the charge trend,
 * the hysteresis, "charging but dropping" - is tested on the JVM. The reasoning for each branch
 * is on [BatteryPolicy].
 */
class BatteryRule {

    /** The last read percent; **-1 = could not be read**. */
    var level: Int = UNKNOWN
        private set

    var charging: Boolean = false
        private set

    /** Charging and not dropping across the window: the rules are off for now. */
    var suspended: Boolean = false
        private set

    private val samples = ArrayDeque<Int>()

    private var warned = false

    fun reset() {
        samples.clear()
        warned = false
        suspended = false
    }

    fun decide(read: Int, plugged: Boolean, warnPercent: Int, stopPercent: Int): BatteryDecision {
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

        // The charger is not doubted until the window fills: with the phone plugged in at 9%
        // the rule must not close the tunnel in the first ten minutes. Only evidence of a drop
        // turns the rule back on while charging.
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

        // Hysteresis: the warning re-arms only once the level rises clearly above the threshold,
        // otherwise a 20% <-> 21% oscillation would hammer the notification.
        if (warned && warnPercent > 0 && read >= warnPercent + HYSTERESIS) {
            warned = false
            return BatteryDecision.Cleared
        }
        return BatteryDecision.None
    }

    companion object {
        const val UNKNOWN = -1

        /**
         * The trend window - the number of samples, i.e. minutes (tick is 60 s). Under the
         * 5G + AP load the battery spends ~4-5 minutes per percent. Not measured yet (Stage 4 Step 4).
         */
        const val WINDOW = 10

        /** How many points above the threshold the level must rise for the warning to re-arm. */
        const val HYSTERESIS = 3
    }
}
