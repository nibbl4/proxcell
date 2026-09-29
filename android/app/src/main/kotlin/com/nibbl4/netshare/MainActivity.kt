package com.nibbl4.netshare

import com.nibbl4.netshare.bridge.Channels
import com.nibbl4.netshare.bridge.ControlChannelHandler
import com.nibbl4.netshare.bridge.GroupController
import com.nibbl4.netshare.bridge.StateEventStreamer
import com.nibbl4.netshare.p2p.P2pGroupManager
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

/**
 * Köprünün kurulduğu yer. Burada mantık yok, sadece kablolama.
 *
 * Aşama 4'te motor foreground service'e taşınınca [GroupController] servise
 * bağlanacak; kanalların kendisi burada kalmaya devam eder.
 */
class MainActivity : FlutterActivity() {

    private val streamer = StateEventStreamer()

    private var controller: GroupController? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        val messenger = flutterEngine.dartExecutor.binaryMessenger

        // Uygulama bağlamı kullanılıyor: grup Activity'den uzun yaşamalı.
        val groupController = P2pGroupManager(applicationContext, streamer)
        controller = groupController

        MethodChannel(messenger, Channels.CONTROL)
            .setMethodCallHandler(ControlChannelHandler(groupController))

        EventChannel(messenger, Channels.STATE)
            .setStreamHandler(streamer)
    }

    override fun onDestroy() {
        controller?.dispose()
        controller = null
        super.onDestroy()
    }
}
