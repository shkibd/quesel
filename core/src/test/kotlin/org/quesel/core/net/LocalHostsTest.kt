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
        for (h in listOf("localhost", "LOCALHOST", "nas.local", "pi.lan", "box.home.arpa")) assertTrue(h, LocalHosts.isLocal(h))
        for (h in listOf("local", "example.com", "lan.example.com", "evil.local.example.com")) assertFalse(h, LocalHosts.isLocal(h))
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
