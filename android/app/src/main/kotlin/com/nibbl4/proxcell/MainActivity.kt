package com.nibbl4.proxcell

import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.ControlChannelHandler
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.bridge.StateEventStreamer
import com.nibbl4.proxcell.p2p.P2pGroupManager
import com.nibbl4.proxcell.permission.NearbyWifiPermission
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

    private val permissions by lazy { NearbyWifiPermission(this) }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        val messenger = flutterEngine.dartExecutor.binaryMessenger

        // Uygulama bağlamı kullanılıyor: grup Activity'den uzun yaşamalı.
        val groupController = P2pGroupManager(applicationContext, streamer)
        controller = groupController

        MethodChannel(messenger, Channels.CONTROL)
            .setMethodCallHandler(ControlChannelHandler(groupController, permissions))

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

    override fun onDestroy() {
        controller?.dispose()
        controller = null
        super.onDestroy()
    }
}
