package com.nibbl4.proxcell.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class Socks5HandshakeTest {

    private fun buf(vararg bytes: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() })

    private fun greeted(): Socks5Handshake = Socks5Handshake().also {
        val step = it.feed(buf(0x05, 0x01, 0x00))
        assertTrue(step is ProxyHandshake.Step.Write)
        assertArrayEquals(byteArrayOf(0x05, 0x00), (step as ProxyHandshake.Step.Write).bytes)
    }

    @Test
    fun domainConnectIsReady() {
        val host = "example.com".toByteArray()
        val request = intArrayOf(0x05, 0x01, 0x00, 0x03, host.size) +
            host.map { it.toInt() }.toIntArray() + intArrayOf(0x01, 0xBB)
        val step = greeted().feed(buf(*request))
        val target = (step as ProxyHandshake.Step.Ready).target
        assertEquals("example.com", target.host)
        assertNull(target.literal)
        assertEquals(443, target.port)
    }

    @Test
    fun ipv4ConnectCarriesALiteral() {
        val step = greeted().feed(buf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x00, 0x50))
        val target = (step as ProxyHandshake.Step.Ready).target
        assertNull(target.host)
        assertEquals("1.1.1.1", target.literal?.hostAddress)
        assertEquals(80, target.port)
    }

    @Test
    fun partialInputAsksForMoreAndRewinds() {
        val handshake = greeted()
        val partial = buf(0x05, 0x01, 0x00, 0x03, 11, 'e'.code)
        assertEquals(ProxyHandshake.Step.NeedMore, handshake.feed(partial))
        assertEquals(0, partial.position())
    }

    @Test
    fun noAuthNotOfferedIsRejectedWithFF() {
        val step = Socks5Handshake().feed(buf(0x05, 0x01, 0x02))
        val reject = step as ProxyHandshake.Step.Reject
        assertEquals(Rep.SILENT, reject.rep)
        assertArrayEquals(byteArrayOf(0x05, 0xFF.toByte()), reject.preface)
    }

    @Test
    fun udpAssociateIsNotSupported() {
        val step = greeted().feed(buf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        assertEquals(Rep.COMMAND_NOT_SUPPORTED, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun unknownAddressTypeIsRejected() {
        val step = greeted().feed(buf(0x05, 0x01, 0x00, 0x09, 0, 0))
        assertEquals(Rep.ADDRESS_NOT_SUPPORTED, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun portZeroIsRejected() {
        val step = greeted().feed(buf(0x05, 0x01, 0x00, 0x01, 1, 2, 3, 4, 0, 0))
        assertEquals(Rep.GENERAL_FAILURE, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun httpOnTheSocksPortIsRejectedSilently() {
        val step = Socks5Handshake().feed(ByteBuffer.wrap("GET / HTTP/1.1\r\n".toByteArray()))
        assertEquals(Rep.SILENT, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun replyIsTenBytes() {
        val reply = Socks5Handshake().reply(Rep.HOST_UNREACHABLE)
        assertEquals(10, reply.size)
        assertEquals(Rep.HOST_UNREACHABLE.toByte(), reply[1])
    }
}
