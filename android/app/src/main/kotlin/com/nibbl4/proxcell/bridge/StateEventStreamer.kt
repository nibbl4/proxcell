package com.nibbl4.proxcell.bridge

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel

/**
 * The state stream's exit gate to Flutter - the upward direction of the bridge (section 3).
 *
 * It gets two things right from the start:
 *
 * 1. **Main thread.** An `EventSink` can only be fed from the main thread. In Stage 1
 *    state already comes from P2P callbacks on the main looper, but in Stage 3 it will
 *    flow from the selector thread. The posting lives here from the beginning so it is
 *    not patched in later.
 * 2. **Keeping the last state.** When the Flutter engine reconnects (hot restart,
 *    return from the background) the listener starts from scratch. If the last state is
 *    not stored the screen shows "idle" while the group is up.
 */
class StateEventStreamer : EventChannel.StreamHandler {

    private val main = Handler(Looper.getMainLooper())

    private var sink: EventChannel.EventSink? = null

    @Volatile
    private var last: Map<String, Any?>? = null

    override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
        sink = events
        // So that a new listener does not start from scratch.
        last?.let { events?.success(it) }
    }

    override fun onCancel(arguments: Any?) {
        sink = null
    }

    /** Can be called from any thread. */
    fun emit(state: Map<String, Any?>) {
        last = state
        main.post { sink?.success(state) }
    }
}
