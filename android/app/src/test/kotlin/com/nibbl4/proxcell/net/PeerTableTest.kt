package com.nibbl4.proxcell.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerTableTest {

    private var changes = 0
    private val table = PeerTable(onDevicesChanged = { changes++ })

    @Test
    fun aNewDeviceIsCountedAndAnnouncedOnce() {
        val peer = table.opened("192.168.49.10", now = 0)
        table.opened("192.168.49.10", now = 1)
        assertEquals(1, table.connectedCount(now = 2))
        assertEquals(1, changes)
        assertEquals(2, peer.live.get())
    }

    @Test
    fun aQuietDeviceStillCountsForFiveMinutes() {
        val peer = table.opened("192.168.49.10", now = 0)
        table.closed(peer, now = 1_000)
        assertEquals(1, table.connectedCount(now = 1_000 + PeerTable.RECENT_MS - 1))
        assertEquals(0, table.connectedCount(now = 1_000 + PeerTable.RECENT_MS))
    }

    @Test
    fun comingBackAfterGoingQuietIsAnnouncedAgain() {
        val peer = table.opened("192.168.49.10", now = 0)
        table.closed(peer, now = 0)
        table.opened("192.168.49.10", now = PeerTable.RECENT_MS + 1)
        assertEquals(2, changes)
    }

    @Test
    fun blockedDevicesAreListedButNotCounted() {
        table.opened("192.168.49.10", now = 0)
        assertTrue(table.block("192.168.49.10"))
        assertFalse(table.block("192.168.49.10"))
        assertTrue(table.isBlocked("192.168.49.10"))
        assertEquals(0, table.connectedCount(now = 1))
        val row = table.snapshot(now = 1).single()
        assertEquals(true, row[PeerTable.KEY_BLOCKED])
        assertTrue(table.unblock("192.168.49.10"))
        assertEquals(1, table.connectedCount(now = 1))
    }

    @Test
    fun snapshotIsNewestFirstWithBytes() {
        val old = table.opened("192.168.49.10", now = 0)
        old.bytesDown.addAndGet(500)
        table.opened("192.168.49.11", now = 10)
        val rows = table.snapshot(now = 20)
        assertEquals("192.168.49.11", rows[0][PeerTable.KEY_IP])
        assertEquals(500L, rows[1][PeerTable.KEY_DOWN])
    }

    @Test
    fun clearForgetsDevicesAndBlocks() {
        table.opened("192.168.49.10", now = 0)
        table.block("192.168.49.10")
        table.clear()
        assertFalse(table.isBlocked("192.168.49.10"))
        assertTrue(table.snapshot().isEmpty())
    }

    @Test
    fun forgetKeepsConnectedAndBlockedDevices() {
        val here = table.opened("192.168.49.10", now = 0)
        assertFalse(table.forget("192.168.49.10", now = 1))
        table.closed(here, now = 1)
        assertFalse(table.forget("192.168.49.10", now = 2)) // still "recent"
        assertTrue(table.forget("192.168.49.10", now = 1 + PeerTable.RECENT_MS))
        assertTrue(table.snapshot().isEmpty())

        val blocked = table.opened("192.168.49.11", now = 0)
        table.closed(blocked, now = 0)
        table.block("192.168.49.11")
        assertFalse(table.forget("192.168.49.11", now = PeerTable.RECENT_MS * 2))
    }

    @Test
    fun aDeviceOnlyAScanSawIsListedButNotCounted() {
        val table = PeerTable()
        table.seenOnLan("192.168.49.20", now = 0)

        val row = table.snapshot(now = 1_000).single()
        assertEquals(true, row[PeerTable.KEY_CONNECTED])
        assertEquals(false, row[PeerTable.KEY_USES_PROXY])
        assertEquals(0, table.connectedCount(now = 1_000))

        val gone = table.snapshot(now = PeerTable.LAN_RECENT_MS).single()
        assertEquals(false, gone[PeerTable.KEY_CONNECTED])
    }

    @Test
    fun aScannedDeviceThatStartsUsingTheProxyIsAnnounced() {
        var announced = 0
        val table = PeerTable(onDevicesChanged = { announced++ })
        table.seenOnLan("192.168.49.21", now = 0)
        table.opened("192.168.49.21", now = 1)

        assertEquals(1, announced)
        assertEquals(1, table.connectedCount(now = 2))
    }
}
