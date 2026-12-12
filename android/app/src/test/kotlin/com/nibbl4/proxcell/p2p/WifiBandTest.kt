package com.nibbl4.proxcell.p2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiBandTest {

    @Test
    fun labelsComeFromTheFrequency() {
        assertEquals("2.4 GHz · ch 6", WifiBand.label(2437))
        assertEquals("5 GHz · ch 149", WifiBand.label(5745))
        assertNull(WifiBand.label(0))
    }

    @Test
    fun anUnknownKeyFallsBackTo5GHz() {
        assertEquals(WifiBand.GHZ_5, WifiBand.parse(null))
        assertEquals(WifiBand.GHZ_2, WifiBand.parse("2.4"))
    }
}
