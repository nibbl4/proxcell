package com.nibbl4.proxcell.bridge

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Köprünün aşağı inen yönü (§3): Flutter komut verir, cevap bekler.
 *
 * Burada iş yapılmaz, [GroupController]'a devredilir. [Channels.Method.START_GROUP]
 * ve [Channels.Method.STOP_GROUP] hemen `null` döner — grup kurulumu saniyeler
 * sürer, sonucu beklemek köprüyü kilitler. Sonuç durum akışından gelir.
 */
class ControlChannelHandler(
    private val controller: GroupController,
    private val permissions: PermissionGateway,
) : MethodChannel.MethodCallHandler {

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            Channels.Method.START_GROUP -> {
                controller.start()
                result.success(null)
            }

            Channels.Method.STOP_GROUP -> {
                controller.stop()
                result.success(null)
            }

            Channels.Method.GET_STATE -> result.success(controller.currentState())

            Channels.Method.GET_SETTINGS -> result.success(controller.settings())

            // Doğrulama motorun tarafında: kuralları dayatan `WifiP2pConfig`, yani
            // bilginin kaynağı orada. Mesaj olduğu gibi ekrana çıkıyor.
            Channels.Method.SAVE_SETTINGS -> {
                val name = call.argument<String>("groupName").orEmpty()
                val pass = call.argument<String>("passphrase").orEmpty()
                try {
                    controller.saveSettings(name, pass)
                    result.success(controller.settings())
                } catch (e: IllegalArgumentException) {
                    result.error("invalidSettings", e.message, null)
                }
            }

            Channels.Method.RESET_USAGE -> {
                controller.resetUsage()
                result.success(controller.currentState())
            }

            Channels.Method.PERMISSION_STATUS -> result.success(permissions.status())

            // Sistem diyaloğu kapanana kadar cevap verilmez.
            Channels.Method.REQUEST_PERMISSION ->
                permissions.request { status -> result.success(status) }

            Channels.Method.OPEN_APP_SETTINGS -> {
                permissions.openAppSettings()
                result.success(null)
            }


            else -> result.notImplemented()
        }
    }
}
