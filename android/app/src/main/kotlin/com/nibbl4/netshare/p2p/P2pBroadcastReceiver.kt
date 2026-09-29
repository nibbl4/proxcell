package com.nibbl4.netshare.p2p

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pManager

/**
 * Sistemin P2P olayları. Burada karar verilmez, [P2pGroupManager]'a haber verilir.
 *
 * `CONNECTION_CHANGED` hem grup kurulduğunda hem istemci gelip gittiğinde düşer —
 * bağlı cihaz sayısı (§4.3) bu yoldan güncelleniyor.
 */
class P2pBroadcastReceiver(
    private val onConnectionChanged: () -> Unit,
    private val onP2pEnabledChanged: (enabled: Boolean) -> Unit,
) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                onP2pEnabledChanged(state == WifiP2pManager.WIFI_P2P_STATE_ENABLED)
            }

            WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> onConnectionChanged()
        }
    }

    companion object {
        fun filter(): IntentFilter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
    }
}
