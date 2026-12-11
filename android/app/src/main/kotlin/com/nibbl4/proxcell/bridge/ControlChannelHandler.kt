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
    private val setup: SetupGateway,
    private val screens: SystemScreenGateway,
    private val ui: UiPrefs,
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

            Channels.Method.GET_POWER_SETTINGS -> result.success(controller.powerSettings())

            // Doğrulama `PowerSettings.update` içinde; `IllegalArgumentException` dalı
            // SAVE_SETTINGS ile paylaşılıyor, yeni bir hata kodu gerekmiyor.
            Channels.Method.SAVE_POWER_SETTINGS -> {
                val idle = call.argument<Int>("idleShutdownMinutes") ?: 0
                val warn = call.argument<Int>("batteryWarnPercent") ?: 0
                val stop = call.argument<Int>("batteryStopPercent") ?: 0
                try {
                    controller.savePowerSettings(idle, warn, stop)
                    result.success(controller.powerSettings())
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

            // --- kurulum adımları (§7 savunma katmanı 2) ---

            Channels.Method.SETUP_STATUS -> result.success(setup.status())

            // Sistem ekranı açılıyor ve hemen dönülüyor: sonucu beklemek diye bir şey yok,
            // kullanıcı geri geldiğinde ekran `setupStatus`'u yeniden okuyor.
            Channels.Method.OPEN_BATTERY_EXEMPTION -> {
                setup.openBatteryExemption()
                result.success(null)
            }

            // Cevap "Samsung'un kendi ekranı mı açıldı": ekran kullanıcıya hangi ekranda
            // olduğunu söylemek zorunda, yoksa yanlış ekran açıldı sanılıyor.
            Channels.Method.OPEN_APP_SLEEP_SETTINGS ->
                result.success(setup.openAppSleepSettings())

            Channels.Method.MARK_BATTERY_PROMPT_SHOWN -> {
                setup.markBatteryPromptShown()
                result.success(null)
            }

            Channels.Method.GET_THEME_MODE -> result.success(ui.themeMode)

            Channels.Method.SET_THEME_MODE -> {
                ui.themeMode = call.argument<String>("mode").orEmpty()
                result.success(ui.themeMode)
            }

            // --- hata kartlarının çözüm düğmeleri ---

            Channels.Method.OPEN_WIFI_PANEL -> {
                screens.openWifiPanel()
                result.success(null)
            }

            Channels.Method.OPEN_INTERNET_PANEL -> {
                screens.openInternetPanel()
                result.success(null)
            }


            else -> result.notImplemented()
        }
    }
}
