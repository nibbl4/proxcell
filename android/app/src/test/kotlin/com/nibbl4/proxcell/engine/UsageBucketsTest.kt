package com.nibbl4.proxcell.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UsageBucketsTest {

    private val today = LocalDate.of(2026, 12, 12)

    @Test
    fun deltasAccumulatePerDay() {
        val buckets = UsageBuckets()
        buckets.add(today, 100, 1_000)
        buckets.add(today, 50, 0)
        buckets.add(today.minusDays(1), 1, 2)
        assertEquals(150L to 1_000L, buckets.bytesOn(today))
        val list = buckets.list()
        assertEquals("2026-12-11", list.first()[UsageBuckets.KEY_DAY])
        assertEquals("2026-12-12", list.last()[UsageBuckets.KEY_DAY])
    }

    @Test
    fun emptyAndNegativeDeltasAreIgnored() {
        val buckets = UsageBuckets()
        buckets.add(today, 0, 0)
        buckets.add(today, -5, -5)
        assertTrue(buckets.list().isEmpty())
        assertTrue(buckets.drainDirty().isEmpty())
    }

    @Test
    fun onlyChangedDaysAreDrained() {
        val buckets = UsageBuckets()
        buckets.add(today, 1, 2)
        assertEquals(mapOf("2026-12-12" to "1,2"), buckets.drainDirty())
        assertTrue(buckets.drainDirty().isEmpty())
        buckets.add(today, 1, 0)
        assertEquals(mapOf("2026-12-12" to "2,2"), buckets.drainDirty())
    }

    @Test
    fun pruneKeepsExactlyTheWindow() {
        val buckets = UsageBuckets()
        buckets.add(today.minusDays(400), 1, 1)
        buckets.add(today.minusDays(399), 1, 1)
        buckets.add(today, 1, 1)
        val removed = buckets.prune(today, 400)
        assertEquals(listOf(today.minusDays(400).toString()), removed)
        assertEquals(2, buckets.list().size)
    }

    @Test
    fun storedEntriesRoundTripAndJunkIsSkipped() {
        val restored = UsageBuckets.fromStored(
            mapOf(
                "2026-12-01" to "10,20",
                "not-a-day" to "1,1",
                "2026-12-02" to "garbage",
                "2026-12-03" to 5,
            ),
        )
        assertEquals(1, restored.list().size)
        assertEquals(10L to 20L, restored.bytesOn(LocalDate.of(2026, 12, 1)))
        assertNull(UsageBuckets.decode("2026-12-01", "1,2,3"))
    }
}
