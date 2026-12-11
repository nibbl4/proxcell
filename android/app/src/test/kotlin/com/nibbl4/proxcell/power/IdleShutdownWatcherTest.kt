package com.nibbl4.proxcell.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class IdleShutdownWatcherTest {

    private val minute = 60_000L
    private lateinit var watcher: IdleShutdownWatcher

    @Before
    fun setUp() {
        watcher = IdleShutdownWatcher().apply { reset(0L) }
    }

    @Test
    fun firstSampleOnlyTakesTheBaseline() {
        assertEquals(IdleDecision.None, watcher.sample(1_000, 20 * minute, 15))
    }

    @Test
    fun warnsTwoMinutesBeforeAndThenShutsDown() {
        watcher.sample(1_000, 0, 15)
        assertEquals(IdleDecision.None, watcher.sample(1_000, 12 * minute, 15))
        assertEquals(IdleDecision.Warn(2), watcher.sample(1_000, 13 * minute, 15))
        // The warning is given once.
        assertEquals(IdleDecision.None, watcher.sample(1_000, 14 * minute, 15))
        assertEquals(IdleDecision.Shutdown(15), watcher.sample(1_000, 15 * minute, 15))
    }

    @Test
    fun trafficAfterTheWarningClearsIt() {
        watcher.sample(1_000, 0, 15)
        watcher.sample(1_000, 13 * minute, 15)
        assertEquals(IdleDecision.Cleared, watcher.sample(2_000, 14 * minute, 15))
        // The quiet time starts again from the traffic, and so does the one-time warning.
        assertEquals(IdleDecision.None, watcher.sample(2_000, 26 * minute, 15))
        assertEquals(IdleDecision.Warn(2), watcher.sample(2_000, 27 * minute, 15))
        assertEquals(IdleDecision.Shutdown(15), watcher.sample(2_000, 29 * minute, 15))
    }

    @Test
    fun offNeverFiresAndDoesNotAccumulateSilence() {
        watcher.sample(1_000, 0, 0)
        assertEquals(IdleDecision.None, watcher.sample(1_000, 120 * minute, 0))
        // Turning it on later must not meet two hours of accumulated silence.
        assertEquals(IdleDecision.None, watcher.sample(1_000, 121 * minute, 15))
    }

    @Test
    fun pendingNoteRoundsUp() {
        watcher.sample(1_000, 0, 15)
        assertNull(watcher.pendingNote(15))
        watcher.sample(1_000, 13 * minute + 30_000, 15)
        assertEquals("No traffic - will close within 2 minutes", watcher.pendingNote(15))
        assertNull(watcher.pendingNote(0))
    }
}
