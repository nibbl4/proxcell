package com.nibbl4.proxcell.engine

import android.content.Context

/**
 * The process's single engine and its state relay.
 *
 * **Why a singleton (Stage 4 / Step 0).** Until Stage 3 the engine was created inside
 * `MainActivity` and torn down in `onDestroy` - so it lived tied to the Activity. Android 16
 * freezes a backgrounded process, `accept()` stops, the laptop silently loses its
 * internet. The engine's lifetime was cut loose from the Activity.
 *
 * **The service owns the lifetime, this is the object's address.** `ProxyForegroundService`
 * starts and stops the engine (`start`/`stop` pass only through it, see `ProxyServiceClient`);
 * this `object` answers "where is that engine". The alternative was `bindService` + `Binder`:
 * the textbook solution, but `getState`/`getSettings` stay unanswered until the bind
 * completes, while the screen pulls both in its first frame. A singleton removes that race
 * entirely and brings no change to the Dart side.
 *
 * **Construction is cheap and side-effect free** - so there is no harm in building it lazily
 * from the `getState` path (verified by reading, not assumed):
 *
 * - `GroupSettings` + `UsageStore`: only read `SharedPreferences`.
 * - `P2pGroupManager` constructor: takes a `WifiP2pManager` reference, **registers no receiver**
 *   and opens no channel - both happen in `start()`.
 * - `CellularBinder` constructor: files no `requestNetwork`.
 *
 * `applicationContext` is held: it leaks no Activity and the engine outlives it.
 */
object EngineHolder {

    /** The engine's single sink; its listeners are the service and (if any) the Activity. */
    val relay = StateRelay()

    @Volatile
    private var instance: ProxcellEngine? = null

    /**
     * Returns the engine, building it if absent.
     *
     * `@Synchronized`: it can be called from two places at once - the bridge (main thread)
     * and the service's `onStartCommand`. Building two engines would mean two P2P managers and
     * two `UsageStore`s; the persistent counter would count twice at that point.
     */
    @Synchronized
    fun of(context: Context): ProxcellEngine =
        instance ?: ProxcellEngine(context.applicationContext, relay::emit)
            .also { instance = it }

    /** Returns the engine if built, **does not build it**. The stop paths need this. */
    fun peek(): ProxcellEngine? = instance
}
