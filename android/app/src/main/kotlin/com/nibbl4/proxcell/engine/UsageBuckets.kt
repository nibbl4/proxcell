package com.nibbl4.proxcell.engine

import java.time.LocalDate
import java.util.TreeMap

/**
 * Bytes carried per local calendar day - the data behind the Usage tab.
 *
 * **Pure on purpose:** no Android API, so the bucketing, pruning and encoding are unit tested
 * on the JVM. [UsageStore] owns persistence and feeds this the same deltas it adds to the totals,
 * so the day buckets and the persistent total cannot drift apart.
 *
 * Monthly totals are not stored: they are a sum over days and the Flutter side derives them.
 */
class UsageBuckets {

    /** ISO day (`2026-12-12`) -> [up, down]. Sorted, so listing needs no extra work. */
    private val days = TreeMap<String, LongArray>()

    /** Days changed since the last [drainDirty] - only those are written back. */
    private val dirty = HashSet<String>()

    fun add(day: LocalDate, up: Long, down: Long) {
        if (up <= 0 && down <= 0) return
        val key = day.toString()
        val bucket = days.getOrPut(key) { LongArray(2) }
        if (up > 0) bucket[0] += up
        if (down > 0) bucket[1] += down
        dirty += key
    }

    /**
     * Forgets days older than [keepDays] before [today].
     *
     * @return the removed keys, so the store can delete them from disk.
     */
    fun prune(today: LocalDate, keepDays: Long): List<String> {
        val oldest = today.minusDays(keepDays - 1).toString()
        // ISO dates sort lexicographically in date order, so the head map is "everything older".
        val removed = days.headMap(oldest).keys.toList()
        removed.forEach {
            days.remove(it)
            dirty.remove(it)
        }
        return removed
    }

    /** The changed days, encoded for storage; clears the dirty set. */
    fun drainDirty(): Map<String, String> {
        val out = dirty.mapNotNull { key -> days[key]?.let { key to encode(it[0], it[1]) } }.toMap()
        dirty.clear()
        return out
    }

    fun clear() {
        days.clear()
        dirty.clear()
    }

    /** Oldest first: `[{day, up, down}]`. */
    fun list(): List<Map<String, Any?>> = days.map { (day, bytes) ->
        mapOf(KEY_DAY to day, KEY_UP to bytes[0], KEY_DOWN to bytes[1])
    }

    fun bytesOn(day: LocalDate): Pair<Long, Long> =
        days[day.toString()]?.let { it[0] to it[1] } ?: (0L to 0L)

    companion object {
        const val KEY_DAY = "day"
        const val KEY_UP = "up"
        const val KEY_DOWN = "down"

        fun encode(up: Long, down: Long): String = "$up,$down"

        /** @return null for anything that is not `"<long>,<long>"` or not keyed by an ISO day. */
        fun decode(day: String, value: Any?): Pair<Long, Long>? {
            if (runCatching { LocalDate.parse(day) }.isFailure) return null
            val parts = (value as? String)?.split(',') ?: return null
            if (parts.size != 2) return null
            val up = parts[0].toLongOrNull() ?: return null
            val down = parts[1].toLongOrNull() ?: return null
            return up to down
        }

        /** Rebuilds the buckets from storage; unreadable entries are skipped, not fatal. */
        fun fromStored(entries: Map<String, *>): UsageBuckets = UsageBuckets().apply {
            for ((day, value) in entries) {
                val (up, down) = decode(day, value) ?: continue
                days[day] = longArrayOf(up, down)
            }
        }
    }
}
