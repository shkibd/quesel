package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportPreviewTest {
    @Test
    fun sanitizeStripsControlsNewlinesAndBidiAndCapsTheLine() {
        assertEquals("a b cdef", ImportPreview.sanitize("a\nb\tc\u0000\u202Ed\u2066e\u200Ff"))
        assertEquals("bad key", ImportPreview.sanitize("bad\u202E\nkey"))
        val long = ImportPreview.sanitize("x".repeat(500))
        assertEquals(ImportPreview.MAX_LINE, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun capDoesNotSplitASurrogatePair() {
        val emoji = "\uD83D\uDE00"
        assertEquals("ab…", ImportPreview.cap("ab$emoji" + "cd", max = 4))
        assertEquals(3, ImportPreview.cap("ab$emoji" + "cd", max = 4).length)
    }

    @Test
    fun endpointsShowTheCountAndHosts() {
        val json = """[{"id":"e1","url":"https://api.example.com/v1","name":"ok"},{"id":"e2","url":"http://192.168.1.20:11434","model":"m"}]"""
        val s = ImportPreview.describe("ai_endpoints", json)
        assertEquals(ImportPreview.Kind.ENDPOINTS, s.kind)
        assertEquals(2, s.count)
        assertTrue(s.detail.contains("api.example.com"))
        assertTrue(s.detail.contains("192.168.1.20"))
        assertFalse(s.detail.contains("\n"))
    }

    @Test
    fun endpointsCapTheHostListAndTheDetail() {
        val entries = (0 until 8).joinToString(",") { """{"id":"e$it","url":"https://host$it.example.com/v1"}""" }
        val s = ImportPreview.describe("ai_endpoints", "[$entries]")
        assertEquals(8, s.count)
        assertTrue(s.detail.endsWith("…"))
        assertTrue(s.detail.length <= 100)
        assertFalse(s.detail.contains("host4.example.com"))
    }

    @Test
    fun blocklistsShowCountsAndHosts() {
        val urls = "# comment\n\nhttps://lists.example.com/a.txt\nhttps://ads.example.org/b.txt\n"
        val u = ImportPreview.describe("web_block_urls", urls)
        assertEquals(ImportPreview.Kind.URLS, u.kind)
        assertEquals(2, u.count)
        assertTrue(u.detail.contains("lists.example.com"))
        assertTrue(u.detail.contains("ads.example.org"))

        val extra = "# note\nads.example.com\n||tracker.example^\n0.0.0.0 telemetry.example\n\n"
        val e = ImportPreview.describe("web_block_extra", extra)
        assertEquals(ImportPreview.Kind.HOSTS, e.kind)
        assertEquals(3, e.count)
        assertEquals("", e.detail)
    }

    @Test
    fun plainValuesAreSingleSanitizedLines() {
        val s = ImportPreview.describe("searx_url", "https://search.example\n\u202E• offline: false" + "y".repeat(300))
        assertEquals(ImportPreview.Kind.TEXT, s.kind)
        assertFalse(s.detail.contains("\n"))
        assertFalse(s.detail.contains("\u202E"))
        assertTrue(s.detail.startsWith("https://search.example • offline"))
        assertTrue(s.detail.length <= ImportPreview.MAX_LINE)
    }
}
