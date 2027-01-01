package dev.javiyt.blockgridrivals.app.duel.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The manual `ip:port` parser of docs/tasks/T33.md (issue #33, AC-3):
 * the path that works when NSD discovery is blocked. The parser is
 * strict on purpose — an IPv4 dotted quad and a port, nothing else —
 * because the issue forbids guessing (no DNS, no subnet scanning).
 */
class ManualAddressTest {

    @Test
    fun parsesCanonicalAddress() {
        val address = ManualAddress.parse("192.168.1.23:45678")
        assertNotNull(address)
        assertEquals("192.168.1.23", address!!.host)
        assertEquals(45678, address.port)
    }

    @Test
    fun parsesBoundaryPorts() {
        assertEquals(1, ManualAddress.parse("10.0.2.15:1")!!.port)
        assertEquals(65535, ManualAddress.parse("10.0.2.15:65535")!!.port)
    }

    @Test
    fun trimsSurroundingWhitespace() {
        val address = ManualAddress.parse("  10.0.0.5:9000  ")
        assertNotNull(address)
        assertEquals("10.0.0.5", address!!.host)
    }

    @Test
    fun rejectsGarbage() {
        // The out-of-scope clause: no hostnames, no scanning, no guessing.
        assertNull(ManualAddress.parse(""))
        assertNull(ManualAddress.parse("192.168.1.23")) // no port
        assertNull(ManualAddress.parse(":45678")) // no host
        assertNull(ManualAddress.parse("192.168.1.23:")) // no port value
        assertNull(ManualAddress.parse("hostname:80")) // not an IPv4
        assertNull(ManualAddress.parse("2001:db8::1:80")) // IPv6 is out of scope
        assertNull(ManualAddress.parse("192.168.1.256:80")) // octet above 255
        assertNull(ManualAddress.parse("192.168.01.2:80")) // leading zero
        assertNull(ManualAddress.parse("192.168.1:80")) // three octets
        assertNull(ManualAddress.parse("192.168.1.2.3:80")) // five octets
        assertNull(ManualAddress.parse("192.168.1.2:0")) // port zero
        assertNull(ManualAddress.parse("192.168.1.2:65536")) // port above range
        assertNull(ManualAddress.parse("192.168.1.2:80:90")) // two separators
        assertNull(ManualAddress.parse("192.168.1.2:abc")) // non-numeric port
        assertNull(ManualAddress.parse("192.168.1. 2:80")) // space inside
    }

    @Test
    fun toStringIsCanonical() {
        val address = ManualAddress.parse("10.0.2.15:9000")
        assertEquals("10.0.2.15:9000", address.toString())
    }
}