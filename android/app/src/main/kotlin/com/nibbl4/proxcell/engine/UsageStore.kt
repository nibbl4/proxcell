package com.nibbl4.proxcell.engine

import android.content.Context
import android.util.Log

/**
 * The **persistent** total of carried bytes.
 *
 * `TrafficCounters` is tied to the proxy object: `ensureProxy()` builds a new server when the
 * group address changes and the counters reset, and when the app is killed everything goes
 * too. Yet the question asked is "how much data have I burned so far" - so the value has to
 * outlive the proxy, the group and the process.
 *
 * **How it works.** The proxy counters are monotonically increasing; this class stores the
 * last value it saw ([baseUp]/[baseDown]) and accumulates only the **difference**. When the
 * proxy changes, [onProxyReplaced] resets the baseline, otherwise the difference would go
 * negative and the total would run backwards.
 *
 * **Disk writes are rare** ([COMMIT_INTERVAL_MS]): section 7 assumes this app can be killed,
 * so writing only at shutdown is unacceptable (session data is lost on death); but writing
 * to disk on a `getState` call every 2 seconds is needless I/O too. Intermediate values
 * live in RAM, are committed once a minute, and forcibly on stop.
 */
class UsageStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile
    var totalUp: Long = prefs.getLong(KEY_UP, 0L)
        private set

    @Volatile
    var totalDown: Long = prefs.getLong(KEY_DOWN, 0L)
        private set

    /** Bytes carried since this `start()` - the "this session" row on screen. */
    @Volatile
    var sessionUp: Long = 0L
        private set

    @Volatile
    var sessionDown: Long = 0L
        private set

    private var baseUp = 0L
    private var baseDown = 0L
    private var lastCommit = 0L
    private var dirty = false

    /** Start was pressed: the session counter starts from zero, the persistent total is kept. */
    fun startSession() {
        sessionUp = 0L
        sessionDown = 0L
        onProxyReplaced()
    }

    /** A new proxy object was built: it counts the counters from zero. */
    fun onProxyReplaced() {
        baseUp = 0L
        baseDown = 0L
    }

    /**
     * The current value of the proxy counters. Adds the difference to the totals.
     *
     * Called from the `getState` path (2 s) and before the proxy shuts down; the two are not
     * on the same thread, hence `synchronized` - the difference computation is read+write.
     */
    @Synchronized
    fun observe(proxyUp: Long, proxyDown: Long) {
        val deltaUp = proxyUp - baseUp
        val deltaDown = proxyDown - baseDown
        if (deltaUp <= 0 && deltaDown <= 0) return
        baseUp = proxyUp
        baseDown = proxyDown
        if (deltaUp > 0) {
            totalUp += deltaUp
            sessionUp += deltaUp
        }
        if (deltaDown > 0) {
            totalDown += deltaDown
            sessionDown += deltaDown
        }
        dirty = true
        val now = System.currentTimeMillis()
        if (now - lastCommit >= COMMIT_INTERVAL_MS) commit(now)
    }

    /** On stop and in `dispose`: the accumulated difference is written to disk. */
    @Synchronized
    fun flush() {
        if (dirty) commit(System.currentTimeMillis())
    }

    @Synchronized
    fun reset() {
        totalUp = 0L
        totalDown = 0L
        sessionUp = 0L
        sessionDown = 0L
        onProxyReplaced()
        dirty = false
        lastCommit = System.currentTimeMillis()
        prefs.edit().putLong(KEY_UP, 0L).putLong(KEY_DOWN, 0L).apply()
        Log.i(TAG, "data counter reset")
    }

    private fun commit(now: Long) {
        lastCommit = now
        dirty = false
        prefs.edit().putLong(KEY_UP, totalUp).putLong(KEY_DOWN, totalDown).apply()
    }

    private companion object {
        const val PREFS = "proxcell"
        const val KEY_UP = "totalBytesUp"
        const val KEY_DOWN = "totalBytesDown"
        const val COMMIT_INTERVAL_MS = 60_000L
        const val TAG = "Proxcell"
    }
}
