package com.nibbl4.proxcell.engine

import android.content.Context
import android.util.Log
import java.time.LocalDate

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

    /**
     * Per-day history, in its own prefs file: one key per day, so a commit rewrites only the
     * days that changed instead of a growing blob. Fed the same deltas as the totals.
     */
    private val historyPrefs = context.applicationContext
        .getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)

    private val history = UsageBuckets.fromStored(historyPrefs.all)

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
        // Attributed to the day it was observed on. Observation runs at least once a minute
        // while the tunnel is up, so at most a minute of traffic can land on the wrong side of midnight.
        history.add(LocalDate.now(), deltaUp, deltaDown)
        dirty = true
        val now = System.currentTimeMillis()
        if (now - lastCommit >= COMMIT_INTERVAL_MS) commit(now)
    }

    /** On stop and in `dispose`: the accumulated difference is written to disk. */
    @Synchronized
    fun flush() {
        if (dirty) commit(System.currentTimeMillis())
    }

    /** `[{day, up, down}]`, oldest first - the Usage tab. Includes what is not on disk yet. */
    @Synchronized
    fun history(): List<Map<String, Any?>> = history.list()

    /**
     * Deletes the day history. Separate from [reset] on purpose: resetting the running counter
     * (for example at the start of a billing period) must not erase the past months.
     */
    @Synchronized
    fun clearHistory() {
        history.clear()
        historyPrefs.edit().clear().apply()
        Log.i(TAG, "usage history cleared")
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
        val removed = history.prune(LocalDate.now(), HISTORY_DAYS)
        val changed = history.drainDirty()
        if (removed.isNotEmpty() || changed.isNotEmpty()) {
            historyPrefs.edit().apply {
                removed.forEach { remove(it) }
                changed.forEach { (day, value) -> putString(day, value) }
            }.apply()
        }
    }

    private companion object {
        const val PREFS = "proxcell"
        const val KEY_UP = "totalBytesUp"
        const val KEY_DOWN = "totalBytesDown"
        const val COMMIT_INTERVAL_MS = 60_000L
        const val HISTORY_PREFS = "proxcell_usage_history"

        /** A bit over a year: enough to compare a month with the same month last year. */
        const val HISTORY_DAYS = 400L
        const val TAG = "Proxcell"
    }
}
