package com.nibbl4.proxcell.bridge

/**
 * The bridge's single vocabulary. The Dart side is written against these names; if a
 * name changes it must change in two places at once (the constant here + its Dart counterpart).
 *
 * ARCHITECTURE.md section 3: the bridge is asymmetric - commands go down over [CONTROL] and
 * expect an answer, state flows up over [STATE] and arrives without Flutter asking.
 */
object Channels {

    private const val PREFIX = "com.nibbl4.proxcell"

    /** MethodChannel - Flutter issues commands and waits for the answer. */
    const val CONTROL = "$PREFIX/control"

    /** EventChannel - Kotlin emits state, Flutter listens. */
    const val STATE = "$PREFIX/state"

    /** Commands on [CONTROL]. */
    object Method {
        const val START_GROUP = "startGroup"
        const val STOP_GROUP = "stopGroup"
        const val GET_STATE = "getState"

        // --- settings and the data counter ---
        const val GET_SETTINGS = "getSettings"

        /** Saves name/passphrase; if the group is up, recreates it with the new values. */
        const val SAVE_SETTINGS = "saveSettings"

        const val RESET_USAGE = "resetUsage"

        /** Per-day byte history for the Usage tab (pulled when the tab opens). */
        const val GET_USAGE_HISTORY = "getUsageHistory"
        const val CLEAR_USAGE_HISTORY = "clearUsageHistory"

        // --- Devices tab: argument "ip" (and "name" for rename); each answers with getState ---
        const val BLOCK_CLIENT = "blockClient"
        const val UNBLOCK_CLIENT = "unblockClient"
        const val RENAME_CLIENT = "renameClient"
        const val FORGET_CLIENT = "forgetClient"

        /** Look for devices on the group's network; answers at once, results arrive with `getState`. */
        const val SCAN_DEVICES = "scanDevices"

        /**
         * Idle shutdown and battery thresholds.
         *
         * **[GET_SETTINGS]/[SAVE_SETTINGS] were deliberately not extended.** The side effect
         * of that path is **recreating the group**: the SSID or passphrase of a live group
         * cannot be changed, so saving drops the connected laptop. Changing a battery
         * threshold should carry no such cost. Folding it into one method would have meant
         * "act according to whichever field changed" diff logic.
         */
        const val GET_POWER_SETTINGS = "getPowerSettings"
        const val SAVE_POWER_SETTINGS = "savePowerSettings"

        // The permission flow lives in Flutter, the requesting happens in the Activity (section 8).
        const val PERMISSION_STATUS = "permissionStatus"
        const val REQUEST_PERMISSION = "requestPermission"
        const val OPEN_APP_SETTINGS = "openAppSettings"

        // --- setup steps (section 7 defense layer 2) ---
        //
        // State is **pulled** here, it does not enter the [STATE] stream: the exemption is
        // not event driven, only the setup screen and the hotspot card ask for it. Its keys
        // are kept by `SetupGateway.Key`.

        const val SETUP_STATUS = "setupStatus"
        const val OPEN_BATTERY_EXEMPTION = "openBatteryExemption"

        /** Samsung's care screen; the answer is "did that screen open, or the fallback". */
        const val OPEN_APP_SLEEP_SETTINGS = "openAppSleepSettings"

        /** The sheet was shown - it does not open by itself again. */
        const val MARK_BATTERY_PROMPT_SHOWN = "markBatteryPromptShown"

        // --- UI preference: theme mode (system | light | dark) ---
        const val GET_THEME_MODE = "getThemeMode"
        const val SET_THEME_MODE = "setThemeMode"

        // --- fix buttons of the error cards (Step 1b) ---

        const val OPEN_WIFI_PANEL = "openWifiPanel"
        const val OPEN_INTERNET_PANEL = "openInternetPanel"
    }

    /**
     * Keys of the map sent over [STATE].
     *
     * **Two groups, two directions.** The upper keys are event driven and rare (start,
     * stop, network flap) - they are **pushed** onto the stream. The three counters below
     * change thousands of times during a page load; pushing per event would directly
     * violate ARCHITECTURE.md section 7's "infrequent UI updates" item, so they are only
     * **pulled** via [Method.GET_STATE]. The split lives in `ProxcellEngine`: `snapshot()`
     * pushes, `currentState()` pulls.
     */
    object StateKey {
        const val STATUS = "status"
        const val SSID = "ssid"
        const val PASSPHRASE = "passphrase"
        const val OWNER_ADDRESS = "ownerAddress"
        const val DEVICE_COUNT = "connectedDeviceCount"
        const val BAND = "band"
        const val ERROR = "errorMessage"

        /**
         * Machine-readable identity of the error - one of the [ErrorCode] values.
         *
         * [ERROR] is a human sentence; this exists so the screen **can attach a fix
         * button**. Parsing the message text would be brittle: the text varies per user,
         * the code does not.
         */
        const val ERROR_CODE = "errorCode"

        /**
         * Why the tunnel closed - set for automatic shutdowns, null when the user stopped it.
         *
         * **Separate from [ERROR] for semantic reasons.** Idle shutdown and the battery
         * threshold are not errors but applied policies: the screen should not show them
         * red as "Error", it should show gray "Off" with the reason underneath. Sharing the
         * same field would carry two different meanings in one place.
         */
        const val CLOSE_REASON = "closeReason"

        /** One of the [CloseCode] values; the machine-readable identity. */
        const val CLOSE_CODE = "closeCode"

        const val PROXY_STATUS = "proxyStatus"
        const val PROXY_PORT = "proxyPort"

        /**
         * HTTP proxy port (Step 3). **May be null:** if the port could not be opened the
         * proxy works over SOCKS5 only and the screen must say so - section 7's silent
         * failure rule.
         */
        const val PROXY_HTTP_PORT = "proxyHttpPort"
        const val PROXY_ERROR = "proxyErrorMessage"
        const val CELLULAR_READY = "cellularReady"

        /**
         * Name of the cellular interface (`rmnet0`) - for diagnosis, not decoration.
         *
         * This is what turns "the internet doesn't work" into "no interface" on screen,
         * without an adb cable. Section 7 defines the app's job as preventing silent failure.
         */
        const val CELLULAR_IFACE = "cellularInterface"

        /**
         * Devices using the proxy (open connection or traffic in the last 5 minutes) - counted at
         * the proxy layer, by IP (section 4.3). Unlike [DEVICE_COUNT], which is the P2P layer's
         * view, this is what the notification and the tile show.
         */
        const val CLIENT_COUNT = "clientCount"

        /**
         * getState only: the session's client devices, newest activity first. Each entry carries
         * the `PeerTable.KEY_*` fields plus [CLIENT_NAME].
         */
        const val CLIENTS = "clients"

        /** The name the user gave the device, or null. */
        const val CLIENT_NAME = "name"

        /** The name the device reported itself (mDNS / NetBIOS), or null. */
        const val CLIENT_HOSTNAME = "hostname"

        // --- getState only (pull) ---
        const val ACTIVE_CONNECTIONS = "activeConnections"
        const val BYTES_UP = "bytesUp"
        const val BYTES_DOWN = "bytesDown"

        /**
         * Bytes carried since this `start()` and since installation.
         *
         * The proxy counters ([BYTES_UP]/[BYTES_DOWN]) reset together with the proxy object;
         * these come from `UsageStore` and survive both a group rebuild and a process death.
         * All on the **pulled** side: they change thousands of times during a page load.
         */
        const val SESSION_UP = "sessionUp"
        const val SESSION_DOWN = "sessionDown"
        const val TOTAL_UP = "totalUp"
        const val TOTAL_DOWN = "totalDown"

        /**
         * Battery level and charging state - on the **pulled** side (Stage 4 / Step 3).
         *
         * Putting them on the pushed side would mean publishing the whole snapshot and
         * waking Flutter on every percent change; yet only someone **with the screen in
         * front** reads this and there is already a 2-second `getState` heartbeat there. The
         * background consumer (the notification) is fed not from the state map but from
         * the `notes` parameter of `NotificationFactory.build`.
         */
        const val BATTERY_LEVEL = "batteryLevel"
        const val BATTERY_CHARGING = "batteryCharging"

        /**
         * Battery warning sentence; **if null there is no warning** and no row appears.
         *
         * The text is produced by the policy ([power.BatteryPolicy.note]): that is the side
         * that knows the threshold and the suspend rule. Having the screen pull the
         * threshold separately and compare would keep a copy of the rule in two places.
         */
        const val BATTERY_WARNING = "batteryWarning"
    }

    /** Values of [StateKey.STATUS]. */
    object Status {
        const val IDLE = "idle"
        const val STARTING = "starting"
        const val ACTIVE = "active"
        const val FAILED = "failed"
    }

    /**
     * Values of [StateKey.ERROR_CODE].
     *
     * Every code has a **fix** on screen (or deliberately none): adding an error code
     * also means taking on telling the user what to do. Section 7 defines the app's job
     * as "preventing silent failure"; printing the raw `reasonName` (the old behavior) is
     * misleading, not diagnostic.
     */
    object ErrorCode {
        /** The Wi-Fi radio is off. The group cannot be created; retried automatically once it turns on. */
        const val WIFI_OFF = "wifiOff"

        /** `createGroup` returned BUSY but Wi-Fi is on. Fix: toggle the radio off and on. */
        const val BUSY = "busy"

        /** `NEARBY_WIFI_DEVICES` missing (section 4.5). Fix: app settings. */
        const val PERMISSION = "permission"

        /** The device does not support Wi-Fi Direct. There is **no** fix - no button is shown either. */
        const val UNSUPPORTED = "unsupported"

        /** The P2P channel was lost. Fix: Start again. */
        const val CHANNEL_LOST = "channelLost"

        const val UNKNOWN = "unknown"
    }

    /**
     * Values of [StateKey.CLOSE_CODE] - reasons the tunnel closed by itself.
     *
     * **[ErrorCode]'s rule "every code takes on a fix button" deliberately does not apply
     * here.** The fix is already the screen's primary button (Start); a second button
     * would be noise. The code is still needed: so that the screen and, later, measurement
     * scripts know which policy fired without parsing the sentence.
     */
    object CloseCode {
        /** The no-traffic threshold elapsed (section 7's most effective optimization item). */
        const val IDLE_SHUTDOWN = "idleShutdown"

        /** Battery dropped below the shutdown threshold. */
        const val BATTERY_LOW = "batteryLow"
    }

    /** Values of [StateKey.PROXY_STATUS] - counterparts of the `ProxyState` subtypes. */
    object ProxyStatus {
        const val STOPPED = "stopped"
        const val LISTENING = "listening"
        const val FAILED = "failed"
    }
}
