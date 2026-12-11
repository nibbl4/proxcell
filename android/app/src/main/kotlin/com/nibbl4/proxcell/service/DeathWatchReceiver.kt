package com.nibbl4.proxcell.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The two system broadcasts that raise the process enough to ask "did we die".
 *
 * **`enabled="false"`** in the manifest; it stays on only for as long as the tunnel should be
 * up, via [DeathWatch.setReceiverEnabled]. The reasoning is there.
 *
 * **Why these two broadcasts.** Both are on the exemption list of Android 8+'s implicit
 * broadcast ban, so they still work as manifest receivers:
 *
 * - `BOOT_COMPLETED` - if it went because the phone restarted, it can be said at once.
 * - `ACTION_POWER_CONNECTED` - section 7's conclusion is *"an app to be used while charging"*,
 *   so plugging in is the most frequent thing this user does. The only cheap way to reduce the
 *   detection delay from hours to minutes; without the battery cost of a periodic alarm.
 *
 * **No logic here and no group is created.** It delegates in a single line to [DeathWatch],
 * which posts the notification and turns the receiver off. Revival was rejected (a user decision).
 */
class DeathWatchReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        // `goAsync()` is not used: the work is two `SharedPreferences` reads and one notification,
        // comfortably within onReceive's 10-second window.
        DeathWatch.reportIfDied(context.applicationContext, notify = true)
    }
}
