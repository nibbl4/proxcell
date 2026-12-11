package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log

/**
 * The **only** safe way to open a system screen.
 *
 * Written inside [BatteryExemption] in Step 1, extracted here in Step 1b: with a second caller
 * ([SystemScreens]) the same discipline would have had to be copied. The rule is one sentence:
 * **no bare `startActivity` is called from this package.**
 *
 * Why: every Intent opened from here can fail - the OEM may have removed the screen, the target
 * may not exist on another device at all, a resolved target may not open because of
 * `exported=false`. An uncaught `ActivityNotFoundException` would mean a crash when the user
 * presses the "fix" button - the exact opposite of what we are trying to fix.
 */
internal fun Activity.launchSystemScreen(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    Log.w(TAG, "no such screen: ${intent.label()} (${e.message})")
    false
} catch (e: SecurityException) {
    // A resolved target can be exported=false: resolveActivity sees it, it does not open.
    Log.w(TAG, "could not open the screen: ${intent.label()} (${e.message})")
    false
}

/**
 * The identity of a log line.
 *
 * Writing `component` is not enough: most targets are built with action + `setPackage`, so
 * `component` is **null**. In this project logcat is the only source of diagnosis (section 7);
 * a "could not open the screen: null" line would lead the next session nowhere.
 */
internal fun Intent.label(): String = action ?: component?.flattenToShortString() ?: "?"

private const val TAG = "Proxcell"
