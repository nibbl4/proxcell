package com.nibbl4.proxcell.engine

import android.content.Context
import android.os.SystemClock

/**
 * The "the tunnel should be up" flag and its heartbeat - **the single source of death detection**
 * (ARCHITECTURE.md section 7 defense layer 3).
 *
 * **The symptom it solves.** When the service is killed (memory pressure, Samsung's "put app
 * to sleep" layer) everything goes with the process: the P2P group, the sockets, and the
 * foreground notification. No trace remains - so even **when the app is reborn** after the
 * proxy died it does not know it died and tells the user nothing. Section 7 counts this as
 * more destructive than all other failures: the laptop loses its internet and the user does
 * not notice immediately.
 *
 * **How it works - a single invariant.** The flag is cleared only on the engine's own exit
 * paths ([ProxcellEngine.stop], `abandon`, `dispose`). When the process goes via `kill -9`
 * none of them runs, so the flag stays `true`. Seeing `true` on the next launch means, by
 * definition, "I did not stop cleanly, I was killed". There is no third state.
 *
 * **Why not on the service side.** `ProxyForegroundService.onDestroy` already calls `stop()`
 * as a safety net; putting the clearing in the service would do the same job in two places
 * and let the two drift apart over time. "Stopping twice must be harmless" is the engine's
 * contract (see [ProxcellEngine] `running`), and this is part of it.
 *
 * The same `SharedPreferences` file as ([UsageStore] and `GroupSettings`): reading a single
 * file in diagnosis is one command, and that `adb install -r` preserves persistent data was
 * measured on Oct 9.
 */
class RunLedger(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The engine started - the flag goes up.
     *
     * `apply()` is asynchronous but ordered; `commit()` would make the main thread wait for
     * disk, and [ProxyForegroundService.startEngine] passes through here before opening sockets.
     */
    fun markRunning() {
        val now = System.currentTimeMillis()
        prefs.edit()
            .putBoolean(KEY_WANTED, true)
            .putLong(KEY_STARTED_WALL, now)
            .putLong(KEY_ALIVE_WALL, now)
            .putLong(KEY_ALIVE_ELAPSED, SystemClock.elapsedRealtime())
            .remove(KEY_EXIT)
            .apply()
    }

    /**
     * Minute heartbeat - the single source of the **moment** of death.
     *
     * The flag alone says "I died", not "when". There is no other way to tell the user
     * "the tunnel dropped at 16:04": nothing can be written while the process is dying, so
     * the last heartbeat written is the last minute lived. Resolution is +-60 s - writing
     * less often would blur the message into "within the last few minutes".
     *
     * [KEY_ALIVE_ELAPSED] does a second job: `elapsedRealtime` resets at boot, so if the
     * stored value is **greater** than the current one the phone rebooted in between. "The
     * system killed it" and "the phone powered off" are different events and tell the user different things.
     */
    fun heartbeat() {
        if (!prefs.getBoolean(KEY_WANTED, false)) return
        prefs.edit()
            .putLong(KEY_ALIVE_WALL, System.currentTimeMillis())
            .putLong(KEY_ALIVE_ELAPSED, SystemClock.elapsedRealtime())
            .apply()
    }

    /**
     * Clean exit - the flag comes down, the reason stays.
     *
     * [exit] is for diagnosis: "did the user stop it, did it close idle, did the battery
     * run out" can only be answered from here in the next session. It is written even if
     * the flag was already down (idempotence: stopping twice is harmless).
     */
    fun markStopped(exit: String) {
        prefs.edit()
            .putBoolean(KEY_WANTED, false)
            .putString(KEY_EXIT, exit)
            .apply()
    }

    /**
     * Did the previous session close cleanly - **`null` means it closed**, otherwise it was killed.
     *
     * The caller reads this once and closes it with [markStopped]; otherwise the same death
     * would be reported again on every launch.
     */
    fun readDeath(): Death? {
        if (!prefs.getBoolean(KEY_WANTED, false)) return null
        val aliveElapsed = prefs.getLong(KEY_ALIVE_ELAPSED, 0L)
        return Death(
            lastAliveWall = prefs.getLong(KEY_ALIVE_WALL, 0L),
            startedWall = prefs.getLong(KEY_STARTED_WALL, 0L),
            // The stored elapsed is greater than now: the counter reset, i.e. a boot happened.
            rebooted = aliveElapsed > SystemClock.elapsedRealtime(),
        )
    }

    /**
     * The state of a previous session that was killed.
     *
     * @param lastAliveWall wall clock of the last heartbeat - "dropped at about this time".
     * @param startedWall the moment the tunnel opened; how long it lived comes from this.
     * @param rebooted whether it went because the phone restarted (not a system kill).
     */
    data class Death(
        val lastAliveWall: Long,
        val startedWall: Long,
        val rebooted: Boolean,
    )

    private companion object {
        /** The same file as [UsageStore] and `GroupSettings` - on purpose. */
        const val PREFS = "proxcell"

        const val KEY_WANTED = "run.wanted"
        const val KEY_STARTED_WALL = "run.startedWall"
        const val KEY_ALIVE_WALL = "run.aliveWall"
        const val KEY_ALIVE_ELAPSED = "run.aliveElapsed"
        const val KEY_EXIT = "run.exit"
    }
}

/**
 * Reason values of [RunLedger.markStopped] - for logcat and diagnosis.
 *
 * Not shown to the user; the displayed text comes from `ShutdownNotice`. These constants are
 * the answer to "what will the person looking at prefs see in the next session".
 */
object RunExit {
    /** The user pressed Stop (from the app or from the notification). */
    const val USER = "user"

    /**
     * The previous session's kill was **detected** and reported.
     *
     * Bringing the flag down is mandatory: if it does not go down the same death would be
     * reported again on every launch.
     */
    const val KILLED = "killed"

    /** Idle shutdown fired (section 7's most effective optimization item). */
    const val IDLE = "idle"

    /** The battery fell below the threshold. */
    const val BATTERY = "battery"

    /** Wi-Fi did not turn on, the start window filled up (`ProxcellEngine.abandon`). */
    const val WIFI_TIMEOUT = "wifiTimeout"

    /** The Activity was destroyed and the engine went with it (`dispose`) - normally the service keeps it alive. */
    const val DISPOSED = "disposed"
}
