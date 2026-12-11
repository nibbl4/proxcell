package com.nibbl4.proxcell

import com.nibbl4.proxcell.bridge.Channels
import com.nibbl4.proxcell.bridge.ControlChannelHandler
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.bridge.StateEventStreamer
import com.nibbl4.proxcell.bridge.UiPrefs
import com.nibbl4.proxcell.engine.EngineHolder
import com.nibbl4.proxcell.engine.StateListener
import com.nibbl4.proxcell.permission.BatteryExemption
import com.nibbl4.proxcell.permission.NearbyWifiPermission
import com.nibbl4.proxcell.permission.SystemScreens
import com.nibbl4.proxcell.service.DeathWatch
import com.nibbl4.proxcell.service.ProxyServiceClient
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

/**
 * Where the bridge is wired up. No logic here, only wiring.
 *
 * **Changed in Stage 4 / Step 0:** the engine is no longer created or torn down here.
 * Its lifetime is owned by `ProxyForegroundService`, its address by `EngineHolder`; this
 * Activity only connects two wires - the command channel ([ProxyServiceClient]) and the
 * state subscription.
 *
 * `onDestroy` used to `dispose()` the engine, i.e. **the tunnel dropped when the screen
 * closed.** That one line was the root cause of the symptom seen in real use.
 */
class MainActivity : FlutterActivity() {

    private val streamer = StateEventStreamer()

    /**
     * The state subscription is **kept in a field.**
     *
     * `StateRelay.remove` works by equality and `streamer::emit` produces a new
     * reference every time it is written: if passed inline, the subscription is not
     * dropped in `onDestroy` and the relay keeps pushing state into the sink of a dead
     * Activity.
     */
    private val stateListener: StateListener = streamer::emit

    private var controller: GroupController? = null

    private val permissions by lazy { NearbyWifiPermission(this) }

    /** The system screens of section 7 defense layer 2 - bound to the Activity like permissions. */
    private val setup by lazy { BatteryExemption(this) }

    /** Fix buttons of the error cards (Wi-Fi / internet panel). */
    private val screens by lazy { SystemScreens(this) }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // If the previous session did not shut down cleanly, the user is told here - in
        // practice the **most frequent** detection path (Stage 4 / Step 2). When the
        // process dies the foreground notification goes too, so opening the app is the
        // only diagnostic gesture the user has at that moment. Runs once per process;
        // `DeathWatch` keeps its own gate, so the warning is not repeated when the
        // Activity is recreated.
        DeathWatch.reportIfDied(applicationContext, notify = true)

        val messenger = flutterEngine.dartExecutor.binaryMessenger

        // Application context: commands go from the Activity to a longer-lived service.
        val controller = ProxyServiceClient(applicationContext)
        this.controller = controller

        // If the engine is already running (service up, Activity just opened) the relay
        // pushes the last state to this subscription immediately - the screen does not
        // show "off" and then correct itself.
        EngineHolder.relay.add(stateListener)

        MethodChannel(messenger, Channels.CONTROL)
            .setMethodCallHandler(
                ControlChannelHandler(controller, permissions, setup, screens, UiPrefs(applicationContext)),
            )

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

    /**
     * **The engine is not torn down.** The only thing that drops is this Activity's state
     * subscription; the group, the listener and the open tunnels belong to the service and keep living.
     */
    override fun onDestroy() {
        EngineHolder.relay.remove(stateListener)
        controller?.dispose()
        controller = null
        super.onDestroy()
    }
}
