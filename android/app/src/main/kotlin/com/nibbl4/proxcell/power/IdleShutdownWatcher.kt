package com.nibbl4.proxcell.power

/**
 * Idle auto shutdown - **section 7's most effective optimization item**
 * ("closing the group after 10-15 minutes without traffic earns more than all other
 * optimizations combined").
 *
 * **A pure decision, no Android API.** The input is three numbers, the output is a decision; the
 * caller supplies the time and the bytes. So the threshold logic can be read without a device and
 * holds no `Context`.
 *
 * **"Idle" = bytes, not connections.** A threshold that looked at the connection count would never
 * fire: in Stage 3 / Step 0, 60 seconds after traffic ended **20 tunnels were still open**
 * (browsers hold keep-alive for minutes). Section 7 also says "no traffic", not "no connections".
 * The presence of a connected laptop does not veto either - a sleeping laptop stays connected to
 * the group and carries no bytes at all; that is exactly the state section 7 wants to shut down.
 *
 * **This is a separate layer from the per-tunnel idle timeout.**
 * `NioProxyServer.IDLE_TIMEOUT_MS` (5 min) closes a single quiet **tunnel**; this closes the
 * **access point** when there is no traffic at all. That constant is not touched.
 *
 * **The accepted behavioral cost:** a long SSH or IMAP session without keep-alive that stays
 * quiet for the threshold drops together with the tunnel. That is why the default is 15 minutes
 * and the helper line on the settings page exists; the user can raise it to 30 or turn it off.
 */
class IdleShutdownWatcher {

    private var lastBytes = -1L

    /** The moment the silence began (`elapsedRealtime`). */
    private var quietSince = 0L

    /** Whether the warning was given in this silence window - given once. */
    private var warned = false

    /** The silence duration measured in the last sample; the `quiet=` field of the `[health]` line. */
    var quietMs: Long = 0L
        private set

    /** New session: the silence counter starts from zero. */
    fun reset(nowElapsed: Long) {
        lastBytes = -1L
        quietSince = nowElapsed
        warned = false
        quietMs = 0L
    }

    /**
     * Takes a sample and makes the decision.
     *
     * @param totalBytes the total bytes carried in the session (`ProxcellEngine.sessionBytes()`).
     *   Monotonically increasing and not reset on a proxy refresh, so no new counter is needed.
     * @param nowElapsed `SystemClock.elapsedRealtime()`. **Not wall clock:** the service's tick is
     *   armed with an `uptimeMillis`-based `postDelayed` and stalls in deep sleep, so "15 ticks
     *   passed = 15 minutes" is wrong. With the `elapsedRealtime` difference the threshold never
     *   fires **early**; it is late, and the accounting stays correct.
     * @param thresholdMinutes the duration the user chose; **0 means off**.
     */
    fun sample(totalBytes: Long, nowElapsed: Long, thresholdMinutes: Int): IdleDecision {
        if (thresholdMinutes <= 0) {
            // Off: keep the counter at zero too, otherwise the moment the user turns the setting
            // on they would meet an accumulated silence and the tunnel would close at once.
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            val hadWarned = warned
            warned = false
            return if (hadWarned) IdleDecision.Cleared else IdleDecision.None
        }

        // First sample: take the baseline, make no decision.
        if (lastBytes < 0) {
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            return IdleDecision.None
        }

        if (totalBytes != lastBytes) {
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            // Traffic came back: the pending warning is now false information and must be removed.
            // If left, the "will close within 2 minutes" notification would hang around even
            // after the shutdown was cancelled - the opposite of diagnosis.
            val hadWarned = warned
            warned = false
            return if (hadWarned) IdleDecision.Cleared else IdleDecision.None
        }

        val threshold = thresholdMinutes * 60_000L
        quietMs = nowElapsed - quietSince
        if (quietMs >= threshold) return IdleDecision.Shutdown(thresholdMinutes)

        if (!warned && quietMs >= threshold - WARN_LEAD_MS) {
            warned = true
            return IdleDecision.Warn(WARN_LEAD_MS / 60_000)
        }
        return IdleDecision.None
    }

    /**
     * The line to add to the persistent notification - **only when shutdown is near**.
     *
     * [sample] returns `Warn` once (an event), this gives the current state (a status): the
     * notification is redrawn on every tick and the line has to stay there. It is recomputed
     * from the state, no separate flag is kept.
     */
    fun pendingNote(thresholdMinutes: Int): String? {
        if (thresholdMinutes <= 0) return null
        val threshold = thresholdMinutes * 60_000L
        if (quietMs < threshold - WARN_LEAD_MS) return null
        val leftMs = (threshold - quietMs).coerceAtLeast(0L)
        // Rounded up: "will close within 0 minutes" is not information.
        val leftMin = (leftMs + 59_999L) / 60_000L
        return "No traffic - will close within $leftMin minutes"
    }

    private companion object {
        /**
         * How long before shutdown the warning is given.
         *
         * **Fixed, not proportional.** 10% of 30 minutes would be 3 minutes; no gain, it would
         * complicate the logic. Two minutes is enough for the user to take a real action (opening
         * a page on the laptop resets the counter).
         *
         * The warning is section 7's "prevent silent failure" item: a shutdown without a warning is,
         * from the user's side, indistinguishable from the tunnel dying by itself.
         */
        const val WARN_LEAD_MS = 2 * 60 * 1000L
    }
}

/** The result of [IdleShutdownWatcher.sample]. */
sealed interface IdleDecision {

    /** Nothing to do. */
    data object None : IdleDecision

    /** Traffic came back (or the setting was turned off): the pending warning must be removed. */
    data object Cleared : IdleDecision

    /** @param minutes how many minutes until shutdown. */
    data class Warn(val minutes: Long) : IdleDecision

    /** @param thresholdMinutes the duration the user chose - it appears in the message. */
    data class Shutdown(val thresholdMinutes: Int) : IdleDecision
}
