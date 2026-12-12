package com.nibbl4.proxcell.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class DeviceNameProbeTest {

    /** A response to [DeviceNameProbe.ptrQuery]: the question echoed, one PTR answer using compression. */
    private fun ptrResponse(id: Int, qname: String, target: String): ByteArray {
        val query = DeviceNameProbe.ptrQuery(id, qname)
        val header = query.copyOf(12)
        header[2] = 0x84.toByte() // QR + AA
        header[7] = 1 // ANCOUNT
        val body = ByteArrayOutputStream()
        body.write(header)
        body.write(query, 12, query.size - 12) // the question
        body.write(0xC0); body.write(12) // answer name: pointer to the question name
        body.write(byteArrayOf(0, 12, 0, 1)) // PTR IN
        body.write(byteArrayOf(0, 0, 0, 10)) // TTL
        val rdata = ByteArrayOutputStream()
        for (label in target.split('.').filter { it.isNotEmpty() }) {
            rdata.write(label.length); rdata.write(label.toByteArray())
        }
        rdata.write(0)
        body.write(0); body.write(rdata.size())
        body.write(rdata.toByteArray())
        return body.toByteArray()
    }

    @Test
    fun readsThePtrTarget() {
        val qname = "176.49.168.192.in-addr.arpa"
        val reply = ptrResponse(0x1234, qname, "Taner-MacBook-Air.local.")
        assertEquals("Taner-MacBook-Air.local", DeviceNameProbe.parsePtrAnswer(reply, 0x1234))
        assertEquals("Taner-MacBook-Air", DeviceNameProbe.cleanMdnsName("Taner-MacBook-Air.local."))
    }

    @Test
    fun ignoresAQueryAndAForeignId() {
        val qname = "1.49.168.192.in-addr.arpa"
        assertNull(DeviceNameProbe.parsePtrAnswer(DeviceNameProbe.ptrQuery(7, qname), 7))
        assertNull(DeviceNameProbe.parsePtrAnswer(ptrResponse(7, qname, "x.local"), 8))
    }

    @Test
    fun nodeStatusPicksTheUniqueWorkstationName() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0))
        out.write(DeviceNameProbe.nodeStatusQuery(0x1234), 12, 34) // the encoded "*" name
        out.write(byteArrayOf(0, 0x21, 0, 1, 0, 0, 0, 0)) // NBSTAT IN TTL
        fun entry(name: String, suffix: Int, group: Boolean): ByteArray =
            name.padEnd(15).toByteArray() +
                byteArrayOf(suffix.toByte(), if (group) 0x80.toByte() else 0, 0)
        val entries = entry("WORKGROUP", 0x00, true) + entry("DESKTOP-7Q2", 0x20, false) +
            entry("DESKTOP-7Q2", 0x00, false)
        out.write(0); out.write(entries.size + 1) // RDLENGTH
        out.write(3) // number of names
        out.write(entries)
        assertEquals("DESKTOP-7Q2", DeviceNameProbe.parseNodeStatus(out.toByteArray()))
    }

    @Test
    fun nodeStatusQueryEncodesTheWildcard() {
        val q = DeviceNameProbe.nodeStatusQuery(1)
        assertEquals(50, q.size)
        assertEquals("CK" + "A".repeat(30), String(q, 13, 32))
    }
}
