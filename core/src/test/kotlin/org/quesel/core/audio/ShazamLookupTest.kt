package org.quesel.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson

class ShazamLookupTest {
    private val found = """{"matches":[{"id":"1","offset":52.2}],"track":{"title":" A Song ","subtitle":"A Band",
        "url":"https://www.shazam.com/track/1/a-song","sections":[{"type":"LYRICS"},{"type":"SONG","metadata":[
        {"title":"Label","text":"L"},{"title":"Album","text":"An Album"}]}]}}"""

    @Test fun readsTheSong() {
        assertEquals(Song("A Song", "A Band", "An Album", "https://www.shazam.com/track/1/a-song"), ShazamLookup.parse(found))
        assertEquals("A Song A Band", ShazamLookup.parse(found)?.query)
        assertEquals("A Band – A Song", ShazamLookup.parse(found)?.label)
    }

    @Test fun missingDetailsStayEmpty() {
        val song = ShazamLookup.parse("""{"track":{"title":"T","url":"https://example.com/x","sections":[null,{"metadata":[7]}]}}""")
        assertEquals(Song("T", ""), song)
        assertEquals("T", song?.query)
    }

    @Test fun noMatchIsNotAnError() = assertNull(ShazamLookup.parse("""{"matches":[],"tagid":"x"}"""))

    @Test fun anythingElseIsRefused() {
        for (bad in listOf("", "<html>busy</html>", "[]", "{}", """{"error":"x"}""", """{"track":{"title":""}}""")) {
            assertThrows(bad, IllegalArgumentException::class.java) { ShazamLookup.parse(bad) }
        }
    }

    @Test fun theRequestCarriesTheFingerprintAndNoLocation() {
        val body = ShazamLookup.body("data:audio/vnd.shazam.sig;base64,AAA=", 80_000, 1_700_000_000_000)
        val root = MiniJson.parse(body) as Map<*, *>
        assertEquals(setOf("signature", "timestamp", "timezone"), root.keys)
        assertEquals(5_000L, (root["signature"] as Map<*, *>)["samplems"])
        assertFalse(body.contains("geo"))
        assertTrue(ShazamLookup.url("ab-c", "d-e").startsWith("https://amp.shazam.com/discovery/v5/en/US/web/-/tag/AB-C/d-e?"))
    }
}
