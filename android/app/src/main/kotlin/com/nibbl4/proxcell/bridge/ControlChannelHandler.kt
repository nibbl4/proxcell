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
    /** GEÇİCİ — Aşama 2 / Adım 6'da bu parametre ve dalı silinecek. */
    private val debugProbe: DebugProbe,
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

            Channels.Method.PERMISSION_STATUS -> result.success(permissions.status())

            // Sistem diyaloğu kapanana kadar cevap verilmez.
            Channels.Method.REQUEST_PERMISSION ->
                permissions.request { status -> result.success(status) }

            Channels.Method.OPEN_APP_SETTINGS -> {
                permissions.openAppSettings()
                result.success(null)
            }

            // Sonuç worker thread'den main thread'e postalanıyor (bkz. ProxcellEngine).
            Channels.Method.DEBUG_PROBE_CELLULAR ->
                debugProbe.probeCellular { probe -> result.success(probe) }

            else -> result.notImplemented()
        }
    }
}
