package com.nibbl4.proxcell.engine

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The engine's single sink, many listeners.
 *
 * **Why it exists (Stage 4 / Step 0).** [ProxcellEngine] writes to a single `(Map) -> Unit`
 * sink and until Stage 3 that sink was the Activity's `StateEventStreamer`. The engine now
 * outlives the Activity, so two places have to listen to the state at once:
 *
 * | Listener | Lifetime |
 * | --- | --- |
 * | Service - notification text | As long as the service is up |
 * | `StateEventStreamer` - Flutter screen | As long as the Activity is up |
 *
 * **It keeps the last state and pushes it to a new listener immediately.** When the Activity is
 * recreated (return from the background, hot restart) the listener starts from scratch; if the
 * last state is not stored the screen shows "off" while the group is up. `StateEventStreamer`
 * already solved the same problem in its own layer - the same rule is needed one layer down
 * too, because the engine now comes up before the Activity.
 *
 * It imports nothing from `io.flutter`: the rule ARCHITECTURE.md section 8 sets for the
 * `engine/` and `net/` packages.
 */
class StateRelay {

    /**
     * `CopyOnWriteArrayList`: publishing comes from any thread (selector, ConnectivityService,
     * main looper), while subscription changes come from the Activity/service lifecycle. One
     * of the two lists can change while the other is being read; the list is too small to be worth a lock.
     */
    private val listeners = CopyOnWriteArrayList<StateListener>()

    /** The most recently published state; the initial value of a new listener. */
    @Volatile
    var last: Map<String, Any?>? = null
        private set

    /**
     * Adds a listener and pushes the **last state to it immediately**.
     *
     * **Trap:** [remove] works by equality and `object::method` produces a new reference
     * every time it is written. The caller must keep the reference it passes in a field - if
     * written inline the subscription is never dropped and state keeps being pushed to a dead Activity.
     */
    fun add(listener: StateListener) {
        listeners += listener
        last?.let(listener)
    }

    fun remove(listener: StateListener) {
        listeners -= listener
    }

    /** The engine's sink. Can be called from any thread. */
    fun emit(state: Map<String, Any?>) {
        last = state
        // One listener blowing up must not silently silence the other: the state stream is
        // this app's only diagnostic surface (section 7).
        listeners.forEach { runCatching { it(state) } }
    }
}

/** For readability: the signature appears in three places (relay, service, Activity). */
typealias StateListener = (Map<String, Any?>) -> Unit
