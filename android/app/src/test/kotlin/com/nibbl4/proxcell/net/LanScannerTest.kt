package com.nibbl4.proxcell.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LanScannerTest {

    @Test
    fun theSubnetWithoutThePhoneItself() {
        val hosts = LanScanner.hostsOf("192.168.49.1")

        assertEquals(253, hosts.size)
        assertFalse("192.168.49.1" in hosts)
        assertEquals("192.168.49.2", hosts.first())
    }
}
