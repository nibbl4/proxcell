package com.nibbl4.netshare.bridge

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * GEÇİCİ — Adım 2'ye ait. Adım 3'te `P2pGroupManager` gelince silinecek.
 *
 * Tek işi köprünün iki yönde de çalıştığını P2P karmaşası girmeden kanıtlamak:
 * komut aşağı iniyor mu, durum yukarı akıyor mu, gecikmeli yayın ekrana
 * düşüyor mu. Wi-Fi'a dokunmaz.
 */
class FakeGroupController(
    private val streamer: StateEventStreamer,
) : GroupController {

    private val main = Handler(Looper.getMainLooper())

    private var state: Map<String, Any?> = mapOf(
        Channels.StateKey.STATUS to Channels.Status.IDLE,
        Channels.StateKey.DEVICE_COUNT to 0,
    )

    override fun start() {
        Log.i(TAG, "start() — sahte grup kuruluyor")
        publish(
            mapOf(
                Channels.StateKey.STATUS to Channels.Status.STARTING,
                Channels.StateKey.DEVICE_COUNT to 0,
            )
        )
        // Gerçek createGroup saniyeler sürüyor; arayüzün bekleme halini de
        // görebilmek için gecikme taklit ediliyor.
        main.postDelayed(
            {
                Log.i(TAG, "sahte grup ayakta")
                publish(
                    mapOf(
                        Channels.StateKey.STATUS to Channels.Status.ACTIVE,
                        Channels.StateKey.SSID to "DIRECT-xx-SahteGrup",
                        Channels.StateKey.PASSPHRASE to "sahte-parola",
                        Channels.StateKey.OWNER_ADDRESS to "192.168.49.1",
                        Channels.StateKey.DEVICE_COUNT to 0,
                        Channels.StateKey.BAND to "fake",
                    )
                )
            },
            FAKE_SETUP_MILLIS,
        )
    }

    override fun stop() {
        Log.i(TAG, "stop()")
        main.removeCallbacksAndMessages(null)
        publish(
            mapOf(
                Channels.StateKey.STATUS to Channels.Status.IDLE,
                Channels.StateKey.DEVICE_COUNT to 0,
            )
        )
    }

    override fun currentState(): Map<String, Any?> = state

    override fun dispose() {
        main.removeCallbacksAndMessages(null)
    }

    private fun publish(next: Map<String, Any?>) {
        state = next
        streamer.emit(next)
    }

    private companion object {
        const val TAG = "NetShare"
        const val FAKE_SETUP_MILLIS = 1_500L
    }
}
