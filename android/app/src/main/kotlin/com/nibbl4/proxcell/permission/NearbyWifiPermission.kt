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
 * `NEARBY_WIFI_DEVICES` izni — ARCHITECTURE.md §4.5'in tek izin yolu.
 *
 * `ACCESS_FINE_LOCATION` dalı yok. Bu yüzden minSdk 33.
 *
 * **Kalıcı ret tespitindeki tuzak:** `shouldShowRequestPermissionRationale`
 * hem "hiç sorulmadı" hem "bir daha sorma" durumunda `false` döner. İkisini
 * ayırmak için iznin daha önce istenip istenmediği ayrıca saklanıyor —
 * yoksa ilk açılışta kullanıcı doğrudan "ayarlara git" ekranına düşer.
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

    override fun request(onResult: (String) -> Unit) {
        if (status() == PermissionGateway.Status.GRANTED) {
            onResult(PermissionGateway.Status.GRANTED)
            return
        }
        pending = onResult
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(PERMISSION), REQUEST_CODE)
    }

    override fun openAppSettings() {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", activity.packageName, null)
            },
        )
    }

    /** `MainActivity.onRequestPermissionsResult` buraya yönlendirir. */
    fun onRequestPermissionsResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_CODE) return false
        // grantResults yerine status() okunuyor: kalıcı ret ayrımını
        // yalnızca o hesaplayabiliyor.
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
