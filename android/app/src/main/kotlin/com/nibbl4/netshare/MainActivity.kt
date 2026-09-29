package com.nibbl4.netshare

import com.nibbl4.netshare.bridge.Channels
import com.nibbl4.netshare.bridge.ControlChannelHandler
import com.nibbl4.netshare.bridge.FakeGroupController
import com.nibbl4.netshare.bridge.GroupController
import com.nibbl4.netshare.bridge.StateEventStreamer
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

        // Adım 3'te FakeGroupController yerine P2pGroupManager gelecek;
        // bu satır dışında hiçbir şey değişmeyecek.
        val groupController = FakeGroupController(streamer)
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
