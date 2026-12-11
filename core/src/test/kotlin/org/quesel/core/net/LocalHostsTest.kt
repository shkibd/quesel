package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHostsTest {
    @Test
    fun privateAndLoopbackIpv4AreLocal() {
        for (h in listOf("10.0.0.1", "127.0.0.1", "192.168.1.100", "172.16.0.1", "172.31.255.255")) assertTrue(h, LocalHosts.isLocal(h))
    }

    @Test
    fun publicSharedAndTrickIpv4AreNot() {
        for (h in listOf("8.8.8.8", "172.32.0.1", "100.64.0.1", "100.127.255.254", "10.0.0.1.example.com", "010.0.0.1", "256.1.1.1", "10.0.0"))
            assertFalse(h, LocalHosts.isLocal(h))
    }

    @Test
    fun localNames() {
        for (h in listOf("localhost", "LOCALHOST", "nas.local", "a.local", "pi.lan", "box.home.arpa")) assertTrue(h, LocalHosts.isLocal(h))
        // A bare suffix has no label in front of it, so it is not the user's name.
        for (h in listOf("local", ".local", ".lan", ".home.arpa", "home.arpa", "..local", "x..local",
            "example.com", "lan.example.com", "evil.local.example.com")) assertFalse(h, LocalHosts.isLocal(h))
    }

    @Test
    fun ipv6LoopbackAndUniqueLocal() {
        for (h in listOf("::1", "[::1]", "0:0:0:0:0:0:0:1", "fd00::1", "[fd12:3456:789a::1]", "fc00::", "FDFF:ffff::1")) assertTrue(h, LocalHosts.isLocal(h))
    }

    @Test
    fun otherIpv6AndMalformedAreNot() {
        for (h in listOf("::", "2001:db8::1", "fe80::1", "fe80::1%wlan0", "::ffff:192.168.1.1", "fd00:::1", "1:2:3:4:5:6:7:8:9", "fd00::12345", "[::1", "::2"))
            assertFalse(h, LocalHosts.isLocal(h))
    }

    @Test
    fun onlyNamesNeedResolving() {
        for (h in listOf("localhost", "nas.local", "Pi.LAN", "box.home.arpa")) assertTrue(h, LocalHosts.isName(h))
        for (h in listOf("192.168.1.2", "127.0.0.1", "::1", "[fd00::1]", "fd00::1", "example.com", "8.8.8.8",
            ".local", ".lan", ".home.arpa")) assertFalse(h, LocalHosts.isName(h))
    }

    @Test
    fun resolvedAddressesFollowTheLiteralRule() {
        fun v4(vararg b: Int) = ByteArray(4) { b[it].toByte() }
        fun v6(s: String) = java.net.InetAddress.getByName(s).address
        for (a in listOf(v4(10, 1, 2, 3), v4(127, 0, 0, 1), v4(192, 168, 0, 9), v4(172, 16, 0, 1), v4(172, 31, 255, 255), v6("::1"), v6("fd00::1"), v6("fc12::5")))
            assertTrue(a.joinToString(), LocalHosts.isLocalAddress(a))
        for (a in listOf(v4(8, 8, 8, 8), v4(172, 32, 0, 1), v4(100, 64, 0, 1), v4(169, 254, 1, 1), v4(192, 169, 0, 1), v4(0, 0, 0, 0),
            v6("::"), v6("2001:db8::1"), v6("fe80::1"), v6("::2"), ByteArray(0), ByteArray(5)))
            assertFalse(a.joinToString(), LocalHosts.isLocalAddress(a))
        // An IPv4-mapped IPv6 address is not local, as for literals. (Java turns "::ffff:a.b.c.d"
        // into an Inet4Address, so build the 16 bytes directly.)
        val mapped = ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = 192.toByte(); it[13] = 168.toByte(); it[15] = 1 }
        assertFalse(LocalHosts.isLocalAddress(mapped))
    }

    @Test
    fun formFieldsRefuseHeaderBreakers() {
        assertEquals("image_file", FormFields.param("image_file"))
        assertEquals("encoded_image[]", FormFields.param("encoded_image[]"))
        for (bad in listOf("", "a\"b", "a\r\nX-Evil: 1", "a\\b", "a\u0000", "a\u007f"))
            assertTrue(bad, runCatching { FormFields.param(bad) }.isFailure)
        assertEquals("image/jpeg", FormFields.mime("image/jpeg"))
        for (bad in listOf("image/jpeg\r\nX: y", "image", "image/jpeg; x=1", ""))
            assertTrue(bad, runCatching { FormFields.mime(bad) }.isFailure)
    }
}
