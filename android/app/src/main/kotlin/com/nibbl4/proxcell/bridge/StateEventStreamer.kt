package com.nibbl4.proxcell.bridge

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel

/**
 * Durum akışının Flutter'a çıkış kapısı — köprünün yukarı akan yönü (§3).
 *
 * İki şeyi baştan doğru yapıyor:
 *
 * 1. **Ana thread.** `EventSink` yalnızca ana thread'den beslenebilir. Aşama
 *    1'de durum zaten ana looper'daki P2P callback'lerinden geliyor, ama Aşama
 *    3'te selector thread'inden akacak. Post etme işi en baştan burada olsun ki
 *    sonradan yamanmasın.
 * 2. **Son durumu tutma.** Flutter motoru yeniden bağlandığında (hot restart,
 *    arka plandan dönüş) dinleyici sıfırdan başlar. Son durum saklanmazsa ekran
 *    grup ayaktayken "idle" gösterir.
 */
class StateEventStreamer : EventChannel.StreamHandler {

    private val main = Handler(Looper.getMainLooper())

    private var sink: EventChannel.EventSink? = null

    @Volatile
    private var last: Map<String, Any?>? = null

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        sink = events
        // Yeni dinleyici sıfırdan başlamasın.
        last?.let { events?.success(it) }
    }

    override fun onCancel(arguments: Any?) {
        sink = null
    }

    /** Her thread'den çağrılabilir. */
    fun emit(state: Map<String, Any?>) {
        last = state
        main.post { sink?.success(state) }
    }
}
