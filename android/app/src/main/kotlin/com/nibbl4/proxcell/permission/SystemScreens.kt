package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.nibbl4.proxcell.bridge.SystemScreenGateway

/**
 * The implementation of [SystemScreenGateway]: the fix buttons of the error cards.
 *
 * The panel APIs (`Settings.Panel.*`) exist since API 29, minSdk is 33 - no version branch.
 * If the panel does not open we fall back to the full settings screen: a button that does
 * nothing would waste the work of improving the error message.
 */
class SystemScreens(private val activity: Activity) : SystemScreenGateway {

    override fun openWifiPanel() = open(
        Settings.Panel.ACTION_WIFI,
        fallback = Settings.ACTION_WIFI_SETTINGS,
    )

    override fun openInternetPanel() = open(
        Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
        // The full screen of the cellular side; if there is no panel the data switch is reached from here.
        fallback = Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
    )

    private fun open(panel: String, fallback: String) {
        // Success is logged too: when the user says "it doesn't go to settings", it must be
        // possible to tell from the log whether the app thought it opened the screen or never tried.
        // In Step 1b only failures were logged and that distinction could not be made (section 7).
        if (activity.launchSystemScreen(Intent(panel))) {
            Log.i(TAG, "system screen opened: $panel")
            return
        }
        Log.w(TAG, "could not open the panel ($panel) - falling back to the full settings screen")
        if (activity.launchSystemScreen(Intent(fallback))) {
            Log.i(TAG, "system screen opened (fallback): $fallback")
            return
        }
        Log.w(TAG, "could not open the settings screen either ($fallback)")
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
