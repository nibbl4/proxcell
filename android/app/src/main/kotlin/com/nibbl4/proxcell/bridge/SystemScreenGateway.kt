package com.nibbl4.proxcell.bridge

/**
 * The system screens opened by the **fix buttons** on the error cards.
 *
 * Same pattern as [PermissionGateway] and [SetupGateway]: *opening* the screen is tied to
 * the Activity, the decision belongs to the UI. [ControlChannelHandler] sees no Android API.
 *
 * **Why a separate port.** `SetupGateway` holds the screens of the setup steps (section 7
 * defense layer 2); the ones here are the fix at the moment of an error - with Wi-Fi off
 * the group cannot be created, with no cellular data the tunnel is useless. The two are
 * opened at different moments and for different reasons; merging them into one interface
 * would make both names wrong.
 */
interface SystemScreenGateway {

    /**
     * Opens the Wi-Fi panel - `Settings.Panel.ACTION_WIFI`.
     *
     * **The panel is deliberate:** a floating surface, the user does not leave the app and
     * turns Wi-Fi on right there. The app cannot turn the radio on (`setWifiEnabled` has
     * been a no-op for apps since Android 10), so the only right thing to do is lead to the screen.
     */
    fun openWifiPanel()

    /**
     * Opens the internet panel - `Settings.Panel.ACTION_INTERNET_CONNECTIVITY`.
     *
     * The cellular data switch and the signal state are visible here. Whether it is "data
     * off" or "no signal" cannot be read reliably by the app without extra permissions; the
     * user sees it at a glance on this screen.
     */
    fun openInternetPanel()
}
