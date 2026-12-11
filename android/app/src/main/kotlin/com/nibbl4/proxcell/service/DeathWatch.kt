package com.nibbl4.proxcell.service

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.nibbl4.proxcell.engine.RunExit
import com.nibbl4.proxcell.engine.RunLedger

/**
 * Death detection - ARCHITECTURE.md section 7 defense layer 3.
 *
 * **The symptom it solves.** When the system kills the service everything goes with the process:
 * the P2P group, the sockets and **the foreground notification**. So the app's only diagnostic
 * surface disappears exactly when it is needed; the laptop is left without internet and the
 * user does not notice. Section 7 counts this state as "more destructive than all other failures".
 *
 * **Detection, not revival** (a user decision). This class does not create the group and does
 * not start the service; its only job is to read [RunLedger]'s flag, post the notification and
 * clear the flag. `START_NOT_STICKY` stays as it is - a half revival (no group but the service
 * up) would be the silent failure itself.
 *
 * **The honest limit - the accepted cost.** Detection is **not instantaneous.** While the process
 * dies no alarm is set and no service comes back; the notification appears only when the process
 * is raised again for some reason:
 *
 * | Path | Delay |
 * | --- | --- |
 * | The user opens the app | Can be hours |
 * | The phone is plugged in ([DeathWatchReceiver]) | Minutes - section 7's "an app to be used while charging" conclusion makes this the most frequent path |
 * | The phone restarts ([DeathWatchReceiver]) | Immediate |
 *
 * In the time in between nothing on the phone says so. The only way to close the gap would have
 * been a periodic alarm (battery cost) or automatic revival; both were rejected.
 */
object DeathWatch {

    /**
     * Once per process - there are three callers and the first one wins.
     *
     * `@Volatile`: the receiver calls from the system's binder thread, the Activity and the
     * service from the main looper.
     */
    @Volatile
    private var reported = false

    /**
     * Checks whether the previous session closed cleanly; reports if not.
     *
     * @param notify whether to post a notification. **`false` in the service's own startup:** saying
     *   "the tunnel dropped" the moment the user presses Start would be noise - the flag still
     *   has to be cleared, otherwise an old death would be reported in the middle of the new session.
     */
    fun reportIfDied(context: Context, notify: Boolean) {
        if (reported) return
        reported = true

        val ledger = RunLedger(context)
        val death = ledger.readDeath() ?: return

        // The flag comes down at once: the same death not being reported a second time depends on this.
        ledger.markStopped(RunExit.KILLED)
        val livedMs = death.lastAliveWall - death.startedWall
        Log.w(
            TAG,
            "[death] the previous session did not close cleanly " +
                "(rebooted=${death.rebooted} lived=${livedMs / 1000}s " +
                "lastHeartbeat=${death.lastAliveWall})",
        )

        if (notify) {
            val notifications = NotificationFactory(context)
            // The channel may not be set up: the process may be up only because of the receiver
            // on this launch and the service's onCreate may never have run.
            notifications.ensureChannels()
            notifications.deathAlert(death)
        }

        // The receiver's job is done: the tunnel is not up, so there is no point in it waking us.
        setReceiverEnabled(context, false)
    }

    /**
     * Turns [DeathWatchReceiver] on/off.
     *
     * **Why `enabled="false"` in the manifest and turning it on from here.** The receiver should
     * exist only during the "tunnel should be up" period: while the app is closed, the process
     * should not come up on every charger plug-in and every restart - section 7's battery
     * discipline. The component state **survives** process death and a reboot, so it stays on
     * exactly when needed and turns itself off.
     *
     * `DONT_KILL_APP`: the flag change must not kill the process - one of the callers is the
     * service itself carrying the tunnel.
     */
    fun setReceiverEnabled(context: Context, enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, DeathWatchReceiver::class.java),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure { Log.w(TAG, "the death watch ${if (enabled) "could not be enabled" else "could not be disabled"}: ${it.message}") }
    }

    private const val TAG = "Proxcell"
}
