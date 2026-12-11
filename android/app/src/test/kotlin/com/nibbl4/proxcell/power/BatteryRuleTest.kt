package com.nibbl4.proxcell.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryRuleTest {

    private val rule = BatteryRule()

    private fun decide(level: Int, plugged: Boolean = false) = rule.decide(level, plugged, 20, 10)

    @Test
    fun unreadableLevelDecidesNothing() {
        assertEquals(BatteryDecision.None, decide(BatteryRule.UNKNOWN))
        assertEquals(BatteryRule.UNKNOWN, rule.level)
    }

    @Test
    fun warnsOnceThenShutsDown() {
        assertEquals(BatteryDecision.None, decide(50))
        assertEquals(BatteryDecision.Warn(20, false), decide(20))
        assertEquals(BatteryDecision.None, decide(19))
        assertEquals(BatteryDecision.Shutdown(10, false), decide(10))
    }

    @Test
    fun warningReArmsOnlyAboveTheHysteresis() {
        decide(20)
        assertEquals(BatteryDecision.None, decide(21))
        assertEquals(BatteryDecision.None, decide(22))
        assertEquals(BatteryDecision.Cleared, decide(23))
        assertEquals(BatteryDecision.Warn(20, false), decide(20))
    }

    @Test
    fun chargingSuspendsTheRuleUntilTheWindowShowsADrop() {
        // Plugged in at 9%: the charger is believed while the window fills.
        repeat(BatteryRule.WINDOW - 1) {
            assertEquals(BatteryDecision.None, decide(9, plugged = true))
            assertTrue(rule.suspended)
        }
        // Window full and flat: still suspended.
        assertEquals(BatteryDecision.None, decide(9, plugged = true))
        assertTrue(rule.suspended)
        // Charging but dropping below the window's first sample: the rule is back on.
        assertEquals(BatteryDecision.Shutdown(8, true), decide(8, plugged = true))
        assertFalse(rule.suspended)
    }

    @Test
    fun pluggingInClearsAPendingWarning() {
        decide(18)
        assertEquals(BatteryDecision.Cleared, decide(18, plugged = true))
    }

    @Test
    fun zeroThresholdsAreOff() {
        assertEquals(BatteryDecision.None, rule.decide(5, false, 0, 0))
    }
}
