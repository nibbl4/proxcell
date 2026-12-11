package com.nibbl4.proxcell

import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.ControlChannelHandler
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.bridge.StateEventStreamer
import com.nibbl4.proxcell.bridge.UiPrefs
import com.nibbl4.proxcell.engine.EngineHolder
import com.nibbl4.proxcell.engine.StateListener
import com.nibbl4.proxcell.permission.BatteryExemption
import com.nibbl4.proxcell.permission.NearbyWifiPermission
import com.nibbl4.proxcell.permission.SystemScreens
import com.nibbl4.proxcell.service.DeathWatch
import com.nibbl4.proxcell.service.ProxyServiceClient
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

/**
 * Köprünün kurulduğu yer. Burada mantık yok, sadece kablolama.
 *
 * **Aşama 4 / Adım 0'da değişen:** motor artık burada kurulmuyor ve burada yıkılmıyor.
 * Ömrünün sahibi `ProxyForegroundService`, adresi `EngineHolder`; bu Activity yalnızca
 * iki kablo bağlıyor — komut kanalı ([ProxyServiceClient]) ve durum aboneliği.
 *
 * Eskiden `onDestroy` motoru `dispose()` ediyordu, yani **ekran kapanınca tünel
 * kopuyordu.** Kullanıcının bildirdiği belirtinin kök sebebi tam olarak o satırdı.
 */
class MainActivity : FlutterActivity() {

    private val streamer = StateEventStreamer()

    /**
     * Durum aboneliği **alanda tutuluyor.**
     *
     * `StateRelay.remove` eşitlik üzerinden çalışıyor ve `streamer::emit` her yazıldığında
     * yeni bir referans üretiyor: satır içinde verilirse abonelik `onDestroy`'da düşmez ve
     * relay ölü bir Activity'nin sink'ine durum basmaya devam eder.
     */
    private val stateListener: StateListener = streamer::emit

    private var controller: GroupController? = null

    private val permissions by lazy { NearbyWifiPermission(this) }

    /** §7 savunma katmanı 2'nin sistem ekranları — izinler gibi Activity'ye bağlı. */
    private val setup by lazy { BatteryExemption(this) }

    /** Hata kartlarının çözüm düğmeleri (Wi-Fi / internet paneli). */
    private val screens by lazy { SystemScreens(this) }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // Önceki oturum temiz kapanmadıysa kullanıcıya burada söyleniyor — pratikte
        // **en sık** tetiklenen tespit yolu (Aşama 4 / Adım 2). Süreç öldüğünde ön plan
        // bildirimi de gidiyor, yani uygulamayı açmak kullanıcının o anda elindeki tek
        // teşhis hareketi. Süreç başına bir kez çalışıyor; `DeathWatch` kendi kapısını
        // tutuyor, yani Activity yeniden kurulduğunda uyarı tekrarlanmıyor.
        DeathWatch.reportIfDied(applicationContext, notify = true)

        val messenger = flutterEngine.dartExecutor.binaryMessenger

        // Uygulama bağlamı: komutlar Activity'den uzun yaşayan bir servise gidiyor.
        val controller = ProxyServiceClient(applicationContext)
        this.controller = controller

        // Motor zaten çalışıyorsa (servis ayakta, Activity yeni açıldı) relay son durumu
        // bu abonelikte anında basıyor — ekran "kapalı" gösterip sonra düzelmiyor.
        EngineHolder.relay.add(stateListener)

        MethodChannel(messenger, Channels.CONTROL)
            .setMethodCallHandler(
                ControlChannelHandler(controller, permissions, setup, screens, UiPrefs(applicationContext)),
            )

        EventChannel(messenger, Channels.STATE)
            .setStreamHandler(streamer)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissionNames: Array<out String>,
        grantResults: IntArray,
    ) {
        if (permissions.onRequestPermissionsResult(requestCode)) return
        super.onRequestPermissionsResult(requestCode, permissionNames, grantResults)
    }

    /**
     * **Motor yıkılmıyor.** Düşen tek şey bu Activity'nin durum aboneliği; grup, dinleyici
     * ve açık tüneller servise ait ve yaşamaya devam ediyor.
     */
    override fun onDestroy() {
        EngineHolder.relay.remove(stateListener)
        controller?.dispose()
        controller = null
        super.onDestroy()
    }
}
