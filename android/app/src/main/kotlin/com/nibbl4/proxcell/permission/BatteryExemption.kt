package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.nibbl4.proxcell.bridge.SetupGateway

/**
 * Section 7's defense layer 2: the only remedy against two of Samsung's four layers.
 *
 * Stage 4 / Step 0 brought the foreground service and fended off **Doze** (the `connectedDevice`
 * type is outside the timeouts). The remaining two layers - "put app to sleep" and "adaptive
 * battery" - cannot be beaten with code; both ask the user to tick something on a system
 * screen. This class's only job is to lead to those screens **reliably**.
 *
 * **Two steps, two different trust levels** (details in the [SetupGateway] comment):
 * the exemption can be read, Samsung's sleep list cannot.
 *
 * **`startActivity` is never called bare in any branch** ([launchSystemScreen], reasoning
 * there) and every branch has a fallback.
 *
 * The prefs file is the same as [NearbyWifiPermission]'s (`proxcell.permissions`): both hold
 * the "where are we in setup" information, splitting into two files would mean looking in
 * two places during diagnosis.
 */
class BatteryExemption(private val activity: Activity) : SetupGateway {

    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun status(): Map<String, Any?> = mapOf(
        SetupGateway.Key.BATTERY_EXEMPT to isExempt(activity),
        SetupGateway.Key.BATTERY_PROMPT_SHOWN to prefs.getBoolean(KEY_PROMPT_SHOWN, false),
        SetupGateway.Key.SLEEP_SCREEN_AVAILABLE to sleepIntents().isNotEmpty(),
    )

    /**
     * `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` - the manifest's
     * `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission exists **for exactly this line**.
     *
     * The permissionless path (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`) throws the user onto
     * a list and makes them search for the app; it stays here as the fallback.
     */
    override fun openBatteryExemption() {
        val dialog = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.fromParts("package", activity.packageName, null))
        if (launch(dialog)) return
        Log.w(TAG, "could not open the exemption dialog - falling back to the system list")
        if (launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return
        Log.w(TAG, "could not open the exemption list either - falling back to the app settings")
        launch(appDetails())
    }

    override fun openAppSleepSettings(): Boolean {
        // Resolving does not guarantee opening (exported=false): the candidates are tried one by one.
        for (intent in sleepIntents()) if (launch(intent)) return true
        // No Samsung screen or none opened: the app detail settings exist on every device and
        // the battery section is reachable from there too. Returns `false` - the screen says so.
        launch(appDetails())
        return false
    }

    override fun markBatteryPromptShown() {
        prefs.edit().putBoolean(KEY_PROMPT_SHOWN, true).apply()
    }

    /**
     * Samsung's care screens - **by action, not by component name.**
     *
     * The first draft used `ComponentName`; the device's own `dumpsys package
     * com.samsung.android.lool` dump showed something better: these screens have intent filters
     * declared with Device Care's own actions and `category.DEFAULT`, i.e. they are designed to
     * be opened from outside. The action stays stable across versions, the component name has
     * changed (`...sm.ui.battery` -> `...sm.battery.ui`) - trusting a fixed name would mean
     * silently falling back in the next One UI.
     *
     * `setPackage`: the target is pinned to a single package, so no chooser dialog appears.
     * For `resolveActivity` to work that package was made visible in the manifest with
     * `<queries>` (Android 11+ package visibility); otherwise it would return `null` even while
     * the screen is on the device and the setup screen would give the false information "not on this device".
     */
    private fun sleepIntents(): List<Intent> = SLEEP_ACTIONS
        .map { Intent(it).setPackage(SAMSUNG_CARE) }
        .filter { activity.packageManager.resolveActivity(it, 0) != null }

    private fun appDetails(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", activity.packageName, null)
        }

    /** The common path - [launchSystemScreen], `SystemScreen.kt`. */
    private fun launch(intent: Intent): Boolean = activity.launchSystemScreen(intent)

    companion object {
        private const val TAG = "Proxcell"
        private const val PREFS = "proxcell.permissions"
        private const val KEY_PROMPT_SHOWN = "battery_prompt_shown"

        /** Samsung Device Care. */
        private const val SAMSUNG_CARE = "com.samsung.android.lool"

        /**
         * From the targeted to the general. Both resolve on the test device (read from the
         * device's `dumpsys package` dump - nothing on the phone was changed): the first is
         * directly the "Background usage limits -> Sleeping apps" page, i.e. exactly the
         * screen where the user will tick; the second is the Battery home page, the fallback.
         */
        private val SLEEP_ACTIONS = listOf(
            "com.samsung.android.sm.ACTION_START_APP_POWER_MANAGEMENT_SETTING",
            "com.samsung.android.sm.ACTION_BATTERY",
        )

        /**
         * Are we exempt - **the read path does not need an Activity**, a `Context` is enough.
         *
         * Deliberately in the `companion`: Stage 4 / Step 2's periodic health check will call it
         * from inside the service (part of the "am I alive" question), and there is no Activity there.
         */
        fun isExempt(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }
}
