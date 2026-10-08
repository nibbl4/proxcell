package com.nibbl4.proxcell.permission

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.nibbl4.proxcell.bridge.SystemScreenGateway

/**
 * [SystemScreenGateway]'in uygulaması: hata kartlarının çözüm düğmeleri.
 *
 * Panel API'leri (`Settings.Panel.*`) API 29'dan beri var, minSdk 33 — sürüm dalı yok.
 * Panel açılmazsa tam ayarlar ekranına düşülüyor: düğmenin hiçbir şey yapmaması, hata
 * mesajını iyileştirme işini boşa çıkarırdı.
 */
class SystemScreens(private val activity: Activity) : SystemScreenGateway {

    override fun openWifiPanel() = open(
        Settings.Panel.ACTION_WIFI,
        fallback = Settings.ACTION_WIFI_SETTINGS,
    )

    override fun openInternetPanel() = open(
        Settings.Panel.ACTION_INTERNET_CONNECTIVITY,
        // Hücresel tarafın tam ekranı; panel yoksa veri anahtarı buradan geçiliyor.
        fallback = Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
    )

    private fun open(panel: String, fallback: String) {
        if (activity.launchSystemScreen(Intent(panel))) return
        Log.w(TAG, "panel açılamadı ($panel) — tam ayarlar ekranına düşülüyor")
        if (activity.launchSystemScreen(Intent(fallback))) return
        Log.w(TAG, "ayarlar ekranı da açılamadı ($fallback)")
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
