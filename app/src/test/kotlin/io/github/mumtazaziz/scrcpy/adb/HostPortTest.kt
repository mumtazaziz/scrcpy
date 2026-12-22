package io.github.mumtazaziz.scrcpy.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostPortTest {
    @Test
    fun parse() {
        assertEquals(HostPort("192.168.1.2", 5555), HostPort.parse(" 192.168.1.2 "))
        assertEquals(HostPort("192.168.1.2", 37123), HostPort.parse("192.168.1.2:37123"))
        assertEquals(HostPort("fe80::1", 5555), HostPort.parse("fe80::1"))
        assertEquals(HostPort("fe80::1", 1234), HostPort.parse("[fe80::1]:1234"))
        assertEquals("[fe80::1]:1234", HostPort("fe80::1", 1234).toString())
    }

    @Test
    fun rejectInvalid() {
        for (text in listOf("", ":5555", "host:", "host:0", "host:65536", "host:abc", "a b", "[::1", "[::1]5555")) {
            assertNull(text, HostPort.parse(text))
        }
        assertNull(HostPort.parse("192.168.1.2", defaultPort = null))
    }
}
