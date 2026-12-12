package com.nibbl4.proxcell.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import com.nibbl4.proxcell.MainActivity
import com.nibbl4.proxcell.R
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.engine.RunLedger
import java.util.Date

/**
 * The persistent notification - **the only diagnostic surface** while the app is closed.
 *
 * ARCHITECTURE.md section 7 defines this app's job as "preventing silent failure": when the proxy
 * dies the laptop loses its internet but the user does not notice at once. Since `_ProxyCard`
 * cannot be looked at with the screen off, the notification carries the same diagnosis and
 * writes **which condition failed** - saying "not working" is not a diagnosis.
 *
 * The text logic is deliberately in the same order as the screen's `_ProxyCard._fault`: if there
 * is no listener the state of the cellular reference is irrelevant anyway.
 */
class NotificationFactory(private val context: Context) {

    private val manager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * Creates the three channels. Calling it again is harmless - `createNotificationChannel`
     * with the same id updates the existing channel.
     *
     * **Why three channels.** There are three different jobs and the user must be able to silence
     * each separately - but most of all they must be able to **not silence the death warning.**
     * In a single channel `IMPORTANCE_LOW` is right for the persistent notification and wrong for
     * "the tunnel dropped": a silent, no-heads-up death warning would be another disguise of
     * section 7's silent failure. The reverse is also true: making an indicator that stays for
     * hours `HIGH` pushes the user to turn the channel off entirely and takes the warning with it.
     */
    fun ensureChannels() {
        // Channels from before the badge was turned off: a channel's badge setting cannot be
        // changed once created, so they were replaced by new ids. Deleting an absent one is a no-op.
        OLD_CHANNELS.forEach(manager::deleteNotificationChannel)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "Proxy service",
                // No sound or vibration: this is an indicator, not a warning; it will stay for hours.
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "The persistent notification shown while the tunnel is up"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERT,
                "Tunnel dropped",
                // With sound and heads-up: if the user misses this the laptop is silently left
                // without internet and the state section 7 wants to prevent comes back.
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description =
                    "The warning given when the tunnel closes unexpectedly. " +
                        "If it is turned off, nothing is left to tell you the tunnel dropped."
                // No dot or count on the app icon: it looked like an unread message.
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NOTICE,
                "Automatic shutdown",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description =
                    "News about idle shutdown and the battery threshold. If it is turned off, why the tunnel " +
                        "closed is visible only on the app screen."
                setShowBadge(false)
            },
        )
    }

    /** Redraws the notification. The service uses this after `startForeground`. */
    fun notify(notification: Notification) = manager.notify(NOTIFICATION_ID, notification)

    /**
     * The persistent notification - **three facts and one button**: is it working, how many
     * devices are on it, how much data this session used, and Stop.
     *
     * Addresses and ports were dropped from it: they are needed once, while setting up the
     * laptop, and the app shows them; in a notification that stays for hours they were noise.
     * When something is wrong the text switches to **which** condition failed - "not working" is
     * not a diagnosis (section 7).
     *
     * @param state the last state from `StateRelay`; null if the service has not seen a publish yet.
     * @param sessionBytes the total bytes carried in this session.
     * @param notes lines added by the policy layers (battery level, approaching idle shutdown).
     *   They appear only when the notification is expanded: the collapsed line stays the same
     *   three facts, and the urgent version of each note already arrives as its own notification
     *   ([notice]). The text is produced by the policy, not here, so the thresholds live in one place.
     */
    fun build(
        state: Map<String, Any?>?,
        sessionBytes: Long?,
        notes: List<String> = emptyList(),
    ): Notification {
        val ready = isTunnelReady(state)
        val title = when {
            ready -> "Proxcell is on"
            state?.get(Channels.StateKey.STATUS) == Channels.Status.STARTING -> "Proxcell is starting"
            else -> "Proxcell is not working"
        }
        val summary = if (ready) usageLine(state, sessionBytes ?: 0L) else fault(state)
        val expanded = if (notes.isEmpty()) summary else summary + "\n" + notes.joinToString("\n")

        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(Notification.BigTextStyle().bigText(expanded))
            .setContentIntent(openApp())
            .addAction(stopAction())
            // So the user cannot swipe it away: while the service is up the notification should
            // stay up too, otherwise the answer to "is it running" is lost.
            //
            // **Not enough on its own.** Since Android 13 foreground service notifications can be
            // dismissed by swiping; `setOngoing` no longer prevents dismissal, it only pins the
            // notification in the ordering. Forbidding it is not possible - [dismissed] below exists
            // for this reason: it is put back the moment it is dismissed.
            .setOngoing(true)
            .setDeleteIntent(dismissed())
            // A timestamp gives the impression of an event notification; this is an indicator.
            .setShowWhen(false)
            // The device count changes during the session; re-posting must not buzz or flash.
            .setOnlyAlertOnce(true)
            .build()
    }

    /** "2 devices · 148 MB used" - the device count comes from the proxy layer (section 4.3). */
    private fun usageLine(state: Map<String, Any?>?, sessionBytes: Long): String {
        val devices = (state?.get(Channels.StateKey.CLIENT_COUNT) as? Int) ?: 0
        val who = when (devices) {
            0 -> "No device yet"
            1 -> "1 device"
            else -> "$devices devices"
        }
        return "$who · ${formatBytes(sessionBytes)} used"
    }

    /**
     * "Tunnel dropped" - the only visible output of death detection (section 7 defense layer 3).
     *
     * **An event notification, not an indicator.** The three flags are the opposite of the
     * persistent notification: `setOngoing(false)` (the user can dismiss it - this is news,
     * deleting it is not a loss of information), `setAutoCancel(true)` (it goes when tapped),
     * `setShowWhen(true)` (the timestamp is **meaningful** here; deliberately off in 4601).
     *
     * **There is deliberately no action button.** Putting Start on the notification would be a
     * one-tap form of the rejected "automatic revival" decision: the user may not be near the
     * phone at that moment and creating the group means turning the radio on. Tapping the body
     * opens the app, the decision is made there.
     */
    fun deathAlert(death: RunLedger.Death) {
        val clock = DateFormat.getTimeFormat(context)
        val at = death.lastAliveWall.takeIf { it > 0 }?.let { clock.format(Date(it)) }
        val text = when {
            death.rebooted ->
                "The hotspot closed because the phone restarted. Connected devices lost their internet."
            at != null ->
                "The hotspot closed around $at - connected devices lost their internet. " +
                    "Tap to open it again."
            // No heartbeat was ever written: the tunnel died before a minute passed.
            else ->
                "The hotspot closed unexpectedly - connected devices lost their internet. " +
                    "Tap to open it again."
        }
        val notification = Notification.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle("Proxcell - tunnel dropped")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setOngoing(false)
            .setAutoCancel(true)
            .setShowWhen(true)
            .build()
        manager.notify(ALERT_ID, notification)
    }

    /**
     * Idle/battery news - news, not an error.
     *
     * **A single id on purpose:** "will close within 2 minutes" and "closed because it was idle"
     * **replace** the same notification, two lines do not accumulate. In the notification shade the
     * user wants to read the latest state of an event, not its history.
     */
    fun notice(title: String, text: String) {
        val notification = Notification.Builder(context, CHANNEL_NOTICE)
            .setSmallIcon(R.drawable.ic_proxcell_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setOngoing(false)
            .setAutoCancel(true)
            .setShowWhen(true)
            .build()
        manager.notify(NOTICE_ID, notification)
    }

    /**
     * Removes the pending news - when traffic comes back or when a new session opens.
     *
     * Without it the "will close within 2 minutes" warning would hang in the notification shade
     * even after the shutdown was cancelled: false information, the opposite of diagnosis.
     */
    fun cancelNotice() = manager.cancel(NOTICE_ID)

    /** Removes a "tunnel dropped" warning once the hotspot is open again - it is no longer true. */
    fun cancelAlert() = manager.cancel(ALERT_ID)

    /** The same three conditions as the screen's `isTunnelReady`: group + listener + cellular. */
    private fun isTunnelReady(state: Map<String, Any?>?): Boolean {
        if (state == null) return false
        return state[Channels.StateKey.STATUS] == Channels.Status.ACTIVE &&
            state[Channels.StateKey.PROXY_STATUS] == Channels.ProxyStatus.LISTENING &&
            state[Channels.StateKey.CELLULAR_READY] == true
    }

    /**
     * **Which** of the three conditions failed.
     *
     * The order is identical to `_ProxyCard._fault`: with no group the proxy's state is
     * irrelevant, with no listener the cellular reference's state is irrelevant.
     */
    private fun fault(state: Map<String, Any?>?): String {
        if (state == null) return "The engine has not reported a state yet."
        return when (state[Channels.StateKey.STATUS]) {
            Channels.Status.IDLE -> "The group is off."
            Channels.Status.STARTING -> "The group is being created…"
            // Since Step 1b the message is **a complete human sentence** ("Wi-Fi is off. Once..."),
            // not the raw `reasonName`: prefixing "Could not create the group:" would be redundant.
            Channels.Status.FAILED ->
                state[Channels.StateKey.ERROR] as? String ?: "Could not create the group."
            else -> proxyFault(state)
        }
    }

    private fun proxyFault(state: Map<String, Any?>): String = when {
        state[Channels.StateKey.PROXY_STATUS] == Channels.ProxyStatus.FAILED ->
            "The listener could not be opened: ${state[Channels.StateKey.PROXY_ERROR] ?: "unknown error"}"

        state[Channels.StateKey.PROXY_STATUS] != Channels.ProxyStatus.LISTENING ->
            "The listener is not open yet."

        state[Channels.StateKey.CELLULAR_READY] != true -> {
            // The real job of cellularInterface is this line: it turns "the internet doesn't work"
            // into something readable without an adb cable (section 4.4).
            val iface = state[Channels.StateKey.CELLULAR_IFACE] as? String
            "No cellular network - outbound connections cannot be opened." +
                if (iface == null) "" else " Interface: $iface."
        }

        else -> "The group is not up."
    }

    /**
     * Notifies the service when the user swipes the notification (and on "Clear all").
     *
     * **Why it is needed.** The notification is the only diagnostic surface while the app is
     * closed (section 7). When it is deleted the fact that the tunnel is open is forgotten and
     * battery and data keep flowing silently - the symptom the user reported is exactly this. When
     * the service receives this Intent it puts the notification back at once, i.e. **deleting it
     * without stopping is not possible**; the only way to remove it is the "Stop" action.
     *
     * The service's minute tick also redrew the notification, so the come-back behavior
     * already existed; this Intent reduces the delay from a minute to zero.
     */
    private fun dismissed(): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_DISMISS,
        ProxyForegroundService.dismissIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Tapping the body: brings the app to the front. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * "Stop" - the way to shut down without opening the app.
     *
     * Also needed for measurement: bringing the app to the front to finish the screen-off round
     * would be breaking exactly the condition being measured.
     */
    private fun stopAction(): Notification.Action = Notification.Action.Builder(
        // A null icon is accepted too but behaves differently across versions; giving the
        // existing vector is free.
        Icon.createWithResource(context, R.drawable.ic_proxcell_notification),
        "Stop",
        PendingIntent.getService(
            context,
            REQUEST_STOP,
            ProxyForegroundService.stopIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
    ).build()

    /**
     * The Kotlin counterpart of `lib/shared/format.dart`. **Base 1000 on purpose:** this is the
     * base the carrier and the operating systems use in data quotas (1 GB = 10^9). It must show
     * the same number as the screen, otherwise the two surfaces contradict each other.
     */
    private fun formatBytes(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB", "TB")
        var value = bytes / 1000.0
        var unit = 0
        while (value >= 1000 && unit < units.size - 1) {
            value /= 1000
            unit++
        }
        return if (value < 10) "%.1f %s".format(value, units[unit])
        else "%.0f %s".format(value, units[unit])
    }

    companion object {
        /** The service uses the same id in `startForeground`. */
        const val NOTIFICATION_ID = 4601

        /** "Tunnel dropped" - does not pollute the foreground notification (4601 is not there at that moment anyway). */
        private const val ALERT_ID = 4602

        /** Idle/battery news - **a single id**, the latest state replaces the older one. */
        private const val NOTICE_ID = 4603

        private const val CHANNEL_SERVICE = "proxcell.service"
        private const val CHANNEL_ALERT = "proxcell.alert.v2"
        private const val CHANNEL_NOTICE = "proxcell.notice.v2"
        private val OLD_CHANNELS = listOf("proxcell.alert", "proxcell.notice")

        private const val REQUEST_OPEN = 1
        private const val REQUEST_STOP = 2
        private const val REQUEST_DISMISS = 3
    }
}
