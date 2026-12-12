package com.nibbl4.proxcell.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/**
 * Hostname inputs only: numeric hosts go through android.net.InetAddresses, which is a stub on
 * the JVM (see testOptions in build.gradle.kts).
 */
class HttpProxyHandshakeTest {

    private fun feed(text: String, handshake: HttpProxyHandshake = HttpProxyHandshake()) =
        handshake.feed(ByteBuffer.wrap(text.toByteArray(Charsets.ISO_8859_1)))

    @Test
    fun connectIsATunnel() {
        val handshake = HttpProxyHandshake()
        val step = feed("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n", handshake)
        val target = (step as ProxyHandshake.Step.Ready).target
        assertEquals("example.com", target.host)
        assertEquals(443, target.port)
        assertTrue(String(handshake.replySuccess()).startsWith("HTTP/1.1 200"))
        assertEquals(0, handshake.upstreamPrefix().size)
    }

    @Test
    fun connectWithoutAPortIsRejected() {
        val step = feed("CONNECT example.com HTTP/1.1\r\n\r\n")
        assertEquals(Rep.ADDRESS_NOT_SUPPORTED, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun bracketedIpv6HostIsSplitCorrectly() {
        val step = feed("CONNECT [example]:8443 HTTP/1.1\r\n\r\n")
        val target = (step as ProxyHandshake.Step.Ready).target
        assertEquals(8443, target.port)
    }

    @Test
    fun absoluteFormIsRewrittenToOriginForm() {
        val handshake = HttpProxyHandshake()
        val step = feed(
            "GET http://example.com/a/b?c=1 HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Proxy-Connection: keep-alive\r\n" +
                "Accept: */*\r\n\r\n",
            handshake,
        )
        val target = (step as ProxyHandshake.Step.Ready).target
        assertEquals("example.com", target.host)
        assertEquals(80, target.port)
        val head = String(handshake.upstreamPrefix(), Charsets.ISO_8859_1)
        assertTrue(head.startsWith("GET /a/b?c=1 HTTP/1.1\r\n"))
        assertTrue(head.contains("Host: example.com\r\n"))
        assertFalse(head.contains("Proxy-Connection", ignoreCase = true))
        assertTrue(head.endsWith("Connection: close\r\n\r\n"))
        // Plain HTTP: no "200 Connection Established" in front of the real response.
        assertEquals(0, handshake.replySuccess().size)
    }

    @Test
    fun hostHeaderComesFromTheTargetNotFromTheClient() {
        val handshake = HttpProxyHandshake()
        feed("GET http://example.com:8081/a HTTP/1.1\r\nHost: other.test\r\n\r\n", handshake)
        val head = String(handshake.upstreamPrefix(), Charsets.ISO_8859_1)

        assertTrue(head.startsWith("GET /a HTTP/1.1\r\nHost: example.com:8081\r\n"))
        assertFalse(head.contains("other.test"))
    }

    @Test
    fun missingHostHeaderIsAddedWithoutUserinfo() {
        val handshake = HttpProxyHandshake()
        feed("GET http://user:pw@example.com/ HTTP/1.1\r\n\r\n", handshake)
        val head = String(handshake.upstreamPrefix(), Charsets.ISO_8859_1)

        assertTrue(head.contains("\r\nHost: example.com\r\n"))
    }

    @Test
    fun incompleteHeadAsksForMore() {
        assertEquals(ProxyHandshake.Step.NeedMore, feed("CONNECT example.com:443 HTTP/1.1\r\n"))
    }

    @Test
    fun originFormWithoutSetupPagesIsNotAProxyRequest() {
        val step = feed("GET / HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals(Rep.COMMAND_NOT_SUPPORTED, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun setupPageIsServedFromTheRoot() {
        val pages = SetupPages("192.168.49.1", 8080, 1080)
        val step = feed("GET / HTTP/1.1\r\nHost: 192.168.49.1:8080\r\n\r\n", HttpProxyHandshake(pages))
        assertTrue(step is ProxyHandshake.Step.Serve)
    }

    @Test
    fun malformedRequestLineIsRejected() {
        val step = feed("NONSENSE\r\n\r\n")
        assertEquals(Rep.GENERAL_FAILURE, (step as ProxyHandshake.Step.Reject).rep)
    }

    @Test
    fun errorRepliesAreHttpResponses() {
        val reply = String(HttpProxyHandshake().reply(Rep.HOST_UNREACHABLE), Charsets.ISO_8859_1)
        assertTrue(reply.startsWith("HTTP/1.1 502 Bad Gateway\r\n"))
        assertTrue(reply.contains("Connection: close"))
    }
}
