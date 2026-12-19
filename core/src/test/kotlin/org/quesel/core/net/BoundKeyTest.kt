package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundKeyTest {
    @Test
    fun aKeyIsReturnedOnlyForItsOwnServer() {
        val stored = BoundKey.bind("https://api.example.com/v1", "sk-1")
        assertEquals(BoundKey.Read.Match("sk-1"), BoundKey.read(stored, "https://api.example.com/v1"))
        // Another path on the same server is the same server.
        assertEquals(BoundKey.Read.Match("sk-1"), BoundKey.read(stored, "https://API.example.com:443/other"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, "https://evil.example.net/v1"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, "http://api.example.com/v1"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, "https://api.example.com:8443/v1"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, ""))
    }

    @Test
    fun anOlderOrServerlessKeyIsUnbound() {
        assertEquals(BoundKey.Read.Unbound("sk-old"), BoundKey.read("sk-old", "https://api.example.com"))
        // A key typed before the server address has no server to be bound to yet.
        assertEquals("sk-2", BoundKey.bind("  ", "sk-2"))
        assertEquals(BoundKey.Read.Unbound("sk-2"), BoundKey.read(BoundKey.bind("", "sk-2"), "https://a.example"))
    }

    @Test
    fun aKeyWithLineBreaksSurvives() {
        val stored = BoundKey.bind("https://a.example", "line1\nline2")
        assertEquals(BoundKey.Read.Match("line1\nline2"), BoundKey.read(stored, "https://a.example/x"))
    }

    @Test
    fun aDamagedBoundValueIsNeverSent() {
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read("quesel-bound:v1\nhttps://a.example", "https://a.example"))
    }

    @Test
    fun sameServerComparesSchemeHostAndPort() {
        assertTrue(BoundKey.sameServer("http://192.168.1.5/x", "http://192.168.1.5:80/y"))
        assertFalse(BoundKey.sameServer("not a url", "not a url"))
        assertFalse(BoundKey.sameServer("https://a.example", "https://b.example"))
        assertFalse(BoundKey.sameServer("/relative", "/relative"))
    }

    @Test
    fun underscoreLanHostsKeepTheirBinding() {
        val stored = BoundKey.bind("http://my_nas.lan:8080/v1", "sk-nas")
        assertEquals(BoundKey.Read.Match("sk-nas"), BoundKey.read(stored, "http://my_nas.lan:8080/other"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, "http://my_nas.lan:8081/v1"))
        assertEquals(BoundKey.Read.Elsewhere, BoundKey.read(stored, "https://my_nas.lan:8080/v1"))
        assertTrue(BoundKey.sameServer("HTTP://MY_NAS.LAN:8080/x", "http://my_nas.lan:8080"))
        assertFalse(BoundKey.sameServer("http://my_nas.lan:8080", "http://my-nas.lan:8080"))
    }

    @Test
    fun aPastedKeyLosesItsSurroundingWhitespace() {
        // The Vault trims the whole stored record, which cannot reach the key behind the server.
        val stored = BoundKey.bind("https://api.example.com/v1", "  sk-3 \n")
        assertEquals(BoundKey.Read.Match("sk-3"), BoundKey.read(stored.trim(), "https://api.example.com/v1"))
        assertEquals("sk-4", BoundKey.bind("", "\tsk-4 "))
    }
}
