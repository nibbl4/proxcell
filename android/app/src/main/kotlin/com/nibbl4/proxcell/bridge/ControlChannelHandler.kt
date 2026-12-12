package com.nibbl4.proxcell.bridge

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * The downward direction of the bridge (section 3): Flutter issues a command and waits for the answer.
 *
 * No work is done here, it is delegated to [GroupController]. [Channels.Method.START_GROUP]
 * and [Channels.Method.STOP_GROUP] return `null` immediately - creating the group takes
 * seconds and waiting for the result would lock up the bridge. The result arrives via the state stream.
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

            // Validation is on the engine's side: `WifiP2pConfig` enforces the rules, so
            // that is the source of truth. The message goes to the screen as is.
            Channels.Method.SAVE_SETTINGS -> {
                val name = call.argument<String>("groupName").orEmpty()
                val pass = call.argument<String>("passphrase").orEmpty()
                val band = call.argument<String>("band")
                try {
                    controller.saveSettings(name, pass, band)
                    result.success(controller.settings())
                } catch (e: IllegalArgumentException) {
                    result.error("invalidSettings", e.message, null)
                }
            }

            Channels.Method.GET_POWER_SETTINGS -> result.success(controller.powerSettings())

            // Validation lives in `PowerSettings.update`; the `IllegalArgumentException` branch is
            // shared with SAVE_SETTINGS, no new error code is needed.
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

            Channels.Method.GET_USAGE_HISTORY -> result.success(controller.usageHistory())

            Channels.Method.CLEAR_USAGE_HISTORY -> {
                controller.clearUsageHistory()
                result.success(controller.usageHistory())
            }

            Channels.Method.BLOCK_CLIENT,
            Channels.Method.UNBLOCK_CLIENT,
            Channels.Method.RENAME_CLIENT,
            Channels.Method.FORGET_CLIENT,
            -> {
                val ip = call.argument<String>("ip")
                if (ip.isNullOrBlank()) {
                    result.error("invalidArgument", "ip is required", null)
                    return
                }
                when (call.method) {
                    Channels.Method.BLOCK_CLIENT -> controller.blockClient(ip)
                    Channels.Method.UNBLOCK_CLIENT -> controller.unblockClient(ip)
                    Channels.Method.FORGET_CLIENT -> controller.forgetClient(ip)
                    else -> controller.renameClient(ip, call.argument<String>("name").orEmpty())
                }
                result.success(controller.currentState())
            }

            Channels.Method.SCAN_DEVICES -> {
                controller.scanDevices()
                result.success(null)
            }

            Channels.Method.PERMISSION_STATUS -> result.success(permissions.status())

            // No answer is given until the system dialog closes.
            Channels.Method.REQUEST_PERMISSION ->
                permissions.request { status -> result.success(status) }

            Channels.Method.OPEN_APP_SETTINGS -> {
                permissions.openAppSettings()
                result.success(null)
            }

            // --- setup steps (section 7 defense layer 2) ---

            Channels.Method.SETUP_STATUS -> result.success(setup.status())

            // The system screen is opened and we return at once: there is no waiting for a result,
            // when the user comes back the screen re-reads `setupStatus`.
            Channels.Method.OPEN_BATTERY_EXEMPTION -> {
                setup.openBatteryExemption()
                result.success(null)
            }

            // The answer is "did Samsung's own screen open": the UI has to tell the user which
            // screen they are on, otherwise it reads as "the wrong screen opened".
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

            // --- fix buttons of the error cards ---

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
