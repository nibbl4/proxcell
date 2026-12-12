package com.nibbl4.proxcell.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.nibbl4.proxcell.bridge.GroupController
import com.nibbl4.proxcell.engine.EngineHolder

/**
 * The bridge's new counterpart: carries commands to the service and queries to the engine.
 *
 * `ControlChannelHandler` was written against the [GroupController] interface and does not know
 * who stands behind it - `FakeGroupController` in Stage 1, `ProxcellEngine` directly in Stages
 * 2-3, now this class. **The Dart side did not change.**
 *
 * **Why the split is like this:**
 *
 * | Call | Where to | Why |
 * | --- | --- | --- |
 * | [start] | Intent to the service | The engine must start only **after** the process has been taken to the foreground; only the service can give that guarantee |
 * | [stop] | Directly to the engine + stop the service | So that stopping does not depend on Intent delivery: the group must come down even if the service is dead/frozen |
 * | [currentState] and other queries | Directly to the engine, synchronous | `MethodChannel` waits for the answer; the `bindService` path would have stayed unanswered in the first frame |
 */
class ProxyServiceClient(private val context: Context) : GroupController {

    override fun start() {
        // startForegroundService: the service calls `startForeground` at once in its own
        // onStartCommand. Since the user pressed from a visible screen we do not fall under the
        // background start restriction.
        ContextCompat.startForegroundService(context, ProxyForegroundService.startIntent(context))
    }

    override fun stop() {
        // The order is deliberate: the engine stops first (the group comes down, the last
        // difference is written to disk, Idle is published), then the service closes. In the
        // reverse case stopping would depend on the service processing the Intent.
        EngineHolder.peek()?.stop()
        context.stopService(Intent(context, ProxyForegroundService::class.java))
    }

    override fun currentState(): Map<String, Any?> = EngineHolder.of(context).currentState()

    override fun settings(): Map<String, Any?> = EngineHolder.of(context).settings()

    override fun saveSettings(groupName: String, passphrase: String, band: String?) =
        EngineHolder.of(context).saveSettings(groupName, passphrase, band)

    override fun powerSettings(): Map<String, Any?> = EngineHolder.of(context).powerSettings()

    override fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int) =
        EngineHolder.of(context).savePowerSettings(idleMinutes, warnPercent, stopPercent)

    override fun resetUsage() = EngineHolder.of(context).resetUsage()

    override fun usageHistory(): List<Map<String, Any?>> = EngineHolder.of(context).usageHistory()

    override fun clearUsageHistory() = EngineHolder.of(context).clearUsageHistory()

    override fun blockClient(ip: String) = EngineHolder.of(context).blockClient(ip)

    override fun unblockClient(ip: String) = EngineHolder.of(context).unblockClient(ip)

    override fun renameClient(ip: String, name: String) =
        EngineHolder.of(context).renameClient(ip, name)

    override fun scanDevices() = EngineHolder.of(context).scanDevices()

    override fun forgetClient(ip: String) = EngineHolder.of(context).forgetClient(ip)

    /**
     * **Deliberately empty - this line is the essence of this step.**
     *
     * `MainActivity.onDestroy` used to tear the engine down from here, so the group and the proxy
     * went when the screen closed. The engine's lifetime now belongs to the service: the Activity
     * dying does not touch the tunnel. The only thing that belongs to the Activity is the state
     * subscription and `MainActivity` drops that from `StateRelay` itself.
     */
    override fun dispose() = Unit
}
