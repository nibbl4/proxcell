package com.nibbl4.proxcell.service

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.nibbl4.proxcell.MainActivity
import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.engine.EngineHolder
import com.nibbl4.proxcell.engine.StateListener

/**
 * The Quick Settings tile: start and stop without opening the app.
 *
 * **A remote control, not a second owner.** It sends the same commands the screen does through
 * [ProxyServiceClient]; the engine's lifetime stays with [ProxyForegroundService] and the state is
 * read from `EngineHolder.relay` - the tile keeps no state of its own.
 *
 * **When it opens the app instead.** Starting needs `NEARBY_WIFI_DEVICES` (section 4.5) and a
 * permission dialog cannot be shown from the shade, so without it a tap opens the app, where the
 * primary button asks. The same fallback covers a refused background foreground-service start:
 * the tap itself is a user action, but the platform rules around tiles have moved between
 * versions, and a tap that silently did nothing would be the worst answer.
 *
 * No new permission: `BIND_QUICK_SETTINGS_TILE` is the permission the *system* must hold to bind it.
 */
class ProxyTileService : TileService() {

    private val main = Handler(Looper.getMainLooper())

    /** Kept in a field: `StateRelay.remove` works by equality (see `ProxyForegroundService`). */
    private val listener: StateListener = { state -> main.post { render(state) } }

    override fun onStartListening() {
        super.onStartListening()
        // `add` replays the last state, so the tile is right the moment the shade opens.
        EngineHolder.relay.add(listener)
        render(EngineHolder.relay.last)
    }

    override fun onStopListening() {
        EngineHolder.relay.remove(listener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val status = EngineHolder.relay.last?.get(Channels.StateKey.STATUS)
        val client = ProxyServiceClient(this)
        if (status == Channels.Status.ACTIVE || status == Channels.Status.STARTING) {
            client.stop()
            return
        }
        if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            openApp()
            return
        }
        try {
            client.start()
            // Shown at once; the real state follows through the relay within ~0.5 s.
            qsTile?.apply {
                state = Tile.STATE_ACTIVE
                subtitle = "Starting…"
                updateTile()
            }
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is an IllegalStateException.
            Log.w(TAG, "tile could not start the service from the background: ${e.message}")
            openApp()
        }
    }

    private fun render(state: Map<String, Any?>?) {
        val tile = qsTile ?: return
        val status = state?.get(Channels.StateKey.STATUS)
        val devices = (state?.get(Channels.StateKey.CLIENT_COUNT) as? Int) ?: 0
        when (status) {
            Channels.Status.ACTIVE -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = when (devices) {
                    0 -> "On"
                    1 -> "1 device"
                    else -> "$devices devices"
                }
            }
            Channels.Status.STARTING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Starting…"
            }
            Channels.Status.FAILED -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Not working"
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Off"
            }
        }
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val TAG = "Proxcell"

        /**
         * Asks the system to refresh the tile. Called when the service starts or stops, so a tile
         * that is not listening right now is correct the next time the shade opens.
         */
        fun refresh(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, ProxyTileService::class.java))
            }
        }
    }
}
