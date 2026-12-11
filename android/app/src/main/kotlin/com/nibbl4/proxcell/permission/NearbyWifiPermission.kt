package com.nibbl4.proxcell.permission

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.nibbl4.proxcell.bridge.PermissionGateway

/**
 * Permissions - ARCHITECTURE.md section 4.5's single permission path, plus the notification permission.
 *
 * There is no `ACCESS_FINE_LOCATION` branch. That is why minSdk is 33.
 *
 * **Two permissions are requested but the gate is on one.** [status] looks only at
 * `NEARBY_WIFI_DEVICES`: without it the Wi-Fi Direct group cannot be created at all, so the
 * permission screen must block there. `POST_NOTIFICATIONS` is needed for the notification of
 * Stage 4's foreground service and if denied **the service keeps running**, it just becomes
 * invisible - not a reason to block, a request cheap enough to be asked in the same dialog round.
 *
 * **The trap in permanent-denial detection:** `shouldShowRequestPermissionRationale` returns
 * `false` both for "never asked" and for "don't ask again". To tell them apart, whether the
 * permission was requested before is stored separately - otherwise on first launch the user
 * would land directly on the "go to settings" screen.
 */
class NearbyWifiPermission(private val activity: Activity) : PermissionGateway {

    private val prefs =
        activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)

    private var pending: ((String) -> Unit)? = null

    override fun status(): String {
        val granted = ContextCompat.checkSelfPermission(activity, PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return PermissionGateway.Status.GRANTED

        val askedBefore = prefs.getBoolean(KEY_ASKED, false)
        val canAskAgain =
            ActivityCompat.shouldShowRequestPermissionRationale(activity, PERMISSION)

        return if (askedBefore && !canAskAgain) {
            PermissionGateway.Status.PERMANENTLY_DENIED
        } else {
            PermissionGateway.Status.DENIED
        }
    }

    /**
     * **The early return trap:** if `NEARBY_WIFI_DEVICES` was granted before, this method makes no
     * request at all, i.e. the notification permission is never asked on that device. On a fresh
     * install both come together; on a previously installed device the notification permission is
     * granted from settings or with `adb shell pm grant ... POST_NOTIFICATIONS` (written in PROGRESS).
     */
    override fun request(onResult: (String) -> Unit) {
        if (status() == PermissionGateway.Status.GRANTED) {
            onResult(PermissionGateway.Status.GRANTED)
            return
        }
        pending = onResult
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        // The system asks the two in order; it skips the one already granted.
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(PERMISSION, Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_CODE,
        )
    }

    override fun openAppSettings() {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", activity.packageName, null)
            },
        )
    }

    /** `MainActivity.onRequestPermissionsResult` routes here. */
    fun onRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_CODE) return false
        // status() is read instead of grantResults: only it can compute the
        // permanent denial distinction.
        pending?.invoke(status())
        pending = null
        return true
    }

    private companion object {
        const val PERMISSION = Manifest.permission.NEARBY_WIFI_DEVICES
        const val REQUEST_CODE = 4501
        const val PREFS = "proxcell.permissions"
        const val KEY_ASKED = "nearby_wifi_asked"
    }
}
